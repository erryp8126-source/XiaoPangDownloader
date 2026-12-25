using System.Diagnostics;
using System.Globalization;

namespace XiaoPang.Core.YtDlp;

public sealed record PreviewSegmentSpec(
    int Index,
    double StartSeconds,
    double DurationSeconds);

public sealed record PreparedPreviewSegment(
    int Index,
    double StartSeconds,
    double DurationSeconds,
    string FilePath,
    long SizeBytes);

public static class PreviewSegmentPlanner
{
    public const double DefaultSegmentSeconds = 25.0;
    public const double ShortSplitMaxSeconds = 35.0;
    public const long MaxTotalCacheBytes = 160L * 1024 * 1024;
    public const long MaxSegmentBytes = 40L * 1024 * 1024;
    public const int MaxCachedSegments = 4;
    public static readonly TimeSpan SegmentTimeout = TimeSpan.FromSeconds(45);

    public static bool ShouldUseSegmentedSplitPreview(YtDlpVideoInfo info, bool hasFfmpeg) =>
        info.Preview is not null
        && info.AudioTrack is not null
        && hasFfmpeg
        && info.DurationSeconds is > ShortSplitMaxSeconds;

    public static int GetSegmentCount(double totalDurationSeconds, double segmentSeconds = DefaultSegmentSeconds)
    {
        if (totalDurationSeconds <= 0 || segmentSeconds <= 0) return 0;
        return Math.Max(1, (int)Math.Ceiling(totalDurationSeconds / segmentSeconds));
    }

    public static PreviewSegmentSpec GetSegment(int index, double totalDurationSeconds, double segmentSeconds = DefaultSegmentSeconds)
    {
        int count = GetSegmentCount(totalDurationSeconds, segmentSeconds);
        if (count == 0) throw new ArgumentOutOfRangeException(nameof(totalDurationSeconds));
        int clamped = Math.Clamp(index, 0, count - 1);
        double start = clamped * segmentSeconds;
        double dur = Math.Max(0.5, Math.Min(segmentSeconds, totalDurationSeconds - start));
        return new PreviewSegmentSpec(clamped, start, dur);
    }

    public static (int SegmentIndex, double OffsetSeconds) MapTimestamp(
        double timelineSeconds,
        double totalDurationSeconds,
        double segmentSeconds = DefaultSegmentSeconds)
    {
        if (totalDurationSeconds <= 0 || segmentSeconds <= 0) return (0, 0);
        double clamped = Math.Clamp(timelineSeconds, 0, Math.Max(0, totalDurationSeconds - 0.05));
        int count = GetSegmentCount(totalDurationSeconds, segmentSeconds);
        int idx = Math.Clamp((int)Math.Floor(clamped / segmentSeconds), 0, count - 1);
        double offset = Math.Max(0, clamped - idx * segmentSeconds);
        return (idx, offset);
    }

    public static IReadOnlyList<int> SelectEvictions(
        IReadOnlyDictionary<int, long> cachedSizes,
        IReadOnlySet<int> protectedIndices,
        int anchorIndex,
        int maxSegments = MaxCachedSegments,
        long maxTotalBytes = MaxTotalCacheBytes)
    {
        var evict = new List<int>();
        long totalBytes = cachedSizes.Values.Sum();
        int remainingCount = cachedSizes.Count;
        if (remainingCount <= maxSegments && totalBytes <= maxTotalBytes)
            return evict;

        var candidates = cachedSizes.Keys
            .Where(i => !protectedIndices.Contains(i))
            .OrderByDescending(i => Math.Abs(i - anchorIndex))
            .ThenBy(i => i)
            .ToList();

        foreach (var candidate in candidates)
        {
            if (remainingCount <= maxSegments && totalBytes <= maxTotalBytes)
                break;
            evict.Add(candidate);
            remainingCount--;
            totalBytes -= cachedSizes[candidate];
        }

        return evict;
    }

    public static string[] BuildFfmpegSegmentArgs(
        Uri videoUrl,
        Uri audioUrl,
        PreviewSegmentSpec segment,
        string outputPath,
        long maxSegmentBytes = MaxSegmentBytes)
    {
        var startStr = segment.StartSeconds.ToString("0.###", CultureInfo.InvariantCulture);
        var durStr = segment.DurationSeconds.ToString("0.###", CultureInfo.InvariantCulture);
        return
        [
            "-nostdin",
            "-loglevel", "error",
            "-y",
            "-protocol_whitelist", "http,tcp",
            "-f", "mov",
            "-ss", startStr,
            "-i", videoUrl.AbsoluteUri,
            "-protocol_whitelist", "http,tcp",
            "-f", "mov",
            "-ss", startStr,
            "-i", audioUrl.AbsoluteUri,
            "-map", "0:v:0",
            "-map", "1:a:0",
            "-c", "copy",
            "-t", durStr,
            "-avoid_negative_ts", "make_zero",
            "-movflags", "+faststart",
            "-fs", maxSegmentBytes.ToString(CultureInfo.InvariantCulture),
            outputPath
        ];
    }
}

/// <summary>
/// 长分轨视频按需分段预览会话：通过本地 PreviewStream 沿用同一代理，按需 FFmpeg 混流单段并有界缓存/清理。
/// </summary>
public sealed class SegmentedPreviewSession : IDisposable
{
    public delegate Task SegmentBuilder(
        Uri videoUrl,
        Uri audioUrl,
        PreviewSegmentSpec segment,
        string outputPath,
        long maxBytes,
        CancellationToken ct);

    private sealed class InFlightSegment(int index, CancellationTokenSource cts)
    {
        public int Index { get; } = index;
        public CancellationTokenSource Cts { get; } = cts;
        public bool HasPrefetchOwner { get; set; }
        public int ForegroundWaiters { get; set; }
        public bool IsPrefetchOnly => HasPrefetchOwner && ForegroundWaiters == 0;
        public Task<PreparedPreviewSegment> Task { get; set; } = null!;
    }

    private readonly object _gate = new();
    private readonly PreviewStream _videoStream;
    private readonly PreviewStream _audioStream;
    private readonly SegmentBuilder _builder;
    private readonly Dictionary<int, PreparedPreviewSegment> _cache = new();
    private readonly Dictionary<int, InFlightSegment> _inFlight = new();
    private readonly CancellationTokenSource _sessionCts = new();
    private readonly SemaphoreSlim _muxLock = new(1, 1);
    private int _activeSegmentIndex = -1;
    private bool _disposed;

    public double TotalDurationSeconds { get; }
    public double SegmentSeconds { get; }
    public int SegmentCount { get; }
    public int MaxCachedSegments { get; }
    public long MaxTotalCacheBytes { get; }
    public long MaxSegmentBytes { get; }
    public string TempFolder { get; }

    public SegmentedPreviewSession(
        PreviewSource videoSource,
        PreviewSource audioSource,
        string? proxy,
        double totalDurationSeconds,
        string ffmpegPath,
        string? tempRoot = null,
        double segmentSeconds = PreviewSegmentPlanner.DefaultSegmentSeconds,
        int maxCachedSegments = PreviewSegmentPlanner.MaxCachedSegments,
        long maxTotalCacheBytes = PreviewSegmentPlanner.MaxTotalCacheBytes,
        long maxSegmentBytes = PreviewSegmentPlanner.MaxSegmentBytes,
        SegmentBuilder? customBuilder = null)
    {
        if (totalDurationSeconds <= 0) throw new ArgumentOutOfRangeException(nameof(totalDurationSeconds));
        TotalDurationSeconds = totalDurationSeconds;
        SegmentSeconds = segmentSeconds;
        SegmentCount = PreviewSegmentPlanner.GetSegmentCount(totalDurationSeconds, segmentSeconds);
        MaxCachedSegments = Math.Max(2, maxCachedSegments);
        MaxTotalCacheBytes = maxTotalCacheBytes;
        MaxSegmentBytes = Math.Min(maxSegmentBytes, maxTotalCacheBytes);

        var root = string.IsNullOrWhiteSpace(tempRoot)
            ? Path.Combine(Path.GetTempPath(), "XiaoPangPreview")
            : tempRoot;
        TempFolder = Path.Combine(root, $"seg-{Guid.NewGuid():N}");
        Directory.CreateDirectory(TempFolder);

        _videoStream = new PreviewStream(videoSource, proxy);
        _audioStream = new PreviewStream(audioSource, proxy);
        _builder = customBuilder ?? ((v, a, spec, outPath, cap, ct) =>
            RunFfmpegAsync(ffmpegPath, v, a, spec, outPath, cap, ct));
    }

    public bool TryGetCachedSegment(int index, out PreparedPreviewSegment? segment)
    {
        lock (_gate)
        {
            if (_cache.TryGetValue(index, out var found) && File.Exists(found.FilePath))
            {
                segment = found;
                return true;
            }
            segment = null;
            return false;
        }
    }

    public bool IsSegmentInFlight(int index)
    {
        lock (_gate)
        {
            return _inFlight.TryGetValue(index, out var op) && !op.Cts.IsCancellationRequested;
        }
    }

    public int CachedSegmentCount
    {
        get { lock (_gate) return _cache.Count; }
    }

    public long CachedTotalBytes
    {
        get { lock (_gate) return _cache.Values.Sum(v => v.SizeBytes); }
    }

    public void SetActiveSegment(int index)
    {
        lock (_gate) _activeSegmentIndex = index;
    }

    public void CancelPrefetch()
    {
        List<CancellationTokenSource>? toCancel = null;
        lock (_gate)
        {
            foreach (var kv in _inFlight.ToArray())
            {
                var op = kv.Value;
                if (!op.HasPrefetchOwner) continue;
                op.HasPrefetchOwner = false;
                if (op.ForegroundWaiters == 0)
                {
                    if (_inFlight.TryGetValue(kv.Key, out var cur) && ReferenceEquals(cur, op))
                        _inFlight.Remove(kv.Key);
                    (toCancel ??= []).Add(op.Cts);
                }
            }
        }
        if (toCancel is not null)
        {
            foreach (var cts in toCancel) SafeCancel(cts);
        }
    }

    public Task<PreparedPreviewSegment> PrepareSegmentAsync(
        int segmentIndex,
        Action<string>? onStatus = null,
        CancellationToken externalCt = default,
        bool isPrefetch = false)
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        int clamped = Math.Clamp(segmentIndex, 0, SegmentCount - 1);
        if (TryGetCachedSegment(clamped, out var cached) && cached is not null)
        {
            return Task.FromResult(cached);
        }

        if (!isPrefetch) externalCt.ThrowIfCancellationRequested();

        InFlightSegment op;
        bool joinedExisting = false;
        List<CancellationTokenSource>? toCancel = null;

        lock (_gate)
        {
            ObjectDisposedException.ThrowIf(_disposed, this);
            if (_cache.TryGetValue(clamped, out cached) && File.Exists(cached.FilePath))
            {
                return Task.FromResult(cached);
            }

            // 仅取消其他段的纯预取任务；绝不取消同段进行中任务，也不打断前台任务。
            foreach (var kv in _inFlight.ToArray())
            {
                if (kv.Key == clamped) continue;
                var other = kv.Value;
                if (other.IsPrefetchOnly)
                {
                    other.HasPrefetchOwner = false;
                    if (_inFlight.TryGetValue(kv.Key, out var cur) && ReferenceEquals(cur, other))
                        _inFlight.Remove(kv.Key);
                    (toCancel ??= []).Add(other.Cts);
                }
            }

            if (_inFlight.TryGetValue(clamped, out var existing) && !existing.Cts.IsCancellationRequested)
            {
                if (isPrefetch) existing.HasPrefetchOwner = true;
                else existing.ForegroundWaiters++;
                op = existing;
                joinedExisting = true;
            }
            else
            {
                var cts = CancellationTokenSource.CreateLinkedTokenSource(_sessionCts.Token);
                cts.CancelAfter(PreviewSegmentPlanner.SegmentTimeout);
                op = new InFlightSegment(clamped, cts)
                {
                    HasPrefetchOwner = isPrefetch,
                    ForegroundWaiters = isPrefetch ? 0 : 1
                };
                _inFlight[clamped] = op;
                op.Task = Task.Run(() => BuildSegmentCoreAsync(op, onStatus));
            }
        }

        if (toCancel is not null)
        {
            foreach (var cts in toCancel) SafeCancel(cts);
        }

        if (joinedExisting && !isPrefetch && onStatus is not null)
        {
            var spec = PreviewSegmentPlanner.GetSegment(clamped, TotalDurationSeconds, SegmentSeconds);
            var startClock = VideoTimeFormatter.FormatClock(spec.StartSeconds);
            var endClock = VideoTimeFormatter.FormatClock(spec.StartSeconds + spec.DurationSeconds);
            onStatus($"正在准备第 {clamped + 1}/{SegmentCount} 段（{startClock} - {endClock}）…");
        }

        return isPrefetch ? op.Task : AwaitForegroundAsync(op, externalCt);
    }

    private async Task<PreparedPreviewSegment> AwaitForegroundAsync(InFlightSegment op, CancellationToken externalCt)
    {
        int released = 0;
        bool completed = false;

        void ReleaseWaiter(bool canceledByCaller)
        {
            if (Interlocked.Exchange(ref released, 1) != 0) return;
            CancellationTokenSource? toCancel = null;
            lock (_gate)
            {
                op.ForegroundWaiters = Math.Max(0, op.ForegroundWaiters - 1);
                if (canceledByCaller && op.ForegroundWaiters == 0 && !op.HasPrefetchOwner)
                {
                    if (_inFlight.TryGetValue(op.Index, out var cur) && ReferenceEquals(cur, op))
                        _inFlight.Remove(op.Index);
                    toCancel = op.Cts;
                }
            }
            if (toCancel is not null) SafeCancel(toCancel);
        }

        using var reg = externalCt.CanBeCanceled
            ? externalCt.Register(() => ReleaseWaiter(canceledByCaller: true))
            : default;
        try
        {
            var result = await op.Task.WaitAsync(externalCt).ConfigureAwait(false);
            completed = true;
            return result;
        }
        finally
        {
            ReleaseWaiter(canceledByCaller: !completed && externalCt.IsCancellationRequested);
        }
    }

    private async Task<PreparedPreviewSegment> BuildSegmentCoreAsync(InFlightSegment op, Action<string>? onStatus)
    {
        var ct = op.Cts.Token;
        bool lockHeld = false;
        try
        {
            await _muxLock.WaitAsync(ct).ConfigureAwait(false);
            lockHeld = true;

            if (TryGetCachedSegment(op.Index, out var cached) && cached is not null)
                return cached;

            var spec = PreviewSegmentPlanner.GetSegment(op.Index, TotalDurationSeconds, SegmentSeconds);
            var startClock = VideoTimeFormatter.FormatClock(spec.StartSeconds);
            var endClock = VideoTimeFormatter.FormatClock(spec.StartSeconds + spec.DurationSeconds);
            onStatus?.Invoke($"正在准备第 {op.Index + 1}/{SegmentCount} 段（{startClock} - {endClock}）…");

            var tempOut = Path.Combine(TempFolder, $"seg_{op.Index:0000}_{Guid.NewGuid():N}.mp4");
            var finalOut = Path.Combine(TempFolder, $"seg_{op.Index:0000}.mp4");
            try
            {
                await _builder(_videoStream.Address, _audioStream.Address, spec, tempOut, MaxSegmentBytes, ct)
                    .ConfigureAwait(false);
                ct.ThrowIfCancellationRequested();

                if (!File.Exists(tempOut))
                    throw new InvalidDataException("分段预览生成失败，仍可直接下载原视频。");
                var size = new FileInfo(tempOut).Length;
                if (size <= 0)
                    throw new InvalidDataException("分段预览内容为空，仍可直接下载原视频。");
                if (size > MaxSegmentBytes + 2 * 1024 * 1024)
                    throw new InvalidDataException("分段体积超出预览限制，请直接下载原视频。");

                File.Move(tempOut, finalOut, overwrite: true);
                var prepared = new PreparedPreviewSegment(op.Index, spec.StartSeconds, spec.DurationSeconds, finalOut, size);

                List<string>? filesToDelete = null;
                bool discarded = false;
                lock (_gate)
                {
                    if (_disposed || op.Cts.IsCancellationRequested)
                    {
                        discarded = true;
                    }
                    else
                    {
                        _cache[op.Index] = prepared;
                        filesToDelete = EvictLocked(anchorIndex: op.Index);
                    }
                }

                if (discarded)
                {
                    TryDeleteFile(finalOut);
                    ct.ThrowIfCancellationRequested();
                    throw new ObjectDisposedException(nameof(SegmentedPreviewSession));
                }

                if (filesToDelete is not null)
                {
                    foreach (var path in filesToDelete) TryDeleteFile(path);
                }

                return prepared;
            }
            catch
            {
                TryDeleteFile(tempOut);
                throw;
            }
        }
        finally
        {
            if (lockHeld)
            {
                try { _muxLock.Release(); } catch (ObjectDisposedException) { }
            }

            // 仅按引用相等清理自身槽位，防止旧取消/失败任务误清后续新任务状态。
            lock (_gate)
            {
                if (_inFlight.TryGetValue(op.Index, out var cur) && ReferenceEquals(cur, op))
                    _inFlight.Remove(op.Index);
            }

            try { op.Cts.Dispose(); } catch { }
        }
    }

    public Task<PreparedPreviewSegment?> PrefetchSegmentAsync(int segmentIndex, Action<string>? onStatus = null)
    {
        if (_disposed || segmentIndex < 0 || segmentIndex >= SegmentCount)
            return Task.FromResult<PreparedPreviewSegment?>(null);
        if (TryGetCachedSegment(segmentIndex, out var existing))
            return Task.FromResult(existing);

        lock (_gate)
        {
            if (_disposed) return Task.FromResult<PreparedPreviewSegment?>(null);
            // 若前台正在准备其他段，不抢占或排入过期预取。
            if (_inFlight.Values.Any(v => v.Index != segmentIndex && v.ForegroundWaiters > 0 && !v.Cts.IsCancellationRequested))
                return Task.FromResult<PreparedPreviewSegment?>(null);
        }

        return RunPrefetchAsync(segmentIndex, onStatus);
    }

    private async Task<PreparedPreviewSegment?> RunPrefetchAsync(
        int segmentIndex,
        Action<string>? onStatus)
    {
        try
        {
            return await PrepareSegmentAsync(segmentIndex, onStatus, CancellationToken.None, isPrefetch: true).ConfigureAwait(false);
        }
        catch (Exception)
        {
            return null;
        }
    }

    private static void SafeCancel(CancellationTokenSource cts)
    {
        try { cts.Cancel(); } catch (ObjectDisposedException) { }
    }

    private List<string> EvictLocked(int anchorIndex)
    {
        var protectedSet = new HashSet<int> { anchorIndex };
        if (_activeSegmentIndex >= 0) protectedSet.Add(_activeSegmentIndex);
        var sizes = _cache.ToDictionary(kv => kv.Key, kv => kv.Value.SizeBytes);
        var toEvict = PreviewSegmentPlanner.SelectEvictions(
            sizes, protectedSet, anchorIndex, MaxCachedSegments, MaxTotalCacheBytes);
        var paths = new List<string>(toEvict.Count);
        foreach (var idx in toEvict)
        {
            if (_cache.Remove(idx, out var removed))
                paths.Add(removed.FilePath);
        }
        return paths;
    }

    private static async Task RunFfmpegAsync(
        string ffmpegPath,
        Uri videoUrl,
        Uri audioUrl,
        PreviewSegmentSpec segment,
        string outputPath,
        long maxBytes,
        CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(ffmpegPath) || !File.Exists(ffmpegPath))
            throw new FileNotFoundException("缺少 FFmpeg，无法进行分轨分段预览。", ffmpegPath);

        var start = new ProcessStartInfo
        {
            FileName = ffmpegPath,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardError = true
        };
        foreach (var arg in PreviewSegmentPlanner.BuildFfmpegSegmentArgs(videoUrl, audioUrl, segment, outputPath, maxBytes))
            start.ArgumentList.Add(arg);

        using var process = Process.Start(start) ?? throw new IOException("无法启动 FFmpeg 预览进程。");
        var stderrTask = process.StandardError.ReadToEndAsync(ct);
        try
        {
            await process.WaitForExitAsync(ct).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            try
            {
                if (!process.HasExited) process.Kill(entireProcessTree: true);
            }
            catch { }
            try { await process.WaitForExitAsync().ConfigureAwait(false); } catch { }
            throw;
        }

        string err = string.Empty;
        try { err = await stderrTask.ConfigureAwait(false); } catch { }
        if (process.ExitCode != 0)
            throw new InvalidDataException(string.IsNullOrWhiteSpace(err)
                ? "该视频分段无法预览，仍可下载原文件。"
                : $"分段预览失败：{err.Trim().Split('\n').FirstOrDefault()}");
    }

    private static void TryDeleteFile(string path)
    {
        try { if (File.Exists(path)) File.Delete(path); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }

    public static async Task CleanupFolderAsync(string folder)
    {
        for (int attempt = 0; attempt < 8; attempt++)
        {
            try
            {
                if (!Directory.Exists(folder)) return;
                Directory.Delete(folder, recursive: true);
                return;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                await Task.Delay(250).ConfigureAwait(false);
            }
        }
    }

    public void Dispose()
    {
        List<CancellationTokenSource> activeCts;
        lock (_gate)
        {
            if (_disposed) return;
            _disposed = true;
            activeCts = _inFlight.Values.Select(v => v.Cts).ToList();
            _inFlight.Clear();
        }
        foreach (var cts in activeCts) SafeCancel(cts);
        try { _sessionCts.Cancel(); } catch { }
        _videoStream.Dispose();
        _audioStream.Dispose();
        _sessionCts.Dispose();
        _muxLock.Dispose();
        _ = CleanupFolderAsync(TempFolder);
    }
}
