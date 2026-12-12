namespace XiaoPang.Core.YtDlp;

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

    public string MergeDisplay => NeedsFfmpegMerge ? "音视频混流 (FFmpeg)" : (IsAudioOnly ? "仅音频" : "直出单流");
}

public sealed record YtDlpVideoInfo(
    string Id,
    string Title,
    string Uploader,
    double? DurationSeconds,
    string ThumbnailUrl,
    string WebpageUrl,
    IReadOnlyList<YtDlpFormatOption> Formats);
