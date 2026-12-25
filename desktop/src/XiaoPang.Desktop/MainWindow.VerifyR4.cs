#if XIAOPANG_R4_VERIFY
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls.Primitives;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.YtDlp;

namespace XiaoPang.Desktop;

public partial class MainWindow
{
    private void ConfigureHeadlessVerifyIfRequested()
    {
        var args = Environment.GetCommandLineArgs();
        if (!args.Contains("--verify-r4", StringComparer.OrdinalIgnoreCase)) return;
        ShowActivated = false;
        ShowInTaskbar = false;
        WindowStyle = WindowStyle.None;
        WindowState = WindowState.Normal;
        Width = 960;
        Height = 640;
        Opacity = 0.01;
        Left = -32000;
        Top = -32000;
    }

    private async Task RunR4AutomatedVerificationAsync(string[] args)
    {
        string GetArg(string name, string fallback = "")
        {
            var idx = Array.FindIndex(args, a => a.Equals(name, StringComparison.OrdinalIgnoreCase));
            return (idx >= 0 && idx + 1 < args.Length) ? args[idx + 1] : fallback;
        }

        var workDir = GetArg("--r4-work", Path.Combine(Path.GetTempPath(), $"xp_r4_wpf_{Guid.NewGuid():N}"));
        var reportPath = GetArg("--report", Path.Combine(workDir, "r4-wpf-report.json"));
        Directory.CreateDirectory(workDir);
        var saveDirSelective = Path.Combine(workDir, "dl-selective");
        var saveDirAll = Path.Combine(workDir, "dl-all");
        Directory.CreateDirectory(saveDirSelective);
        Directory.CreateDirectory(saveDirAll);

        _saveRootDir = saveDirSelective;
        UpdateSaveDirLabels();
        YtProxyEnabledBox.IsChecked = false;

        var checks = new Dictionary<string, object?>();
        var failures = new List<string>();

        void Expect(bool condition, string name, string reason)
        {
            if (!condition) failures.Add($"{name}: {reason}");
        }

        try
        {
            var ffmpeg = _envStatus.FfmpegPath ?? throw new FileNotFoundException("ffmpeg.exe not found");
            var ytdlp = _envStatus.YtDlpPath ?? throw new FileNotFoundException("yt-dlp.exe not found");

            // 1. 生成本机静音测试素材（两个不同内容的短视频、1.2s GIF 动图、80s 分轨视频/音频、缩略图）
            var assetsDir = Path.Combine(workDir, "assets");
            Directory.CreateDirectory(assetsDir);
            var clip1File = Path.Combine(assetsDir, "clip1.mp4");
            var clip2File = Path.Combine(assetsDir, "clip2.mp4");
            var gifFile = Path.Combine(assetsDir, "anim_gif.mp4");
            var longVideo = Path.Combine(assetsDir, "long_v.mp4");
            var longAudio = Path.Combine(assetsDir, "long_a.m4a");
            var thumb1 = Path.Combine(assetsDir, "t1.png");

            await RunVerifyToolAsync(ffmpeg, ["-nostdin", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0xdd4422:s=160x120:r=10:d=2", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-movflags", "+faststart", clip1File]);
            await RunVerifyToolAsync(ffmpeg, ["-nostdin", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x2266cc:s=160x120:r=10:d=3", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-movflags", "+faststart", clip2File]);
            await RunVerifyToolAsync(ffmpeg, ["-nostdin", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x22aa66:s=160x120:r=10:d=1.2", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-movflags", "+faststart", gifFile]);
            await RunVerifyToolAsync(ffmpeg, ["-nostdin", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x334455:s=160x120:r=10:d=80", "-c:v", "libx264", "-preset", "ultrafast", "-g", "10", "-pix_fmt", "yuv420p", "-movflags", "+faststart", longVideo]);
            await RunVerifyToolAsync(ffmpeg, ["-nostdin", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo", "-t", "80", "-c:a", "aac", "-b:a", "48k", "-movflags", "+faststart", longAudio]);
            await RunVerifyToolAsync(ffmpeg, ["-nostdin", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x558877:s=120x68:d=0.1", "-frames:v", "1", thumb1]);

            var expectedHash1 = ComputeSha256(clip1File);
            var expectedHash2 = ComputeSha256(clip2File);

            using var server = new VerifyRangeServer(new Dictionary<string, string>
            {
                ["/clip1.mp4"] = clip1File,
                ["/clip2.mp4"] = clip2File,
                ["/tweet_video/gif.mp4"] = gifFile,
                ["/long_v.mp4"] = longVideo,
                ["/long_a.m4a"] = longAudio,
                ["/t1.png"] = thumb1
            });

            // 构造本机双视频同一播放列表（HTML5 双 <video> 与 RSS 双 <enclosure>）
            var playlistUrl = $"{server.BaseUri}playlist.html";
            var parsedFirst = await ExecuteYtDlpQueryAsync(playlistUrl);
            if (parsedFirst is null || _clips.Count != 2)
            {
                playlistUrl = $"{server.BaseUri}feed.xml";
                parsedFirst = await ExecuteYtDlpQueryAsync(playlistUrl);
            }

            await Task.Delay(350);

            // --- 检查 A1: 真实播放列表解析 -> 观看第一项仅勾第二项 -> 真正触发主按钮事件经过队列 ---
            var clipCount = _clips.Count;
            var sameSelector = clipCount == 2 && _clips[0].Choice?.FormatSelector == _clips[1].Choice?.FormatSelector;
            var sharedSelector = clipCount >= 1 ? _clips[0].Choice?.FormatSelector : null;
            var initialPrimary = YtDownloadButton.Content?.ToString();
            var initialSecondaryVis = SecondaryVideoDownloadButton.Visibility.ToString();

            Expect(clipCount == 2, "playlistParse", $"Expected 2 clips from local playlist, got {clipCount}");
            Expect(sameSelector, "sameFormatId", $"Expected identical format_id across both clips, got [{_clips.ElementAtOrDefault(0)?.Choice?.FormatSelector}, {_clips.ElementAtOrDefault(1)?.Choice?.FormatSelector}]");
            Expect(initialPrimary == "下载当前视频", "initialPrimary", $"Expected '下载当前视频', got '{initialPrimary}'");
            Expect(initialSecondaryVis == "Collapsed", "initialSecondaryVis", $"Expected Collapsed, got '{initialSecondaryVis}'");

            string? selectiveFile = null;
            string? selectiveHash = null;
            int selectiveQueueCount = 0;
            int? selectiveJobPlaylistIndex = null;
            string? selectiveJobState = null;

            if (clipCount == 2)
            {
                Clips.SelectedIndex = 0;
                _clips[1].Marked = true;
                var checkedPrimary = YtDownloadButton.Content?.ToString();
                var checkedSecondaryVis = SecondaryVideoDownloadButton.Visibility.ToString();
                var checkedSecondaryLabel = SecondaryVideoDownloadButton.Content?.ToString();

                Expect(_activeClip?.Info.Id == _clips[0].Info.Id, "activeClipStaysFirst", "Active clip changed unexpectedly when marking second clip");
                Expect(checkedPrimary == "下载已选 1 项", "checkedPrimary", $"Expected '下载已选 1 项', got '{checkedPrimary}'");
                Expect(checkedSecondaryVis == "Visible", "checkedSecondaryVis", $"Expected Visible, got '{checkedSecondaryVis}'");
                Expect(checkedSecondaryLabel == "仅下载当前视频", "checkedSecondaryLabel", $"Expected '仅下载当前视频', got '{checkedSecondaryLabel}'");

                // 真正触发主按钮实际 Click 事件 -> 经过真实下载队列执行
                YtDownloadButton.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent));
                await WaitForQueueIdleAsync(TimeSpan.FromSeconds(30));

                selectiveQueueCount = _queueJobs.Count;
                selectiveJobPlaylistIndex = _queueJobs.FirstOrDefault()?.Request.PlaylistIndex;
                selectiveJobState = _queueJobs.FirstOrDefault()?.State.ToString();

                var selectiveFiles = Directory.Exists(Path.Combine(saveDirSelective, "yt-dlp"))
                    ? Directory.GetFiles(Path.Combine(saveDirSelective, "yt-dlp"), "*.mp4")
                    : [];
                selectiveFile = selectiveFiles.FirstOrDefault();
                selectiveHash = selectiveFile != null ? ComputeSha256(selectiveFile) : null;

                Expect(selectiveQueueCount == 1, "selectiveQueueCount", $"Expected 1 queued job, got {selectiveQueueCount}");
                Expect(selectiveJobPlaylistIndex == 2, "selectivePlaylistIndex", $"Expected playlist index 2, got {selectiveJobPlaylistIndex}");
                Expect(selectiveJobState == nameof(DownloadTaskState.Succeeded), "selectiveJobSucceeded", $"Expected Succeeded, got {selectiveJobState}");
                Expect(selectiveFiles.Length == 1, "selectiveSingleOutputFile", $"Expected 1 output file, got {selectiveFiles.Length}");
                Expect(selectiveHash == expectedHash2, "selectiveOutputHashMatch2", $"Expected hash {expectedHash2}, got {selectiveHash}");

                checks["selectivePrimaryButtonQueue"] = new
                {
                    playlistUrl,
                    clipCount,
                    sharedSelector,
                    sameSelector,
                    initialPrimary,
                    initialSecondaryVis,
                    checkedPrimary,
                    checkedSecondaryVis,
                    checkedSecondaryLabel,
                    activeClipIndex = Clips.SelectedIndex,
                    selectiveQueueCount,
                    selectiveJobPlaylistIndex,
                    selectiveJobState,
                    outputFileCount = selectiveFiles.Length,
                    hashMatchesClip2 = selectiveHash == expectedHash2,
                    hashDiffersFromClip1 = selectiveHash != null && selectiveHash != expectedHash1
                };

                // --- 检查 A2: 隔离验证「全选」+ 真正触发主按钮事件 -> 双文件独立且哈希均匹配 ---
                _queueJobs.Clear();
                _historyEntries.Clear();
                _saveRootDir = saveDirAll;
                UpdateSaveDirLabels();

                AllClips.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent));
                var allCheckedPrimary = YtDownloadButton.Content?.ToString();
                Expect(allCheckedPrimary == "下载已选 2 项", "allCheckedPrimary", $"Expected '下载已选 2 项', got '{allCheckedPrimary}'");

                YtDownloadButton.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent));
                await WaitForQueueIdleAsync(TimeSpan.FromSeconds(45));

                var allQueueCount = _queueJobs.Count;
                var allSucceededCount = _queueJobs.Count(j => j.State == DownloadTaskState.Succeeded);
                var allFiles = Directory.Exists(Path.Combine(saveDirAll, "yt-dlp"))
                    ? Directory.GetFiles(Path.Combine(saveDirAll, "yt-dlp"), "*.mp4")
                    : [];
                var allHashes = allFiles.Select(ComputeSha256).ToHashSet(StringComparer.OrdinalIgnoreCase);

                Expect(allQueueCount == 2, "selectAllQueueCount", $"Expected 2 queued jobs, got {allQueueCount}");
                Expect(allSucceededCount == 2, "selectAllSucceededCount", $"Expected 2 succeeded jobs, got {allSucceededCount}");
                Expect(allFiles.Length == 2, "selectAllOutputFileCount", $"Expected 2 output files, got {allFiles.Length}");
                Expect(allHashes.Contains(expectedHash1) && allHashes.Contains(expectedHash2), "selectAllHashesMatchBoth",
                    $"Expected hashes [{expectedHash1}, {expectedHash2}], got [{string.Join(", ", allHashes)}]");

                checks["selectAllPrimaryButtonQueue"] = new
                {
                    allCheckedPrimary,
                    allQueueCount,
                    allSucceededCount,
                    outputFileCount = allFiles.Length,
                    hasClip1Hash = allHashes.Contains(expectedHash1),
                    hasClip2Hash = allHashes.Contains(expectedHash2)
                };
            }

            // --- 检查 B: GIF 实际播放观察自动回绕与关循环后停止 ---
            var gifInfo = YtDlpFormatParser.ParseDumpJson(JsonSerializer.Serialize(new
            {
                id = "gif1",
                title = "GIF 播放实测",
                duration = 1.2,
                formats = new[] { new { format_id = "0", url = $"{server.BaseUri}tweet_video/gif.mp4", ext = "mp4", vcodec = "avc1", acodec = "none", height = 120 } }
            }));
            var normalInfo = new YtDlpVideoInfo("norm1", "普通视频", "QA", 2, $"{server.BaseUri}t1.png", $"{server.BaseUri}clip1.mp4",
                [new YtDlpFormatOption("0", "120p · MP4", "160x120", 120, 10, "mp4", "avc1", new FileInfo(clip1File).Length, false, false)])
            {
                PlaylistIndex = 2,
                Preview = new PreviewSource(new Uri(server.BaseUri, "/clip1.mp4"), new Dictionary<string, string>())
            };

            LoadVideoClips([gifInfo, normalInfo]);
            await Task.Delay(250);
            var gifLoopDefault = _loopEnabled;
            var gifLoopLabelDefault = VideoLoopToggle.Content?.ToString();

            int gifMediaEndedCount = 0;
            RoutedEventHandler countGifEnded = (_, _) => gifMediaEndedCount++;
            VideoPlayer.MediaEnded += countGifEnded;
            double gifNaturalDuration = 0;
            double gifMaxPosFirstLoop = 0;
            double gifMinPosAfterWrap = double.MaxValue;
            double gifMaxPosSecondLoop = 0;
            bool gifObservedWrap = false;
            bool gifStoppedAfterLoopOff = false;
            int endedCountAtStop = 0;
            int endedCountAfterHold = 0;
            bool normalLoopAfterSwitch = true;

            try
            {
                StartPreview.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent));

                // 等待实际 MediaOpened 并观察第 1 轮播放 -> MediaEnded 自动回绕 -> 第 2 轮继续推进
                var sw = Stopwatch.StartNew();
                while (sw.Elapsed < TimeSpan.FromSeconds(8))
                {
                    await Task.Delay(80);
                    if (VideoPlayer.NaturalDuration.HasTimeSpan && gifNaturalDuration <= 0)
                        gifNaturalDuration = VideoPlayer.NaturalDuration.TimeSpan.TotalSeconds;

                    double pos = VideoPlayer.Position.TotalSeconds;
                    if (gifMediaEndedCount == 0)
                    {
                        if (pos > gifMaxPosFirstLoop) gifMaxPosFirstLoop = pos;
                    }
                    else
                    {
                        if (pos < gifMinPosAfterWrap) gifMinPosAfterWrap = pos;
                        if (pos > gifMaxPosSecondLoop) gifMaxPosSecondLoop = pos;
                        if (gifMaxPosFirstLoop > 0.25 && gifMaxPosSecondLoop > 0.25 && _playing && !_ended)
                        {
                            gifObservedWrap = true;
                            break;
                        }
                    }
                }

                // 关循环按钮 -> 等待播放自然结束并停止
                VideoLoopToggle.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent));
                var loopEnabledAfterToggleOff = _loopEnabled;
                var swStop = Stopwatch.StartNew();
                while (swStop.Elapsed < TimeSpan.FromSeconds(5) && !_ended)
                {
                    await Task.Delay(80);
                }

                endedCountAtStop = gifMediaEndedCount;
                var endedFlagAtStop = _ended;
                var playingFlagAtStop = _playing;
                var playGlyphAtStop = VideoPlay.Content?.ToString();

                // 额外静置 700ms，确认不再回绕或续播
                await Task.Delay(700);
                endedCountAfterHold = gifMediaEndedCount;
                gifStoppedAfterLoopOff = !loopEnabledAfterToggleOff
                    && endedFlagAtStop
                    && !playingFlagAtStop
                    && _ended
                    && !_playing
                    && playGlyphAtStop == "\uE72C"
                    && endedCountAfterHold == endedCountAtStop;

                // 切换到普通视频确认默认不循环
                Clips.SelectedIndex = 1;
                await Task.Delay(150);
                normalLoopAfterSwitch = _loopEnabled;

                Expect(gifInfo.IsLoopingAnimation && gifLoopDefault, "gifDetectedAndLoopDefault", "GIF not detected or loop not enabled by default");
                Expect(gifNaturalDuration > 0.5, "gifMediaOpened", $"GIF MediaElement did not open with valid duration ({gifNaturalDuration:0.###}s)");
                Expect(gifObservedWrap, "gifRealPlaybackAutoWrap", $"Did not observe real playback wrap (endedCount={gifMediaEndedCount}, maxFirst={gifMaxPosFirstLoop:0.###}, maxSecond={gifMaxPosSecondLoop:0.###})");
                Expect(gifStoppedAfterLoopOff, "gifStopsWhenLoopDisabled", $"GIF did not stop cleanly after disabling loop (ended={_ended}, playing={_playing}, endedAtStop={endedCountAtStop}, endedAfterHold={endedCountAfterHold})");
                Expect(!normalLoopAfterSwitch, "normalVideoLoopDefaultOff", "Normal video should default to loop off");

                checks["gifRealPlayback"] = new
                {
                    detectedAsGif = gifInfo.IsLoopingAnimation,
                    gifLoopDefault,
                    gifLoopLabelDefault,
                    gifNaturalDuration = Math.Round(gifNaturalDuration, 3),
                    gifMediaEndedCountBeforeStop = endedCountAtStop,
                    gifMaxPosFirstLoop = Math.Round(gifMaxPosFirstLoop, 3),
                    gifMinPosAfterWrap = gifMinPosAfterWrap == double.MaxValue ? -1 : Math.Round(gifMinPosAfterWrap, 3),
                    gifMaxPosSecondLoop = Math.Round(gifMaxPosSecondLoop, 3),
                    gifObservedWrap,
                    loopEnabledAfterToggleOff,
                    gifStoppedAfterLoopOff,
                    endedCountAtStop,
                    endedCountAfterHold,
                    normalLoopAfterSwitch
                };
            }
            finally
            {
                VideoPlayer.MediaEnded -= countGifEnded;
            }

            // --- 检查 C: 80s 长分轨实际播放 -> 跨 60 秒滑块跳转至 65s -> 校验实际播放位置推进 -> 取消清理 ---
            var longFmt = new YtDlpFormatOption("v+a", "120p · MP4", "160x120", 120, 10, "mp4", "avc1 + aac", 200_000, false, true);
            var longInfo = new YtDlpVideoInfo("long80", "80秒分轨实测", "QA", 80, "", $"{server.BaseUri}long", [longFmt])
            {
                Preview = new PreviewSource(new Uri(server.BaseUri, "/long_v.mp4"), new Dictionary<string, string>()),
                AudioTrack = new PreviewSource(new Uri(server.BaseUri, "/long_a.m4a"), new Dictionary<string, string>())
            };

            LoadVideoClips([longInfo]);
            StartPreview.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent));

            double seg0LocalPos = 0;
            var swSeg0 = Stopwatch.StartNew();
            while (swSeg0.Elapsed < TimeSpan.FromSeconds(15))
            {
                await Task.Delay(100);
                if (_currentSegment?.Index == 0 && !_opening && _playing && VideoPlayer.Position.TotalSeconds >= 0.25)
                {
                    seg0LocalPos = VideoPlayer.Position.TotalSeconds;
                    break;
                }
            }

            var segFolder = _segmentedSession?.TempFolder;
            var seekMax = VideoSeek.Maximum;

            // 通过真实 VideoSeek 滑块跳转到 65 秒（跨过 60 秒，落入第 2 段 50..75s，段内偏移 15s）
            VideoSeek.Value = 65.0;

            double postSeekLocalPos1 = 0;
            double postSeekTimelinePos1 = 0;
            var swJump = Stopwatch.StartNew();
            while (swJump.Elapsed < TimeSpan.FromSeconds(15))
            {
                await Task.Delay(100);
                if (_currentSegment?.Index == 2 && !_opening && !_isTransitioningSegment && _playing
                    && VideoPlayer.Position.TotalSeconds >= 13.5)
                {
                    postSeekLocalPos1 = VideoPlayer.Position.TotalSeconds;
                    postSeekTimelinePos1 = _currentSegment.StartSeconds + postSeekLocalPos1;
                    break;
                }
            }

            // 等待 700ms 确认真实播放位置继续向前推进
            await Task.Delay(700);
            double postSeekLocalPos2 = VideoPlayer.Position.TotalSeconds;
            double postSeekTimelinePos2 = (_currentSegment?.StartSeconds ?? 0) + postSeekLocalPos2;
            var clockAfterSeek = VideoClock.Text;
            var jumpedSegIndex = _currentSegment?.Index;
            var jumpedSegStart = _currentSegment?.StartSeconds;

            StopVideoPreview();
            if (!string.IsNullOrEmpty(segFolder))
                await SegmentedPreviewSession.CleanupFolderAsync(segFolder);
            var tempCleanedUp = !string.IsNullOrEmpty(segFolder) && !Directory.Exists(segFolder);

            Expect(seg0LocalPos >= 0.25, "seg0RealPlayback", $"Segment 0 did not advance playback position ({seg0LocalPos:0.###}s)");
            Expect(Math.Abs(seekMax - 80.0) < 0.5, "fullTimelineSeekMax", $"Expected VideoSeek.Maximum=80, got {seekMax}");
            Expect(jumpedSegIndex == 2 && jumpedSegStart == 50, "jumpedToSegment2", $"Expected seg 2 @ 50s, got seg {jumpedSegIndex} @ {jumpedSegStart}s");
            Expect(postSeekTimelinePos1 > 60.0, "actualPositionPast60s", $"Expected actual timeline position > 60s after seek, got {postSeekTimelinePos1:0.###}s (local {postSeekLocalPos1:0.###}s)");
            Expect(postSeekTimelinePos2 > postSeekTimelinePos1 + 0.15, "actualPlaybackAdvancesPast60s", $"Expected playback to advance past 60s ({postSeekTimelinePos1:0.###}s -> {postSeekTimelinePos2:0.###}s)");
            Expect(tempCleanedUp, "tempFolderCleaned", $"Temp folder was not removed: {segFolder}");

            checks["segmentedSplitTrackRealPlayback"] = new
            {
                seg0LocalPos = Math.Round(seg0LocalPos, 3),
                seekMax,
                jumpedSegIndex,
                jumpedSegStart,
                postSeekLocalPos1 = Math.Round(postSeekLocalPos1, 3),
                postSeekTimelinePos1 = Math.Round(postSeekTimelinePos1, 3),
                postSeekLocalPos2 = Math.Round(postSeekLocalPos2, 3),
                postSeekTimelinePos2 = Math.Round(postSeekTimelinePos2, 3),
                clockAfterSeek,
                tempCleanedUp
            };

            // --- 检查 D: 提示动作（直连不给代理、代理错误点击真打开设置、无误入队） ---
            int queueBeforeToast = _queueJobs.Count;
            ShowFailure(new InvalidOperationException("proxy connect failed token=SECRET"),
                new DownloadFeedbackContext(UsesProxy: false, CanRetry: true, CanReparse: true),
                onRetry: () => { });
            var directActionLabel = ToastActionButton.Content?.ToString();
            var directDetailVis = ToastDetailsButton.Visibility.ToString();

            ShowFailure(new InvalidOperationException("无法连接代理端口 127.0.0.1:7897"),
                new DownloadFeedbackContext(UsesProxy: true, CanRetry: true, CanReparse: true));
            var proxyActionLabel = ToastActionButton.Content?.ToString();
            ToastActionButton.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent));
            var settingsOpenedByProxyAction = SettingsOverlay.Visibility == Visibility.Visible;
            var noAccidentalEnqueue = _queueJobs.Count == queueBeforeToast;

            Expect(directActionLabel == "重试", "directNoProxyAction", $"Expected '重试', got '{directActionLabel}'");
            Expect(directDetailVis == "Visible", "directDetailButton", $"Expected Visible, got '{directDetailVis}'");
            Expect(proxyActionLabel == "检查代理", "proxyActionLabel", $"Expected '检查代理', got '{proxyActionLabel}'");
            Expect(settingsOpenedByProxyAction, "proxyActionOpensSettings", "Clicking '检查代理' did not open settings overlay");
            Expect(noAccidentalEnqueue, "noAccidentalEnqueue", "Toast actions accidentally enqueued a job");

            checks["feedbackActions"] = new
            {
                directActionLabel,
                directDetailVis,
                proxyActionLabel,
                settingsOpenedByProxyAction,
                noAccidentalEnqueue
            };

            bool ok = failures.Count == 0;
            await File.WriteAllTextAsync(reportPath, JsonSerializer.Serialize(new { ok, failures, checks }, new JsonSerializerOptions { WriteIndented = true }));
            Application.Current.Shutdown(ok ? 0 : 1);
        }
        catch (Exception ex)
        {
            failures.Add($"UnhandledException: {ex.Message}");
            await File.WriteAllTextAsync(reportPath, JsonSerializer.Serialize(new { ok = false, failures, error = ex.ToString(), checks }, new JsonSerializerOptions { WriteIndented = true }));
            Application.Current.Shutdown(1);
        }
    }

    private async Task WaitForQueueIdleAsync(TimeSpan timeout)
    {
        var sw = Stopwatch.StartNew();
        // 给 Dispatcher 启动队列循环一点时间
        await Task.Delay(100);
        while (sw.Elapsed < timeout)
        {
            if (!_isProcessingQueue && _pendingQueue.Count == 0
                && _queueJobs.All(j => j.State is DownloadTaskState.Succeeded or DownloadTaskState.Failed or DownloadTaskState.Suspended))
            {
                return;
            }
            await Task.Delay(120);
        }
    }

    private static string ComputeSha256(string path)
    {
        using var fs = File.OpenRead(path);
        return Convert.ToHexString(SHA256.HashData(fs)).ToLowerInvariant();
    }

    private static async Task RunVerifyToolAsync(string exe, string[] args)
    {
        var psi = new ProcessStartInfo { FileName = exe, UseShellExecute = false, CreateNoWindow = true };
        foreach (var a in args) psi.ArgumentList.Add(a);
        using var proc = Process.Start(psi) ?? throw new IOException($"Cannot start {exe}");
        await proc.WaitForExitAsync();
        if (proc.ExitCode != 0) throw new InvalidOperationException($"{exe} exited with {proc.ExitCode}");
    }

    private sealed class VerifyRangeServer : IDisposable
    {
        private readonly TcpListener _listener = new(IPAddress.Loopback, 0);
        private readonly CancellationTokenSource _cts = new();
        private readonly Dictionary<string, string> _files;
        public Uri BaseUri { get; }

        public VerifyRangeServer(Dictionary<string, string> files)
        {
            _files = files;
            _listener.Start(16);
            BaseUri = new Uri($"http://127.0.0.1:{((IPEndPoint)_listener.LocalEndpoint).Port}/");
            _ = AcceptLoopAsync(_cts.Token);
        }

        private async Task AcceptLoopAsync(CancellationToken ct)
        {
            try
            {
                while (!ct.IsCancellationRequested)
                {
                    var c = await _listener.AcceptTcpClientAsync(ct).ConfigureAwait(false);
                    _ = HandleAsync(c, ct);
                }
            }
            catch (Exception) { }
        }

        private async Task HandleAsync(TcpClient client, CancellationToken ct)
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
                if (req.Length < 2) return;

                if (req[1] == "/playlist.html")
                {
                    var html = $"""
                        <!doctype html>
                        <html><head><title>QA Dual Playlist</title></head><body>
                        <video poster="{BaseUri}t1.png" src="{BaseUri}clip1.mp4"></video>
                        <video poster="{BaseUri}missing.png" src="{BaseUri}clip2.mp4"></video>
                        </body></html>
                        """;
                    await WriteTextResponseAsync(stream, "text/html; charset=utf-8", html, req[0] == "HEAD", ct);
                    return;
                }

                if (req[1] == "/feed.xml")
                {
                    var xml = $"""
                        <?xml version="1.0" encoding="UTF-8"?>
                        <rss version="2.0"><channel><title>QA Dual Playlist</title>
                        <item><title>第一条测试视频</title><guid>qa-clip-1</guid><enclosure url="{BaseUri}clip1.mp4" type="video/mp4" length="{new FileInfo(_files["/clip1.mp4"]).Length}"/></item>
                        <item><title>第二条测试视频</title><guid>qa-clip-2</guid><enclosure url="{BaseUri}clip2.mp4" type="video/mp4" length="{new FileInfo(_files["/clip2.mp4"]).Length}"/></item>
                        </channel></rss>
                        """;
                    await WriteTextResponseAsync(stream, "application/rss+xml; charset=utf-8", xml, req[0] == "HEAD", ct);
                    return;
                }

                if (!_files.TryGetValue(req[1], out var path) || !File.Exists(path))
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
                var mime = path.EndsWith(".png", StringComparison.OrdinalIgnoreCase) ? "image/png" : "video/mp4";
                var sb = new StringBuilder();
                sb.Append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
                sb.Append($"Content-Type: {mime}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n");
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

        private static async Task WriteTextResponseAsync(NetworkStream stream, string contentType, string body, bool headOnly, CancellationToken ct)
        {
            var bytes = Encoding.UTF8.GetBytes(body);
            var hdr = Encoding.ASCII.GetBytes($"HTTP/1.1 200 OK\r\nContent-Type: {contentType}\r\nContent-Length: {bytes.Length}\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(hdr, ct).ConfigureAwait(false);
            if (!headOnly) await stream.WriteAsync(bytes, ct).ConfigureAwait(false);
        }

        public void Dispose()
        {
            try { _cts.Cancel(); } catch { }
            try { _listener.Stop(); } catch { }
            _cts.Dispose();
        }
    }
}
#endif
