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

/// <summary>图集或混合内容结果页的三选一保存方式（静图 | 实况 | 视频）。</summary>
public enum GallerySaveMode
{
    Static,
    LivePhoto,
    Video
}

/// <summary>三种保存方式的可用性；不可用选项在 UI 中置灰禁用而不隐藏。</summary>
public sealed record SaveModeAvailability(
    bool CanSaveStatic,
    bool CanSaveLivePhoto,
    bool CanSaveVideo,
    bool PreferVideoDefault = false)
{
    public bool IsEnabled(GallerySaveMode mode) => mode switch
    {
        GallerySaveMode.Static => CanSaveStatic,
        GallerySaveMode.LivePhoto => CanSaveLivePhoto,
        GallerySaveMode.Video => CanSaveVideo,
        _ => false
    };
}

public static class GallerySaveModePolicy
{
    public static SaveModeAvailability ComputeAvailability(
        IEnumerable<(bool HasImage, bool HasMotion, bool IsStandaloneVideo)> pages)
    {
        bool hasStatic = false;
        bool hasNonStandaloneStatic = false;
        bool hasLive = false;
        bool hasVideo = false;
        foreach (var (hasImage, hasMotion, isStandaloneVideo) in pages)
        {
            if (hasImage) hasStatic = true;
            if (hasImage && !isStandaloneVideo) hasNonStandaloneStatic = true;
            if (hasImage && hasMotion && !isStandaloneVideo) hasLive = true;
            if (isStandaloneVideo && hasMotion) hasVideo = true;
        }

        bool preferVideoDefault = hasVideo && !hasLive && !hasNonStandaloneStatic;
        return new SaveModeAvailability(hasStatic, hasLive, hasVideo, preferVideoDefault);
    }

    /// <summary>有实况素材默认「实况」；纯独立视频默认「视频」；否则有静图默认「静图」，再否则「视频」。</summary>
    public static GallerySaveMode DefaultMode(SaveModeAvailability availability)
    {
        if (availability.CanSaveLivePhoto) return GallerySaveMode.LivePhoto;
        if (availability.PreferVideoDefault && availability.CanSaveVideo) return GallerySaveMode.Video;
        if (availability.CanSaveStatic) return GallerySaveMode.Static;
        return GallerySaveMode.Video;
    }

    public static (bool SaveImage, bool SaveMotion) ResolvePageAssets(
        bool hasImage,
        bool hasMotion,
        bool isStandaloneVideo,
        GallerySaveMode mode) => mode switch
    {
        GallerySaveMode.Static => (hasImage, false),
        GallerySaveMode.LivePhoto => isStandaloneVideo ? (false, false) : (hasImage, hasImage && hasMotion),
        GallerySaveMode.Video => (false, isStandaloneVideo && hasMotion),
        _ => (hasImage, hasMotion)
    };

    public static string FormatMusicDuration(int durationSeconds)
    {
        if (durationSeconds <= 0) return string.Empty;
        var mins = durationSeconds / 60;
        var secs = durationSeconds % 60;
        return $"{mins:D2}:{secs:D2}";
    }
}
