using System.Net;
using System.Net.Sockets;
using XiaoPang.Core.Platforms;

namespace XiaoPang.Core.Network;

public sealed record ParsedProxyConfig(Uri ProxyUri, string Host, int Port);

/// <summary>
/// 桌面端网络分流策略：
/// - 抖音/云析所有 HTTP 与 WebView2 请求强制直连（关闭代理，不走系统代理）；
/// - yt-dlp 格式查询与视频下载显式走用户配置的本机 HTTP/mixed 代理（或显式关闭）。
/// </summary>
public static class NetworkSplitPolicy
{
    public static bool IsSafeHttpUrl(string? url)
    {
        if (string.IsNullOrWhiteSpace(url)) return false;
        var trimmed = url.Trim();
        if (trimmed.IndexOfAny(['\r', '\n', '\0']) >= 0) return false;
        return Uri.TryCreate(trimmed, UriKind.Absolute, out var uri) &&
               (uri.Scheme.Equals(Uri.UriSchemeHttp, StringComparison.OrdinalIgnoreCase) ||
                uri.Scheme.Equals(Uri.UriSchemeHttps, StringComparison.OrdinalIgnoreCase)) &&
               !string.IsNullOrWhiteSpace(uri.Host);
    }

    public static bool IsPublicHttpUrl(string? url)
    {
        if (!IsSafeHttpUrl(url)) return false;
        var uri = new Uri(url!.Trim(), UriKind.Absolute);
        if (!string.IsNullOrEmpty(uri.UserInfo)) return false;

        var host = uri.IdnHost.TrimEnd('.').ToLowerInvariant();
        if (string.IsNullOrWhiteSpace(host)) return false;
        if (host is "localhost" or "localhost.localdomain" ||
            host.EndsWith(".localhost", StringComparison.Ordinal) ||
            host.EndsWith(".local", StringComparison.Ordinal) ||
            host.EndsWith(".internal", StringComparison.Ordinal) ||
            host.EndsWith(".home.arpa", StringComparison.Ordinal))
        {
            return false;
        }

        if (IPAddress.TryParse(host.Trim('[', ']'), out var ip))
        {
            return !IsNonPublicIp(ip);
        }

        // Public DNS hostnames must have at least one dot (blocks bare intranet names like "router").
        return host.Contains('.', StringComparison.Ordinal);
    }

    public static bool IsPrivateOrLoopbackAddress(IPAddress? address)
    {
        if (address is null) return false;
        if (address.IsIPv4MappedToIPv6) address = address.MapToIPv4();
        if (IPAddress.IsLoopback(address)) return true;

        if (address.AddressFamily == AddressFamily.InterNetwork)
        {
            var b = address.GetAddressBytes();
            return b[0] == 10 ||
                   (b[0] == 172 && b[1] is >= 16 and <= 31) ||
                   (b[0] == 192 && b[1] == 168) ||
                   (b[0] == 169 && b[1] == 254);
        }

        if (address.AddressFamily == AddressFamily.InterNetworkV6)
        {
            if (address.IsIPv6LinkLocal || address.IsIPv6SiteLocal) return true;
            var b = address.GetAddressBytes();
            return (b[0] & 0xFE) == 0xFC; // fc00::/7 Unique Local
        }

        return false;
    }

    private static bool IsNonPublicIp(IPAddress ip)
    {
        if (ip.IsIPv4MappedToIPv6) ip = ip.MapToIPv4();
        if (IPAddress.IsLoopback(ip) || ip.Equals(IPAddress.Any) || ip.Equals(IPAddress.IPv6Any) || ip.Equals(IPAddress.Broadcast))
            return true;

        if (ip.AddressFamily == AddressFamily.InterNetwork)
        {
            var b = ip.GetAddressBytes();
            return b[0] == 0 ||
                   b[0] == 10 ||
                   b[0] == 127 ||
                   (b[0] == 100 && b[1] is >= 64 and <= 127) || // CGNAT 100.64.0.0/10
                   (b[0] == 169 && b[1] == 254) ||              // link-local / cloud metadata
                   (b[0] == 172 && b[1] is >= 16 and <= 31) ||  // RFC1918
                   (b[0] == 192 && b[1] == 168) ||              // RFC1918
                   b[0] >= 224;                                 // multicast / reserved
        }

        if (ip.AddressFamily == AddressFamily.InterNetworkV6)
        {
            if (ip.IsIPv6LinkLocal || ip.IsIPv6Multicast || ip.IsIPv6SiteLocal) return true;
            var b = ip.GetAddressBytes();
            return (b[0] & 0xFE) == 0xFC; // ULA fc00::/7
        }

        return true;
    }

    public static bool MatchesCookieDomain(string? cookieDomain, string targetDomain)
    {
        if (string.IsNullOrWhiteSpace(cookieDomain) || string.IsNullOrWhiteSpace(targetDomain))
            return false;
        var host = cookieDomain.Trim().TrimStart('.').TrimEnd('.').ToLowerInvariant();
        var target = targetDomain.Trim().TrimStart('.').TrimEnd('.').ToLowerInvariant();
        if (string.IsNullOrEmpty(host) || string.IsNullOrEmpty(target)) return false;
        return host == target || host.EndsWith("." + target, StringComparison.Ordinal);
    }

    public static bool IsAllowedPlatformHost(GalleryPlatform platform, Uri? uri, bool requireHttps = true, bool forCookie = false)
    {
        if (uri is null || !uri.IsAbsoluteUri) return false;
        if (!string.IsNullOrEmpty(uri.UserInfo)) return false;

        bool schemeOk = requireHttps
            ? uri.Scheme.Equals(Uri.UriSchemeHttps, StringComparison.OrdinalIgnoreCase)
            : uri.Scheme.Equals(Uri.UriSchemeHttps, StringComparison.OrdinalIgnoreCase) ||
              uri.Scheme.Equals(Uri.UriSchemeHttp, StringComparison.OrdinalIgnoreCase);
        if (!schemeOk) return false;

        var host = uri.IdnHost.TrimEnd('.').ToLowerInvariant();
        if (string.IsNullOrEmpty(host)) return false;

        bool MatchesAny(params string[] roots) =>
            roots.Any(root => host == root || host.EndsWith("." + root, StringComparison.Ordinal));

        return platform switch
        {
            GalleryPlatform.Xiaohongshu => forCookie
                ? MatchesAny("xiaohongshu.com")
                : MatchesAny("xiaohongshu.com", "xhslink.com"),
            GalleryPlatform.Kuaishou => forCookie
                ? MatchesAny("kuaishou.com", "chenzhongtech.com")
                : MatchesAny("kuaishou.com", "chenzhongtech.com", "kuaishouapp.com", "gifshow.com"),
            GalleryPlatform.Weibo => MatchesAny("weibo.cn", "weibo.com", "sina.cn"),
            GalleryPlatform.Pixiv => MatchesAny("pixiv.net", "pximg.net"),
            GalleryPlatform.Douyin => MatchesAny("douyin.com", "iesdouyin.com"),
            GalleryPlatform.X => MatchesAny("x.com", "twitter.com", "twimg.com", "fxtwitter.com", "vxtwitter.com"),
            _ => false
        };
    }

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
