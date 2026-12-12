namespace XiaoPang.Core.Douyin;

/// <summary>
/// 30+ 页大图集内存与并发加载策略纯函数：侧栏用低分辨率缩略图，主舞台大图按 LRU 上限释放。
/// </summary>
public static class LargeGalleryPolicy
{
    public const int LargeGalleryThreshold = 12;
    public const int MaxConcurrentPreviewLoads = 4;
    public const int ThumbnailDecodePixelWidth = 160;
    public const int MaxFullPreviewCache = 6;

    public static IReadOnlyList<int> ComputePrefetchIndices(int selectedIndex, int totalCount, int radius = 2)
    {
        if (totalCount <= 0)
        {
            return Array.Empty<int>();
        }

        int anchor = Math.Clamp(selectedIndex, 0, totalCount - 1);
        var result = new List<int> { anchor };

        for (int step = 1; step <= Math.Max(0, radius); step++)
        {
            int next = anchor + step;
            if (next < totalCount)
            {
                result.Add(next);
            }

            int prev = anchor - step;
            if (prev >= 0)
            {
                result.Add(prev);
            }
        }

        return result;
    }

    public static IReadOnlyList<int> TrackLruSelection(List<int> lruOrder, int selectedIndex, int maxCached)
    {
        if (maxCached <= 0)
        {
            return Array.Empty<int>();
        }

        lruOrder.Remove(selectedIndex);
        lruOrder.Add(selectedIndex);

        if (lruOrder.Count <= maxCached)
        {
            return Array.Empty<int>();
        }

        var evicted = new List<int>();
        while (lruOrder.Count > maxCached)
        {
            evicted.Add(lruOrder[0]);
            lruOrder.RemoveAt(0);
        }

        return evicted;
    }
}
