using System.Globalization;
using System.Text.RegularExpressions;

namespace XiaoPang.Core.Downloads;

public enum DownloadTaskState
{
    Suspended,
    Queued,
    Running,
    Succeeded,
    Failed
}

public enum EnqueueDecision
{
    EnqueueAll,
    SkipDuplicatesOnly,
    BlockAllDuplicate
}

/// <summary>
/// 队列顶栏徽标与防重入队策略纯函数。
/// </summary>
public static class DownloadQueueLogic
{
    private static readonly Regex PercentRegex = new(@"(?<!\d)(\d{1,3}(?:\.\d+)?)\s*%", RegexOptions.Compiled);
    private static readonly Regex PageProgressRegex = new(@"第\s*(\d+)\s*/\s*(\d+)\s*页", RegexOptions.Compiled);

    public static string FormatTopPillLabel(int activeCount, int historyCount, int failedCount)
    {
        if (activeCount > 0)
        {
            return $"↓ 下载中 {activeCount}";
        }

        if (failedCount > 0)
        {
            return $"↓ 队列 · {failedCount} 失败";
        }

        return historyCount > 0 ? $"↓ 记录 {historyCount}" : "↓ 记录";
    }

    public static string? ExtractLiveProgressHint(string? statusText)
    {
        if (string.IsNullOrWhiteSpace(statusText))
        {
            return null;
        }

        var pctMatch = PercentRegex.Match(statusText);
        if (pctMatch.Success &&
            double.TryParse(pctMatch.Groups[1].Value, NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var pct) &&
            double.IsFinite(pct))
        {
            int rounded = (int)Math.Clamp(Math.Round(pct), 0, 100);
            return $"{rounded}%";
        }

        var pageMatch = PageProgressRegex.Match(statusText);
        if (pageMatch.Success)
        {
            return $"{pageMatch.Groups[1].Value}/{pageMatch.Groups[2].Value}";
        }

        return null;
    }

    public static string FormatTopPillLabelWithProgress(
        int activeCount,
        int batchCompleted,
        int batchTotal,
        int historyCount,
        int failedCount,
        string? activeStatusText)
    {
        if (activeCount <= 0)
        {
            return FormatTopPillLabel(0, historyCount, failedCount);
        }

        var hint = ExtractLiveProgressHint(activeStatusText);
        if (batchTotal > 1)
        {
            int current = Math.Clamp(batchCompleted + 1, 1, batchTotal);
            return hint is not null ? $"↓ 下载 {current}/{batchTotal} · {hint}" : $"↓ 下载 {current}/{batchTotal}";
        }

        return hint is not null ? $"↓ 下载中 · {hint}" : $"↓ 下载中 {activeCount}";
    }

    public static EnqueueDecision ResolveEnqueueDecision(bool hasDuplicates, bool allDuplicates, bool forceOverwrite)
    {
        if (forceOverwrite || !hasDuplicates)
        {
            return EnqueueDecision.EnqueueAll;
        }

        return allDuplicates ? EnqueueDecision.BlockAllDuplicate : EnqueueDecision.SkipDuplicatesOnly;
    }
}
