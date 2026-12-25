using System.IO;
using System.Net;
using System.Net.Http;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Integration;
using XiaoPang.Core.Network;
using XiaoPang.Core.Platforms;
using Xunit;

namespace XiaoPang.Core.Tests;

public sealed class IterationV05Tests
{
    [Fact]
    public void SaveArchivePolicyCoversAllModesAndDefendsAgainstReservedNamesAndTraversal()
    {
        var now = new DateTimeOffset(2026, 12, 25, 10, 0, 0, TimeSpan.FromHours(8));
        var root = @"D:\Downloads";

        // Flat keeps legacy exact paths
        Assert.Equal(
            Path.Combine(root, "示例作品_12345"),
            SaveArchivePolicy.ResolveGalleryDirectory(root, SaveArchiveMode.Flat, GalleryPlatform.Douyin, "作者A", "示例作品", "12345", now));
        Assert.Equal(
            Path.Combine(root, "yt-dlp"),
            SaveArchivePolicy.ResolveVideoDirectory(root, SaveArchiveMode.Flat, "Channel", "youtube.com", now));

        // ByPlatform / ByPlatformAndAuthor / ByDateAndTitle
        Assert.Equal(
            Path.Combine(root, "抖音", "示例作品_12345"),
            SaveArchivePolicy.ResolveGalleryDirectory(root, SaveArchiveMode.ByPlatform, GalleryPlatform.Douyin, "作者A", "示例作品", "12345", now));
        Assert.Equal(
            Path.Combine(root, "抖音", "作者A", "示例作品_12345"),
            SaveArchivePolicy.ResolveGalleryDirectory(root, SaveArchiveMode.ByPlatformAndAuthor, GalleryPlatform.Douyin, "作者A", "示例作品", "12345", now));
        Assert.Equal(
            Path.Combine(root, "2026-12", "示例作品_12345"),
            SaveArchivePolicy.ResolveGalleryDirectory(root, SaveArchiveMode.ByDateAndTitle, GalleryPlatform.Douyin, "作者A", "示例作品", "12345", now));
        Assert.Equal(
            Path.Combine(root, "youtube.com", "Channel"),
            SaveArchivePolicy.ResolveVideoDirectory(root, SaveArchiveMode.ByPlatformAndAuthor, "Channel", "youtube.com", now));

        // Reserved names & traversal protection
        Assert.Equal("CON_", SaveArchivePolicy.SanitizePathSegment("CON", "fallback"));
        Assert.Equal("nul_", SaveArchivePolicy.SanitizePathSegment("nul", "fallback"));
        Assert.Equal("com1_", SaveArchivePolicy.SanitizePathSegment("com1", "fallback"));
        var safeTrav = SaveArchivePolicy.SanitizePathSegment("../../Windows/System32", "fallback");
        Assert.DoesNotContain("..", safeTrav);
        Assert.DoesNotContain("/", safeTrav);
        Assert.DoesNotContain("\\", safeTrav);
        Assert.Equal(SaveArchiveMode.Flat, SaveArchivePolicy.ParseMode("bogus"));
    }

    [Fact]
    public void XStatusGalleryParserExtractsIdsUpgradesPhotosAndParsesPureAndMixedTweets()
    {
        Assert.True(XStatusGalleryParser.TryExtractStatusId("https://x.com/user/status/1876543210987654321?s=20", out var id1));
        Assert.Equal("1876543210987654321", id1);
        Assert.True(XStatusGalleryParser.TryExtractStatusId("https://mobile.twitter.com/i/statuses/9876543210", out var id2));
        Assert.Equal("9876543210", id2);
        Assert.False(XStatusGalleryParser.TryExtractStatusId("https://evilx.com/user/status/1876543210987654321", out _));
        Assert.False(XStatusGalleryParser.TryExtractStatusId("https://x.com/home", out _));

        var synUrl = XStatusGalleryParser.BuildSyndicationUrl("1876543210987654321");
        Assert.StartsWith("https://cdn.syndication.twimg.com/tweet-result?id=1876543210987654321&lang=en&token=", synUrl);

        Assert.Equal(
            "https://pbs.twimg.com/media/AbcDef123?format=jpg&name=orig",
            XStatusGalleryParser.UpgradePhotoToOrigUrl("https://pbs.twimg.com/media/AbcDef123.jpg"));
        Assert.Equal(
            "https://pbs.twimg.com/media/Xyz999?format=png&name=orig",
            XStatusGalleryParser.UpgradePhotoToOrigUrl("https://pbs.twimg.com/media/Xyz999?format=png&name=small"));

        Assert.True(XStatusGalleryParser.IsNoVideoInTweetError("ERROR: [twitter] 123: No video could be found in this tweet"));
        Assert.True(XStatusGalleryParser.IsNoVideoInTweetError("ERROR: Unsupported URL: https://www.nasa.gov/news-release/..."));
        Assert.False(XStatusGalleryParser.IsNoVideoInTweetError("HTTP Error 429: Too Many Requests"));

        const string sampleJson = """
        {
          "text": "Mixed photo and gif tweet",
          "user": { "name": "Alice", "screen_name": "alice" },
          "mediaDetails": [
            { "type": "photo", "media_url_https": "https://pbs.twimg.com/media/PicOne.jpg" },
            {
              "type": "animated_gif",
              "media_url_https": "https://pbs.twimg.com/tweet_video_thumb/GifOne.jpg",
              "video_info": {
                "variants": [
                  { "content_type": "video/mp4", "bitrate": 0, "url": "https://video.twimg.com/tweet_video/GifOne.mp4" }
                ]
              }
            }
          ],
          "photos": [
            { "url": "https://pbs.twimg.com/media/PicOne.jpg" },
            { "url": "https://pbs.twimg.com/media/PicTwo.png" }
          ]
        }
        """;

        var work = XStatusGalleryParser.ParseSyndicationJson("1876543210987654321", sampleJson);
        Assert.Equal(GalleryPlatform.X, work.Platform);
        Assert.Equal("Alice", work.Author);
        Assert.Equal(3, work.Pages.Count);
        Assert.Equal("https://pbs.twimg.com/media/PicOne?format=jpg&name=orig", work.Pages[0].ImageUrl);
        Assert.Equal("https://video.twimg.com/tweet_video/GifOne.mp4", work.Pages[1].MotionUrl);
        Assert.Equal("https://pbs.twimg.com/media/PicTwo?format=png&name=orig", work.Pages[2].ImageUrl);

        const string fxJson = """
        {
          "code": 200,
          "tweet": {
            "id": "1876543210987654321",
            "text": "Fx photo post",
            "author": { "name": "NASA", "screen_name": "NASA" },
            "media": {
              "all": [
                { "type": "photo", "url": "https://pbs.twimg.com/media/WebOne.jpg" },
                { "type": "photo", "url": "https://pbs.twimg.com/media/WebTwo.png" }
              ]
            }
          }
        }
        """;
        var fxWork = XStatusGalleryParser.ParseFxTwitterJson("1876543210987654321", fxJson);
        Assert.Equal("NASA", fxWork.Author);
        Assert.Equal(2, fxWork.Pages.Count);
        Assert.Equal("https://pbs.twimg.com/media/WebOne?format=jpg&name=orig", fxWork.Pages[0].ImageUrl);
        Assert.Equal("https://pbs.twimg.com/media/WebTwo?format=png&name=orig", fxWork.Pages[1].ImageUrl);

        const string vxJson = """
        {
          "text": "Vx photo post",
          "user_name": "ESA",
          "media_extended": [
            { "type": "image", "url": "https://pbs.twimg.com/media/VxOne.jpg" }
          ]
        }
        """;
        var vxWork = XStatusGalleryParser.ParseVxTwitterJson("1876543210987654321", vxJson);
        Assert.Equal("ESA", vxWork.Author);
        Assert.Single(vxWork.Pages);
        Assert.Equal("https://pbs.twimg.com/media/VxOne?format=jpg&name=orig", vxWork.Pages[0].ImageUrl);
    }

    [Fact]
    public void PixivUgoiraPlannerParsesMetaRejectsZipSlipAndBuildsFfconcatManifest()
    {
        const string validMeta = """
        {
          "error": false,
          "body": {
            "originalSrc": "https://i.pximg.net/img-zip-ugoira/img/2026/12/25/12345_ugoira1920x1080.zip",
            "frames": [
              { "file": "000000.jpg", "delay": 80 },
              { "file": "000001.jpg", "delay": 120 }
            ]
          }
        }
        """;
        var meta = PixivUgoiraPlanner.ParseUgoiraMetaJson(validMeta);
        Assert.Contains("12345_ugoira1920x1080.zip", meta.ZipUrl);
        Assert.Equal(2, meta.Frames.Count);

        var manifest = PixivUgoiraPlanner.BuildFfconcatManifest(meta.Frames);
        Assert.Contains("ffconcat version 1.0", manifest);
        Assert.Contains("file '000000.jpg'", manifest);
        Assert.Contains("duration 0.08", manifest);
        Assert.Contains("duration 0.12", manifest);
        // Final frame repeated once per FFmpeg concat spec
        Assert.Equal(2, manifest.Split("file '000001.jpg'").Length - 1);

        var ffArgs = PixivUgoiraPlanner.BuildMp4EncodeArguments("frames.ffconcat", "out.mp4");
        Assert.Contains("concat", ffArgs);
        Assert.Contains("-fps_mode", ffArgs);
        Assert.Contains("vfr", ffArgs);
        Assert.Contains("yuv420p", ffArgs);
        Assert.Contains("+faststart", ffArgs);

        const string evilZipSlip = """
        { "body": { "originalSrc": "https://i.pximg.net/a.zip", "frames": [ { "file": "../evil.jpg", "delay": 50 } ] } }
        """;
        Assert.Throws<InvalidDataException>(() => PixivUgoiraPlanner.ParseUgoiraMetaJson(evilZipSlip));

        // Backward-compatible ParsePixivAjaxJson: default still rejects ugoira, allowUgoira=true parses cover
        const string ugoiraIllust = """
        { "error": false, "body": { "illustType": 2, "title": "Anim", "userName": "PixAuthor", "urls": { "original": "https://i.pximg.net/cover.jpg" } } }
        """;
        Assert.Equal(2, MultiPlatformPayloadParser.DetectPixivIllustType(ugoiraIllust));
        Assert.Throws<InvalidOperationException>(() => MultiPlatformPayloadParser.ParsePixivAjaxJson("99", ugoiraIllust, ""));
        var allowed = MultiPlatformPayloadParser.ParsePixivAjaxJson("99", ugoiraIllust, "", allowUgoira: true);
        Assert.Single(allowed.Pages);
        Assert.Equal("https://i.pximg.net/cover.jpg", allowed.Pages[0].ImageUrl);
    }

    [Fact]
    public void XiaoPangUriProtocolValidatesRoundTripAndBlocksUnsafeSchemes()
    {
        var launch = XiaoPangUriProtocol.BuildLaunchUri("https://www.youtube.com/watch?v=abc&t=10s");
        Assert.True(XiaoPangUriProtocol.TryParseLaunchUri(launch, out var parsed, out var err));
        Assert.Null(err);
        Assert.Equal("https://www.youtube.com/watch?v=abc&t=10s", parsed);

        Assert.False(XiaoPangUriProtocol.TryParseLaunchUri("xiaopang://parse?url=javascript:alert(1)", out _, out _));
        Assert.False(XiaoPangUriProtocol.TryParseLaunchUri("xiaopang://parse?url=file:///C:/Windows/win.ini", out _, out _));
        Assert.False(XiaoPangUriProtocol.TryParseLaunchUri("xiaopang://parse?url=https://a.com/\r\nX:1", out _, out _));
        Assert.False(XiaoPangUriProtocol.TryParseLaunchUri("http://example.com/?url=https://a.com", out _, out _));

        var script = XiaoPangUriProtocol.BuildUserscript();
        Assert.Contains("// ==UserScript==", script);
        Assert.Contains("xiaopang://parse?url=", script);
    }

    [Fact]
    public void LanLinkReceiverLogicVerifiesTokensPayloadsAndBuildsSelfContainedHtml()
    {
        var token = LanLinkReceiverLogic.GeneratePairingToken();
        Assert.Equal(32, token.Length);
        Assert.True(LanLinkReceiverLogic.VerifyToken(token, token));
        Assert.False(LanLinkReceiverLogic.VerifyToken(token[..^1] + "z", token));
        Assert.False(LanLinkReceiverLogic.VerifyToken("", token));

        Assert.True(LanLinkReceiverLogic.TryExtractUrlFromPayload(
            """{"url":"分享链接 https://v.douyin.com/abc123/ 复制打开"}""",
            "application/json",
            out var u1,
            out _));
        Assert.Equal("https://v.douyin.com/abc123/", u1);

        Assert.True(LanLinkReceiverLogic.TryExtractUrlFromPayload(
            "url=https%3A%2F%2Fx.com%2Fu%2Fstatus%2F12345",
            "application/x-www-form-urlencoded",
            out var u2,
            out _));
        Assert.Equal("https://x.com/u/status/12345", u2);

        Assert.False(LanLinkReceiverLogic.TryExtractUrlFromPayload("""{"url":"javascript:alert(1)"}""", "application/json", out _, out _));

        var html = LanLinkReceiverLogic.BuildMobilePushPageHtml(token);
        Assert.Contains(token, html);
        Assert.Contains("/api/send", html);
        Assert.DoesNotContain("<script src=", html, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task TransientHttpRetryRetriesTransportErrorsOnceAndNeverRetriesStatusOrCancel()
    {
        int calls = 0;
        var ok = await TransientHttpRetry.ExecuteIdempotentAsync(ct =>
        {
            calls++;
            if (calls == 1)
            {
                throw new HttpRequestException("The SSL connection could not be established.");
            }
            return Task.FromResult("ok");
        }, delayMs: 0);
        Assert.Equal("ok", ok);
        Assert.Equal(2, calls);

        int statusCalls = 0;
        await Assert.ThrowsAsync<HttpRequestException>(() => TransientHttpRetry.ExecuteIdempotentAsync<string>(ct =>
        {
            statusCalls++;
            throw new HttpRequestException("Forbidden", null, HttpStatusCode.Forbidden);
        }, delayMs: 0));
        Assert.Equal(1, statusCalls);

        using var cts = new CancellationTokenSource();
        cts.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            TransientHttpRetry.ExecuteIdempotentAsync(_ => Task.FromResult("never"), cts.Token, delayMs: 0));
    }

    [Fact]
    public void MiniQrCodeGeneratorEncodesVersions1To5AndEnforcesBounds()
    {
        var v1 = MiniQrCodeGenerator.Encode("HELLO");
        Assert.Equal(21, v1.GetLength(0));
        Assert.Equal(21, v1.GetLength(1));

        var v2 = MiniQrCodeGenerator.Encode("http://192.168.1.5:18766/");
        Assert.Equal(25, v2.GetLength(0));

        var v3 = MiniQrCodeGenerator.Encode("http://192.168.1.5:18766/?token=0123456789abcdef");
        Assert.Equal(29, v3.GetLength(0));

        var v4 = MiniQrCodeGenerator.Encode("http://192.168.123.123:18766/?token=0123456789abcdef0123456789abcdef");
        Assert.Equal(33, v4.GetLength(0));

        var v5 = MiniQrCodeGenerator.Encode(new string('A', 95));
        Assert.Equal(37, v5.GetLength(0));

        // Top-left, top-right, bottom-left 7x7 finder corners & dark module check on v4
        int n = v4.GetLength(0);
        Assert.True(v4[0, 0] && v4[0, 6] && v4[6, 0] && v4[6, 6] && v4[3, 3]);
        Assert.True(v4[0, n - 7] && v4[0, n - 1] && v4[3, n - 4]);
        Assert.True(v4[n - 7, 0] && v4[n - 1, 0] && v4[n - 4, 3]);
        Assert.True(v4[n - 8, 8]); // fixed dark module (4*V + 9, 8)

        Assert.Throws<ArgumentException>(() => MiniQrCodeGenerator.Encode(""));
        Assert.Throws<ArgumentOutOfRangeException>(() => MiniQrCodeGenerator.Encode(new string('X', MiniQrCodeGenerator.MaxUtf8Bytes + 1)));
    }

    [Fact]
    public void QueueLiveProgressPillAndClipRangeBandHelpersFormatAccurately()
    {
        Assert.Equal("64%", DownloadQueueLogic.ExtractLiveProgressHint("[download]  64.2% of 12.40MiB at 3.20MiB/s ETA 00:02"));
        Assert.Equal("2/5", DownloadQueueLogic.ExtractLiveProgressHint("正在保存第 2/5 页…"));
        Assert.Null(DownloadQueueLogic.ExtractLiveProgressHint("排队等待下载…"));

        Assert.Equal(
            "↓ 下载 1/3 · 64%",
            DownloadQueueLogic.FormatTopPillLabelWithProgress(activeCount: 3, batchCompleted: 0, batchTotal: 3, historyCount: 10, failedCount: 0, activeStatusText: "[download] 64.2% of 10MiB"));
        Assert.Equal(
            "↓ 下载中 · 2/5",
            DownloadQueueLogic.FormatTopPillLabelWithProgress(activeCount: 1, batchCompleted: 0, batchTotal: 1, historyCount: 10, failedCount: 0, activeStatusText: "正在保存第 2/5 页…"));
        Assert.Equal(
            "↓ 记录 10",
            DownloadQueueLogic.FormatTopPillLabelWithProgress(activeCount: 0, batchCompleted: 0, batchTotal: 0, historyCount: 10, failedCount: 0, activeStatusText: null));

        var band = XiaoPang.Core.YtDlp.ClipRangeParser.TryComputeNormalizedBand("00:10", "00:30", 100.0);
        Assert.NotNull(band);
        Assert.Equal(0.10, band!.StartFraction, 3);
        Assert.Equal(0.20, band.WidthFraction, 3);
        Assert.Equal("00:10–00:30", band.Label);
        Assert.Null(XiaoPang.Core.YtDlp.ClipRangeParser.TryComputeNormalizedBand("", "", 100.0));
        Assert.Null(XiaoPang.Core.YtDlp.ClipRangeParser.TryComputeNormalizedBand("00:30", "00:10", 100.0));

        Assert.Equal("导出片段 GIF（00:10–00:30）", XiaoPang.Core.YtDlp.ClipRangeParser.FormatExportGifButtonLabel("10", "30"));
        Assert.Equal("导出片段 GIF（00:05–末尾）", XiaoPang.Core.YtDlp.ClipRangeParser.FormatExportGifButtonLabel("5", ""));
        Assert.Equal("另存为 GIF（当前片段）", XiaoPang.Core.YtDlp.ClipRangeParser.FormatExportGifButtonLabel("", ""));
    }

    [Fact]
    public void NetworkSplitPolicyGuardsPublicUrlsPlatformHostsAndCookieDomains()
    {
        Assert.True(NetworkSplitPolicy.IsSafeHttpUrl("https://example.com/a.jpg"));
        Assert.False(NetworkSplitPolicy.IsSafeHttpUrl(@"C:\Windows\win.ini"));
        Assert.False(NetworkSplitPolicy.IsSafeHttpUrl(@"\\attacker\share\a.mp4"));
        Assert.False(NetworkSplitPolicy.IsSafeHttpUrl("file:///C:/Windows/win.ini"));

        Assert.True(NetworkSplitPolicy.IsPublicHttpUrl("https://v.douyin.com/abc/"));
        Assert.False(NetworkSplitPolicy.IsPublicHttpUrl("http://127.0.0.1:8080/admin"));
        Assert.False(NetworkSplitPolicy.IsPublicHttpUrl("http://localhost:18766/"));
        Assert.False(NetworkSplitPolicy.IsPublicHttpUrl("http://192.168.1.1/"));
        Assert.False(NetworkSplitPolicy.IsPublicHttpUrl("http://169.254.169.254/latest/meta-data/"));
        Assert.False(NetworkSplitPolicy.IsPublicHttpUrl("http://[::1]/"));
        Assert.False(NetworkSplitPolicy.IsPublicHttpUrl("http://[::ffff:127.0.0.1]/"));
        Assert.False(NetworkSplitPolicy.IsPublicHttpUrl("https://user:pass@example.com/a"));
        Assert.False(NetworkSplitPolicy.IsPublicHttpUrl("http://intranet/secret"));

        Assert.True(NetworkSplitPolicy.IsPrivateOrLoopbackAddress(IPAddress.Loopback));
        Assert.True(NetworkSplitPolicy.IsPrivateOrLoopbackAddress(IPAddress.Parse("192.168.0.100")));
        Assert.True(NetworkSplitPolicy.IsPrivateOrLoopbackAddress(IPAddress.Parse("10.0.0.5")));
        Assert.True(NetworkSplitPolicy.IsPrivateOrLoopbackAddress(IPAddress.Parse("::ffff:192.168.1.2")));
        Assert.False(NetworkSplitPolicy.IsPrivateOrLoopbackAddress(IPAddress.Parse("8.8.8.8")));

        Assert.True(NetworkSplitPolicy.MatchesCookieDomain(".douyin.com", ".douyin.com"));
        Assert.True(NetworkSplitPolicy.MatchesCookieDomain("www.douyin.com", ".douyin.com"));
        Assert.True(NetworkSplitPolicy.MatchesCookieDomain("douyin.com", ".douyin.com"));
        Assert.False(NetworkSplitPolicy.MatchesCookieDomain("evil-douyin.com", ".douyin.com"));
        Assert.False(NetworkSplitPolicy.MatchesCookieDomain("douyin.com.evil.com", ".douyin.com"));

        Assert.True(NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Xiaohongshu, new Uri("https://www.xiaohongshu.com/explore/123"), requireHttps: true, forCookie: true));
        Assert.False(NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Xiaohongshu, new Uri("http://www.xiaohongshu.com/explore/123"), requireHttps: true, forCookie: true));
        Assert.False(NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Xiaohongshu, new Uri("https://xhslink.com/a/b"), requireHttps: true, forCookie: true));
        Assert.True(NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Xiaohongshu, new Uri("http://xhslink.com/a/b"), requireHttps: false, forCookie: false));
        Assert.False(NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Xiaohongshu, new Uri("https://evil.com/explore/123"), requireHttps: false, forCookie: false));
        Assert.True(NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Kuaishou, new Uri("https://v.m.chenzhongtech.com/fw/photo/1"), requireHttps: true, forCookie: true));
        Assert.False(NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Kuaishou, new Uri("https://evil-kuaishou.com/fw/photo/1"), requireHttps: false, forCookie: false));
    }

    [Fact]
    public void ParsersDropLocalPathsAndUncUrlsAndEnforceReservedFileNames()
    {
        Assert.Equal(string.Empty, XStatusGalleryParser.UpgradePhotoToOrigUrl(@"C:\Windows\win.ini"));
        Assert.Equal(string.Empty, XStatusGalleryParser.UpgradePhotoToOrigUrl(@"\\attacker\share\leak.jpg"));

        const string hostileFx = """
        {
          "code": 200,
          "tweet": {
            "text": "Hostile",
            "author": { "name": "Bad" },
            "media": {
              "all": [
                { "type": "photo", "url": "C:\\Windows\\win.ini" },
                { "type": "video", "url": "\\\\attacker\\share\\ntlm.mp4", "thumbnail_url": "file:///etc/passwd" },
                { "type": "photo", "url": "https://pbs.twimg.com/media/GoodOne.jpg" }
              ]
            }
          }
        }
        """;
        var fx = XStatusGalleryParser.ParseFxTwitterJson("1234567890", hostileFx);
        Assert.Single(fx.Pages);
        Assert.Equal("https://pbs.twimg.com/media/GoodOne?format=jpg&name=orig", fx.Pages[0].ImageUrl);

        Assert.False(PixivUgoiraPlanner.IsSafeSingleSegmentName("C:evil.jpg"));
        Assert.False(PixivUgoiraPlanner.IsSafeSingleSegmentName("frame:ads.jpg"));
        Assert.False(PixivUgoiraPlanner.IsSafeSingleSegmentName("CON.jpg"));
        Assert.False(PixivUgoiraPlanner.IsSafeSingleSegmentName("nul.png"));
        Assert.False(PixivUgoiraPlanner.IsSafeSingleSegmentName("COM1.jpg"));
        Assert.False(PixivUgoiraPlanner.IsSafeSingleSegmentName("000000.jpg."));
        Assert.True(PixivUgoiraPlanner.IsSafeSingleSegmentName("000000.jpg"));

        const string untrustedZipMeta = """
        { "body": { "originalSrc": "https://evil.example.com/a.zip", "frames": [ { "file": "000000.jpg", "delay": 50 } ] } }
        """;
        Assert.Throws<InvalidDataException>(() => PixivUgoiraPlanner.ParseUgoiraMetaJson(untrustedZipMeta));

        Assert.Equal("CON_.txt", SaveArchivePolicy.SanitizePathSegment("CON.txt", "fallback"));
        Assert.Equal("nul_.mp4", SaveArchivePolicy.SanitizePathSegment("nul.mp4", "fallback"));
    }

    [Fact]
    public void UriProtocolLanPayloadAndYtDlpArgsHandleMalformedEscapesSsrfAndDashUrls()
    {
        Assert.False(XiaoPangUriProtocol.TryParseLaunchUri("xiaopang://parse?url=%ZZ", out _, out var err1));
        Assert.NotNull(err1);
        Assert.False(XiaoPangUriProtocol.TryParseLaunchUri("xiaopang://parse?url=http%3A%2F%2F127.0.0.1%3A8080%2F", out _, out _));
        Assert.False(XiaoPangUriProtocol.TryParseLaunchUri("xiaopang://parse?url=http%3A%2F%2F169.254.169.254%2Flatest", out _, out _));

        Assert.False(LanLinkReceiverLogic.TryExtractUrlFromPayload("url=%ZZ", "application/x-www-form-urlencoded", out _, out var err2));
        Assert.NotNull(err2);
        Assert.False(LanLinkReceiverLogic.TryExtractUrlFromPayload("""{"url":"http://127.0.0.1:18766/"}""", "application/json", out _, out _));
        Assert.False(LanLinkReceiverLogic.TryExtractUrlFromPayload("""{"url":"http://192.168.1.1/"}""", "application/json", out _, out _));

        var queryArgs = XiaoPang.Core.YtDlp.YtDlpArgumentBuilder.BuildQueryArguments("https://example.com/v", null);
        Assert.Equal("--", queryArgs[^2]);
        Assert.Equal("https://example.com/v", queryArgs[^1]);
    }
}
