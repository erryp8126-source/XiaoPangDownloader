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

    public static EnqueueDecision ResolveEnqueueDecision(bool hasDuplicates, bool allDuplicates, bool forceOverwrite)
    {
        if (forceOverwrite || !hasDuplicates)
        {
            return EnqueueDecision.EnqueueAll;
        }

        return allDuplicates ? EnqueueDecision.BlockAllDuplicate : EnqueueDecision.SkipDuplicatesOnly;
    }
}
