using XiaoPang.Core.YtDlp;
using Xunit;

namespace XiaoPang.Core.Tests;

public class DirectVideoTests
{
    private const string Url = "http://127.0.0.1:41869/qa.mp4";
    // Reduced from yt-dlp 2026.12.06 --dump-single-json on the local MP4.
    private const string SingleMp4 = """
        {"direct":true,"id":"qa","title":"qa","formats":[
          {"format_id":"mp4","url":"http://127.0.0.1:41869/qa.mp4","ext":"mp4",
           "vcodec":null,"video_ext":"mp4","audio_ext":"none","protocol":"http","resolution":null}
        ]}
        """;

    [Theory]
    [InlineData(null, "")]
    [InlineData("", "")]
    [InlineData("  ", "")]
    [InlineData("http://127.0.0.1:7890", "http://127.0.0.1:7890")]
    [InlineData("socks5://127.0.0.1:1080", "socks5://127.0.0.1:1080")]
    public void QueryAndDownloadPassProxyValueAsOneArgument(string? proxy, string value)
    {
        var format = Assert.Single(YtDlpFormatParser.ParseDumpJson(SingleMp4).Formats);
        var query = YtDlpArgumentBuilder.BuildQueryArguments(Url, proxy);
        var download = YtDlpArgumentBuilder.BuildDownloadArguments(Url, format, "file.%(ext)s", proxy, null);
        foreach (var args in new[] { query, download })
        {
            Assert.DoesNotContain("--no-proxy", args);
            Assert.Single(args, arg => arg == "--proxy");
            Assert.Equal(value, args[args.ToList().IndexOf("--proxy") + 1]);
            Assert.Equal(Url, args.Last());
        }
        Assert.Equal("mp4", download[download.ToList().IndexOf("-f") + 1]);
        Assert.DoesNotContain("--merge-output-format", download);
    }

    [Fact]
    public void DirectFileWithoutCodecsIsSelectableWithoutFfmpeg()
    {
        var formats = YtDlpFormatParser.ParseDumpJson(SingleMp4).Formats;
        var original = Assert.Single(formats);
        Assert.Same(original, YtDlpRecommendationPicker.SelectRecommendedFormat(formats, false));
        Assert.False(original.NeedsFfmpegMerge);
        Assert.False(original.IsAudioOnly);
        Assert.Equal("原画质", original.Resolution);
        Assert.Contains("原画质 · MP4", YtDlpRecommendationPicker.FormatRecommendedTitle(original));
    }

    [Fact]
    public void DirectFileCanUseTopLevelMetadataWithoutInventingAudio()
    {
        var file = Assert.Single(YtDlpFormatParser.ParseDumpJson("""
            {"direct":true,"format_id":"http","url":"https://example.com/file?x=1",
             "ext":"mp4","height":720,"filesize":1234,"vcodec":"avc1","acodec":"none"}
            """).Formats);
        Assert.Equal("http", file.FormatSelector);
        Assert.Equal(720, file.Height);
        Assert.Equal(1234L, file.ApproxSizeBytes);
        Assert.False(file.NeedsFfmpegMerge);
    }

    [Theory]
    [InlineData("\"direct\":true", "\"direct\":false")]
    [InlineData("\"direct\":true", "\"direct\":true,\"has_drm\":true")]
    [InlineData("\"vcodec\":null", "\"has_drm\":true")]
    [InlineData("\"vcodec\":null", "\"vcodec\":\"none\"")]
    [InlineData("\"ext\":\"mp4\"", "\"ext\":\"mhtml\"")]
    [InlineData("\"protocol\":\"http\"", "\"protocol\":\"m3u8_native\"")]
    [InlineData(Url, "file:///video.mp4")]
    public void UnknownMetadataAloneDoesNotQualify(string from, string to)
    {
        Assert.Empty(YtDlpFormatParser.ParseDumpJson(SingleMp4.Replace(from, to)).Formats);
    }

    [Fact]
    public void AudioOnlyStaysAudioOnly()
    {
        var json = SingleMp4.Replace("\"vcodec\":null", "\"vcodec\":\"none\",\"acodec\":\"aac\"");
        Assert.True(Assert.Single(YtDlpFormatParser.ParseDumpJson(json).Formats).IsAudioOnly);
    }
}
