namespace XiaoPang.Core.YtDlp;

public static class VideoTimeFormatter
{
    public static string FormatDuration(double? seconds)
    {
        if (seconds is not (> 0 and <= 31536000) || double.IsNaN(seconds.Value) || double.IsInfinity(seconds.Value))
            return string.Empty;
        var time = TimeSpan.FromSeconds(seconds.Value);
        return time.TotalHours >= 1 ? $"{(int)time.TotalHours}:{time:mm\\:ss}" : $"{time:mm\\:ss}";
    }

    public static string FormatClock(double seconds)
    {
        if (double.IsNaN(seconds) || double.IsInfinity(seconds)) seconds = 0;
        var time = TimeSpan.FromSeconds(Math.Clamp(seconds, 0, 31536000));
        return time.TotalHours >= 1 ? $"{(int)time.TotalHours}:{time:mm\\:ss}" : $"{time:mm\\:ss}";
    }
}

public sealed record YtDlpFormatOption(
    string FormatSelector,
    string DisplayLabel,
    string Resolution,
    int Height,
    double? Fps,
    string Extension,
    string CodecSummary,
    long? ApproxSizeBytes,
    bool IsAudioOnly,
    bool NeedsFfmpegMerge)
{
    public string SizeDisplay => ApproxSizeBytes switch
    {
        null or <= 0 => "未知大小",
        < 1024 * 1024 => $"{ApproxSizeBytes / 1024.0:F0} KB",
        _ => $"{ApproxSizeBytes / (1024.0 * 1024.0):F1} MB"
    };

    public string ConciseSizeDisplay => ApproxSizeBytes switch
    {
        null or <= 0 => string.Empty,
        < 1024 * 1024 => $"约 {Math.Max(1, Math.Round(ApproxSizeBytes.Value / 1024.0)):0} KB",
        >= 1024L * 1024 * 1024 => $"约 {ApproxSizeBytes.Value / (1024.0 * 1024.0 * 1024.0):0.##} GB",
        >= 10L * 1024 * 1024 => $"约 {Math.Round(ApproxSizeBytes.Value / (1024.0 * 1024.0)):0} MB",
        _ => $"约 {ApproxSizeBytes.Value / (1024.0 * 1024.0):0.#} MB"
    };

    public string ConciseQuality
    {
        get
        {
            if (IsAudioOnly) return "仅音频";
            var baseQuality = Height > 0 ? $"{Height}p" : (string.IsNullOrWhiteSpace(Resolution) ? "原画质" : Resolution);
            return Fps is >= 50 ? $"{baseQuality} {Fps.Value:0}fps" : baseQuality;
        }
    }

    public string ConciseLabel
    {
        get
        {
            var ext = string.IsNullOrWhiteSpace(Extension) ? "MP4" : Extension.ToUpperInvariant();
            var size = ConciseSizeDisplay;
            return string.IsNullOrEmpty(size)
                ? $"{ConciseQuality} · {ext}"
                : $"{ConciseQuality} · {ext} · {size}";
        }
    }

    public string FriendlyHint => IsAudioOnly
        ? "仅保存音轨"
        : NeedsFfmpegMerge
            ? "高清音视频合并"
            : "单文件直接保存";

    public string TechnicalDetails
    {
        get
        {
            var parts = new List<string>();
            if (!string.IsNullOrWhiteSpace(Resolution) && !IsAudioOnly) parts.Add($"分辨率 {Resolution}");
            if (Fps is > 0 && !IsAudioOnly) parts.Add($"{Fps.Value:0.##} fps");
            if (!string.IsNullOrWhiteSpace(CodecSummary)) parts.Add($"编码 {CodecSummary}");
            parts.Add(MergeDisplay);
            if (!string.IsNullOrWhiteSpace(FormatSelector)) parts.Add($"格式 ID {FormatSelector}");
            return string.Join(" · ", parts);
        }
    }

    public string MergeDisplay => NeedsFfmpegMerge ? "音视频混流 (FFmpeg)" : (IsAudioOnly ? "仅音频" : "直出单流");
}

public sealed record YtDlpVideoInfo(
    string Id,
    string Title,
    string Uploader,
    double? DurationSeconds,
    string ThumbnailUrl,
    string WebpageUrl,
    IReadOnlyList<YtDlpFormatOption> Formats)
{
    public int? PlaylistIndex { get; init; }
    public bool IsLoopingAnimation { get; init; }
    // Temporary signed URLs never go into queue or history records.
    [System.Text.Json.Serialization.JsonIgnore]
    public PreviewSource? Preview { get; init; }
    [System.Text.Json.Serialization.JsonIgnore]
    public PreviewSource? AudioTrack { get; init; }
}

public sealed record PreviewSource(Uri Url, IReadOnlyDictionary<string,string> Headers);
