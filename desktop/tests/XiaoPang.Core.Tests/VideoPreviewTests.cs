using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.YtDlp;
using Xunit;

namespace XiaoPang.Core.Tests;

public class VideoPreviewTests
{
    private const string Post = """
        {"_type":"playlist","entries":[
          {"id":"post-1","title":"一","thumbnail":"https://example.org/a.jpg","format_id":"0",
           "formats":[{"format_id":"0","url":"https://example.org/one.mp4","ext":"mp4","vcodec":null}]},
          null,
          {"id":"post-3","title":"三","playlist_index":3,
           "formats":[{"format_id":"0","url":"https://example.org/three.mp4?sig=private","ext":"mp4"}]}
        ]}
        """;

    [Fact]
    public void MultipleClipsRetainOriginalIndicesAndIndependentSources()
    {
        var clips = YtDlpFormatParser.ParseVideos(Post);
        Assert.Equal(2, clips.Count);
        Assert.Equal(1, clips[0].PlaylistIndex);
        Assert.Equal(3, clips[1].PlaylistIndex);
        Assert.Equal("/three.mp4", clips[1].Preview!.Url.AbsolutePath);
        Assert.Equal("https://example.org/a.jpg", clips[0].ThumbnailUrl);
        Assert.DoesNotContain("sig=private", JsonSerializer.Serialize(clips[1]));
    }

    [Fact]
    public void SameSelectorInSamePostStaysDistinctInResumeAndArguments()
    {
        var clips = YtDlpFormatParser.ParseVideos(Post);
        PendingDownload Job(YtDlpVideoInfo clip) => new(clip.Title, "", "https://example.org/post",
            clip.Id, @"D:\save", null, [], clip.Formats.Single()) { PlaylistIndex = clip.PlaylistIndex };
        var a = Job(clips[0]);
        var b = JsonSerializer.Deserialize<PendingDownload>(JsonSerializer.Serialize(Job(clips[1])))!;
        Assert.NotEqual(a.SourceKey, b.SourceKey);
        Assert.Equal(3, b.PlaylistIndex);
        Assert.Equal(VideoIdentity.Source(a.Url), (a with { PlaylistIndex = null }).SourceKey);
        var args = YtDlpArgumentBuilder.BuildDownloadArguments(b.Url,b.Format!,"out",null,null,b.PlaylistIndex).ToList();
        Assert.Equal("3", args[args.IndexOf("--playlist-items") + 1]);
        Assert.Equal("0", args[args.IndexOf("-f") + 1]);
        Assert.DoesNotContain("--playlist-items", YtDlpArgumentBuilder.BuildDownloadArguments(a.Url,a.Format!,"out",null,null));
    }

    [Fact]
    public void SplitTracksUseSignedHttpSourcesFromSameResultWithoutLeakingThemToHistory()
    {
        var video = YtDlpFormatParser.ParseDumpJson("""
            {"formats":[
              {"format_id":"high","height":2160,"url":"https://e.test/4k","ext":"mp4","vcodec":"avc1","acodec":"none"},
              {"format_id":"mid","height":480,"url":"https://e.test/mid?sig=video","ext":"mp4","vcodec":"avc1","acodec":"none"},
              {"format_id":"audio","url":"https://e.test/music?sig=audio","ext":"m4a","vcodec":"none","acodec":"mp4a"}]}
            """);
        Assert.Equal("/mid", video.Preview!.Url.AbsolutePath);
        Assert.Equal("/music", video.AudioTrack!.Url.AbsolutePath);
        Assert.DoesNotContain("sig=", JsonSerializer.Serialize(video));
    }

    [Fact]
    public void PrefersProgressiveAvcAndDoesNotForwardSecrets()
    {
        var info = YtDlpFormatParser.ParseDumpJson("""
            {"http_headers":{"Cookie":"secret","Authorization":"secret","Referer":"https://example.org/"},
            "formats":[
              {"format_id":"high","height":1080,"url":"https://e.test/high","ext":"mp4","vcodec":"avc1","acodec":"none"},
              {"format_id":"play","height":720,"url":"https://e.test/play","ext":"mp4","vcodec":"avc1","acodec":"aac"},
              {"format_id":"music","url":"https://e.test/a","ext":"m4a","vcodec":"none","acodec":"aac"}]}
            """);
        Assert.Equal("/play", info.Preview!.Url.AbsolutePath);
        Assert.Single(info.Preview.Headers);
        Assert.Equal("https://example.org/", info.Preview.Headers["Referer"]);
        Assert.Equal(1080, YtDlpRecommendationPicker.SelectRecommendedFormat(info.Formats,true)!.Height);
    }

    [Theory]
    [InlineData("file:///C:/private.mp4","https",false)]
    [InlineData("https://example.org/drm.mp4","https",true)]
    [InlineData("https://example.org/live.m3u8","m3u8_native",false)]
    public void NoUnsafeOrUnsupportedPlayerSources(string url,string protocol,bool has_drm)
    {
        var json = JsonSerializer.Serialize(new { formats = new[] {
            new {format_id="0",url,protocol,has_drm,ext="mp4",vcodec="avc1",acodec="aac"} } });
        Assert.Null(YtDlpFormatParser.ParseDumpJson(json).Preview);
    }

    [Theory]
    [InlineData("http://example.org/list.m3u8", "mp4", "m3u8_native", false)]
    [InlineData("https://example.org/clip.webm", "webm", "https", true)]
    public void NonNativeFormatsUseTemporaryPlayback(string url, string ext, string protocol, bool direct)
    {
        var json = JsonSerializer.Serialize(new {direct, formats = new[] {new {format_id="0", url, ext, protocol}}});
        var info = YtDlpFormatParser.ParseDumpJson(json);
        Assert.Equal(ext, Assert.Single(info.Formats).Extension);
        Assert.Null(info.Preview);
    }

    [Fact]
    public async Task OnlyCurrentClipCanBeReadAndRangeGoesThroughChosenProxy()
    {
        using var proxy = new TcpListener(IPAddress.Loopback, 0);
        proxy.Start();
        var uri = new Uri("http://example.invalid/one.mp4");
        using var relay = new PreviewStream(new PreviewSource(uri, new Dictionary<string,string>()),
            $"http://127.0.0.1:{((IPEndPoint)proxy.LocalEndpoint).Port}");
        using var client = new HttpClient(new HttpClientHandler { UseProxy = false });
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(8));
        using var bad = await client.GetAsync(new Uri(relay.Address,"/wrong.mp4"),timeout.Token);
        Assert.Equal(HttpStatusCode.NotFound,bad.StatusCode);
        using var request = new HttpRequestMessage(HttpMethod.Get,relay.Address);
        request.Headers.Range = new(3,5);
        var result = client.SendAsync(request,timeout.Token);
        using var peer = await proxy.AcceptTcpClientAsync(timeout.Token);
        using var stream = peer.GetStream();
        using var reader = new StreamReader(stream);
        Assert.Equal("GET http://example.invalid/one.mp4 HTTP/1.1",await reader.ReadLineAsync(timeout.Token));
        var headers = new List<string>();
        while (await reader.ReadLineAsync(timeout.Token) is {Length:>0} h) headers.Add(h);
        Assert.Contains("Range: bytes=3-5",headers);
        await stream.WriteAsync(Encoding.ASCII.GetBytes(
            "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 3-5/10\r\nContent-Length: 3\r\n\r\nabc"),timeout.Token);
        using var response = await result;
        Assert.Equal(HttpStatusCode.PartialContent,response.StatusCode);
        Assert.Equal("bytes 3-5/10",response.Content.Headers.ContentRange!.ToString());
        Assert.Equal("abc",await response.Content.ReadAsStringAsync(timeout.Token));
    }
}
