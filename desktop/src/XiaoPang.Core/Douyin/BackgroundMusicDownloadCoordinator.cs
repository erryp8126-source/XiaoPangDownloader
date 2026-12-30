/*
 * XiaoPangDownloader (小庞下载器) - Windows Desktop Edition
 * Copyright (C) 2026 CYQawa and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

namespace XiaoPang.Core.Douyin;

public readonly record struct BackgroundMusicDownloadLease(
    long Generation,
    string WorkKey,
    CancellationToken Token);

/// <summary>
/// 背景音乐下载任务生命周期协调器（纯逻辑，无 UI 依赖）：
/// 绑定作品上下文与代际序号，支持用户主动取消、切换作品、清空结果页及窗口关闭时安全取消并丢弃过期回调。
/// </summary>
public sealed class BackgroundMusicDownloadCoordinator : IDisposable
{
    private readonly object _gate = new();
    private readonly Dictionary<long, CancellationTokenSource> _leaseCts = new();
    private long _generation;
    private long _activeGeneration;
    private string? _activeWorkKey;
    private bool _isDownloading;

    public bool IsDownloading
    {
        get { lock (_gate) return _isDownloading; }
    }

    public string? ActiveWorkKey
    {
        get { lock (_gate) return _activeWorkKey; }
    }

    /// <summary>切换到新作品或清空状态（workKey=null），取消任何在途下载并推进代际。</summary>
    public void BeginWork(string? workKey)
    {
        CancellationTokenSource? toCancel = null;
        lock (_gate)
        {
            _generation++;
            _activeWorkKey = string.IsNullOrWhiteSpace(workKey) ? null : workKey.Trim();
            _isDownloading = false;
            if (_activeGeneration != 0 && _leaseCts.TryGetValue(_activeGeneration, out var cts))
            {
                toCancel = cts;
            }
            _activeGeneration = 0;
        }
        CancelOnly(toCancel);
    }

    /// <summary>取消当前在途下载并推进代际，使旧任务的完成/错误回调自动失效。</summary>
    public bool CancelActive()
    {
        CancellationTokenSource? toCancel = null;
        bool hadActive;
        lock (_gate)
        {
            hadActive = _isDownloading || _activeGeneration != 0;
            _generation++;
            _isDownloading = false;
            if (_activeGeneration != 0 && _leaseCts.TryGetValue(_activeGeneration, out var cts))
            {
                toCancel = cts;
            }
            _activeGeneration = 0;
        }
        CancelOnly(toCancel);
        return hadActive;
    }

    /// <summary>尝试为当前作品开启一次新的背景音乐下载；若已有任务正在下载则返回 false。</summary>
    public bool TryStart(string workKey, out BackgroundMusicDownloadLease lease)
    {
        var normalizedKey = workKey.Trim();
        lock (_gate)
        {
            if (_isDownloading)
            {
                lease = default;
                return false;
            }

            _activeWorkKey = normalizedKey;
            _generation++;
            var cts = new CancellationTokenSource();
            _leaseCts[_generation] = cts;
            _activeGeneration = _generation;
            _isDownloading = true;
            lease = new BackgroundMusicDownloadLease(_generation, normalizedKey, cts.Token);
            return true;
        }
    }

    public bool IsCurrent(BackgroundMusicDownloadLease lease)
    {
        lock (_gate)
        {
            return lease.Generation == _generation &&
                   string.Equals(lease.WorkKey, _activeWorkKey, StringComparison.Ordinal);
        }
    }

    /// <summary>
    /// 结束一次下载租约；若仍属于当前作品与当前代际则返回 true，否则返回 false（调用方应忽略过期结果）。
    /// 始终在工作线程离开后才释放该租约对应的 CancellationTokenSource，避免与在途 CreateLinkedTokenSource 竞态抛出 ObjectDisposedException。
    /// </summary>
    public bool Complete(BackgroundMusicDownloadLease lease)
    {
        CancellationTokenSource? toDispose = null;
        bool isCurrent;
        lock (_gate)
        {
            isCurrent = lease.Generation == _generation &&
                        string.Equals(lease.WorkKey, _activeWorkKey, StringComparison.Ordinal);
            if (isCurrent)
            {
                _isDownloading = false;
                _activeGeneration = 0;
            }
            if (_leaseCts.Remove(lease.Generation, out var cts))
            {
                toDispose = cts;
            }
        }
        if (toDispose is not null)
        {
            try { toDispose.Dispose(); } catch { }
        }
        return isCurrent;
    }

    public void Dispose()
    {
        List<CancellationTokenSource> pending;
        lock (_gate)
        {
            _generation++;
            _isDownloading = false;
            _activeGeneration = 0;
            pending = _leaseCts.Values.ToList();
        }
        foreach (var cts in pending)
        {
            CancelOnly(cts);
        }
    }

    private static void CancelOnly(CancellationTokenSource? cts)
    {
        if (cts is null) return;
        try { cts.Cancel(); } catch { }
    }
}
