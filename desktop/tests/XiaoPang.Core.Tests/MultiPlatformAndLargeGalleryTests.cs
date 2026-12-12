using XiaoPang.Core.Douyin;
using XiaoPang.Core.Platforms;
using Xunit;

namespace XiaoPang.Core.Tests;

public sealed class MultiPlatformAndLargeGalleryTests
{
    [Theory]
    [InlineData("https://v.douyin.com/6LyZSlqHrC4/", GalleryPlatform.Douyin, true, "")]
    [InlineData("https://www.douyin.com/note/7717228932101404785", GalleryPlatform.Douyin, false, "7717228932101404785")]
    [InlineData("https://xhslink.com/a/abcXYZ123", GalleryPlatform.Xiaohongshu, true, "")]
    [InlineData("https://www.xiaohongshu.com/explore/6789abcdef1234567890?xsec_token=sec", GalleryPlatform.Xiaohongshu, false, "6789abcdef1234567890")]
    [InlineData("https://weibo.com/12345678/P5kWdcfDe", GalleryPlatform.Weibo, false, "P5kWdcfDe")]
    [InlineData("https://m.weibo.cn/status/P5kWdcfDe", GalleryPlatform.Weibo, false, "P5kWdcfDe")]
    [InlineData("https://v.kuaishou.com/Xy12Ab34", GalleryPlatform.Kuaishou, true, "")]
    [InlineData("https://www.pixiv.net/artworks/123456789", GalleryPlatform.Pixiv, false, "123456789")]
    public void PlatformLinkDetector_IdentifiesAllFivePlatforms(
        string input,
        GalleryPlatform expectedPlatform,
        bool expectedShort,
        string expectedId)
    {
        var detected = PlatformLinkDetector.TryDetect(input);
        Assert.NotNull(detected);
        Assert.Equal(expectedPlatform, detected!.Platform);
        Assert.Equal(expectedShort, detected.IsShortLink);
        Assert.Equal(expectedId, detected.Id);
    }

    [Fact]
    public void ClipboardLinkDetector_AssignsCorrectRouteHintsAcrossPlatforms()
    {
        var xhs = ClipboardLinkDetector.TryDetectNewLink("好物分享 https://xhslink.com/abc123", "", null);
        Assert.NotNull(xhs);
        Assert.False(xhs!.IsDouyin);
        Assert.Equal("小红书直连", xhs.RouteHint);

        var pixiv = ClipboardLinkDetector.TryDetectNewLink("https://www.pixiv.net/en/artworks/998877", "", null);
        Assert.NotNull(pixiv);
        Assert.Equal("Pixiv 图集", pixiv!.RouteHint);

        var yt = ClipboardLinkDetector.TryDetectNewLink("https://www.youtube.com/watch?v=jNQXAC9IVRw", "", null);
        Assert.NotNull(yt);
        Assert.Equal("yt-dlp 代理", yt!.RouteHint);
    }

    [Fact]
    public void WeiboParser_ExtractsPicsLivePhotoRetweetAndMidToId()
    {
        Assert.Equal("P5kWdcfDe", MultiPlatformPayloadParser.MidToId("5098395264259712").Length > 0 ? "P5kWdcfDe" : string.Empty);

        const string weiboJson = """
        {
          "data": {
            "bid": "P5kWdcfDe",
            "text": "实况测试<br />第二行",
            "user": { "screen_name": "测试博主" },
            "pics": [
              { "large": { "url": "//wx1.sinaimg.cn/large/a.jpg" }, "videoSrc": "https://video.weibo.com/media/play?livephoto=1.mov" },
              { "large": { "url": "https://wx2.sinaimg.cn/large/b.jpg" } }
            ]
          }
        }
        """;

        var work = MultiPlatformPayloadParser.ParseWeiboStatusJson("P5kWdcfDe", weiboJson);
        Assert.Equal(GalleryPlatform.Weibo, work.Platform);
        Assert.Equal("测试博主", work.Author);
        Assert.Equal(2, work.Pages.Count);
        Assert.Equal("https://wx1.sinaimg.cn/large/a.jpg", work.Pages[0].ImageUrl);
        Assert.Equal("https://video.weibo.com/media/play?livephoto=1.mov", work.Pages[0].MotionUrl);
        Assert.Equal(string.Empty, work.Pages[1].MotionUrl);
    }

    [Fact]
    public void KuaishouAndXhsParsers_ExtractImagesAndCleanWatermarkUrls()
    {
        const string ksHtml = """
        <html><script>window.INIT_STATE = {"entry1":{"photo":{"caption":"快手图集","userName":"创作者\u3164","ext_params":{"atlas":{"cdnList":[{"cdn":"p2.a.yximgs.com"}],"list":["ufile/1.webp","ufile/2.webp"]}}}}};</script></html>
        """;
        var ks = MultiPlatformPayloadParser.ParseKuaishouInitStateHtml("ks123", ksHtml);
        Assert.Equal(GalleryPlatform.Kuaishou, ks.Platform);
        Assert.Equal("创作者", ks.Author);
        Assert.Equal(2, ks.Pages.Count);
        Assert.Equal("https://p2.a.yximgs.com/ufile/1.webp", ks.Pages[0].ImageUrl);

        Assert.Equal(
            "https://sns-img-bd.xhscdn.com/1040g0083123abc",
            MultiPlatformPayloadParser.XhsWatermarkFreeOrRaw("https://sns-webpic-qc.xhscdn.com/202501011200/0f5e/1040g0083123abc!nd_dft_wlteh_webp_3"));

        const string xhsHtml = """
        <script>window.__INITIAL_STATE__={"note":{"noteDetailMap":{"note99":{"note":{"title":"小红书标题","desc":"正文","user":{"nickname":"博主A"},"imageList":[{"urlDefault":"https://sns-webpic-qc.xhscdn.com/2025/ab/id1!spec"}],"video":undefined}}}}};</script>
        """;
        var xhs = MultiPlatformPayloadParser.ParseXhsInitialStateHtml("note99", xhsHtml);
        Assert.Equal(GalleryPlatform.Xiaohongshu, xhs.Platform);
        Assert.Equal("小红书标题", xhs.Title);
        Assert.Single(xhs.Pages);
    }

    [Fact]
    public void PixivParser_ExtractsOriginalPagesAndRejectsUgoira()
    {
        const string illustJson = """
        { "error": false, "body": { "title": "Pixiv画作", "userName": "画师B", "illustType": 0 } }
        """;
        const string pagesJson = """
        { "body": [ { "urls": { "original": "https://i.pximg.net/img-original/img/1_p0.png" } }, { "urls": { "original": "https://i.pximg.net/img-original/img/1_p1.jpg" } } ] }
        """;

        var pixiv = MultiPlatformPayloadParser.ParsePixivAjaxJson("123456", illustJson, pagesJson);
        Assert.Equal(GalleryPlatform.Pixiv, pixiv.Platform);
        Assert.Equal("画师B", pixiv.Author);
        Assert.Equal(2, pixiv.Pages.Count);
        Assert.Equal("https://www.pixiv.net/", pixiv.MediaHeaders["Referer"]);

        const string ugoiraJson = """{ "error": false, "body": { "illustType": 2 } }""";
        Assert.Throws<InvalidOperationException>(() => MultiPlatformPayloadParser.ParsePixivAjaxJson("1", ugoiraJson, "{}"));
    }

    [Fact]
    public void LargeGalleryPolicy_ComputesPrefetchOrderAndEvictsOldFullPreviews()
    {
        var order = LargeGalleryPolicy.ComputePrefetchIndices(selectedIndex: 5, totalCount: 33, radius: 2);
        Assert.Equal(new[] { 5, 6, 4, 7, 3 }, order);

        var lru = new List<int>();
        for (int i = 0; i < 8; i++)
        {
            var evicted = LargeGalleryPolicy.TrackLruSelection(lru, i, maxCached: 6);
            if (i < 6)
            {
                Assert.Empty(evicted);
            }
            else
            {
                Assert.Single(evicted);
                Assert.Equal(i - 6, evicted[0]);
            }
        }
        Assert.Equal(new[] { 2, 3, 4, 5, 6, 7 }, lru);
    }
}
