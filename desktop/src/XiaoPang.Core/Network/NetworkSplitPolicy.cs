using System.Net;
using System.Net.Sockets;

namespace XiaoPang.Core.Network;

public sealed record ParsedProxyConfig(Uri ProxyUri, string Host, int Port);

/// <summary>
/// 桌面端网络分流策略：
/// - 抖音/云析所有 HTTP 与 WebView2 请求强制直连（关闭代理，不走系统代理）；
/// - yt-dlp 格式查询与视频下载显式走用户配置的本机 HTTP/mixed 代理（或显式关闭）。
/// </summary>
public static class NetworkSplitPolicy
{
    public static HttpClient CreateDirectHttpClient(TimeSpan timeout, bool allowAutoRedirect = true)
    {
        var handler = new SocketsHttpHandler
        {
            UseProxy = false,
            Proxy = null,
            AllowAutoRedirect = allowAutoRedirect,
            AutomaticDecompression = DecompressionMethods.All,
            UseCookies = false
        };
        return new HttpClient(handler, disposeHandler: true)
        {
            Timeout = timeout
        };
    }

    public static (bool Ok, ParsedProxyConfig? Config, string Error) ValidateProxyAddress(string? rawProxy)
    {
        if (string.IsNullOrWhiteSpace(rawProxy))
        {
            return (false, null, "代理地址不能为空，例如 http://127.0.0.1:7897");
        }

        var trimmed = rawProxy.Trim();
        if (!trimmed.Contains("://", StringComparison.Ordinal))
        {
            trimmed = "http://" + trimmed;
        }

        if (!Uri.TryCreate(trimmed, UriKind.Absolute, out var uri))
        {
            return (false, null, $"代理地址格式无效：{rawProxy}");
        }

        var scheme = uri.Scheme.ToLowerInvariant();
        if (scheme is not ("http" or "https" or "socks5" or "socks5h"))
        {
            return (false, null, $"不支持的代理协议：{uri.Scheme}（请使用 http:// 或 socks5://）");
        }

        if (string.IsNullOrWhiteSpace(uri.Host) || uri.Port <= 0 || uri.Port > 65535)
        {
            return (false, null, $"代理主机或端口无效：{rawProxy}");
        }

        return (true, new ParsedProxyConfig(uri, uri.Host, uri.Port), string.Empty);
    }

    public static async Task<(bool Reachable, string Error)> ProbeProxyPortAsync(
        string host,
        int port,
        int timeoutMs = 2000,
        CancellationToken ct = default)
    {
        try
        {
            using var client = new TcpClient();
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(timeoutMs);
            await client.ConnectAsync(host, port, cts.Token).ConfigureAwait(false);
            return (true, string.Empty);
        }
        catch (Exception ex)
        {
            return (false, $"代理端口 {host}:{port} 无法连接（{ex.Message}）。请确认代理客户端已启动且端口正确。");
        }
    }
}
