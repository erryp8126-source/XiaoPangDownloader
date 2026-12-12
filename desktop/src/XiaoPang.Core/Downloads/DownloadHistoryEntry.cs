using System.Text.Json.Serialization;
using XiaoPang.Core.Logging;

namespace XiaoPang.Core.Downloads;

/// <summary>
/// 下载历史条目（已对 SourceUrl 自动脱敏，不含 Cookie / token / 查询参数）。
/// </summary>
public sealed class DownloadHistoryEntry
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N");

    public string Key { get; set; } = string.Empty;

    public string Platform { get; set; } = string.Empty;

    public string Title { get; set; } = string.Empty;

    public string SourceUrl { get; set; } = string.Empty;

    public string Summary { get; set; } = string.Empty;

    public string OutputDirectory { get; set; } = string.Empty;

    public List<string> OutputFiles { get; set; } = new();

    public List<string> ItemKeys { get; set; } = new();

    public DateTimeOffset CompletedAtUtc { get; set; } = DateTimeOffset.UtcNow;

    [JsonIgnore]
    public string CompletedLocalTimeText => CompletedAtUtc.ToLocalTime().ToString("MM-dd HH:mm");

    public static string BuildMediaItemKey(string platformKey, string workId, int pageIndex) =>
        $"{platformKey.Trim().ToLowerInvariant()}:{workId.Trim()}:p{pageIndex}";

    public static string BuildYtDlpItemKey(string videoId, string formatSelector) =>
        $"ytdlp:{videoId.Trim()}:{formatSelector.Trim()}";

    public static DownloadHistoryEntry SanitizeEntry(DownloadHistoryEntry entry) => new()
    {
        Id = string.IsNullOrWhiteSpace(entry.Id) ? Guid.NewGuid().ToString("N") : entry.Id,
        Key = entry.Key ?? string.Empty,
        Platform = entry.Platform ?? string.Empty,
        Title = entry.Title ?? string.Empty,
        SourceUrl = string.IsNullOrWhiteSpace(entry.SourceUrl) ? string.Empty : LogSanitizer.SanitizeUrl(entry.SourceUrl),
        Summary = entry.Summary ?? string.Empty,
        OutputDirectory = entry.OutputDirectory ?? string.Empty,
        OutputFiles = (entry.OutputFiles ?? new List<string>()).Where(f => !string.IsNullOrWhiteSpace(f)).Distinct(StringComparer.OrdinalIgnoreCase).ToList(),
        ItemKeys = (entry.ItemKeys ?? new List<string>()).Where(k => !string.IsNullOrWhiteSpace(k)).Distinct(StringComparer.Ordinal).ToList(),
        CompletedAtUtc = entry.CompletedAtUtc == default ? DateTimeOffset.UtcNow : entry.CompletedAtUtc
    };
}
