using System.IO;
using System.IO.Pipes;
using System.Text;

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
                using var reader = new StreamReader(server, Encoding.UTF8, leaveOpen: true);
                var line = await reader.ReadLineAsync(ct);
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

    public void Dispose()
    {
        _cts.Cancel();
        _cts.Dispose();
    }
}
