using XiaoPang.Core.Douyin;
using XiaoPang.Core.YtDlp;
using Xunit;

namespace XiaoPang.Core.Tests;

public class Phase2InteractionTests
{
    [Fact]
    public void DouyinSelectionSummary_ComputesCountsAndFormatsLabelsCorrectly()
    {
        var empty = DouyinSelectionSummary.Compute(new[] { (false, false), (false, true) });
        Assert.Equal(0, empty.SelectedPageCount);
        Assert.Equal(0, empty.TotalSelectedFileCount);
        Assert.Equal("保存所选", DouyinSelectionSummary.FormatSaveSelectedLabel(empty));
        Assert.Equal("勾选右侧页卡即可保存原图与动图", DouyinSelectionSummary.FormatSelectedBreakdown(empty));

        var staticOnly = DouyinSelectionSummary.Compute(new[] { (true, false), (false, false) });
        Assert.Equal(1, staticOnly.TotalSelectedFileCount);
        Assert.Equal("保存所选 1 个文件", DouyinSelectionSummary.FormatSaveSelectedLabel(staticOnly));
        Assert.Equal("1 张原图", DouyinSelectionSummary.FormatSelectedBreakdown(staticOnly));

        var threePagesFull = DouyinSelectionSummary.Compute(new[] { (true, false), (true, false), (true, true) });
        Assert.Equal(4, threePagesFull.TotalSelectedFileCount);
        Assert.Equal("保存所选 4 个文件", DouyinSelectionSummary.FormatSaveSelectedLabel(threePagesFull));
        Assert.Equal("3 张原图 + 1 个动图 MP4", DouyinSelectionSummary.FormatSelectedBreakdown(threePagesFull));
        Assert.Equal("保存整帖 4 个文件", DouyinSelectionSummary.FormatSaveAllLabel(threePagesFull));
    }

    [Fact]
    public void YtDlpRecommendationPicker_PrefersHighestUpTo1080pRespectingFfmpeg()
    {
        var formats = new List<YtDlpFormatOption>
        {
            new("313+140", "2160p 4K", "3840x2160", 2160, 60, "mp4", "vp9+mp4a", 50_000_000, false, true),
            new("137+140", "1080p MP4", "1920x1080", 1080, 30, "mp4", "avc1+mp4a", 12_000_000, false, true),
            new("22", "720p 直出", "1280x720", 720, 30, "mp4", "avc1+mp4a", 5_000_000, false, false),
            new("140", "仅音频", "audio", 0, null, "m4a", "mp4a", 1_000_000, true, false),
        };

        var withFfmpeg = YtDlpRecommendationPicker.SelectRecommendedFormat(formats, hasFfmpeg: true);
        Assert.NotNull(withFfmpeg);
        Assert.Equal("137+140", withFfmpeg.FormatSelector);
        Assert.Equal("1080p · MP4 · 11.4 MB", YtDlpRecommendationPicker.FormatRecommendedTitle(withFfmpeg));
        Assert.Equal("下载推荐画质", YtDlpRecommendationPicker.FormatDownloadButtonLabel(withFfmpeg, isRecommended: true));

        var withoutFfmpeg = YtDlpRecommendationPicker.SelectRecommendedFormat(formats, hasFfmpeg: false);
        Assert.NotNull(withoutFfmpeg);
        Assert.Equal("22", withoutFfmpeg.FormatSelector);
        Assert.Equal("720p · MP4 · 4.8 MB", YtDlpRecommendationPicker.FormatRecommendedTitle(withoutFfmpeg));
    }

    [Fact]
    public void ClipboardLinkDetector_DetectsNewDouyinAndPublicLinksAndDeduplicates()
    {
        const string shareText = "3.48 复制打开抖音 https://v.douyin.com/6LyZSlqHrC4/ 看看作品";
        var hit = ClipboardLinkDetector.TryDetectNewLink(shareText, "", null);
        Assert.NotNull(hit);
        Assert.True(hit.IsDouyin);
        Assert.Equal("https://v.douyin.com/6LyZSlqHrC4/", hit.ExtractedUrl);
        Assert.Equal("抖音直连", hit.RouteHint);

        Assert.Null(ClipboardLinkDetector.TryDetectNewLink(shareText, "https://v.douyin.com/6LyZSlqHrC4/", null));
        Assert.Null(ClipboardLinkDetector.TryDetectNewLink(shareText, "", "https://v.douyin.com/6LyZSlqHrC4/"));

        var yt = ClipboardLinkDetector.TryDetectNewLink("https://www.youtube.com/watch?v=jNQXAC9IVRw", "", null);
        Assert.NotNull(yt);
        Assert.False(yt.IsDouyin);
        Assert.Equal("yt-dlp 代理", yt.RouteHint);
        Assert.DoesNotContain("jNQXAC9IVRw", yt.DisplayUrl);

        Assert.Null(ClipboardLinkDetector.TryDetectNewLink("一段普通文字没有任何网址", "", null));
    }

    [Fact]
    public void PreviewLayoutResolver_ForcesFullImageWhenNoMotionAndSwitchesWhenMotionPresent()
    {
        var staticSide = PreviewLayoutResolver.Resolve(hasMotion: false, PreviewViewMode.SideBySide);
        Assert.True(staticSide.ShowImage);
        Assert.False(staticSide.ShowMotion);
        Assert.Equal(PreviewViewMode.ImageOnly, staticSide.EffectiveMode);

        var side = PreviewLayoutResolver.Resolve(hasMotion: true, PreviewViewMode.SideBySide);
        Assert.True(side.ShowImage && side.ShowMotion);
        Assert.Equal(PreviewViewMode.SideBySide, side.EffectiveMode);

        var motionOnly = PreviewLayoutResolver.Resolve(hasMotion: true, PreviewViewMode.MotionOnly);
        Assert.False(motionOnly.ShowImage);
        Assert.True(motionOnly.ShowMotion);
        Assert.Equal(PreviewViewMode.MotionOnly, motionOnly.EffectiveMode);
    }
}
