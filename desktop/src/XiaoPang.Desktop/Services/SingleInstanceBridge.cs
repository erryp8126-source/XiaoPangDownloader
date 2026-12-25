using System.IO;
using System.IO.Pipes;
using System.Text;
using XiaoPang.Core.Integration;

namespace XiaoPang.Desktop.Services;

/// <summary>
/// Lightweight per-user named-pipe bridge so xiaopang:// protocol launches forward URLs
/// to an already-running XiaoPang Desktop window instead of spawning duplicate instances.
/// </summary>
public sealed class SingleInstanceBridge : IDisposable
{
    private readonly string _pipeName;
    private readonly Action<string> _onUriReceived;
    private readonly CancellationTokenSource _cts = new();
    private Task? _listenTask;

    public SingleInstanceBridge(Action<string> onUriReceived, string? customPipeName = null)
    {
        _onUriReceived = onUriReceived;
        _pipeName = customPipeName ?? BuildDefaultPipeName();
    }

    public static string BuildDefaultPipeName()
    {
        var user = Environment.UserName ?? "default";
        var safeUser = new string(user.Where(char.IsLetterOrDigit).ToArray());
        return $"XiaoPangDownloader_SingleInstance_v1_{safeUser}";
    }

    public void StartListening()
    {
        if (_listenTask is not null) return;
        _listenTask = Task.Run(() => ListenLoopAsync(_cts.Token));
    }

    public static bool TryForwardToRunningInstance(string rawUri, string? customPipeName = null, int timeoutMs = 800)
    {
        var pipeName = customPipeName ?? BuildDefaultPipeName();
        try
        {
            using var client = new NamedPipeClientStream(".", pipeName, PipeDirection.Out, PipeOptions.CurrentUserOnly);
            client.Connect(timeoutMs);
            var payload = Encoding.UTF8.GetBytes(rawUri.Trim() + "\n");
            client.Write(payload, 0, payload.Length);
            client.Flush();
            return true;
        }
        catch
        {
            return false;
        }
    }

    private async Task ListenLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                await using var server = new NamedPipeServerStream(
                    _pipeName,
                    PipeDirection.In,
                    maxNumberOfServerInstances: 4,
                    PipeTransmissionMode.Byte,
                    PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);

                await server.WaitForConnectionAsync(ct);
                using var readCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                readCts.CancelAfter(TimeSpan.FromSeconds(2));
                var line = await ReadBoundedLineAsync(server, XiaoPangUriProtocol.MaxUriLength, readCts.Token);
                if (!string.IsNullOrWhiteSpace(line))
                {
                    _onUriReceived(line.Trim());
                }
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch
            {
                try { await Task.Delay(250, ct); } catch { break; }
            }
        }
    }

    private static async Task<string?> ReadBoundedLineAsync(Stream stream, int maxChars, CancellationToken ct)
    {
        var maxBytes = maxChars * 4;
        using var ms = new MemoryStream();
        var buf = new byte[512];
        while (ms.Length < maxBytes)
        {
            int got = await stream.ReadAsync(buf.AsMemory(0, Math.Min(buf.Length, maxBytes - (int)ms.Length)), ct);
            if (got <= 0) break;
            int nlIdx = Array.IndexOf(buf, (byte)'\n', 0, got);
            if (nlIdx >= 0)
            {
                ms.Write(buf, 0, nlIdx);
                break;
            }
            ms.Write(buf, 0, got);
        }

        if (ms.Length == 0) return null;
        var text = Encoding.UTF8.GetString(ms.GetBuffer(), 0, (int)ms.Length).TrimEnd('\r');
        return text.Length <= maxChars ? text : null;
    }

    public void Dispose()
    {
        _cts.Cancel();
        _cts.Dispose();
    }
}
