using System.Net;
using System.Net.Http.Headers;
using System.Net.Sockets;
using System.Text;
using XiaoPang.Core.Network;

namespace XiaoPang.Core.YtDlp;

// MediaElement cannot attach extractor headers or use a per-video proxy.
// Expose one opaque, local-only URL for the current clip. No arbitrary targets.
public sealed class PreviewStream : IDisposable
{
    private readonly TcpListener _listener = new(IPAddress.Loopback, 0);
    private readonly CancellationTokenSource _stop = new();
    private readonly HttpClient _client;
    private readonly PreviewSource _media;
    public Uri Address { get; }

    public static HttpClient CreateClient(string? proxy)
    {
        var handler = new SocketsHttpHandler
        {
            UseCookies = false, UseProxy = proxy != null, ConnectTimeout = TimeSpan.FromSeconds(12)
        };
        if (proxy != null)
        {
            var (_, config, error) = NetworkSplitPolicy.ValidateProxyAddress(proxy);
            if (config == null) throw new ArgumentException(error);
            handler.Proxy = new WebProxy(config.ProxyUri);
        }
        return new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(25) };
    }

    public PreviewStream(PreviewSource media, string? proxy)
    {
        _media = media;
        _client = CreateClient(proxy);
        _listener.Start(8);
        Address = new Uri($"http://127.0.0.1:{((IPEndPoint)_listener.LocalEndpoint).Port}/{Guid.NewGuid():N}.mp4");
        _ = AcceptAsync(_stop.Token);
    }

    private async Task AcceptAsync(CancellationToken stop)
    {
        try
        {
            while (!stop.IsCancellationRequested)
            {
                var socket = await _listener.AcceptTcpClientAsync(stop).ConfigureAwait(false);
                _ = SendAsync(socket, stop);
            }
        }
        catch (Exception e) when (e is OperationCanceledException or SocketException or ObjectDisposedException) { }
    }

    private async Task SendAsync(TcpClient socket, CancellationToken stop)
    {
        using var connection = socket;
        using var cancel = CancellationTokenSource.CreateLinkedTokenSource(stop);
        var ct = cancel.Token;
        try
        {
            cancel.CancelAfter(TimeSpan.FromSeconds(10));
            var stream = connection.GetStream();
            var header = new byte[16384];
            int length = 0, end;
            do
            {
                int read = await stream.ReadAsync(header.AsMemory(length), ct).ConfigureAwait(false);
                if (read == 0) return;
                length += read;
                end = header.AsSpan(0, length).IndexOf("\r\n\r\n"u8);
            } while (end < 0 && length < header.Length);
            if (end < 0) return;
            var lines = Encoding.ASCII.GetString(header, 0, end).Split("\r\n");
            var first = lines[0].Split(' ');
            if (first.Length != 3 || first[0] is not ("GET" or "HEAD") || first[1] != Address.AbsolutePath)
            {
                await stream.WriteAsync("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n"u8.ToArray(), ct);
                return;
            }
            cancel.CancelAfter(Timeout.InfiniteTimeSpan);
            using var request = new HttpRequestMessage(first[0] == "HEAD" ? HttpMethod.Head : HttpMethod.Get, _media.Url);
            foreach (var (name, value) in _media.Headers) request.Headers.TryAddWithoutValidation(name, value);
            var range = lines.FirstOrDefault(l => l.StartsWith("Range:", StringComparison.OrdinalIgnoreCase));
            if (range != null && RangeHeaderValue.TryParse(range[6..].Trim(), out var parsed) && parsed.Ranges.Count == 1)
                request.Headers.Range = parsed;

            using var response = await _client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
            var status = (int)response.StatusCode;
            var content = response.Content.Headers;
            var reply = new StringBuilder($"HTTP/1.1 {status} {(status == 206 ? "Partial Content" : status == 200 ? "OK" : "Error")}\r\n");
            reply.Append("Content-Type: video/mp4\r\nConnection: close\r\n");
            if (response.Headers.AcceptRanges.Contains("bytes") || status == 206) reply.Append("Accept-Ranges: bytes\r\n");
            if (content.ContentRange != null) reply.Append($"Content-Range: {content.ContentRange}\r\n");
            if (content.ContentLength is long size) reply.Append($"Content-Length: {size}\r\n");
            await stream.WriteAsync(Encoding.ASCII.GetBytes(reply.Append("\r\n").ToString()), ct);
            if (first[0] == "GET" && status is 200 or 206)
                await response.Content.CopyToAsync(stream, ct).ConfigureAwait(false);
        }
        catch (Exception e) when (e is IOException or SocketException or HttpRequestException
            or OperationCanceledException or ObjectDisposedException or InvalidOperationException)
        {
            // Seeks abandon the previous connection. MediaFailed handles playback errors.
        }
    }

    public void Dispose()
    {
        _stop.Cancel();
        _listener.Stop();
        _client.Dispose();
        _stop.Dispose();
    }
}
