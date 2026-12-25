using XiaoPang.Core.Logging;
using XiaoPang.Core.Platforms;
using XiaoPang.Core.YtDlp;

namespace XiaoPang.Core.Downloads;

public sealed record PageChoice(int Index, bool Image, bool Motion);

public sealed record PendingDownload(
    string Title, string Summary, string Url, string WorkId, string SaveRoot,
    GalleryPlatform? Gallery, PageChoice[] Pages, YtDlpFormatOption? Format)
{
    public int? PlaylistIndex { get; init; }
    public string? DownloadSection { get; init; }
    public string? VideoUploader { get; init; }
    public string? VideoWebpageUrl { get; init; }
    public string? VideoOutputDir { get; init; }
    public string Id { get; init; } = Guid.NewGuid().ToString("N");
    [System.Text.Json.Serialization.JsonIgnore]
    public string SourceKey => Gallery is null ? VideoIdentity.Source(Url, PlaylistIndex) : WorkId;
    public string? GalleryTitle { get; set; }
    public Dictionary<string, SavedAsset> CompletedAssets { get; init; } = new();
    public string Platform => Gallery is { } p ? GalleryPlatformMeta.GetDisplayName(p) : "视频";
}

public enum DownloadErrorCategory
{
    PermissionDenied,
    DiskFull,
    MissingFfmpeg,
    MissingYtDlp,
    AuthRequired,
    ExpiredOrForbidden,
    RateLimited,
    ProxyError,
    Timeout,
    NetworkError,
    Unknown,
    MissingJsRuntime
}

public enum DownloadFailureActionKind
{
    None,
    Retry,
    Reparse,
    CheckProxy,
    OpenSettings,
    ChangeSaveDirectory,
    ViewDetails
}

public sealed record DownloadFeedbackContext(
    bool UsesProxy,
    bool CanRetry,
    bool CanReparse,
    bool CanChangeSaveDirectory = true);

public sealed record DownloadFeedbackAdvice(
    DownloadErrorCategory Category,
    string Message,
    DownloadFailureActionKind PrimaryAction,
    string PrimaryActionLabel,
    bool ShowDetailsAction,
    string SafeDetail);

public static class DownloadFeedback
{
    public static DownloadErrorCategory Classify(Exception error)
    {
        var message = error.Message ?? string.Empty;
        bool Contains(params string[] terms) =>
            terms.Any(term => message.Contains(term, StringComparison.OrdinalIgnoreCase));

        if (error is UnauthorizedAccessException || Contains("Permission denied", "Access is denied", "拒绝访问"))
            return DownloadErrorCategory.PermissionDenied;
        if (error.HResult == unchecked((int)0x80070070) || Contains("no space left", "disk full", "空间不足"))
            return DownloadErrorCategory.DiskFull;
        if (Contains("no supported javascript runtime", "js-runtimes"))
            return DownloadErrorCategory.MissingJsRuntime;
        if (error is FileNotFoundException && Contains("ffmpeg", "yt-dlp"))
            return Contains("ffmpeg") ? DownloadErrorCategory.MissingFfmpeg : DownloadErrorCategory.MissingYtDlp;
        if (Contains("sign in", "confirm you're not a bot", "confirm you’re not a bot", "登录", "cookie"))
            return DownloadErrorCategory.AuthRequired;
        if (Contains("403", "404", "过期", "已失效", "顺序已变化", "已变更"))
            return DownloadErrorCategory.ExpiredOrForbidden;
        if (Contains("429", "too many requests"))
            return DownloadErrorCategory.RateLimited;
        if (Contains("proxy", "代理端口", "代理地址"))
            return DownloadErrorCategory.ProxyError;
        if (error is TimeoutException or TaskCanceledException || Contains("timeout", "timed out", "超时"))
            return DownloadErrorCategory.Timeout;
        if (error is HttpRequestException || Contains("connection refused", "resolve host", "无法连接", "network"))
            return DownloadErrorCategory.NetworkError;
        return DownloadErrorCategory.Unknown;
    }

    public static string Describe(Exception error) => Classify(error) switch
    {
        DownloadErrorCategory.PermissionDenied => "无法写入，请换一个保存位置。",
        DownloadErrorCategory.DiskFull => "磁盘空间不足，请腾出空间后重试。",
        DownloadErrorCategory.MissingFfmpeg => "缺少 FFmpeg，请在设置中检查下载工具。",
        DownloadErrorCategory.MissingYtDlp => "缺少视频下载工具，请在设置中检查。",
        DownloadErrorCategory.MissingJsRuntime => "缺少 JS 运行时（Deno / Node.js），YouTube 解析受限，请在设置中检查引擎。",
        DownloadErrorCategory.AuthRequired => "站点需要登录或验证，请先在浏览器中检查链接。",
        DownloadErrorCategory.ExpiredOrForbidden => "链接可能失效或被站点拒绝，请重新解析。",
        DownloadErrorCategory.RateLimited => "请求太频繁，请稍后重试。",
        DownloadErrorCategory.ProxyError => "无法连接代理，请在设置中检查地址和端口。",
        DownloadErrorCategory.Timeout => "连接超时，请稍后重试。",
        DownloadErrorCategory.NetworkError => "连接失败，请检查网络后重试。",
        _ => "暂时无法完成，请重试或查看详情。"
    };

    public static DownloadFeedbackAdvice Advise(Exception error, DownloadFeedbackContext context)
    {
        var category = Classify(error);
        var message = Describe(error);
        var safeDetail = LogSanitizer.SanitizeLine(error.Message ?? error.GetType().Name);

        // 直连任务绝不引导去检查代理。
        if (!context.UsesProxy && category == DownloadErrorCategory.ProxyError)
        {
            message = "直连请求失败，请检查网络连接后重试。";
            category = DownloadErrorCategory.NetworkError;
        }

        var (action, label) = category switch
        {
            DownloadErrorCategory.PermissionDenied when context.CanChangeSaveDirectory =>
                (DownloadFailureActionKind.ChangeSaveDirectory, "更换目录"),
            DownloadErrorCategory.MissingFfmpeg or DownloadErrorCategory.MissingYtDlp =>
                (DownloadFailureActionKind.OpenSettings, "检查工具"),
            DownloadErrorCategory.MissingJsRuntime =>
                (DownloadFailureActionKind.OpenSettings, "检查引擎"),
            DownloadErrorCategory.ProxyError when context.UsesProxy =>
                (DownloadFailureActionKind.CheckProxy, "检查代理"),
            DownloadErrorCategory.ExpiredOrForbidden or DownloadErrorCategory.AuthRequired when context.CanReparse =>
                (DownloadFailureActionKind.Reparse, "重新解析"),
            DownloadErrorCategory.DiskFull or DownloadErrorCategory.RateLimited
                or DownloadErrorCategory.Timeout or DownloadErrorCategory.NetworkError when context.CanRetry =>
                (DownloadFailureActionKind.Retry, "重试"),
            DownloadErrorCategory.DiskFull or DownloadErrorCategory.RateLimited
                or DownloadErrorCategory.Timeout or DownloadErrorCategory.NetworkError when context.CanReparse =>
                (DownloadFailureActionKind.Reparse, "重新解析"),
            _ when context.CanRetry => (DownloadFailureActionKind.Retry, "重试"),
            _ when context.CanReparse => (DownloadFailureActionKind.Reparse, "重新解析"),
            _ => (DownloadFailureActionKind.ViewDetails, "查看详情")
        };

        return new DownloadFeedbackAdvice(
            Category: category,
            Message: message,
            PrimaryAction: action,
            PrimaryActionLabel: label,
            ShowDetailsAction: action != DownloadFailureActionKind.ViewDetails,
            SafeDetail: safeDetail);
    }
}
