using XiaoPang.Core.YtDlp;
using Xunit;

namespace XiaoPang.Core.Tests;

public class SegmentedPreviewPrefetchTests : IDisposable
{
    private readonly string _tempRoot = Directory.CreateTempSubdirectory("xp_r4_r2_prefetch_").FullName;

    public void Dispose()
    {
        try { if (Directory.Exists(_tempRoot)) Directory.Delete(_tempRoot, recursive: true); } catch { }
    }

    private SegmentedPreviewSession CreateSession(SegmentedPreviewSession.SegmentBuilder builder)
    {
        var dummySource = new PreviewSource(new Uri("http://127.0.0.1:1/dummy.mp4"), new Dictionary<string, string>());
        return new SegmentedPreviewSession(
            dummySource,
            dummySource,
            proxy: null,
            totalDurationSeconds: 120,
            ffmpegPath: "unused-with-custom-builder",
            tempRoot: _tempRoot,
            segmentSeconds: 20,
            maxCachedSegments: 4,
            customBuilder: builder);
    }

    [Fact]
    public async Task RepeatedSameSegmentPrefetch_SharesSingleInFlightBuildWithoutCancelling()
    {
        int buildStarts = 0;
        int buildCancels = 0;
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);

        using var session = CreateSession(async (_, _, spec, outPath, _, ct) =>
        {
            Interlocked.Increment(ref buildStarts);
            started.TrySetResult();
            try
            {
                await release.Task.WaitAsync(ct);
                await File.WriteAllBytesAsync(outPath, new byte[2048], ct);
            }
            catch (OperationCanceledException)
            {
                Interlocked.Increment(ref buildCancels);
                throw;
            }
        });

        var t1 = session.PrefetchSegmentAsync(1);
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));

        // 模拟 OnVideoTick 每 250ms 重复触发同段预取
        var t2 = session.PrefetchSegmentAsync(1);
        var t3 = session.PrefetchSegmentAsync(1);
        var t4 = session.PrefetchSegmentAsync(1);

        await Task.Delay(50);
        Assert.Equal(1, Volatile.Read(ref buildStarts));
        Assert.Equal(0, Volatile.Read(ref buildCancels));

        release.SetResult();
        var results = await Task.WhenAll(t1, t2, t3, t4).WaitAsync(TimeSpan.FromSeconds(5));

        Assert.All(results, r =>
        {
            Assert.NotNull(r);
            Assert.Equal(1, r!.Index);
            Assert.True(File.Exists(r.FilePath));
        });
        Assert.Equal(1, Volatile.Read(ref buildStarts));
        Assert.Equal(0, Volatile.Read(ref buildCancels));
    }

    [Fact]
    public async Task ForegroundRequestForSameSegment_JoinsActivePrefetchWithoutRestartOrCancel()
    {
        int buildStarts = 0;
        int buildCancels = 0;
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);

        using var session = CreateSession(async (_, _, spec, outPath, _, ct) =>
        {
            Interlocked.Increment(ref buildStarts);
            started.TrySetResult();
            try
            {
                await release.Task.WaitAsync(ct);
                await File.WriteAllBytesAsync(outPath, new byte[2048], ct);
            }
            catch (OperationCanceledException)
            {
                Interlocked.Increment(ref buildCancels);
                throw;
            }
        });

        var prefetchTask = session.PrefetchSegmentAsync(1);
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));

        // 段 0 播放完毕，前台请求同一段（段 1）
        var foregroundTask = session.PrepareSegmentAsync(1);
        await Task.Delay(50);

        // 即使之后调用 CancelPrefetch，已提升为前台的同段也不应被打断
        session.CancelPrefetch();
        await Task.Delay(50);

        Assert.Equal(1, Volatile.Read(ref buildStarts));
        Assert.Equal(0, Volatile.Read(ref buildCancels));

        release.SetResult();
        var fgSeg = await foregroundTask.WaitAsync(TimeSpan.FromSeconds(5));
        var pfSeg = await prefetchTask.WaitAsync(TimeSpan.FromSeconds(5));

        Assert.Equal(1, fgSeg.Index);
        Assert.NotNull(pfSeg);
        Assert.Equal(fgSeg.FilePath, pfSeg!.FilePath);
        Assert.Equal(1, Volatile.Read(ref buildStarts));
        Assert.Equal(0, Volatile.Read(ref buildCancels));
    }

    [Fact]
    public async Task ConcurrentForegroundRequestsForSameSegment_ShareSingleBuild()
    {
        int buildStarts = 0;
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);

        using var session = CreateSession(async (_, _, spec, outPath, _, ct) =>
        {
            Interlocked.Increment(ref buildStarts);
            started.TrySetResult();
            await release.Task.WaitAsync(ct);
            await File.WriteAllBytesAsync(outPath, new byte[1024], ct);
        });

        var a = session.PrepareSegmentAsync(2);
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        var b = session.PrepareSegmentAsync(2);

        await Task.Delay(40);
        Assert.Equal(1, Volatile.Read(ref buildStarts));

        release.SetResult();
        var segs = await Task.WhenAll(a, b).WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(segs[0].FilePath, segs[1].FilePath);
        Assert.Equal(1, Volatile.Read(ref buildStarts));
    }

    [Fact]
    public async Task DifferentSegmentSeekAndPrefetchRetarget_CancelOldPrefetchWithoutClobberingNewState()
    {
        var seg1Started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var seg1Canceled = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var allowSeg1Exit = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var seg1SecondStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseSeg1Second = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int seg1Attempt = 0;

        using var session = CreateSession(async (_, _, spec, outPath, _, ct) =>
        {
            if (spec.Index == 1)
            {
                int attempt = Interlocked.Increment(ref seg1Attempt);
                if (attempt == 1)
                {
                    seg1Started.TrySetResult();
                    try
                    {
                        await Task.Delay(Timeout.Infinite, ct);
                    }
                    catch (OperationCanceledException)
                    {
                        seg1Canceled.TrySetResult();
                        // 故意延迟旧任务退出，验证不会误清后续新状态
                        await allowSeg1Exit.Task;
                        throw;
                    }
                }

                seg1SecondStarted.TrySetResult();
                await releaseSeg1Second.Task.WaitAsync(ct);
                await File.WriteAllBytesAsync(outPath, new byte[1536], ct);
                return;
            }

            await File.WriteAllBytesAsync(outPath, new byte[1536], ct);
        });

        // 1. 预取段 1 后立即跳转前台段 3 -> 应及时取消旧预取并完成段 3
        var oldPrefetch = session.PrefetchSegmentAsync(1);
        await seg1Started.Task.WaitAsync(TimeSpan.FromSeconds(5));

        var seekSeg3 = session.PrepareSegmentAsync(3);
        await seg1Canceled.Task.WaitAsync(TimeSpan.FromSeconds(5));
        allowSeg1Exit.SetResult();

        var seg3 = await seekSeg3.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(3, seg3.Index);
        Assert.Null(await oldPrefetch.WaitAsync(TimeSpan.FromSeconds(5)));

        // 2. 再次预取段 1 并用新任务替换，确认旧任务收尾不会破坏新任务
        var retrySeg1 = session.PrefetchSegmentAsync(1);
        await seg1SecondStarted.Task.WaitAsync(TimeSpan.FromSeconds(5));
        var joinSeg1 = session.PrepareSegmentAsync(1);
        releaseSeg1Second.SetResult();

        var seg1 = await joinSeg1.WaitAsync(TimeSpan.FromSeconds(5));
        var pf1 = await retrySeg1.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(1, seg1.Index);
        Assert.NotNull(pf1);
        Assert.Equal(2, Volatile.Read(ref seg1Attempt));
    }

    [Fact]
    public async Task FailedOrCanceledBuild_CanBeRetriedAndSucceeds()
    {
        int attempts = 0;
        var secondStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);

        using var session = CreateSession(async (_, _, spec, outPath, _, ct) =>
        {
            int attempt = Interlocked.Increment(ref attempts);
            if (attempt == 1)
                throw new IOException("transient mux error");
            if (attempt == 2)
            {
                secondStarted.TrySetResult();
                await Task.Delay(Timeout.Infinite, ct);
            }

            await File.WriteAllBytesAsync(outPath, new byte[2048], ct);
        });

        // 第一次失败
        await Assert.ThrowsAsync<IOException>(() => session.PrepareSegmentAsync(1));

        // 第二次被调用方取消
        using var cts = new CancellationTokenSource();
        var canceledTask = session.PrepareSegmentAsync(1, externalCt: cts.Token);
        await secondStarted.Task.WaitAsync(TimeSpan.FromSeconds(5));
        cts.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => canceledTask.WaitAsync(TimeSpan.FromSeconds(5)));

        // 第三次重试成功并写入缓存
        var seg = await session.PrepareSegmentAsync(1);
        Assert.Equal(1, seg.Index);
        Assert.True(File.Exists(seg.FilePath));
        Assert.Equal(3, Volatile.Read(ref attempts));
    }

    [Fact]
    public async Task Dispose_CancelsActiveBuildImmediatelyAndCleansTempFolder()
    {
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var canceled = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);

        var session = CreateSession(async (_, _, _, _, _, ct) =>
        {
            started.TrySetResult();
            try { await Task.Delay(Timeout.Infinite, ct); }
            catch (OperationCanceledException)
            {
                canceled.TrySetResult();
                throw;
            }
        });
        var folder = session.TempFolder;

        var prefetch = session.PrefetchSegmentAsync(0);
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));

        session.Dispose();

        await canceled.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Null(await prefetch.WaitAsync(TimeSpan.FromSeconds(5)));
        await SegmentedPreviewSession.CleanupFolderAsync(folder);
        Assert.False(Directory.Exists(folder));
    }
}
