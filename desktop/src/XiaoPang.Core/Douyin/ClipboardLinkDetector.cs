using XiaoPang.Core.Logging;
using XiaoPang.Core.Platforms;

namespace XiaoPang.Core.Douyin;

public sealed record ClipboardSuggestion(
    string RawText,
    string ExtractedUrl,
    string DisplayUrl,
    bool IsDouyin,
    string RouteHint);

/// <summary>
/// 剪贴板链接轻提示检测器（仅作纯文本提取与去重，不发起任何网络请求）。
/// </summary>
public static class ClipboardLinkDetector
{
    public static ClipboardSuggestion? TryDetectNewLink(
        string? clipboardText,
        string? currentInputText,
        string? lastHandledUrl)
    {
        var extracted = DouyinLinkUtils.ExtractFirstUrl(clipboardText);
        if (string.IsNullOrWhiteSpace(extracted) ||
            !Uri.TryCreate(extracted, UriKind.Absolute, out var uri) ||
            (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
        {
            return null;
        }

        var currentUrl = DouyinLinkUtils.ExtractFirstUrl(currentInputText);
        if (string.Equals(extracted, currentUrl, StringComparison.OrdinalIgnoreCase) ||
            string.Equals(extracted, lastHandledUrl?.Trim(), StringComparison.OrdinalIgnoreCase))
        {
            return null;
        }

        var platformLink = PlatformLinkDetector.TryDetect(extracted);
        var sanitized = LogSanitizer.SanitizeUrl(extracted);
        var display = sanitized.Length > 58 ? sanitized[..55] + "…" : sanitized;
        var isDouyin = platformLink?.Platform == GalleryPlatform.Douyin;
        var hint = platformLink is not null
            ? GalleryPlatformMeta.GetRouteHint(platformLink.Platform)
            : "yt-dlp 代理";

        return new ClipboardSuggestion(
            RawText: clipboardText!.Trim(),
            ExtractedUrl: extracted,
            DisplayUrl: display,
            IsDouyin: isDouyin,
            RouteHint: hint);
    }
}
