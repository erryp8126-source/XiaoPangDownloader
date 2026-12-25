using System.Globalization;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using XiaoPang.Core.Integration;
using XiaoPang.Core.Network;

namespace XiaoPang.Desktop.Services;

/// <summary>
/// Minimal zero-UAC TCP HTTP/1.1 receiver for local-LAN phone-to-desktop link handoff.
/// Requires a per-session random pairing token on every request.
/// </summary>
public sealed class LanLinkReceiverService : IDisposable
{
    private const int MaxConcurrentClients = 16;

    private readonly Action<string> _onUrlReceived;
    private readonly AppLogger? _logger;
    private readonly object _lock = new();
    private readonly SemaphoreSlim _clientSlots = new(MaxConcurrentClients, MaxConcurrentClients);
    private TcpListener? _listener;
    private CancellationTokenSource? _cts;
    private Task? _acceptTask;

    public LanLinkReceiverService(Action<string> onUrlReceived, AppLogger? logger = null)
    {
        _onUrlReceived = onUrlReceived;
        _logger = logger;
        PairingToken = LanLinkReceiverLogic.GeneratePairingToken();
    }

    public string PairingToken { get; private set; }
    public int ListeningPort { get; private set; }
    public bool IsRunning => _listener is not null;

    public string RotateToken()
    {
        lock (_lock)
        {
            PairingToken = LanLinkReceiverLogic.GeneratePairingToken();
            return PairingToken;
        }
    }

    public int Start(int port = LanLinkReceiverLogic.DefaultPort, IPAddress? bindAddress = null)
    {
        Stop();
        var addr = bindAddress ?? IPAddress.Any;
        var listener = new TcpListener(addr, port);
        listener.Start();
        var actualPort = ((IPEndPoint)listener.LocalEndpoint).Port;

        lock (_lock)
        {
            _listener = listener;
            ListeningPort = actualPort;
            _cts = new CancellationTokenSource();
            var token = _cts.Token;
            _acceptTask = Task.Run(() => AcceptLoopAsync(listener, token), token);
        }

        _logger?.Info("LAN", $"局域网收链服务已启动 port={actualPort}");
        return actualPort;
    }

    public void Stop()
    {
        TcpListener? prevListener;
        CancellationTokenSource? prevCts;
        Task? prevAccept;
        lock (_lock)
        {
            prevListener = _listener;
            prevCts = _cts;
            prevAccept = _acceptTask;
            _listener = null;
            _cts = null;
            _acceptTask = null;
            ListeningPort = 0;
        }

        try { prevCts?.Cancel(); } catch { }
        try { prevListener?.Stop(); } catch { }
        if (prevCts is not null)
        {
            if (prevAccept is not null && !prevAccept.IsCompleted)
            {
                _ = prevAccept.ContinueWith(_ => { try { prevCts.Dispose(); } catch { } }, TaskScheduler.Default);
            }
            else
            {
                try { prevCts.Dispose(); } catch { }
            }
        }
    }

    public static IReadOnlyList<string> GetLocalLanIpv4Addresses()
    {
        var results = new List<string>();
        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up) continue;
                if (nic.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
                var desc = nic.Description ?? string.Empty;
                var name = nic.Name ?? string.Empty;
                if (desc.Contains("Wintun", StringComparison.OrdinalIgnoreCase) ||
                    desc.Contains("Clash", StringComparison.OrdinalIgnoreCase) ||
                    name.Contains("vEthernet", StringComparison.OrdinalIgnoreCase) ||
                    name.Contains("WSL", StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }

                foreach (var ua in nic.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    var bytes = ua.Address.GetAddressBytes();
                    bool isPrivate = bytes[0] == 10
                        || (bytes[0] == 172 && bytes[1] is >= 16 and <= 31)
                        || (bytes[0] == 192 && bytes[1] == 168);
                    if (isPrivate)
                    {
                        results.Add(ua.Address.ToString());
                    }
                }
            }
        }
        catch
        {
            // best effort
        }

        return results.Distinct(StringComparer.Ordinal).ToList();
    }

    private async Task AcceptLoopAsync(TcpListener listener, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            TcpClient? client = null;
            try
            {
                client = await listener.AcceptTcpClientAsync(ct);
                if (!_clientSlots.Wait(0))
                {
                    client.Dispose();
                    continue;
                }
                var accepted = client;
                client = null;
                _ = Task.Run(async () =>
                {
                    try { await HandleClientAsync(accepted, ct); }
                    finally { _clientSlots.Release(); }
                }, CancellationToken.None);
            }
            catch (OperationCanceledException)
            {
                client?.Dispose();
                break;
            }
            catch (ObjectDisposedException)
            {
                client?.Dispose();
                break;
            }
            catch
            {
                client?.Dispose();
            }
        }
    }

    private async Task HandleClientAsync(TcpClient client, CancellationToken ct)
    {
        using (client)
        {
            try
            {
                if (client.Client.RemoteEndPoint is IPEndPoint remoteEp &&
                    !NetworkSplitPolicy.IsPrivateOrLoopbackAddress(remoteEp.Address))
                {
                    return;
                }

                client.ReceiveTimeout = 5000;
                client.SendTimeout = 5000;
                using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                timeoutCts.CancelAfter(TimeSpan.FromSeconds(5));
                var tok = timeoutCts.Token;

                await using var stream = client.GetStream();
                var raw = await ReadBoundedRequestAsync(stream, LanLinkReceiverLogic.MaxRequestBytes, tok);
                if (raw.Length == 0) return;

                var headerEnd = FindHeaderBoundary(raw);
                if (headerEnd < 0)
                {
                    await WriteResponseAsync(stream, 400, "Bad Request", "application/json; charset=utf-8",
                        "{\"ok\":false,\"error\":\"Malformed HTTP request\"}", tok);
                    return;
                }

                var headerText = Encoding.ASCII.GetString(raw, 0, headerEnd);
                var lines = headerText.Split(["\r\n", "\n"], StringSplitOptions.None);
                if (lines.Length == 0) return;

                var reqParts = lines[0].Split(' ');
                if (reqParts.Length < 2)
                {
                    await WriteResponseAsync(stream, 400, "Bad Request", "application/json; charset=utf-8",
                        "{\"ok\":false,\"error\":\"Invalid request line\"}", tok);
                    return;
                }

                var method = reqParts[0].Trim().ToUpperInvariant();
                var rawTarget = reqParts[1].Trim();
                var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                for (int i = 1; i < lines.Length; i++)
                {
                    var colon = lines[i].IndexOf(':');
                    if (colon > 0)
                    {
                        headers[lines[i][..colon].Trim()] = lines[i][(colon + 1)..].Trim();
                    }
                }

                var bodyStart = headerEnd + (raw[headerEnd] == '\r' ? 4 : 2);
                int contentLength = 0;
                if (headers.TryGetValue("Content-Length", out var clRaw))
                {
                    if (!int.TryParse(clRaw, NumberStyles.None, CultureInfo.InvariantCulture, out contentLength))
                    {
                        await WriteResponseAsync(stream, 400, "Bad Request", "application/json; charset=utf-8",
                            "{\"ok\":false,\"error\":\"Invalid Content-Length\"}", tok);
                        return;
                    }
                }

                if (contentLength > LanLinkReceiverLogic.MaxRequestBytes)
                {
                    await WriteResponseAsync(stream, 413, "Payload Too Large", "application/json; charset=utf-8",
                        "{\"ok\":false,\"error\":\"Payload too large\"}", tok);
                    return;
                }

                using var bodyBytes = new MemoryStream();
                if (bodyStart < raw.Length)
                {
                    bodyBytes.Write(raw, bodyStart, raw.Length - bodyStart);
                }

                var buf = new byte[4096];
                while (bodyBytes.Length < contentLength)
                {
                    int need = (int)Math.Min(buf.Length, contentLength - bodyBytes.Length);
                    int got = await stream.ReadAsync(buf.AsMemory(0, need), tok);
                    if (got <= 0) break;
                    bodyBytes.Write(buf, 0, got);
                }

                var qIdx = rawTarget.IndexOf('?');
                var path = qIdx >= 0 ? rawTarget[..qIdx] : rawTarget;
                var query = qIdx >= 0 ? rawTarget[(qIdx + 1)..] : string.Empty;
                var expectedToken = PairingToken;

                if (method == "GET" && path == "/")
                {
                    var queryToken = ExtractQueryParam(query, "token");
                    if (!LanLinkReceiverLogic.VerifyToken(queryToken, expectedToken))
                    {
                        await WriteResponseAsync(stream, 401, "Unauthorized", "text/plain; charset=utf-8",
                            "Unauthorized: invalid or missing pairing token.", tok);
                        return;
                    }

                    var html = LanLinkReceiverLogic.BuildMobilePushPageHtml(expectedToken);
                    await WriteResponseAsync(stream, 200, "OK", "text/html; charset=utf-8", html, tok);
                    return;
                }

                if (method == "POST" && path == "/api/send")
                {
                    headers.TryGetValue("X-XiaoPang-Token", out var headerToken);
                    var providedToken = headerToken ?? ExtractQueryParam(query, "token");
                    if (!LanLinkReceiverLogic.VerifyToken(providedToken, expectedToken))
                    {
                        await WriteResponseAsync(stream, 401, "Unauthorized", "application/json; charset=utf-8",
                            "{\"ok\":false,\"error\":\"配对口令无效\"}", tok);
                        return;
                    }

                    headers.TryGetValue("Content-Type", out var contentType);
                    var bodyText = Encoding.UTF8.GetString(bodyBytes.ToArray());
                    if (!LanLinkReceiverLogic.TryExtractUrlFromPayload(bodyText, contentType, out var url, out var err) || url is null)
                    {
                        var errJson = JsonSerializer.Serialize(new { ok = false, error = err ?? "无效链接" });
                        await WriteResponseAsync(stream, 400, "Bad Request", "application/json; charset=utf-8", errJson, tok);
                        return;
                    }

                    _logger?.Info("LAN", "收到来自局域网手机投送的链接");
                    _onUrlReceived(url);
                    await WriteResponseAsync(stream, 200, "OK", "application/json; charset=utf-8", "{\"ok\":true}", tok);
                    return;
                }

                await WriteResponseAsync(stream, 404, "Not Found", "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":\"Not Found\"}", tok);
            }
            catch
            {
                // Ignore client disconnects or malformed sockets
            }
        }
    }

    private static async Task<byte[]> ReadBoundedRequestAsync(NetworkStream stream, int maxBytes, CancellationToken ct)
    {
        using var ms = new MemoryStream();
        var buf = new byte[4096];
        while (ms.Length < maxBytes)
        {
            int got = await stream.ReadAsync(buf.AsMemory(0, Math.Min(buf.Length, maxBytes - (int)ms.Length)), ct);
            if (got <= 0) break;
            ms.Write(buf, 0, got);
            if (FindHeaderBoundary(ms.GetBuffer(), (int)ms.Length) >= 0)
            {
                break;
            }
        }
        return ms.ToArray();
    }

    private static int FindHeaderBoundary(byte[] data, int? length = null)
    {
        int len = length ?? data.Length;
        for (int i = 0; i + 3 < len; i++)
        {
            if (data[i] == '\r' && data[i + 1] == '\n' && data[i + 2] == '\r' && data[i + 3] == '\n')
                return i;
        }
        for (int i = 0; i + 1 < len; i++)
        {
            if (data[i] == '\n' && data[i + 1] == '\n')
                return i;
        }
        return -1;
    }

    private static string? ExtractQueryParam(string query, string key)
    {
        if (string.IsNullOrEmpty(query)) return null;
        foreach (var pair in query.Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var kv = pair.Split('=', 2);
            if (kv.Length == 2 && kv[0].Equals(key, StringComparison.OrdinalIgnoreCase))
            {
                try
                {
                    return Uri.UnescapeDataString(kv[1].Replace('+', ' '));
                }
                catch (UriFormatException)
                {
                    return null;
                }
            }
        }
        return null;
    }

    private static async Task WriteResponseAsync(
        NetworkStream stream,
        int statusCode,
        string reason,
        string contentType,
        string body,
        CancellationToken ct)
    {
        var bodyBytes = Encoding.UTF8.GetBytes(body);
        var head = $"HTTP/1.1 {statusCode} {reason}\r\n" +
                   $"Content-Type: {contentType}\r\n" +
                   $"Content-Length: {bodyBytes.Length}\r\n" +
                   "Cache-Control: no-store\r\n" +
                   "Referrer-Policy: no-referrer\r\n" +
                   "X-Content-Type-Options: nosniff\r\n" +
                   "Connection: close\r\n\r\n";
        var headBytes = Encoding.ASCII.GetBytes(head);
        await stream.WriteAsync(headBytes, ct);
        await stream.WriteAsync(bodyBytes, ct);
        await stream.FlushAsync(ct);
    }

    public void Dispose() => Stop();
}
