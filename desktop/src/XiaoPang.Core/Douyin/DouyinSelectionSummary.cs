namespace XiaoPang.Core.Douyin;

public sealed record SelectionCounts(
    int SelectedPageCount,
    int SelectedImageCount,
    int SelectedMotionCount,
    int TotalPageCount,
    int TotalMotionCount)
{
    public int TotalSelectedFileCount => SelectedImageCount + SelectedMotionCount;
}

/// <summary>
/// 抖音多页勾选统计与主按钮文案生成器（纯函数，无 UI 依赖）。
/// </summary>
public static class DouyinSelectionSummary
{
    public static SelectionCounts Compute(IEnumerable<(bool IsSelected, bool HasMotion)> pages)
    {
        int selPages = 0;
        int selMotions = 0;
        int totalPages = 0;
        int totalMotions = 0;

        foreach (var (isSelected, hasMotion) in pages)
        {
            totalPages++;
            if (hasMotion)
            {
                totalMotions++;
            }

            if (isSelected)
            {
                selPages++;
                if (hasMotion)
                {
                    selMotions++;
                }
            }
        }

        return new SelectionCounts(selPages, selPages, selMotions, totalPages, totalMotions);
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

        return counts.SelectedMotionCount > 0
            ? $"{counts.SelectedImageCount} 张原图 + {counts.SelectedMotionCount} 个动图 MP4"
            : $"{counts.SelectedImageCount} 张原图";
    }

    public static string FormatSaveAllLabel(SelectionCounts counts)
    {
        var totalFiles = counts.TotalPageCount + counts.TotalMotionCount;
        return totalFiles <= 0 ? "保存整帖" : $"保存整帖 {totalFiles} 个文件";
    }
}
