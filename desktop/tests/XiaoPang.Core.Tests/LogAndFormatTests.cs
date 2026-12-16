using XiaoPang.Core.Douyin;
using XiaoPang.Core.Logging;
using XiaoPang.Core.YtDlp;
using Xunit;

namespace XiaoPang.Core.Tests;

public class LogAndFormatTests
{
    [Fact]
    public void LogSanitizer_StripsQueryTokensAndCookies()
    {
        const string raw =
            "[DIRECT] GET https://p3-pc-sign.douyinpic.com/tos-cn-i-0813/abc~tplv.webp?x-expires=1799&x-signature=SECRET123 Cookie: ttwid=xyz; sessionid=abc msToken=tok";
        var sanitized = LogSanitizer.SanitizeLine(raw);

        Assert.DoesNotContain("x-signature", sanitized);
        Assert.DoesNotContain("SECRET123", sanitized);
        Assert.DoesNotContain("xyz", sanitized);
        Assert.DoesNotContain("sessionid=abc", sanitized);
        Assert.DoesNotContain("msToken=tok", sanitized);
        Assert.Contains("https://p3-pc-sign.douyinpic.com/tos-cn-i-0813/abc~tplv.webp?<redacted>", sanitized);

        const string redirectLine =
            "短链展开 HTTP 302 https://v.douyin.com/6LyZSlqHrC4/ -> https://www.iesdouyin.com/share/slides/7717228932101404785/?share_track_info={\"link_description_type\":\"\"}&utm_source=copy&ts=1796811251";
        var cleanRedirect = LogSanitizer.SanitizeLine(redirectLine);
        Assert.DoesNotContain("utm_source", cleanRedirect);
        Assert.DoesNotContain("link_description_type", cleanRedirect);
        Assert.EndsWith("https://www.iesdouyin.com/share/slides/7717228932101404785/?<redacted>", cleanRedirect);
    }

    [Fact]
    public void YtDlpFormatParser_ExtractsSelectableFormatsSorted()
    {
        const string sampleJson = """
        {
          "id": "jNQXAC9IVRw",
          "title": "Me at the zoo",
          "uploader": "jawed",
          "duration": 19,
          "formats": [
            { "format_id": "sb0", "ext": "mhtml", "vcodec": "none", "acodec": "none" },
            { "format_id": "18", "ext": "mp4", "vcodec": "avc1", "acodec": "mp4a", "height": 360, "width": 480, "fps": 15, "tbr": 300, "filesize": 790000, "resolution": "480x360" },
            { "format_id": "137", "ext": "mp4", "vcodec": "avc1", "acodec": "none", "height": 1080, "width": 1920, "fps": 30, "tbr": 2200, "filesize": 5000000, "resolution": "1920x1080" },
            { "format_id": "140", "ext": "m4a", "vcodec": "none", "acodec": "mp4a", "tbr": 128, "filesize": 320000, "resolution": "audio only" }
          ]
        }
        """;

        var info = YtDlpFormatParser.ParseDumpJson(sampleJson);
        Assert.Equal("jNQXAC9IVRw", info.Id);
        Assert.Equal(3, info.Formats.Count);
        Assert.Equal("137+140", info.Formats[0].FormatSelector);
        Assert.True(info.Formats[0].NeedsFfmpegMerge);
        Assert.Equal("18", info.Formats[1].FormatSelector);
        Assert.False(info.Formats[1].NeedsFfmpegMerge);
        Assert.True(info.Formats[2].IsAudioOnly);
        Assert.Equal("140", info.Formats[2].FormatSelector);
    }

    [Fact]
    public void YtDlpArgumentBuilder_AlwaysIncludesUtf8EncodingForQueryAndDownload()
    {
        var queryWithProxy = YtDlpArgumentBuilder.BuildQueryArguments("https://www.youtube.com/watch?v=jNQXAC9IVRw", "http://127.0.0.1:17897");
        Assert.Contains("--encoding", queryWithProxy);
        Assert.Contains("utf-8", queryWithProxy);
        Assert.Contains("--proxy", queryWithProxy);
        Assert.Contains("http://127.0.0.1:17897", queryWithProxy);

        var queryNoProxy = YtDlpArgumentBuilder.BuildQueryArguments("https://www.youtube.com/watch?v=jNQXAC9IVRw", null);
        Assert.Contains("--encoding", queryNoProxy);
        Assert.Contains("utf-8", queryNoProxy);
        Assert.Contains("--proxy", queryNoProxy);
        Assert.DoesNotContain("--no-proxy", queryNoProxy);

        var mergeFmt = new YtDlpFormatOption("230+140", "240p (MP4 混流)", "426x240", 240, 24, "mp4", "avc1+mp4a", 600000, false, true);
        var dlArgs = YtDlpArgumentBuilder.BuildDownloadArguments(
            "https://www.youtube.com/watch?v=jNQXAC9IVRw",
            mergeFmt,
            @"D:\Antigravity-Projects\解析\XiaoPangDesktop\_reverify_yt_cn\yt-dlp\%(title).80s [%(id)s].%(ext)s",
            "http://127.0.0.1:17897",
            @"D:\tools");
        Assert.Contains("--encoding", dlArgs);
        Assert.Contains("utf-8", dlArgs);
        Assert.Contains("--merge-output-format", dlArgs);
        Assert.Contains("mp4", dlArgs);
        Assert.Contains("after_move:XIAOPANG_FILE:%(filepath)s", dlArgs);
        Assert.Contains("--proxy", dlArgs);
    }

    [Fact]
    public void MotionPlaybackFormatter_FormatsPlayingPausedUnknownAndClampedBounds()
    {
        Assert.Equal("00:02.3 / 00:10.0 · 播放中", MotionPlaybackFormatter.FormatStatus(TimeSpan.FromSeconds(2.34), TimeSpan.FromSeconds(10.0), true));
        Assert.Equal("00:05.7 / 00:10.0 · 已暂停", MotionPlaybackFormatter.FormatStatus(TimeSpan.FromSeconds(5.7), TimeSpan.FromSeconds(10.0), false));
        Assert.Equal("00:00.0 / --:-- · 播放中", MotionPlaybackFormatter.FormatStatus(TimeSpan.FromSeconds(-1), null, true));
        Assert.Equal("00:10.0 / 00:10.0 · 已暂停", MotionPlaybackFormatter.FormatStatus(TimeSpan.FromSeconds(12), TimeSpan.FromSeconds(10.0), false));
    }
}
