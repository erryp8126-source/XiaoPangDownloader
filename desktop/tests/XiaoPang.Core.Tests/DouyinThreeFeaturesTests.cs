/*
 * XiaoPangDownloader (小庞下载器) - Windows Desktop Edition
 * Copyright (C) 2026 CYQawa and contributors
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

using XiaoPang.Core.Douyin;
using XiaoPang.Core.Platforms;
using Xunit;

namespace XiaoPang.Core.Tests;

public class DouyinThreeFeaturesTests
{
    [Fact]
    public void AudioMediaGuard_DetectsAudioContentTypeAndExtensionsAndNeverOutputsMp4()
    {
        Assert.True(AudioMediaGuard.IsAudioContentType("audio/mpeg"));
        Assert.True(AudioMediaGuard.IsAudioContentType("AUDIO/MP4; charset=utf-8"));
        Assert.True(AudioMediaGuard.IsAudioContentType("audio/aac"));
        Assert.False(AudioMediaGuard.IsAudioContentType("video/mp4"));
        Assert.False(AudioMediaGuard.IsAudioContentType(null));

        Assert.True(AudioMediaGuard.IsAudioExtension("https://cdn.example.com/a.mp3?x=1"));
        Assert.True(AudioMediaGuard.IsAudioExtension("https://cdn.example.com/a.M4A#hash"));
        Assert.True(AudioMediaGuard.IsAudioExtension("https://cdn.example.com/a.aac"));
        Assert.False(AudioMediaGuard.IsAudioExtension("https://cdn.example.com/a.mp4"));

        Assert.Equal("mp3", AudioMediaGuard.ResolveAudioExtension("https://cdn.example.com/stream", "audio/mpeg"));
        Assert.Equal("m4a", AudioMediaGuard.ResolveAudioExtension("https://cdn.example.com/stream", "audio/mp4"));
        Assert.Equal("m4a", AudioMediaGuard.ResolveAudioExtension("https://cdn.example.com/stream", "audio/x-m4a"));
        Assert.Equal("m4a", AudioMediaGuard.ResolveAudioExtension("https://cdn.example.com/bgm.m4a", null));
        Assert.Equal("m4a", AudioMediaGuard.ResolveAudioExtension("https://cdn.example.com/bgm.aac", null));
        Assert.Equal("mp3", AudioMediaGuard.ResolveAudioExtension("https://cdn.example.com/bgm.mp3", null));

        Assert.Equal("song.mp3", AudioMediaGuard.EnsureAudioFileName("song.mp4", "https://cdn.example.com/stream", "audio/mpeg"));
        Assert.Equal("song.m4a", AudioMediaGuard.EnsureAudioFileName("song.mp4", "https://cdn.example.com/s.m4a", null));
    }

    [Fact]
    public void SanitizedFixture7717228932101404785_BlocksAudioTopLevelVideoAndProvidesLivePhotoAndBgm()
    {
        var path = Path.Combine(AppContext.BaseDirectory, "Fixtures", "douyin_note_7717228932101404785_sanitized.html");
        var html = File.ReadAllText(path);

        var forbidden = new[]
        {
            "x-signature", "x-expires", "msToken", "ttwid",
            "sessionid", "__ac_", "UIFID", "odin", "cookie", "token"
        };
        foreach (var marker in forbidden)
        {
            Assert.DoesNotContain(marker, html, StringComparison.OrdinalIgnoreCase);
        }

        var detail = DouyinSsrHtmlExtractor.ExtractWorkDetail(html, "7717228932101404785");
        Assert.NotNull(detail);
        Assert.Equal("7717228932101404785", detail!.AwemeId);
        Assert.Equal(3, detail.Images.Count);
        Assert.Equal("", detail.Images[0].MotionUrl);
        Assert.Equal("", detail.Images[1].MotionUrl);
        Assert.Contains("v11-weba.douyinvod.com", detail.Images[2].MotionUrl);

        // 背景音乐
        Assert.NotNull(detail.Music);
        Assert.Contains("7717228932101404785_bgm.mp3", detail.Music!.PlayUrl);
        Assert.Equal("样例背景音乐", detail.Music.Title);
        Assert.Equal("样例音乐作者", detail.Music.Author);
        Assert.Equal(14, detail.Music.DurationSeconds);
        Assert.Equal("00:14", GallerySaveModePolicy.FormatMusicDuration(detail.Music.DurationSeconds));

        // 顶层 video 实际返回 audio/mpeg -> 被拦截，不生成视频项
        Assert.Contains("lf3-static.bytednsdoc.com", detail.TopLevelVideoUrl);
        Assert.True(AudioMediaGuard.IsAudioResource(detail.TopLevelVideoUrl, "audio/mpeg"));

        // 保存方式可用性与默认选中
        var pageTuples = detail.Images.Select(img => (
            HasImage: !string.IsNullOrWhiteSpace(img.Url),
            HasMotion: !string.IsNullOrWhiteSpace(img.MotionUrl),
            IsStandaloneVideo: false)).ToList();
        var availability = GallerySaveModePolicy.ComputeAvailability(pageTuples);
        Assert.True(availability.CanSaveStatic);
        Assert.True(availability.CanSaveLivePhoto);
        Assert.False(availability.CanSaveVideo);
        Assert.Equal(GallerySaveMode.LivePhoto, GallerySaveModePolicy.DefaultMode(availability));

        // 静图模式：3 页仅保存静图（不保存第 3 页动图）
        var staticFlags = pageTuples.Select(p => GallerySaveModePolicy.ResolvePageAssets(p.HasImage, p.HasMotion, p.IsStandaloneVideo, GallerySaveMode.Static)).ToList();
        Assert.Equal(3, staticFlags.Count(x => x.SaveImage));
        Assert.Equal(0, staticFlags.Count(x => x.SaveMotion));

        // 实况模式：3 页保存 3 张静图 + 第 3 页动图
        var liveFlags = pageTuples.Select(p => GallerySaveModePolicy.ResolvePageAssets(p.HasImage, p.HasMotion, p.IsStandaloneVideo, GallerySaveMode.LivePhoto)).ToList();
        Assert.Equal(3, liveFlags.Count(x => x.SaveImage));
        Assert.Equal(1, liveFlags.Count(x => x.SaveMotion));
    }

    [Fact]
    public void SaveModePolicy_StaticOnlyAndMixedContent()
    {
        var staticOnly = new[] { (true, false, false), (true, false, false) };
        var staticAvail = GallerySaveModePolicy.ComputeAvailability(staticOnly);
        Assert.True(staticAvail.CanSaveStatic);
        Assert.False(staticAvail.CanSaveLivePhoto);
        Assert.False(staticAvail.CanSaveVideo);
        Assert.Equal(GallerySaveMode.Static, GallerySaveModePolicy.DefaultMode(staticAvail));

        var mixed = new[] { (true, false, false), (false, true, true) };
        var mixedAvail = GallerySaveModePolicy.ComputeAvailability(mixed);
        Assert.True(mixedAvail.CanSaveStatic);
        Assert.False(mixedAvail.CanSaveLivePhoto);
        Assert.True(mixedAvail.CanSaveVideo);
        Assert.Equal(GallerySaveMode.Static, GallerySaveModePolicy.DefaultMode(mixedAvail));

        var videoFlags = mixed.Select(p => GallerySaveModePolicy.ResolvePageAssets(p.Item1, p.Item2, p.Item3, GallerySaveMode.Video)).ToList();
        Assert.Equal(0, videoFlags.Count(x => x.SaveImage));
        Assert.Equal(1, videoFlags.Count(x => x.SaveMotion));
    }

    [Fact]
    public void MultiPlatformParsers_RejectAudioUrlsAsVideo()
    {
        const string weiboJson = """
        {
          "data": {
            "bid": "WeiboAudioTest",
            "text": "test",
            "user": { "screen_name": "author" },
            "pics": [
              { "large": { "url": "https://wx1.sinaimg.cn/large/1.jpg" }, "videoSrc": "https://cdn.weibo.com/fake.mp3" }
            ],
            "page_info": {
              "urls": { "mp4_720p_mp4": "https://cdn.weibo.com/audio_only.m4a" }
            }
          }
        }
        """;

        var work = MultiPlatformPayloadParser.ParseWeiboStatusJson("WeiboAudioTest", weiboJson);
        Assert.Single(work.Pages);
        Assert.Equal(string.Empty, work.Pages[0].MotionUrl);
        Assert.Null(work.SingleVideoUrl);
    }
}
