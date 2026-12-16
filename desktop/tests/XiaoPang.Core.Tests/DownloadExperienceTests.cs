using System.Text.Json;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Platforms;
using Xunit;

namespace XiaoPang.Core.Tests;

public class DownloadExperienceTests
{
    [Fact]
    public void VideoOnlyDoesNotCountAnImaginaryPhoto()
    {
        var counts = DouyinSelectionSummary.Compute(new[] { (true, false, true), (false, true, true) });
        Assert.Equal(1, counts.TotalSelectedFileCount);
        Assert.Equal("1 个 MP4", DouyinSelectionSummary.FormatSelectedBreakdown(counts));
        Assert.Equal("保存整帖 3 个文件", DouyinSelectionSummary.FormatSaveAllLabel(counts));
    }

    [Fact]
    public void PhotoAndMotionOnOnePageCanBeSavedSeparately()
    {
        var key = DownloadHistoryEntry.BuildMediaItemKey("douyin", "123", 3);
        var history = new DownloadHistoryEntry { ItemKeys = [key], OutputFiles = ["a_03.webp", "a_03_motion.mp4"] };
        bool Exists(string name) => name == "a_03.webp";
        Assert.True(DownloadDuplicateChecker.HasAsset([history], key, 3, false, Exists, out _));
        Assert.False(DownloadDuplicateChecker.HasAsset([history], key, 3, true, Exists, out _));
        Assert.False(DownloadDuplicateChecker.HasAsset([history], key, 1, false, Exists, out _));
    }

    [Fact]
    public void ResumeKeepsOnlyTheRequestedAssetsAndOriginalDestination()
    {
        var task = new PendingDownload("标题", "1 个 MP4", "https://example.org/123", "123",
            "下载目录", GalleryPlatform.Douyin, [new PageChoice(3, false, true)], null);
        var copy = JsonSerializer.Deserialize<PendingDownload>(JsonSerializer.Serialize(task))!;
        Assert.Equal(task.Id, copy.Id);
        Assert.Equal(task.SaveRoot, copy.SaveRoot);
        Assert.Equal(task.Pages.Single(), copy.Pages.Single());
    }

    [Theory]
    [InlineData("HTTP 403 Proxy", "重新解析")]
    [InlineData("HTTP 429", "稍后重试")]
    [InlineData("no space left on device", "磁盘")]
    [InlineData("connection timed out", "超时")]
    [InlineData("proxy unavailable", "代理")]
    [InlineData("unexpected error", "详情")]
    public void FailuresSuggestNextAction(string error, string expected) =>
        Assert.Contains(expected, DownloadFeedback.Describe(new Exception(error)));
}
