namespace XiaoPang.Core.YtDlp;

public enum VideoPrimaryActionKind
{
    DownloadCurrent,
    DownloadSelected
}

public sealed record VideoClipDescriptor(
    string Id,
    string Title,
    int? PlaylistIndex,
    bool IsMarked,
    bool IsActive,
    YtDlpFormatOption? Choice,
    YtDlpFormatOption? Recommended);

public sealed record VideoDownloadButtonPlan(
    VideoPrimaryActionKind PrimaryKind,
    string PrimaryLabel,
    bool PrimaryEnabled,
    bool ShowSecondary,
    string SecondaryLabel,
    bool SecondaryEnabled,
    int MarkedCount,
    int TotalCount,
    bool CanSelectAll,
    bool CanClearSelection);

public sealed record BatchDownloadValidation(
    bool IsValid,
    IReadOnlyList<VideoClipDescriptor> Targets,
    IReadOnlyList<VideoClipDescriptor> MissingFormatClips,
    IReadOnlyList<VideoClipDescriptor> MissingFfmpegClips,
    string? ErrorMessage);

public static class VideoDownloadActionPlanner
{
    public static VideoDownloadButtonPlan Resolve(IReadOnlyList<VideoClipDescriptor> clips, bool isBusy)
    {
        int total = clips.Count;
        var active = clips.FirstOrDefault(c => c.IsActive) ?? clips.FirstOrDefault();
        bool activeHasFormat = active?.Choice is not null;

        if (total <= 1)
        {
            bool isRec = active?.Choice is not null && active.Choice == active.Recommended;
            var label = activeHasFormat
                ? YtDlpRecommendationPicker.FormatDownloadButtonLabel(active!.Choice, isRec)
                : "暂无可用画质";
            return new VideoDownloadButtonPlan(
                PrimaryKind: VideoPrimaryActionKind.DownloadCurrent,
                PrimaryLabel: label,
                PrimaryEnabled: !isBusy && activeHasFormat,
                ShowSecondary: false,
                SecondaryLabel: string.Empty,
                SecondaryEnabled: false,
                MarkedCount: 0,
                TotalCount: total,
                CanSelectAll: false,
                CanClearSelection: false);
        }

        int marked = clips.Count(c => c.IsMarked);
        bool canSelectAll = !isBusy && marked < total;
        bool canClear = !isBusy && marked > 0;

        if (marked > 0)
        {
            return new VideoDownloadButtonPlan(
                PrimaryKind: VideoPrimaryActionKind.DownloadSelected,
                PrimaryLabel: $"下载已选 {marked} 项",
                PrimaryEnabled: !isBusy,
                ShowSecondary: true,
                SecondaryLabel: activeHasFormat ? "仅下载当前视频" : "当前视频暂无可用画质",
                SecondaryEnabled: !isBusy && activeHasFormat,
                MarkedCount: marked,
                TotalCount: total,
                CanSelectAll: canSelectAll,
                CanClearSelection: canClear);
        }

        return new VideoDownloadButtonPlan(
            PrimaryKind: VideoPrimaryActionKind.DownloadCurrent,
            PrimaryLabel: activeHasFormat ? "下载当前视频" : "当前视频暂无可用画质",
            PrimaryEnabled: !isBusy && activeHasFormat,
            ShowSecondary: false,
            SecondaryLabel: string.Empty,
            SecondaryEnabled: false,
            MarkedCount: 0,
            TotalCount: total,
            CanSelectAll: canSelectAll,
            CanClearSelection: false);
    }

    public static BatchDownloadValidation ValidateBatch(IReadOnlyList<VideoClipDescriptor> clips, bool hasFfmpeg)
    {
        var marked = clips.Where(c => c.IsMarked).ToList();
        if (marked.Count == 0)
        {
            return new BatchDownloadValidation(false, [], [], [], "请先勾选至少一条视频。");
        }

        var missingFormat = marked.Where(c => c.Choice is null).ToList();
        if (missingFormat.Count > 0)
        {
            var names = string.Join("、", missingFormat.Take(3).Select(FormatClipName));
            var suffix = missingFormat.Count > 3 ? $" 等 {missingFormat.Count} 条" : string.Empty;
            return new BatchDownloadValidation(
                false,
                [],
                missingFormat,
                [],
                $"已选中的「{names}」{suffix}没有可用下载格式，请取消勾选或重新选择画质，避免漏下。");
        }

        var missingFfmpeg = hasFfmpeg
            ? new List<VideoClipDescriptor>()
            : marked.Where(c => c.Choice!.NeedsFfmpegMerge).ToList();
        if (missingFfmpeg.Count > 0)
        {
            var names = string.Join("、", missingFfmpeg.Take(3).Select(FormatClipName));
            var suffix = missingFfmpeg.Count > 3 ? $" 等 {missingFfmpeg.Count} 条" : string.Empty;
            return new BatchDownloadValidation(
                false,
                [],
                [],
                missingFfmpeg,
                $"已选中的「{names}」{suffix}需要 FFmpeg 混流，请安装 FFmpeg 或改选直出格式。");
        }

        return new BatchDownloadValidation(true, marked, [], [], null);
    }

    public static string FormatClipMetaSummary(YtDlpVideoInfo info, YtDlpFormatOption? choice)
    {
        var parts = new List<string>(2);
        var duration = VideoTimeFormatter.FormatDuration(info.DurationSeconds);
        if (!string.IsNullOrEmpty(duration)) parts.Add(duration);
        parts.Add(choice is not null ? choice.ConciseLabel : "暂无可用格式");
        return string.Join(" · ", parts);
    }

    private static string FormatClipName(VideoClipDescriptor clip)
    {
        var title = string.IsNullOrWhiteSpace(clip.Title) ? clip.Id : clip.Title.Trim();
        return clip.PlaylistIndex is int idx ? $"{idx:00} {title}" : title;
    }
}

public static class PreviewLoopPolicy
{
    public static bool DefaultLoopEnabled(YtDlpVideoInfo? info) => info?.IsLoopingAnimation == true;
}
