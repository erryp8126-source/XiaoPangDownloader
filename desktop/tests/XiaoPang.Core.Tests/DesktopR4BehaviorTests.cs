using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.YtDlp;
using Xunit;

namespace XiaoPang.Core.Tests;

public class DesktopR4BehaviorTests : IDisposable
{
    private readonly string _tempRoot = Directory.CreateTempSubdirectory("xp_r4_test_").FullName;

    public void Dispose()
    {
        try { if (Directory.Exists(_tempRoot)) Directory.Delete(_tempRoot, recursive: true); } catch { }
    }

    // --- 1. 多视频列表元数据 & 缩略图按需限并发、代理一致、防串图 ---

    [Fact]
    public async Task VideoThumbnailLoader_RespectsMaxConcurrencyAndPreventsCrossSessionBleed()
    {
        int active = 0;
        int peak = 0;
        var gateLock = new object();

        using var loader = new VideoThumbnailLoader(async (uri, ct) =>
        {
            lock (gateLock)
            {
                active++;
                if (active > peak) peak = active;
            }
            try
            {
                await Task.Delay(60, ct);
                return Encoding.UTF8.GetBytes($"img:{uri.AbsolutePath}");
            }
            finally
            {
                lock (gateLock) active--;
            }
        }, generation: 7, maxConcurrency: 2);

        var tasks = Enumerable.Range(1, 6)
            .Select(i => loader.LoadBytesAsync($"https://example.test/thumb/{i}.jpg"))
            .ToArray();
        var results = await Task.WhenAll(tasks);

        Assert.True(peak <= 2, $"Peak concurrency exceeded limit: {peak}");
        Assert.Equal(6, results.Count(r => r != null && r.Length > 0));

        // 校验非法 URL / 带凭据 URL 均返回 null（失败占位）
        Assert.Null(await loader.LoadBytesAsync("file:///C:/secret.jpg"));
        Assert.Null(await loader.LoadBytesAsync("https://user:pass@example.test/thumb.jpg"));
        Assert.Null(await loader.LoadBytesAsync(""));

        // Dispose 后旧会话不可再产出图片（防切换串图）
        loader.Dispose();
        Assert.Null(await loader.LoadBytesAsync("https://example.test/thumb/late.jpg"));
    }

    [Fact]
    public async Task VideoThumbnailLoader_UsesConfiguredProxyConsistently()
    {
        using var proxy = new TcpListener(IPAddress.Loopback, 0);
        proxy.Start();
        var proxyUrl = $"http://127.0.0.1:{((IPEndPoint)proxy.LocalEndpoint).Port}";

        using var loader = new VideoThumbnailLoader(proxyUrl, generation: 1, maxConcurrency: 2);
        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(8));

        var loadTask = loader.LoadBytesAsync("http://example.invalid/poster.jpg", cts.Token);
        using var peer = await proxy.AcceptTcpClientAsync(cts.Token);
        using var stream = peer.GetStream();
        using var reader = new StreamReader(stream, Encoding.ASCII);

        var requestLine = await reader.ReadLineAsync(cts.Token);
        Assert.Equal("GET http://example.invalid/poster.jpg HTTP/1.1", requestLine);
        while (!string.IsNullOrEmpty(await reader.ReadLineAsync(cts.Token))) { }

        var payload = new byte[] { 0xFF, 0xD8, 0xFF, 0xD9 };
        var header = $"HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: {payload.Length}\r\nConnection: close\r\n\r\n";
        await stream.WriteAsync(Encoding.ASCII.GetBytes(header), cts.Token);
        await stream.WriteAsync(payload, cts.Token);

        var bytes = await loadTask;
        Assert.Equal(payload, bytes);
    }

    [Fact]
    public void VideoClipMetaSummary_OmitsUnknownDurationAndSizeWithoutFabrication()
    {
        var optKnown = new YtDlpFormatOption("137+140", "", "1920x1080", 1080, 30, "mp4", "avc1 + mp4a", 25_165_824, false, true);
        var optUnknownSize = new YtDlpFormatOption("22", "", "1280x720", 720, 30, "mp4", "avc1 + mp4a", null, false, false);

        var knownInfo = new YtDlpVideoInfo("v1", "标题一", "UP", 125, "", "https://e.test/1", [optKnown]);
        Assert.Equal("02:05 · 1080p · MP4 · 约 24 MB", VideoDownloadActionPlanner.FormatClipMetaSummary(knownInfo, optKnown));

        var unknownInfo = new YtDlpVideoInfo("v2", "标题二", "UP", null, "", "https://e.test/2", [optUnknownSize]);
        var summaryUnknown = VideoDownloadActionPlanner.FormatClipMetaSummary(unknownInfo, optUnknownSize);
        Assert.Equal("720p · MP4", summaryUnknown);
        Assert.DoesNotContain("未知", summaryUnknown);
        Assert.DoesNotContain("00:00", summaryUnknown);
        Assert.DoesNotContain("MB", summaryUnknown);

        // 切换格式后文案联动更新
        Assert.Equal("1080p · MP4 · 约 24 MB", VideoDownloadActionPlanner.FormatClipMetaSummary(unknownInfo, optKnown));
    }

    // --- 2. 主次按钮消歧与防漏下 ---

    [Fact]
    public void VideoDownloadActionPlanner_UncheckedDownloadsCurrentAndCheckedPromotesBatchToPrimary()
    {
        var fmtA = new YtDlpFormatOption("0", "1080p · MP4", "1920x1080", 1080, 30, "mp4", "avc1", 10_000_000, false, false);
        var fmtB = new YtDlpFormatOption("0", "720p · MP4", "1280x720", 720, 30, "mp4", "avc1", 5_000_000, false, false);

        // 初始：观看第一项，未勾选任何项 -> 主按钮下载当前，无次要按钮
        var noneChecked = new[]
        {
            new VideoClipDescriptor("c1", "一", 1, IsMarked: false, IsActive: true, fmtA, fmtA),
            new VideoClipDescriptor("c2", "二", 2, IsMarked: false, IsActive: false, fmtB, fmtB)
        };
        var p0 = VideoDownloadActionPlanner.Resolve(noneChecked, isBusy: false);
        Assert.Equal(VideoPrimaryActionKind.DownloadCurrent, p0.PrimaryKind);
        Assert.Equal("下载当前视频", p0.PrimaryLabel);
        Assert.False(p0.ShowSecondary);
        Assert.True(p0.CanSelectAll);
        Assert.False(p0.CanClearSelection);

        // 观看第一项，仅勾选第二项 -> 主按钮变为“下载已选 1 项”，次要按钮为“仅下载当前视频”
        var onlySecondChecked = new[]
        {
            new VideoClipDescriptor("c1", "一", 1, IsMarked: false, IsActive: true, fmtA, fmtA),
            new VideoClipDescriptor("c2", "二", 2, IsMarked: true, IsActive: false, fmtB, fmtB)
        };
        var p1 = VideoDownloadActionPlanner.Resolve(onlySecondChecked, isBusy: false);
        Assert.Equal(VideoPrimaryActionKind.DownloadSelected, p1.PrimaryKind);
        Assert.Equal("下载已选 1 项", p1.PrimaryLabel);
        Assert.True(p1.ShowSecondary);
        Assert.Equal("仅下载当前视频", p1.SecondaryLabel);
        Assert.True(p1.SecondaryEnabled);

        // 批量校验必须只返回第二项（绝不下第一项）
        var batch = VideoDownloadActionPlanner.ValidateBatch(onlySecondChecked, hasFfmpeg: true);
        Assert.True(batch.IsValid);
        Assert.Equal("c2", Assert.Single(batch.Targets).Id);

        // 全选后计数一致，CanSelectAll=false, CanClearSelection=true
        var allChecked = new[]
        {
            new VideoClipDescriptor("c1", "一", 1, IsMarked: true, IsActive: false, fmtA, fmtA),
            new VideoClipDescriptor("c2", "二", 2, IsMarked: true, IsActive: true, fmtB, fmtB)
        };
        var p2 = VideoDownloadActionPlanner.Resolve(allChecked, isBusy: false);
        Assert.Equal("下载已选 2 项", p2.PrimaryLabel);
        Assert.False(p2.CanSelectAll);
        Assert.True(p2.CanClearSelection);
    }

    [Fact]
    public void VideoDownloadActionPlanner_PreventsSilentPartialDropWhenCheckedClipLacksValidFormat()
    {
        var fmt = new YtDlpFormatOption("0", "1080p · MP4", "1920x1080", 1080, 30, "mp4", "avc1", 10_000_000, false, false);
        var clips = new[]
        {
            new VideoClipDescriptor("c1", "正常视频", 1, IsMarked: true, IsActive: true, fmt, fmt),
            new VideoClipDescriptor("c2", "缺失格式视频", 2, IsMarked: true, IsActive: false, Choice: null, Recommended: null)
        };

        var validation = VideoDownloadActionPlanner.ValidateBatch(clips, hasFfmpeg: true);
        Assert.False(validation.IsValid);
        Assert.Empty(validation.Targets);
        Assert.Equal("c2", Assert.Single(validation.MissingFormatClips).Id);
        Assert.Contains("缺失格式视频", validation.ErrorMessage);
    }

    // --- 3. 清晰度简洁展示与技术详情分离 ---

    [Fact]
    public void YtDlpFormatParser_ProducesConciseLabelsAndRetainsTechnicalDetailsAndSemantics()
    {
        const string json = """
        {
          "id": "demo1",
          "title": "Demo",
          "duration": 180,
          "formats": [
            { "format_id": "137", "ext": "mp4", "vcodec": "avc1.640028", "acodec": "none", "height": 1080, "width": 1920, "fps": 30, "tbr": 2200, "filesize": 24117248, "resolution": "1920x1080" },
            { "format_id": "140", "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2", "tbr": 128, "filesize": 1048576, "resolution": "audio only" },
            { "format_id": "22", "ext": "mp4", "vcodec": "avc1.64001F", "acodec": "mp4a.40.2", "height": 720, "width": 1280, "fps": 30, "tbr": 1100, "resolution": "1280x720" }
          ]
        }
        """;

        var info = YtDlpFormatParser.ParseDumpJson(json);
        var hd = info.Formats.First(f => f.Height == 1080);
        var sd = info.Formats.First(f => f.Height == 720);
        var audio = info.Formats.First(f => f.IsAudioOnly);

        Assert.Equal("1080p · MP4 · 约 24 MB", hd.ConciseLabel);
        Assert.Equal(hd.ConciseLabel, hd.DisplayLabel);
        Assert.DoesNotContain("#137", hd.ConciseLabel);
        Assert.DoesNotContain("avc1", hd.ConciseLabel);
        Assert.DoesNotContain("混流", hd.ConciseLabel);
        Assert.Contains("137+140", hd.TechnicalDetails);
        Assert.Contains("avc1", hd.TechnicalDetails);
        Assert.Contains("混流", hd.TechnicalDetails);
        Assert.Equal("137+140", hd.FormatSelector);
        Assert.True(hd.NeedsFfmpegMerge);

        Assert.Equal("720p · MP4", sd.ConciseLabel);
        Assert.False(sd.NeedsFfmpegMerge);
        Assert.Equal("仅音频 · M4A · 约 1 MB", audio.ConciseLabel);
        Assert.Equal(hd, YtDlpRecommendationPicker.SelectRecommendedFormat(info.Formats, hasFfmpeg: true));
        Assert.Equal(sd, YtDlpRecommendationPicker.SelectRecommendedFormat(info.Formats, hasFfmpeg: false));
    }

    // --- 4. GIF / 动图视频识别与默认循环策略 ---

    [Fact]
    public void YtDlpFormatParser_IdentifiesAnimatedGifWithoutFalsePositives()
    {
        var twitterGif = YtDlpFormatParser.ParseDumpJson("""
            {
              "id": "tw1", "title": "cute cat", "webpage_url": "https://x.com/user/status/1",
              "formats": [{"format_id": "0", "url": "https://video.twimg.com/tweet_video/abc.mp4", "ext": "mp4", "vcodec": "avc1", "acodec": "none", "height": 360}]
            }
            """);
        Assert.True(twitterGif.IsLoopingAnimation);
        Assert.True(PreviewLoopPolicy.DefaultLoopEnabled(twitterGif));
        Assert.NotNull(twitterGif.Preview);
        Assert.Null(twitterGif.AudioTrack);

        var explicitGif = YtDlpFormatParser.ParseDumpJson("""
            {
              "id": "g1", "title": "reaction", "media_type": "animated_gif",
              "formats": [{"format_id": "mp4", "url": "https://cdn.example.org/clip.mp4", "ext": "mp4", "vcodec": "avc1", "acodec": "none", "height": 480}]
            }
            """);
        Assert.True(explicitGif.IsLoopingAnimation);
        Assert.True(PreviewLoopPolicy.DefaultLoopEnabled(explicitGif));

        // 标题含 GIF 字样的普通教学视频不应误判为自动循环动图
        var normalVideo = YtDlpFormatParser.ParseDumpJson("""
            {
              "id": "yt1", "title": "How to make a GIF in 5 minutes", "webpage_url": "https://example.org/watch?v=1",
              "formats": [{"format_id": "22", "url": "https://cdn.example.org/video.mp4", "ext": "mp4", "vcodec": "avc1", "acodec": "aac", "height": 720}]
            }
            """);
        Assert.False(normalVideo.IsLoopingAnimation);
        Assert.False(PreviewLoopPolicy.DefaultLoopEnabled(normalVideo));
    }

    // --- 5. DownloadFeedback 分类、可点击下一步与直连不给代理 ---

    [Fact]
    public void DownloadFeedback_AdviseProvidesActionableNextStepsAndNeverSuggestsProxyForDirectTasks()
    {
        // 代理开启遇到代理错误 -> 检查代理 + 安全详情
        var proxyAdvice = DownloadFeedback.Advise(
            new InvalidOperationException("无法连接代理端口 127.0.0.1:7897?token=SECRET"),
            new DownloadFeedbackContext(UsesProxy: true, CanRetry: true, CanReparse: true));
        Assert.Equal(DownloadErrorCategory.ProxyError, proxyAdvice.Category);
        Assert.Equal(DownloadFailureActionKind.CheckProxy, proxyAdvice.PrimaryAction);
        Assert.Equal("检查代理", proxyAdvice.PrimaryActionLabel);
        Assert.True(proxyAdvice.ShowDetailsAction);
        Assert.DoesNotContain("SECRET", proxyAdvice.SafeDetail);

        // 直连任务即使异常文案包含 proxy 字样，也绝不给“检查代理”
        var directAdvice = DownloadFeedback.Advise(
            new InvalidOperationException("proxy connect failed"),
            new DownloadFeedbackContext(UsesProxy: false, CanRetry: true, CanReparse: true));
        Assert.NotEqual(DownloadFailureActionKind.CheckProxy, directAdvice.PrimaryAction);
        Assert.Equal(DownloadFailureActionKind.Retry, directAdvice.PrimaryAction);
        Assert.DoesNotContain("代理", directAdvice.Message);

        // 403 链接过期 -> 重新解析 + 脱敏详情
        var expiredAdvice = DownloadFeedback.Advise(
            new InvalidOperationException("HTTP 403 Forbidden https://cdn.example.org/v.mp4?x-signature=TOPSECRET"),
            new DownloadFeedbackContext(UsesProxy: false, CanRetry: true, CanReparse: true));
        Assert.Equal(DownloadFailureActionKind.Reparse, expiredAdvice.PrimaryAction);
        Assert.Equal("重新解析", expiredAdvice.PrimaryActionLabel);
        Assert.DoesNotContain("TOPSECRET", expiredAdvice.SafeDetail);

        // 缺少 FFmpeg -> 检查工具
        var ffmpegAdvice = DownloadFeedback.Advise(
            new FileNotFoundException("缺少 ffmpeg.exe"),
            new DownloadFeedbackContext(UsesProxy: true, CanRetry: true, CanReparse: true));
        Assert.Equal(DownloadFailureActionKind.OpenSettings, ffmpegAdvice.PrimaryAction);

        // 写入被拒 -> 更换目录
        var permAdvice = DownloadFeedback.Advise(
            new UnauthorizedAccessException("Access is denied"),
            new DownloadFeedbackContext(UsesProxy: false, CanRetry: true, CanReparse: true));
        Assert.Equal(DownloadFailureActionKind.ChangeSaveDirectory, permAdvice.PrimaryAction);
    }

    // --- 6. 长分轨按需分段加载、跨 60 秒跳转、有界缓存与清理 ---

    [Fact]
    public void PreviewSegmentPlanner_MapsTimelineAndEnforcesBoundedCacheAndDegradationBoundary()
    {
        var splitLong = new YtDlpVideoInfo("long", "Long", "UP", 180, "", "https://e.test/v", [])
        {
            Preview = new PreviewSource(new Uri("https://e.test/v.mp4"), new Dictionary<string, string>()),
            AudioTrack = new PreviewSource(new Uri("https://e.test/a.m4a"), new Dictionary<string, string>())
        };
        Assert.True(PreviewSegmentPlanner.ShouldUseSegmentedSplitPreview(splitLong, hasFfmpeg: true));
        Assert.False(PreviewSegmentPlanner.ShouldUseSegmentedSplitPreview(splitLong, hasFfmpeg: false));

        // 未知总时长明确降级（不启分段全轴模式）
        var splitUnknownDur = splitLong with { DurationSeconds = null };
        Assert.False(PreviewSegmentPlanner.ShouldUseSegmentedSplitPreview(splitUnknownDur, hasFfmpeg: true));

        // 180s 按 25s 分 8 段；跳到 95s -> 第 3 段（75..100s）偏移 20s
        Assert.Equal(8, PreviewSegmentPlanner.GetSegmentCount(180, 25));
        var (idx, offset) = PreviewSegmentPlanner.MapTimestamp(95, 180, 25);
        Assert.Equal(3, idx);
        Assert.Equal(20, offset, precision: 3);

        // 有界缓存淘汰离锚点最远的段，绝不淘汰受保护段
        var cached = new Dictionary<int, long>
        {
            [0] = 30_000_000,
            [1] = 30_000_000,
            [3] = 30_000_000,
            [4] = 30_000_000,
            [5] = 30_000_000
        };
        var evictions = PreviewSegmentPlanner.SelectEvictions(
            cached,
            new HashSet<int> { 4, 5 },
            anchorIndex: 5,
            maxSegments: 3,
            maxTotalBytes: 100_000_000);
        Assert.Contains(0, evictions);
        Assert.Contains(1, evictions);
        Assert.DoesNotContain(4, evictions);
        Assert.DoesNotContain(5, evictions);
    }

    [Fact]
    public async Task SegmentedPreviewSession_RealFfmpegMuxesSegmentZeroSeeksPast60sEvictsAndCleansUp()
    {
        var ffmpegPath = FindLocalFfmpeg();
        if (ffmpegPath is null) return; // 环境无本地 ffmpeg 时跳过，不伪造通过

        var mediaDir = Path.Combine(_tempRoot, "media");
        Directory.CreateDirectory(mediaDir);
        var videoOnly = Path.Combine(mediaDir, "video_90s.mp4");
        var audioOnly = Path.Combine(mediaDir, "audio_90s.m4a");

        // 本地自制 90 秒静音测试素材（极速生成）
        await RunProcessAsync(ffmpegPath,
            ["-nostdin", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x1e3a5f:s=160x120:r=10:d=90",
             "-c:v", "libx264", "-preset", "ultrafast", "-g", "10", "-pix_fmt", "yuv420p", "-movflags", "+faststart", videoOnly]);
        await RunProcessAsync(ffmpegPath,
            ["-nostdin", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo", "-t", "90",
             "-c:a", "aac", "-b:a", "48k", "-movflags", "+faststart", audioOnly]);

        using var server = new LocalRangeFileServer(new Dictionary<string, string>
        {
            ["/video.mp4"] = videoOnly,
            ["/audio.m4a"] = audioOnly
        });

        var previewTempRoot = Path.Combine(_tempRoot, "segcache");
        string sessionFolder;
        using (var session = new SegmentedPreviewSession(
            new PreviewSource(new Uri(server.BaseUri, "/video.mp4"), new Dictionary<string, string>()),
            new PreviewSource(new Uri(server.BaseUri, "/audio.m4a"), new Dictionary<string, string>()),
            proxy: null,
            totalDurationSeconds: 90,
            ffmpegPath: ffmpegPath,
            tempRoot: previewTempRoot,
            segmentSeconds: 20,
            maxCachedSegments: 2))
        {
            sessionFolder = session.TempFolder;
            var statusLog = new List<string>();

            // 1. 准备第 0 段（0-20s），尽早可播
            var seg0 = await session.PrepareSegmentAsync(0, statusLog.Add);
            Assert.Equal(0, seg0.Index);
            Assert.True(File.Exists(seg0.FilePath));
            Assert.True(seg0.SizeBytes > 1000);
            Assert.Contains(statusLog, s => s.Contains("第 1/5 段"));

            // 2. 跨过 60 秒直接跳转到 68 秒（第 3 段: 60-80s）
            var (targetIdx, localOffset) = PreviewSegmentPlanner.MapTimestamp(68, 90, 20);
            Assert.Equal(3, targetIdx);
            Assert.Equal(8, localOffset, precision: 3);

            session.SetActiveSegment(targetIdx);
            var seg3 = await session.PrepareSegmentAsync(targetIdx, statusLog.Add);
            Assert.Equal(3, seg3.Index);
            Assert.Equal(60, seg3.StartSeconds, precision: 3);
            Assert.True(File.Exists(seg3.FilePath));
            Assert.True(seg3.SizeBytes > 1000);

            // 3. 预取第 4 段（80-90s），触发有界缓存淘汰第 0 段
            var seg4 = await session.PrefetchSegmentAsync(4);
            Assert.NotNull(seg4);
            Assert.Equal(4, seg4!.Index);
            Assert.True(session.CachedSegmentCount <= 2);
            Assert.False(File.Exists(seg0.FilePath));
            Assert.True(File.Exists(seg3.FilePath));
            Assert.True(File.Exists(seg4.FilePath));
        }

        // 4. Dispose 后临时目录被彻底清理
        await SegmentedPreviewSession.CleanupFolderAsync(sessionFolder);
        Assert.False(Directory.Exists(sessionFolder));
    }

    private static string? FindLocalFfmpeg()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null)
        {
            var candidate = Path.Combine(dir.FullName, "tools", "ffmpeg.exe");
            if (File.Exists(candidate)) return candidate;
            var desktopCandidate = Path.Combine(dir.FullName, "desktop", "tools", "ffmpeg.exe");
            if (File.Exists(desktopCandidate)) return desktopCandidate;
            dir = dir.Parent;
        }
        return null;
    }

    private static async Task RunProcessAsync(string exe, string[] args)
    {
        var psi = new ProcessStartInfo { FileName = exe, UseShellExecute = false, CreateNoWindow = true };
        foreach (var a in args) psi.ArgumentList.Add(a);
        using var proc = Process.Start(psi) ?? throw new IOException($"Cannot start {exe}");
        await proc.WaitForExitAsync();
        if (proc.ExitCode != 0) throw new InvalidOperationException($"{exe} exited with {proc.ExitCode}");
    }

    private sealed class LocalRangeFileServer : IDisposable
    {
        private readonly TcpListener _listener = new(IPAddress.Loopback, 0);
        private readonly CancellationTokenSource _cts = new();
        private readonly Dictionary<string, string> _files;

        public Uri BaseUri { get; }

        public LocalRangeFileServer(Dictionary<string, string> files)
        {
            _files = files;
            _listener.Start(16);
            BaseUri = new Uri($"http://127.0.0.1:{((IPEndPoint)_listener.LocalEndpoint).Port}");
            _ = AcceptLoopAsync(_cts.Token);
        }

        private async Task AcceptLoopAsync(CancellationToken ct)
        {
            try
            {
                while (!ct.IsCancellationRequested)
                {
                    var client = await _listener.AcceptTcpClientAsync(ct).ConfigureAwait(false);
                    _ = HandleClientAsync(client, ct);
                }
            }
            catch (Exception) { }
        }

        private async Task HandleClientAsync(TcpClient client, CancellationToken ct)
        {
            using var c = client;
            try
            {
                var stream = c.GetStream();
                var buf = new byte[8192];
                int len = 0, end;
                do
                {
                    int n = await stream.ReadAsync(buf.AsMemory(len), ct).ConfigureAwait(false);
                    if (n == 0) return;
                    len += n;
                    end = buf.AsSpan(0, len).IndexOf("\r\n\r\n"u8);
                } while (end < 0 && len < buf.Length);
                if (end < 0) return;

                var lines = Encoding.ASCII.GetString(buf, 0, end).Split("\r\n");
                var req = lines[0].Split(' ');
                if (req.Length < 2 || !_files.TryGetValue(req[1], out var path) || !File.Exists(path))
                {
                    await stream.WriteAsync("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"u8.ToArray(), ct);
                    return;
                }

                var total = new FileInfo(path).Length;
                long start = 0, stop = total - 1;
                bool partial = false;
                var rangeLine = lines.FirstOrDefault(l => l.StartsWith("Range:", StringComparison.OrdinalIgnoreCase));
                if (rangeLine is not null && rangeLine.Contains("bytes=", StringComparison.OrdinalIgnoreCase))
                {
                    var spec = rangeLine[(rangeLine.IndexOf("bytes=", StringComparison.OrdinalIgnoreCase) + 6)..].Trim();
                    var parts = spec.Split('-', 2);
                    if (long.TryParse(parts[0], out var s)) start = Math.Clamp(s, 0, total - 1);
                    if (parts.Length > 1 && long.TryParse(parts[1], out var e)) stop = Math.Clamp(e, start, total - 1);
                    partial = true;
                }

                long count = stop - start + 1;
                var sb = new StringBuilder();
                sb.Append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
                sb.Append("Content-Type: video/mp4\r\nAccept-Ranges: bytes\r\nConnection: close\r\n");
                if (partial) sb.Append($"Content-Range: bytes {start}-{stop}/{total}\r\n");
                sb.Append($"Content-Length: {count}\r\n\r\n");
                await stream.WriteAsync(Encoding.ASCII.GetBytes(sb.ToString()), ct).ConfigureAwait(false);

                if (req[0] != "HEAD")
                {
                    await using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read);
                    fs.Seek(start, SeekOrigin.Begin);
                    var copyBuf = new byte[65536];
                    long remaining = count;
                    while (remaining > 0)
                    {
                        int toRead = (int)Math.Min(copyBuf.Length, remaining);
                        int read = await fs.ReadAsync(copyBuf.AsMemory(0, toRead), ct).ConfigureAwait(false);
                        if (read <= 0) break;
                        await stream.WriteAsync(copyBuf.AsMemory(0, read), ct).ConfigureAwait(false);
                        remaining -= read;
                    }
                }
            }
            catch (Exception) { }
        }

        public void Dispose()
        {
            try { _cts.Cancel(); } catch { }
            try { _listener.Stop(); } catch { }
            _cts.Dispose();
        }
    }
}
