namespace XiaoPang.Core.YtDlp;

/// <summary>
/// 普通视频默认推荐画质选择与展示文案（纯函数，无 UI 依赖）。
/// </summary>
public static class YtDlpRecommendationPicker
{
    public static YtDlpFormatOption? SelectRecommendedFormat(
        IReadOnlyList<YtDlpFormatOption> formats,
        bool hasFfmpeg)
    {
        if (formats.Count == 0)
        {
            return null;
        }

        var videoCandidates = formats.Where(f => !f.IsAudioOnly).ToList();
        if (videoCandidates.Count == 0)
        {
            return formats[0];
        }

        var playable = hasFfmpeg
            ? videoCandidates
            : videoCandidates.Where(f => !f.NeedsFfmpegMerge).ToList();

        if (playable.Count == 0)
        {
            playable = videoCandidates;
        }

        return playable
            .Where(f => f.Height is > 0 and <= 1080)
            .OrderByDescending(f => f.Height)
            .ThenByDescending(f => f.Extension.Equals("mp4", StringComparison.OrdinalIgnoreCase))
            .ThenByDescending(f => f.Fps ?? 0)
            .FirstOrDefault()
            ?? playable
                .OrderByDescending(f => f.Height)
                .ThenByDescending(f => f.Extension.Equals("mp4", StringComparison.OrdinalIgnoreCase))
                .FirstOrDefault()
            ?? formats[0];
    }

    public static string FormatRecommendedTitle(YtDlpFormatOption option)
    {
        var quality = option.IsAudioOnly
            ? "仅音频"
            : (option.Height > 0 ? $"{option.Height}p" : option.Resolution);
        var ext = option.Extension.ToUpperInvariant();
        return $"{quality} · {ext} · {option.SizeDisplay}";
    }

    public static string FormatDownloadButtonLabel(YtDlpFormatOption? option, bool isRecommended)
    {
        if (option is null)
        {
            return "下载视频";
        }

        return isRecommended ? "下载推荐画质" : $"下载所选 ({(option.Height > 0 ? $"{option.Height}p" : option.Extension.ToUpperInvariant())})";
    }
}
