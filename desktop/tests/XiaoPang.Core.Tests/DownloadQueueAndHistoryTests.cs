using XiaoPang.Core.Downloads;
using Xunit;

namespace XiaoPang.Core.Tests;

public sealed class DownloadQueueAndHistoryTests
{
    [Fact]
    public void HistoryStore_LoadMissingOrCorrupt_ReturnsEmptyList()
    {
        var dir = Path.Combine(Path.GetTempPath(), $"xp-hist-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(dir);
        try
        {
            Assert.Empty(DownloadHistoryStore.Load(Path.Combine(dir, "none.json")));
            var badPath = Path.Combine(dir, "bad.json");
            File.WriteAllText(badPath, "[{ broken json");
            Assert.Empty(DownloadHistoryStore.Load(badPath));
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void HistoryStore_SaveAndUpsert_SanitizesUrlAndCapsAtMax()
    {
        var dir = Path.Combine(Path.GetTempPath(), $"xp-hist-rt-{Guid.NewGuid():N}");
        Directory.CreateDirectory(dir);
        try
        {
            var path = Path.Combine(dir, "history.json");
            var list = new List<DownloadHistoryEntry>();
            DownloadHistoryStore.Upsert(list, new DownloadHistoryEntry
            {
                Key = "douyin:123",
                Platform = "抖音",
                Title = "测试作品",
                SourceUrl = "https://www.iesdouyin.com/share/slides/123/?token=secret&cookie=abc",
                OutputDirectory = dir,
                OutputFiles = new List<string> { Path.Combine(dir, "test_01.webp") },
                ItemKeys = new List<string> { DownloadHistoryEntry.BuildMediaItemKey("douyin", "123", 1) }
            });

            // 补存同作品第 2 页时合并 ItemKeys 与 OutputFiles
            DownloadHistoryStore.Upsert(list, new DownloadHistoryEntry
            {
                Key = "douyin:123",
                Platform = "抖音",
                Title = "测试作品",
                SourceUrl = "https://v.douyin.com/abc/",
                OutputDirectory = dir,
                OutputFiles = new List<string> { Path.Combine(dir, "test_02.webp") },
                ItemKeys = new List<string> { DownloadHistoryEntry.BuildMediaItemKey("douyin", "123", 2) }
            });

            Assert.Single(list);
            Assert.Equal(2, list[0].ItemKeys.Count);
            Assert.Equal(2, list[0].OutputFiles.Count);

            // 填充超过 MaxEntries (200)
            for (int i = 0; i < 205; i++)
            {
                DownloadHistoryStore.Upsert(list, new DownloadHistoryEntry
                {
                    Key = $"yt:{i}",
                    Platform = "视频",
                    Title = $"V{i}",
                    SourceUrl = $"https://www.youtube.com/watch?v={i}&list=secret"
                });
            }

            Assert.Equal(DownloadHistoryStore.MaxEntries, list.Count);
            DownloadHistoryStore.Save(path, list);
            var loaded = DownloadHistoryStore.Load(path);
            Assert.Equal(DownloadHistoryStore.MaxEntries, loaded.Count);
            Assert.DoesNotContain("secret", loaded[0].SourceUrl, StringComparison.OrdinalIgnoreCase);
            Assert.Contains("?<redacted>", loaded[0].SourceUrl, StringComparison.Ordinal);
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void DuplicateChecker_DetectsPartialAllAndMissingDiskFiles()
    {
        const string p1 = @"D:\Downloads\work_01.webp";
        const string p3 = @"D:\Downloads\work_03.webp";
        const string p3Motion = @"D:\Downloads\work_03_motion.mp4";
        const string ytFile = @"D:\Downloads\yt-dlp\sample.mp4";

        var existing = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { p1, p3Motion, ytFile };
        var history = new List<DownloadHistoryEntry>
        {
            new()
            {
                Key = "douyin:7717",
                Platform = "抖音",
                Title = "样例",
                OutputDirectory = @"D:\Downloads",
                OutputFiles = new List<string> { p1, p3, p3Motion },
                ItemKeys = new List<string>
                {
                    DownloadHistoryEntry.BuildMediaItemKey("douyin", "7717", 1),
                    DownloadHistoryEntry.BuildMediaItemKey("douyin", "7717", 3)
                }
            },
            new()
            {
                Key = "ytdlp:jNQXAC9IVRw:230+140",
                Platform = "视频",
                Title = "Me at the zoo",
                OutputDirectory = @"D:\Downloads\yt-dlp",
                OutputFiles = new List<string> { ytFile },
                ItemKeys = new List<string>
                {
                    DownloadHistoryEntry.BuildYtDlpItemKey("jNQXAC9IVRw", "230+140")
                }
            }
        };

        var allDup = DownloadDuplicateChecker.CheckMediaPages("douyin", "7717", new[] { 1, 3 }, history, existing.Contains);
        Assert.True(allDup.AllDuplicates);
        Assert.Equal("第 1、3 页", allDup.FormatDuplicatePagesText());

        var partialDup = DownloadDuplicateChecker.CheckMediaPages("douyin", "7717", new[] { 1, 2, 3 }, history, existing.Contains);
        Assert.True(partialDup.HasDuplicates);
        Assert.False(partialDup.AllDuplicates);
        Assert.Equal(new[] { 1, 3 }, partialDup.DuplicatePages);
        Assert.Equal(new[] { 2 }, partialDup.NewPages);

        // 删除磁盘文件后，不再阻止保存
        existing.Remove(p1);
        var afterDelete = DownloadDuplicateChecker.CheckMediaPages("douyin", "7717", new[] { 1 }, history, existing.Contains);
        Assert.False(afterDelete.HasDuplicates);

        // yt-dlp 同清晰度拦截，不同清晰度放行
        var ytDup = DownloadDuplicateChecker.CheckYtDlpVideo("jNQXAC9IVRw", "230+140", history, existing.Contains);
        Assert.True(ytDup.IsDuplicate);
        Assert.Equal(ytFile, ytDup.ExistingFilePath);

        var ytOtherFmt = DownloadDuplicateChecker.CheckYtDlpVideo("jNQXAC9IVRw", "18", history, existing.Contains);
        Assert.False(ytOtherFmt.IsDuplicate);
    }

    [Fact]
    public void QueueLogic_FormatsPillAndResolvesEnqueueDecisions()
    {
        Assert.Equal("↓ 记录", DownloadQueueLogic.FormatTopPillLabel(0, 0, 0));
        Assert.Equal("↓ 记录 5", DownloadQueueLogic.FormatTopPillLabel(0, 5, 0));
        Assert.Equal("↓ 下载中 2", DownloadQueueLogic.FormatTopPillLabel(2, 5, 1));
        Assert.Equal("↓ 队列 · 1 失败", DownloadQueueLogic.FormatTopPillLabel(0, 5, 1));

        Assert.Equal(EnqueueDecision.EnqueueAll, DownloadQueueLogic.ResolveEnqueueDecision(false, false, false));
        Assert.Equal(EnqueueDecision.EnqueueAll, DownloadQueueLogic.ResolveEnqueueDecision(true, true, true));
        Assert.Equal(EnqueueDecision.BlockAllDuplicate, DownloadQueueLogic.ResolveEnqueueDecision(true, true, false));
        Assert.Equal(EnqueueDecision.SkipDuplicatesOnly, DownloadQueueLogic.ResolveEnqueueDecision(true, false, false));
    }
}
