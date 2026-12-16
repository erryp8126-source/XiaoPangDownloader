using XiaoPang.Core.Platforms;
using XiaoPang.Core.YtDlp;

namespace XiaoPang.Core.Downloads;

public sealed record PageChoice(int Index, bool Image, bool Motion);

public sealed record PendingDownload(
    string Title, string Summary, string Url, string WorkId, string SaveRoot,
    GalleryPlatform? Gallery, PageChoice[] Pages, YtDlpFormatOption? Format)
{
    public string Id { get; init; } = Guid.NewGuid().ToString("N");
    [System.Text.Json.Serialization.JsonIgnore]
    public string SourceKey => Gallery is null ? VideoIdentity.Source(Url) : WorkId;
    public string? GalleryTitle { get; set; }
    public Dictionary<string, SavedAsset> CompletedAssets { get; init; } = new();
    public string Platform => Gallery is { } p ? GalleryPlatformMeta.GetDisplayName(p) : "视频";
}

public static class DownloadFeedback
{
    public static string Describe(Exception error)
    {
        var message = error.Message;
        bool Contains(params string[] terms) =>
            terms.Any(term => message.Contains(term, StringComparison.OrdinalIgnoreCase));

        if (error is UnauthorizedAccessException || Contains("Permission denied", "Access is denied", "拒绝访问"))
            return "无法写入，请换一个保存位置。";
        if (error.HResult == unchecked((int)0x80070070) || Contains("no space left", "disk full", "空间不足"))
            return "磁盘空间不足，请腾出空间后重试。";
        if (error is FileNotFoundException && Contains("ffmpeg", "yt-dlp"))
            return Contains("ffmpeg") ? "缺少 FFmpeg，请在设置中检查下载工具。" : "缺少视频下载工具，请在设置中检查。";
        if (Contains("sign in", "登录", "cookie")) return "站点需要登录或验证，请先在浏览器中检查链接。";
        if (Contains("403", "404", "过期")) return "链接可能失效或被站点拒绝，请重新解析。";
        if (Contains("429", "too many requests")) return "请求太频繁，请稍后重试。";
        if (Contains("proxy", "代理端口")) return "无法连接代理，请在设置中检查地址和端口。";
        if (error is TimeoutException or TaskCanceledException || Contains("timeout", "timed out", "超时"))
            return "连接超时，请稍后重试。";
        if (error is HttpRequestException || Contains("connection refused", "resolve host"))
            return "连接失败，请检查网络后重试。";
        return "暂时无法完成，请重试或查看详情。";
    }
}
