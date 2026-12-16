namespace XiaoPang.Core.Douyin;

public sealed record SelectionCounts(
    int SelectedPageCount,
    int SelectedImageCount,
    int SelectedMotionCount,
    int TotalPageCount,
    int TotalImageCount,
    int TotalMotionCount)
{
    public int TotalSelectedFileCount => SelectedImageCount + SelectedMotionCount;
}

/// <summary>
/// 抖音多页勾选统计与主按钮文案生成器（纯函数，无 UI 依赖）。
/// </summary>
public static class DouyinSelectionSummary
{
    public static SelectionCounts Compute(IEnumerable<(bool IsSelected, bool HasMotion)> pages) =>
        Compute(pages.Select(p => (p.IsSelected, true, p.HasMotion)));

    public static SelectionCounts Compute(IEnumerable<(bool IsSelected, bool HasImage, bool HasMotion)> pages)
    {
        int selected = 0, images = 0, motions = 0;
        int total = 0, totalImages = 0, totalMotions = 0;
        foreach (var (isSelected, hasImage, hasMotion) in pages)
        {
            total++;
            if (hasImage) totalImages++;
            if (hasMotion) totalMotions++;
            if (!isSelected || (!hasImage && !hasMotion)) continue;
            selected++;
            if (hasImage) images++;
            if (hasMotion) motions++;
        }
        return new SelectionCounts(selected, images, motions, total, totalImages, totalMotions);
    }

    public static string FormatSaveSelectedLabel(SelectionCounts counts)
    {
        if (counts.TotalSelectedFileCount <= 0)
        {
            return "保存所选";
        }

        return $"保存所选 {counts.TotalSelectedFileCount} 个文件";
    }

    public static string FormatSelectedBreakdown(SelectionCounts counts)
    {
        if (counts.SelectedPageCount <= 0)
        {
            return "勾选右侧页卡即可保存原图与动图";
        }

        if (counts.SelectedImageCount == 0) return $"{counts.SelectedMotionCount} 个 MP4";
        return counts.SelectedMotionCount > 0
            ? $"{counts.SelectedImageCount} 张原图 + {counts.SelectedMotionCount} 个动图 MP4"
            : $"{counts.SelectedImageCount} 张原图";
    }

    public static string FormatSaveAllLabel(SelectionCounts counts)
    {
        var totalFiles = counts.TotalImageCount + counts.TotalMotionCount;
        return totalFiles <= 0 ? "保存整帖" : $"保存整帖 {totalFiles} 个文件";
    }
}
