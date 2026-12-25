namespace XiaoPang.Core.YtDlp;

/// <summary>
/// 按需限并发、代理一致、防串图的视频缩略图字节加载器。
/// </summary>
public sealed class VideoThumbnailLoader : IDisposable
{
    public const int DefaultMaxConcurrency = 3;
    public const long MaxThumbnailBytes = 4L * 1024 * 1024;

    private readonly SemaphoreSlim _gate;
    private readonly HttpClient? _ownedClient;
    private readonly Func<Uri, CancellationToken, Task<byte[]>> _fetcher;
    private readonly CancellationTokenSource _lifetime = new();
    private bool _disposed;

    public long Generation { get; }

    public VideoThumbnailLoader(string? proxy, long generation, int maxConcurrency = DefaultMaxConcurrency)
    {
        if (maxConcurrency < 1) throw new ArgumentOutOfRangeException(nameof(maxConcurrency));
        Generation = generation;
        _gate = new SemaphoreSlim(maxConcurrency, maxConcurrency);
        _ownedClient = PreviewStream.CreateClient(proxy);
        _ownedClient.MaxResponseContentBufferSize = MaxThumbnailBytes;
        _ownedClient.Timeout = TimeSpan.FromSeconds(15);
        _fetcher = FetchWithOwnedClientAsync;
    }

    public VideoThumbnailLoader(
        Func<Uri, CancellationToken, Task<byte[]>> fetcher,
        long generation,
        int maxConcurrency = DefaultMaxConcurrency)
    {
        if (maxConcurrency < 1) throw new ArgumentOutOfRangeException(nameof(maxConcurrency));
        Generation = generation;
        _gate = new SemaphoreSlim(maxConcurrency, maxConcurrency);
        _fetcher = fetcher ?? throw new ArgumentNullException(nameof(fetcher));
    }

    public static bool TryValidateUrl(string? url, out Uri? uri)
    {
        uri = null;
        if (string.IsNullOrWhiteSpace(url)) return false;
        if (!Uri.TryCreate(url.Trim(), UriKind.Absolute, out var parsed)) return false;
        if (parsed.Scheme is not ("http" or "https") || parsed.UserInfo.Length > 0) return false;
        uri = parsed;
        return true;
    }

    public async Task<byte[]?> LoadBytesAsync(string? url, CancellationToken externalCt = default)
    {
        if (_disposed || !TryValidateUrl(url, out var uri) || uri is null)
            return null;

        using var linked = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token, externalCt);
        var ct = linked.Token;
        bool acquired = false;
        try
        {
            await _gate.WaitAsync(ct).ConfigureAwait(false);
            acquired = true;
            if (_disposed || ct.IsCancellationRequested) return null;
            var data = await _fetcher(uri, ct).ConfigureAwait(false);
            if (_disposed || ct.IsCancellationRequested || data.Length == 0 || data.Length > MaxThumbnailBytes)
                return null;
            return data;
        }
        catch (Exception)
        {
            return null;
        }
        finally
        {
            if (acquired)
            {
                try { _gate.Release(); } catch (ObjectDisposedException) { }
            }
        }
    }

    private async Task<byte[]> FetchWithOwnedClientAsync(Uri uri, CancellationToken ct)
    {
        using var response = await _ownedClient!.GetAsync(uri, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode) return Array.Empty<byte>();
        if (response.Content.Headers.ContentLength is > MaxThumbnailBytes) return Array.Empty<byte>();
        await using var stream = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        using var ms = new MemoryStream();
        var buffer = new byte[16384];
        long total = 0;
        int read;
        while ((read = await stream.ReadAsync(buffer, ct).ConfigureAwait(false)) > 0)
        {
            total += read;
            if (total > MaxThumbnailBytes) return Array.Empty<byte>();
            ms.Write(buffer, 0, read);
        }
        return ms.ToArray();
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        try { _lifetime.Cancel(); } catch { }
        _ownedClient?.Dispose();
        _lifetime.Dispose();
        _gate.Dispose();
    }
}
