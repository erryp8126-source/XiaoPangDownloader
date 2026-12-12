using System.Text.RegularExpressions;

namespace XiaoPang.Core.Logging;

/// <summary>
/// 日志脱敏工具：剥离 URL 查询参数（如 x-signature / x-expires / msToken / share_sign），
/// 并遮蔽任何意外出现的 Cookie / token / Authorization 字段。
/// </summary>
public static class LogSanitizer
{
    private static readonly Regex UrlWithQueryRegex = new(
        @"(https?://[^\s?]+)\?([^\s#]+)",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    private static readonly Regex CookieHeaderRegex = new(
        @"(?i)\b(Cookie|Set-Cookie|Authorization)\s*[:=]\s*([^\r\n;]+(?:;\s*[^\r\n;]+)*)",
        RegexOptions.Compiled);

    private static readonly Regex SensitiveKeyValueRegex = new(
        @"(?i)\b(x-signature|x-expires|msToken|ttwid|sessionid|__ac_signature|__ac_nonce|UIFID|share_sign|token|verifyFp)\s*[:=]\s*([^\s,;&""'}]+)",
        RegexOptions.Compiled);

    public static string SanitizeUrl(string? url)
    {
        if (string.IsNullOrWhiteSpace(url))
        {
            return string.Empty;
        }

        var trimmed = url.Trim();
        var hashIdx = trimmed.IndexOf('#');
        if (hashIdx >= 0)
        {
            trimmed = trimmed[..hashIdx];
        }

        var qIdx = trimmed.IndexOf('?');
        if (qIdx >= 0)
        {
            return trimmed[..qIdx] + "?<redacted>";
        }

        return trimmed;
    }

    public static string SanitizeLine(string? line)
    {
        if (string.IsNullOrEmpty(line))
        {
            return string.Empty;
        }

        var step1 = UrlWithQueryRegex.Replace(line, "$1?<redacted>");
        var step2 = CookieHeaderRegex.Replace(step1, "$1=<redacted>");
        return SensitiveKeyValueRegex.Replace(step2, "$1=<redacted>");
    }
}
