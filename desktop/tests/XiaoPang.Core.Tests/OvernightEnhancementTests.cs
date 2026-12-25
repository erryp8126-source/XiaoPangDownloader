using System.Security.Cryptography;
using System.Text;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Platforms;
using XiaoPang.Core.YtDlp;
using Xunit;

namespace XiaoPang.Core.Tests;

public sealed class OvernightEnhancementTests
{
    [Fact]
    public void JsRuntimeInfoFormatsExpectedYtDlpArgument()
    {
        Assert.Equal("deno:C:\\tools\\deno.exe", new JsRuntimeInfo(JsRuntimeKind.Deno, "C:\\tools\\deno.exe").ToYtDlpArgument());
        Assert.Equal("node:C:\\Program Files\\nodejs\\node.exe", new JsRuntimeInfo(JsRuntimeKind.Node, "C:\\Program Files\\nodejs\\node.exe").ToYtDlpArgument());
        Assert.Equal("quickjs:C:\\tools\\qjs.exe", new JsRuntimeInfo(JsRuntimeKind.QuickJs, "C:\\tools\\qjs.exe").ToYtDlpArgument());
    }

    [Fact]
    public void UpdaterBuildsExpectedApiUrlsAndParsesChannels()
    {
        Assert.Equal(
            "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest",
            YtDlpUpdaterLogic.BuildReleaseApiUrl(YtDlpUpdateChannel.Stable));
        Assert.Equal(
            "https://api.github.com/repos/yt-dlp/yt-dlp-nightly-builds/releases/latest",
            YtDlpUpdaterLogic.BuildReleaseApiUrl(YtDlpUpdateChannel.Nightly));
        Assert.Equal(YtDlpUpdateChannel.Nightly, YtDlpUpdaterLogic.ParseChannel("nightly"));
        Assert.Equal(YtDlpUpdateChannel.Stable, YtDlpUpdaterLogic.ParseChannel("unknown"));
        Assert.Equal(YtDlpUpdateChannel.Stable, YtDlpUpdaterLogic.ParseChannel(null));
    }

    [Fact]
    public void UpdaterParsesValidReleaseJsonAndRejectsUntrustedOrIncompletePayloads()
    {
        const string validJson = """
        {
          "tag_name": "2026.12.20",
          "assets": [
            { "name": "yt-dlp.exe", "browser_download_url": "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.20/yt-dlp.exe" },
            { "name": "SHA2-256SUMS", "browser_download_url": "https://release-assets.githubusercontent.com/yt-dlp/SHA2-256SUMS" }
          ]
        }
        """;
        var asset = YtDlpUpdaterLogic.ParseReleaseJson(validJson);
        Assert.Equal("2026.12.20", asset.TagName);
        Assert.Contains("github.com", asset.DownloadUrl);
        Assert.Contains("release-assets.githubusercontent.com", asset.ChecksumsUrl);

        const string untrustedHostJson = """
        {
          "tag_name": "2026.12.20",
          "assets": [
            { "name": "yt-dlp.exe", "browser_download_url": "https://evil.example.com/yt-dlp.exe" },
            { "name": "SHA2-256SUMS", "browser_download_url": "https://github.com/yt-dlp/SHA2-256SUMS" }
          ]
        }
        """;
        Assert.Throws<InvalidDataException>(() => YtDlpUpdaterLogic.ParseReleaseJson(untrustedHostJson));

        const string missingSumsJson = """
        {
          "tag_name": "2026.12.20",
          "assets": [
            { "name": "yt-dlp.exe", "browser_download_url": "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.20/yt-dlp.exe" }
          ]
        }
        """;
        Assert.Throws<InvalidDataException>(() => YtDlpUpdaterLogic.ParseReleaseJson(missingSumsJson));
        Assert.False(YtDlpUpdaterLogic.IsTrustedReleaseUrl("https://user:pass@github.com/a/b"));
        Assert.False(YtDlpUpdaterLogic.IsTrustedReleaseUrl("http://github.com/a/b"));
    }

    [Fact]
    public void UpdaterParsesSha256SumsAndVerifiesHashInConstantTime()
    {
        var payload = Encoding.UTF8.GetBytes("xiaopang-test-binary");
        var hash = SHA256.HashData(payload);
        var hex = Convert.ToHexString(hash).ToLowerInvariant();

        var sumsPlain = $"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  yt-dlp\n{hex}  yt-dlp.exe\r\n";
        Assert.Equal(hex, YtDlpUpdaterLogic.ParseSha256Sums(sumsPlain));

        var sumsBinaryStar = $"{hex.ToUpperInvariant()} *yt-dlp.exe\n";
        Assert.Equal(hex, YtDlpUpdaterLogic.ParseSha256Sums(sumsBinaryStar));

        Assert.True(YtDlpUpdaterLogic.VerifySha256(hash, hex));
        Assert.False(YtDlpUpdaterLogic.VerifySha256(hash, hex[..^2] + "00"));
        Assert.False(YtDlpUpdaterLogic.VerifySha256(hash, "not-hex"));
        Assert.Throws<InvalidDataException>(() => YtDlpUpdaterLogic.ParseSha256Sums("abc  yt-dlp.exe"));
    }

    [Fact]
    public void UpdaterComparesVersionsAndPrioritizesUserDataBinary()
    {
        Assert.True(YtDlpUpdaterLogic.IsNewerVersion("2026.12.06", "2026.12.20"));
        Assert.True(YtDlpUpdaterLogic.IsNewerVersion("2026.12.06", "2026.12.06.233012"));
        Assert.True(YtDlpUpdaterLogic.IsNewerVersion(null, "2026.12.06"));
        Assert.False(YtDlpUpdaterLogic.IsNewerVersion("2026.12.20", "2026.12.20"));
        Assert.False(YtDlpUpdaterLogic.IsNewerVersion("2026.12.20", "2026.12.06"));

        var p1 = YtDlpUpdaterLogic.SelectPreferredToolPath(@"C:\data\tools\yt-dlp.exe", @"C:\app\tools\yt-dlp.exe", @"C:\path\yt-dlp.exe");
        Assert.Equal(@"C:\data\tools\yt-dlp.exe", p1.Path);
        Assert.True(p1.IsUserUpdated);

        var p2 = YtDlpUpdaterLogic.SelectPreferredToolPath(null, @"C:\app\tools\yt-dlp.exe", @"C:\path\yt-dlp.exe");
        Assert.Equal(@"C:\app\tools\yt-dlp.exe", p2.Path);
        Assert.False(p2.IsUserUpdated);

        var p3 = YtDlpUpdaterLogic.SelectPreferredToolPath("", "", @"C:\path\yt-dlp.exe");
        Assert.Equal(@"C:\path\yt-dlp.exe", p3.Path);
        Assert.False(p3.IsUserUpdated);
    }

    [Fact]
    public void YtDlpArgumentBuilderWiresJsRuntimeCookiesAndSectionsWhileStayingBackwardCompatible()
    {
        var defaultQuery = YtDlpArgumentBuilder.BuildQueryArguments("https://example.com/v", "http://127.0.0.1:7897");
        Assert.DoesNotContain("--js-runtimes", defaultQuery);
        Assert.DoesNotContain("--cookies", defaultQuery);

        var fullQuery = YtDlpArgumentBuilder.BuildQueryArguments(
            "https://www.youtube.com/watch?v=123",
            null,
            jsRuntimeArg: "deno:C:\\tools\\deno.exe",
            cookiesFilePath: "C:\\data\\cookies.txt");
        Assert.Contains("--js-runtimes", fullQuery);
        Assert.Contains("deno:C:\\tools\\deno.exe", fullQuery);
        Assert.Contains("--cookies", fullQuery);
        Assert.Contains("C:\\data\\cookies.txt", fullQuery);

        var directSingle = new YtDlpFormatOption(
            FormatSelector: "18",
            DisplayLabel: "360p MP4",
            Resolution: "640x360",
            Height: 360,
            Fps: 30,
            Extension: "mp4",
            CodecSummary: "h264/aac",
            ApproxSizeBytes: 1024,
            IsAudioOnly: false,
            NeedsFfmpegMerge: false);

        var sectionArgs = YtDlpArgumentBuilder.BuildDownloadArguments(
            "https://www.youtube.com/watch?v=123",
            directSingle,
            "out.%(ext)s",
            null,
            ffmpegDir: @"C:\tools",
            jsRuntimeArg: "node:C:\\node.exe",
            cookiesFilePath: @"C:\data\cookies.txt",
            downloadSectionArg: "*00:00:10-00:00:25");

        Assert.Contains("--ffmpeg-location", sectionArgs);
        Assert.Contains(@"C:\tools", sectionArgs);
        Assert.Contains("--download-sections", sectionArgs);
        Assert.Contains("*00:00:10-00:00:25", sectionArgs);
        Assert.Contains("--js-runtimes", sectionArgs);
        Assert.Contains("--cookies", sectionArgs);
        Assert.DoesNotContain("--merge-output-format", sectionArgs);
    }

    [Fact]
    public void GifExportPlannerClampsOptionsValidatesRangesAndHeaders()
    {
        var args = GifExportPlanner.BuildFfmpegArguments(
            @"C:\in\clip.mp4",
            @"C:\out\clip.gif",
            new GifExportOptions(Fps: 99, MaxWidth: 50, StartSeconds: 2.5, EndSeconds: 7.0));
        Assert.Contains("-ss", args);
        Assert.Contains("2.5", args);
        Assert.Contains("-t", args);
        Assert.Contains("4.5", args);
        var vf = args[args.ToList().IndexOf("-vf") + 1];
        Assert.Contains("fps=30", vf);
        Assert.Contains("scale='min(160,iw)'", vf);
        Assert.Contains("palettegen", vf);
        Assert.Contains("paletteuse", vf);

        Assert.Throws<ArgumentOutOfRangeException>(() =>
            GifExportPlanner.BuildFfmpegArguments("in.mp4", "out.gif", new GifExportOptions(StartSeconds: 5, EndSeconds: 5)));

        Assert.Equal("可爱小猫_p03.gif", GifExportPlanner.SuggestGifFileName("可爱小猫:*/?", pageIndex: 3));
        Assert.Equal("animation.gif", GifExportPlanner.SuggestGifFileName("   "));

        Assert.True(GifExportPlanner.HasValidGifHeader("GIF89a"u8));
        Assert.True(GifExportPlanner.HasValidGifHeader("GIF87a"u8));
        Assert.False(GifExportPlanner.HasValidGifHeader("PNG\r\n\0"u8));
        Assert.False(GifExportPlanner.HasValidGifHeader("GIF"u8));
    }

    [Fact]
    public void ClipRangeParserHandlesValidAndInvalidRangesAndCookiesFiles()
    {
        Assert.True(ClipRangeParser.TryParseRange("", "  ", out var emptySec, out _, out _, out var emptyErr));
        Assert.Null(emptySec);
        Assert.Null(emptyErr);

        Assert.True(ClipRangeParser.TryParseRange("12.5", "01:05", out var s1, out var st1, out var en1, out _));
        Assert.Equal("*00:00:12.5-00:01:05", s1);
        Assert.Equal(12.5, st1);
        Assert.Equal(65.0, en1);

        Assert.True(ClipRangeParser.TryParseRange("00:01:00", "", out var s2, out _, out _, out _));
        Assert.Equal("*00:01:00-inf", s2);

        Assert.True(ClipRangeParser.TryParseRange("", "30", out var s3, out _, out _, out _));
        Assert.Equal("*0-00:00:30", s3);

        Assert.False(ClipRangeParser.TryParseRange("01:60", "02:00", out _, out _, out _, out _));
        Assert.False(ClipRangeParser.TryParseRange("20", "10", out _, out _, out _, out _));
        Assert.False(ClipRangeParser.TryParseRange("-5", "10", out _, out _, out _, out _));

        var tempDir = Path.Combine(Path.GetTempPath(), $"xp_cookies_test_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        try
        {
            var validCookies = Path.Combine(tempDir, "valid.txt");
            File.WriteAllText(validCookies, "# Netscape HTTP Cookie File\n.example.com\tTRUE\t/\tTRUE\t1999999999\tsid\tdummy\n");
            Assert.True(ClipRangeParser.ValidateCookiesFile(validCookies, out var okErr));
            Assert.Null(okErr);

            var badCookies = Path.Combine(tempDir, "bad.txt");
            File.WriteAllText(badCookies, "just plain text secret_value=12345");
            Assert.False(ClipRangeParser.ValidateCookiesFile(badCookies, out var badErr));
            Assert.NotNull(badErr);
            Assert.DoesNotContain("secret_value", badErr);

            Assert.False(ClipRangeParser.ValidateCookiesFile(Path.Combine(tempDir, "missing.txt"), out _));
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public void BatchLinkExtractorDeduplicatesAndClassifiesMixedText()
    {
        const string text = """
        看这个抖音 https://v.douyin.com/abc123/】，还有小红书（https://xhslink.com/xyz789）；
        重复的 https://v.douyin.com/abc123/。
        推特 https://x.com/user/status/1234567890?s=20，油管 https://www.youtube.com/watch?v=dQw4w9WgXcQ.
        """;
        var links = BatchLinkExtractor.ExtractUniqueLinks(text);
        Assert.Equal(4, links.Count);
        Assert.Equal(GalleryPlatform.Douyin, links[0].Platform);
        Assert.Equal("https://v.douyin.com/abc123/", links[0].Url);
        Assert.Equal(GalleryPlatform.Xiaohongshu, links[1].Platform);
        Assert.Equal("https://xhslink.com/xyz789", links[1].Url);
        Assert.Null(links[2].Platform);
        Assert.Equal("https://x.com/user/status/1234567890?s=20", links[2].Url);
        Assert.Null(links[3].Platform);
        Assert.Equal("https://www.youtube.com/watch?v=dQw4w9WgXcQ", links[3].Url);
    }

    [Fact]
    public void DownloadFeedbackDetectsMissingJsRuntimeAndBotChallenge()
    {
        var jsAdvice = DownloadFeedback.Advise(
            new InvalidOperationException("WARNING: [youtube] No supported JavaScript runtime could be found."),
            new DownloadFeedbackContext(UsesProxy: true, CanRetry: false, CanReparse: true));
        Assert.Equal(DownloadErrorCategory.MissingJsRuntime, jsAdvice.Category);
        Assert.Equal(DownloadFailureActionKind.OpenSettings, jsAdvice.PrimaryAction);
        Assert.Equal("检查引擎", jsAdvice.PrimaryActionLabel);

        var botAdvice = DownloadFeedback.Advise(
            new InvalidOperationException("ERROR: Sign in to confirm you're not a bot"),
            new DownloadFeedbackContext(UsesProxy: true, CanRetry: false, CanReparse: true));
        Assert.Equal(DownloadErrorCategory.AuthRequired, botAdvice.Category);
    }
}
