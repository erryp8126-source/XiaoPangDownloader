/*
 * YunX (云析) - Ported test suite for XiaoPangDesktop (AGPL-3.0-or-later).
 * Copyright (C) 2026 CYQawa
 */

using System.Net;
using XiaoPang.Core.Douyin;
using Xunit;

namespace XiaoPang.Core.Tests;

public class DouyinImagePickerTests
{
    private static List<DouyinImageItem> Items(int count, string prefix) =>
        Enumerable.Range(1, count).Select(i => new DouyinImageItem($"https://example.com/{prefix}/{i}.webp")).ToList();

    [Fact]
    public void PickImages_OnlySsr_ReturnsSsrComplete()
    {
        var ssr = Items(33, "ssr");
        var picked = DouyinImagePicker.PickImages(ssr, Array.Empty<DouyinImageItem>(), Items(4, "dom"));

        Assert.Equal(DouyinImageSource.Ssr, picked.Source);
        Assert.Equal(33, picked.Items.Count);
        Assert.False(picked.IsIncomplete);
        Assert.False(picked.SourceCountMismatch);
    }

    [Fact]
    public void PickImages_SsrAndHookDifferentCounts_PicksLongerAndFlagsMismatch()
    {
        var pickedSsr = DouyinImagePicker.PickImages(Items(31, "ssr"), Items(10, "hook"), Array.Empty<DouyinImageItem>());
        Assert.Equal(DouyinImageSource.Ssr, pickedSsr.Source);
        Assert.Equal(31, pickedSsr.Items.Count);
        Assert.True(pickedSsr.SourceCountMismatch);
        Assert.False(pickedSsr.IsIncomplete);

        var pickedHook = DouyinImagePicker.PickImages(Items(5, "ssr"), Items(31, "hook"), Array.Empty<DouyinImageItem>());
        Assert.Equal(DouyinImageSource.Hook, pickedHook.Source);
        Assert.Equal(31, pickedHook.Items.Count);
        Assert.True(pickedHook.SourceCountMismatch);
    }

    [Fact]
    public void PickImages_OnlyHook_ReturnsHookComplete()
    {
        var picked = DouyinImagePicker.PickImages(Array.Empty<DouyinImageItem>(), Items(3, "hook"), Items(1, "dom"));
        Assert.Equal(DouyinImageSource.Hook, picked.Source);
        Assert.Equal(3, picked.Items.Count);
        Assert.False(picked.IsIncomplete);
    }

    [Fact]
    public void PickImages_OnlyDom_MarksIncompleteAndWaitMs15000()
    {
        var picked = DouyinImagePicker.PickImages(
            new[] { new DouyinImageItem("   ") },
            Array.Empty<DouyinImageItem>(),
            new[] { new DouyinImageItem("https://example.com/1.webp"), new DouyinImageItem(""), new DouyinImageItem("https://example.com/2.webp") });

        Assert.Equal(DouyinImageSource.Dom, picked.Source);
        Assert.Equal(2, picked.Items.Count);
        Assert.True(picked.IsIncomplete);
        Assert.Equal(15_000, DouyinImagePicker.DomFallbackMinWaitMs);
    }

    [Fact]
    public void PickImages_AllEmpty_ReturnsNone()
    {
        var picked = DouyinImagePicker.PickImages(Array.Empty<DouyinImageItem>(), Array.Empty<DouyinImageItem>(), Array.Empty<DouyinImageItem>());
        Assert.Equal(DouyinImageSource.None, picked.Source);
        Assert.Empty(picked.Items);
        Assert.False(picked.IsIncomplete);
    }

    [Fact]
    public void WebPathType_RoutesSlidesAndNoteToNoteAndVideoToVideo()
    {
        Assert.Equal("note", DouyinImagePicker.WebPathType("https://www.iesdouyin.com/share/slides/7717228932101404785/?region=CN&is_slides=1"));
        Assert.Equal("note", DouyinImagePicker.WebPathType("https://www.iesdouyin.com/share/note/7709460871592652966/"));
        Assert.Equal("note", DouyinImagePicker.WebPathType("https://www.douyin.com/video/7717228932101404785?is_slides=1"));
        Assert.Equal("video", DouyinImagePicker.WebPathType("https://www.iesdouyin.com/share/video/7123456789012345678/"));
    }

    [Fact]
    public void SanitizedFixture_ExtractsAll33Images()
    {
        var path = Path.Combine(AppContext.BaseDirectory, "Fixtures", "douyin_note_7709460871592652966_sanitized.html");
        var html = File.ReadAllText(path);

        var images = DouyinSsrHtmlExtractor.ExtractImages(html, "7709460871592652966");
        Assert.Equal(33, images.Count);
        Assert.All(images, img => Assert.StartsWith("https://", img.Url));

        var wrongWork = DouyinSsrHtmlExtractor.ExtractImages(html, "9999999999999999999");
        Assert.Empty(wrongWork);
    }

    [Fact]
    public void RenderData_ExtractsLivePhotoMotionUrlAligned()
    {
        const string json = """
        {"app":{"videoDetail":{"awemeId":"7717228932101404785","images":[
          {"urlList":["https://p3.douyinpic.com/p1.webp"]},
          {"urlList":["https://p3.douyinpic.com/p2.webp"]},
          {"urlList":["https://p3.douyinpic.com/p3.webp"],"video":{"playAddr":[{"src":"https://v11.douyinvod.com/m3.mp4"}]}}
        ]}}}
        """;
        var encoded = WebUtility.UrlEncode(json).Replace("+", "%20");
        var html = $"<html><body><script id=\"RENDER_DATA\">{encoded}</script></body></html>";

        var items = DouyinSsrHtmlExtractor.ExtractImages(html, "7717228932101404785");
        Assert.Equal(3, items.Count);
        Assert.Equal("", items[0].MotionUrl);
        Assert.Equal("", items[1].MotionUrl);
        Assert.Equal("https://v11.douyinvod.com/m3.mp4", items[2].MotionUrl);
    }
}
