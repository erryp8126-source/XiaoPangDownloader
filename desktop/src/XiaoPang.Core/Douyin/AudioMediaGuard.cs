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

/// <summary>
/// 音频类型防护（纯逻辑，无 UI/网络依赖）：
/// 任何解析器拿到的 URL，若响应 Content-Type 以 <c>audio/</c> 开头或扩展名是
/// <c>mp3</c> / <c>m4a</c> / <c>aac</c>，一律不得当作视频处理，不得进入视频下载路径或保存为 <c>.mp4</c>。
/// </summary>
public static class AudioMediaGuard
{
    private static readonly HashSet<string> AudioExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "mp3", "m4a", "aac"
    };

    private static readonly HashSet<string> ReplaceableMediaExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "mp4", "mov", "flv", "mkv", "webm", "m4v", "ts", "mp3", "m4a", "aac"
    };

    public static string ExtractUrlExtension(string? url)
    {
        if (string.IsNullOrWhiteSpace(url))
        {
            return string.Empty;
        }

        var clean = url.Trim();
        var hash = clean.IndexOf('#');
        if (hash >= 0) clean = clean[..hash];
        var query = clean.IndexOf('?');
        if (query >= 0) clean = clean[..query];

        var schemeIdx = clean.IndexOf("://", StringComparison.Ordinal);
        var pathPart = schemeIdx >= 0 ? clean[(schemeIdx + 3)..] : clean;
        var slash = pathPart.LastIndexOf('/');
        if (slash < 0 || slash == pathPart.Length - 1)
        {
            return string.Empty;
        }

        var segment = pathPart[(slash + 1)..];
        var dot = segment.LastIndexOf('.');
        if (dot <= 0 || dot == segment.Length - 1)
        {
            return string.Empty;
        }

        return segment[(dot + 1)..].ToLowerInvariant();
    }

    public static bool IsAudioExtension(string? url)
    {
        var ext = ExtractUrlExtension(url);
        return ext.Length > 0 && AudioExtensions.Contains(ext);
    }

    public static bool IsAudioContentType(string? contentType)
    {
        var mediaType = NormalizeMediaType(contentType);
        return mediaType.StartsWith("audio/", StringComparison.Ordinal);
    }

    public static bool IsAudioResource(string? url, string? contentType = null) =>
        IsAudioContentType(contentType) || IsAudioExtension(url);

    /// <summary>
    /// 按 Content-Type 或 URL 扩展名决定音频保存后缀，严格收敛为 <c>mp3</c> 或 <c>m4a</c>（绝不返回 <c>mp4</c>）。
    /// </summary>
    public static string ResolveAudioExtension(string? url, string? contentType = null)
    {
        var mediaType = NormalizeMediaType(contentType);
        switch (mediaType)
        {
            case "audio/mpeg":
            case "audio/mp3":
            case "audio/x-mpeg":
            case "audio/mpeg3":
                return "mp3";
            case "audio/mp4":
            case "audio/m4a":
            case "audio/x-m4a":
            case "audio/aac":
            case "audio/aacp":
            case "audio/x-aac":
                return "m4a";
        }

        if (mediaType.StartsWith("audio/", StringComparison.Ordinal))
        {
            if (mediaType.Contains("mp4", StringComparison.Ordinal) ||
                mediaType.Contains("m4a", StringComparison.Ordinal) ||
                mediaType.Contains("aac", StringComparison.Ordinal))
            {
                return "m4a";
            }

            if (mediaType.Contains("mpeg", StringComparison.Ordinal) ||
                mediaType.Contains("mp3", StringComparison.Ordinal))
            {
                return "mp3";
            }
        }

        return ExtractUrlExtension(url) switch
        {
            "mp3" => "mp3",
            "m4a" or "aac" => "m4a",
            _ => "mp3"
        };
    }

    public static string EnsureAudioFileName(string? fileName, string? url, string? contentType = null)
    {
        var ext = ResolveAudioExtension(url, contentType);
        var trimmed = string.IsNullOrWhiteSpace(fileName) ? "audio" : fileName.Trim();
        var dot = trimmed.LastIndexOf('.');
        var stem = trimmed;
        if (dot > 0)
        {
            var currentExt = trimmed[(dot + 1)..];
            if (ReplaceableMediaExtensions.Contains(currentExt))
            {
                stem = trimmed[..dot];
            }
        }

        return $"{stem}.{ext}";
    }

    public static int NormalizeDurationSeconds(long rawDuration)
    {
        if (rawDuration <= 0) return 0;
        var seconds = rawDuration > 36_000 ? (rawDuration + 500) / 1000 : rawDuration;
        return (int)Math.Clamp(seconds, 0, int.MaxValue);
    }

    private static string NormalizeMediaType(string? contentType)
    {
        if (string.IsNullOrWhiteSpace(contentType))
        {
            return string.Empty;
        }

        var semi = contentType.IndexOf(';');
        var part = semi >= 0 ? contentType[..semi] : contentType;
        return part.Trim().ToLowerInvariant();
    }
}
