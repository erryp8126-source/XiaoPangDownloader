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

using System.Security.Cryptography;
using System.Text;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Platforms;

namespace XiaoPang.Core.Douyin;

public sealed record AudioPayloadValidationResult(
    bool IsValid,
    string? DetectedExtension = null,
    string? RejectReason = null);

/// <summary>
/// 音频类型防护（纯逻辑，无 UI/网络依赖）：
/// 任何解析器拿到的 URL，若响应 Content-Type 以 <c>audio/</c> 开头或扩展名是
/// <c>mp3</c> / <c>m4a</c> / <c>aac</c>，一律不得当作视频处理，不得进入视频下载路径或保存为 <c>.mp4</c>。
/// 同时提供真实媒体内容嗅探与动图缓存键生成，防止把 HTML/JSON/文本或视频误判为音频，或把音频/过期缓存当作动图视频。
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

    /// <summary>
    /// 按平台、作品 ID、页码与资源 URL 的 SHA-256 哈希生成动图预览缓存文件名，
    /// 避免跨平台/跨作品/旧资源缓存串用，且不在文件名中暴露原始 URL 或参数。
    /// </summary>
    public static string BuildMotionCacheFileName(
        GalleryPlatform platform,
        string workId,
        int pageIndex,
        string motionUrl)
    {
        var platformKey = GalleryPlatformMeta.GetKey(platform);
        var safeWorkId = SaveArchivePolicy.SanitizePathSegment(workId, "work", maxLength: 48);
        var normalizedUrl = (motionUrl ?? string.Empty).Trim();
        var hashBytes = SHA256.HashData(Encoding.UTF8.GetBytes(normalizedUrl));
        var urlHash = Convert.ToHexString(hashBytes, 0, 8).ToLowerInvariant();
        return $"{platformKey}_{safeWorkId}_p{pageIndex:D2}_{urlHash}_motion.mp4";
    }

    public static AudioPayloadValidationResult ValidateAudioContentTypeHeader(string? contentType)
    {
        var mediaType = NormalizeMediaType(contentType);
        if (string.IsNullOrEmpty(mediaType))
        {
            return new AudioPayloadValidationResult(true);
        }

        if (mediaType.StartsWith("text/", StringComparison.Ordinal) ||
            mediaType is "application/json" or "application/ld+json" or "application/xml" or "application/xhtml+xml" or "application/javascript" or "application/x-javascript")
        {
            return new AudioPayloadValidationResult(false, RejectReason: $"响应类型为 {mediaType}（文本/网页/JSON），不是有效音频。");
        }

        if (mediaType.StartsWith("image/", StringComparison.Ordinal))
        {
            return new AudioPayloadValidationResult(false, RejectReason: $"响应类型为 {mediaType}（图片），不是有效音频。");
        }

        if (mediaType.StartsWith("video/", StringComparison.Ordinal))
        {
            return new AudioPayloadValidationResult(false, RejectReason: $"响应类型为 {mediaType}（视频），已拒绝按音频保存。");
        }

        return new AudioPayloadValidationResult(true);
    }

    /// <summary>
    /// 基于文件头（及可选文件尾）字节与 Content-Type 校验真实音频内容，
    /// 拒绝 HTML/JSON/纯文本/图片/明显视频，防止伪装成 .mp3/.m4a 假成功保存。
    /// </summary>
    public static AudioPayloadValidationResult ValidateAudioPayload(
        ReadOnlySpan<byte> headerBytes,
        string? contentType,
        string? url,
        ReadOnlySpan<byte> tailBytes = default)
    {
        if (headerBytes.IsEmpty)
        {
            return new AudioPayloadValidationResult(false, RejectReason: "音频内容为空。");
        }

        var headerCheck = ValidateAudioContentTypeHeader(contentType);
        if (!headerCheck.IsValid)
        {
            return headerCheck;
        }

        if (LooksLikeHtmlOrXml(headerBytes))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为网页/XML，不是有效音频。");
        }

        if (LooksLikeJson(headerBytes))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为 JSON 文本，不是有效音频。");
        }

        if (LooksLikeImage(headerBytes))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为图片，不是有效音频。");
        }

        if (LooksLikeObviousVideoContainer(headerBytes, tailBytes))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为视频流/视频容器，已拒绝按音频保存。");
        }

        // Known binary audio signatures
        if (headerBytes.Length >= 3 && headerBytes[0] == (byte)'I' && headerBytes[1] == (byte)'D' && headerBytes[2] == (byte)'3')
        {
            return new AudioPayloadValidationResult(true, "mp3");
        }

        if (headerBytes.Length >= 4 && headerBytes[0] == (byte)'O' && headerBytes[1] == (byte)'g' && headerBytes[2] == (byte)'g' && headerBytes[3] == (byte)'S')
        {
            if (ContainsAscii(headerBytes, "theora"))
            {
                return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为 Ogg 视频，不是纯音频。");
            }
            return new AudioPayloadValidationResult(true, ResolveAudioExtension(url, contentType));
        }

        if (headerBytes.Length >= 4 && headerBytes[0] == (byte)'f' && headerBytes[1] == (byte)'L' && headerBytes[2] == (byte)'a' && headerBytes[3] == (byte)'C')
        {
            return new AudioPayloadValidationResult(true, ResolveAudioExtension(url, contentType));
        }

        if (headerBytes.Length >= 12 &&
            headerBytes[0] == (byte)'R' && headerBytes[1] == (byte)'I' && headerBytes[2] == (byte)'F' && headerBytes[3] == (byte)'F' &&
            headerBytes[8] == (byte)'W' && headerBytes[9] == (byte)'A' && headerBytes[10] == (byte)'V' && headerBytes[11] == (byte)'E')
        {
            return new AudioPayloadValidationResult(true, ResolveAudioExtension(url, contentType));
        }

        if (IsIsoBmff(headerBytes))
        {
            if (HasIsoBmffVideoIndicators(headerBytes, tailBytes))
            {
                return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为 MP4/MOV 视频，已拒绝按音频保存。");
            }

            if (HasIsoBmffAudioBrand(headerBytes) ||
                ContainsAscii(headerBytes, "soun") ||
                ContainsAscii(tailBytes, "soun") ||
                IsAudioContentType(contentType))
            {
                return new AudioPayloadValidationResult(true, "m4a");
            }

            return new AudioPayloadValidationResult(false, RejectReason: "MP4 容器未包含可识别的纯音频标识，已拒绝保存。");
        }

        if (IsAdtsAacFrame(headerBytes))
        {
            return new AudioPayloadValidationResult(true, "m4a");
        }

        if (IsMp3FrameSync(headerBytes))
        {
            return new AudioPayloadValidationResult(true, "mp3");
        }

        if (IsEbml(headerBytes))
        {
            if (ContainsEbmlVideoCodec(headerBytes) || ContainsEbmlVideoCodec(tailBytes))
            {
                return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为 WebM/MKV 视频，已拒绝按音频保存。");
            }
            if (ContainsEbmlAudioCodec(headerBytes) || IsAudioContentType(contentType))
            {
                return new AudioPayloadValidationResult(true, ResolveAudioExtension(url, contentType));
            }
            return new AudioPayloadValidationResult(false, RejectReason: "响应容器未包含音频轨道标识。");
        }

        if (LooksLikePlainText(headerBytes))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为纯文本，不是有效音频。");
        }

        if (IsAudioContentType(contentType))
        {
            return new AudioPayloadValidationResult(true, ResolveAudioExtension(url, contentType));
        }

        return new AudioPayloadValidationResult(false, RejectReason: "无法识别为有效音频内容，已拒绝保存。");
    }

    public static AudioPayloadValidationResult ValidateAudioFile(string filePath, string? contentType, string? url)
    {
        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "音频临时文件不存在。");
        }

        var (head, tail) = ReadHeadAndTail(filePath, 8192, 65536);
        return ValidateAudioPayload(head, contentType, url, tail);
    }

    /// <summary>
    /// 校验动图预览/保存缓存文件字节是否为真实视频容器（拒绝音频、HTML/JSON/文本及损坏文件）。
    /// </summary>
    public static bool IsValidMotionVideoPayload(ReadOnlySpan<byte> headerBytes, ReadOnlySpan<byte> tailBytes = default)
    {
        if (headerBytes.Length < 12)
        {
            return false;
        }

        if (LooksLikeHtmlOrXml(headerBytes) || LooksLikeJson(headerBytes) || LooksLikePlainText(headerBytes))
        {
            return false;
        }

        // Reject known audio-only formats
        if (headerBytes[0] == (byte)'I' && headerBytes[1] == (byte)'D' && headerBytes[2] == (byte)'3') return false;
        if (headerBytes[0] == (byte)'f' && headerBytes[1] == (byte)'L' && headerBytes[2] == (byte)'a' && headerBytes[3] == (byte)'C') return false;
        if (headerBytes[0] == (byte)'O' && headerBytes[1] == (byte)'g' && headerBytes[2] == (byte)'g' && headerBytes[3] == (byte)'S' &&
            !ContainsAscii(headerBytes, "theora")) return false;
        if (headerBytes[0] == (byte)'R' && headerBytes[1] == (byte)'I' && headerBytes[2] == (byte)'F' && headerBytes[3] == (byte)'F' &&
            headerBytes[8] == (byte)'W' && headerBytes[9] == (byte)'A' && headerBytes[10] == (byte)'V' && headerBytes[11] == (byte)'E') return false;
        if (IsAdtsAacFrame(headerBytes) || IsMp3FrameSync(headerBytes)) return false;

        if (IsIsoBmff(headerBytes))
        {
            // Audio-only M4A/M4B container without any video track is NOT a valid motion video
            if (HasIsoBmffAudioOnlyMajorBrand(headerBytes) && !HasIsoBmffVideoTrackMarker(headerBytes, tailBytes))
            {
                return false;
            }
            if ((ContainsAscii(headerBytes, "soun") || ContainsAscii(tailBytes, "soun")) &&
                !HasIsoBmffVideoTrackMarker(headerBytes, tailBytes) &&
                HasIsoBmffAudioBrand(headerBytes))
            {
                return false;
            }
            return true;
        }

        if (IsEbml(headerBytes))
        {
            if (ContainsEbmlAudioCodec(headerBytes) && !ContainsEbmlVideoCodec(headerBytes) && !ContainsEbmlVideoCodec(tailBytes))
            {
                return false;
            }
            return true;
        }

        // FLV / AVI / MPEG-TS / GIF
        if (headerBytes[0] == (byte)'F' && headerBytes[1] == (byte)'L' && headerBytes[2] == (byte)'V') return true;
        if (headerBytes[0] == (byte)'R' && headerBytes[1] == (byte)'I' && headerBytes[2] == (byte)'F' && headerBytes[3] == (byte)'F' &&
            headerBytes[8] == (byte)'A' && headerBytes[9] == (byte)'V' && headerBytes[10] == (byte)'I' && headerBytes[11] == (byte)' ') return true;
        if (IsMpegTs(headerBytes)) return true;
        if (headerBytes.Length >= 6 && headerBytes[0] == (byte)'G' && headerBytes[1] == (byte)'I' && headerBytes[2] == (byte)'F' && headerBytes[3] == (byte)'8') return true;

        return false;
    }

    public static bool IsValidMotionVideoFile(string? filePath)
    {
        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath))
        {
            return false;
        }

        try
        {
            var info = new FileInfo(filePath);
            if (info.Length < 12) return false;
            var (head, tail) = ReadHeadAndTail(filePath, 8192, 65536);
            return IsValidMotionVideoPayload(head, tail);
        }
        catch
        {
            return false;
        }
    }

    private static (byte[] Head, byte[] Tail) ReadHeadAndTail(string filePath, int maxHead, int maxTail)
    {
        using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read);
        var len = fs.Length;
        if (len <= 0) return (Array.Empty<byte>(), Array.Empty<byte>());

        var headLen = (int)Math.Min(len, maxHead);
        var head = new byte[headLen];
        var totalRead = 0;
        while (totalRead < headLen)
        {
            var n = fs.Read(head, totalRead, headLen - totalRead);
            if (n <= 0) break;
            totalRead += n;
        }
        if (totalRead != headLen) Array.Resize(ref head, totalRead);

        if (len <= headLen)
        {
            return (head, Array.Empty<byte>());
        }

        var tailLen = (int)Math.Min(len - headLen, maxTail);
        fs.Seek(len - tailLen, SeekOrigin.Begin);
        var tail = new byte[tailLen];
        var tailRead = 0;
        while (tailRead < tailLen)
        {
            var n = fs.Read(tail, tailRead, tailLen - tailRead);
            if (n <= 0) break;
            tailRead += n;
        }
        if (tailRead != tailLen) Array.Resize(ref tail, tailRead);
        return (head, tail);
    }

    private static ReadOnlySpan<byte> TrimLeadingBomAndWhitespace(ReadOnlySpan<byte> data)
    {
        var span = data;
        if (span.Length >= 3 && span[0] == 0xEF && span[1] == 0xBB && span[2] == 0xBF)
        {
            span = span[3..];
        }
        int i = 0;
        while (i < span.Length && (span[i] == (byte)' ' || span[i] == (byte)'\t' || span[i] == (byte)'\r' || span[i] == (byte)'\n'))
        {
            i++;
        }
        return span[i..];
    }

    private static bool StartsWithAsciiIgnoreCase(ReadOnlySpan<byte> span, string prefix)
    {
        if (span.Length < prefix.Length) return false;
        for (int i = 0; i < prefix.Length; i++)
        {
            var b = span[i];
            if (b >= (byte)'A' && b <= (byte)'Z') b = (byte)(b + 32);
            var p = prefix[i];
            if (p >= 'A' && p <= 'Z') p = (char)(p + 32);
            if (b != (byte)p) return false;
        }
        return true;
    }

    private static bool LooksLikeHtmlOrXml(ReadOnlySpan<byte> data)
    {
        var trimmed = TrimLeadingBomAndWhitespace(data);
        return StartsWithAsciiIgnoreCase(trimmed, "<!doctype") ||
               StartsWithAsciiIgnoreCase(trimmed, "<html") ||
               StartsWithAsciiIgnoreCase(trimmed, "<head") ||
               StartsWithAsciiIgnoreCase(trimmed, "<body") ||
               StartsWithAsciiIgnoreCase(trimmed, "<script") ||
               StartsWithAsciiIgnoreCase(trimmed, "<?xml") ||
               StartsWithAsciiIgnoreCase(trimmed, "<svg") ||
               StartsWithAsciiIgnoreCase(trimmed, "<meta") ||
               StartsWithAsciiIgnoreCase(trimmed, "<error");
    }

    private static bool LooksLikeJson(ReadOnlySpan<byte> data)
    {
        var trimmed = TrimLeadingBomAndWhitespace(data);
        if (trimmed.Length < 2) return false;
        if (trimmed[0] != (byte)'{' && trimmed[0] != (byte)'[') return false;

        int checkLen = Math.Min(trimmed.Length, 256);
        int controlCount = 0;
        for (int i = 0; i < checkLen; i++)
        {
            byte b = trimmed[i];
            if (b < 0x20 && b != (byte)'\r' && b != (byte)'\n' && b != (byte)'\t')
            {
                controlCount++;
            }
        }
        return controlCount == 0;
    }

    private static bool LooksLikePlainText(ReadOnlySpan<byte> data)
    {
        if (data.Length < 16) return false;
        int checkLen = Math.Min(data.Length, 256);
        int printable = 0;
        for (int i = 0; i < checkLen; i++)
        {
            byte b = data[i];
            if ((b >= 0x20 && b <= 0x7E) || b == (byte)'\r' || b == (byte)'\n' || b == (byte)'\t')
            {
                printable++;
            }
        }
        return printable * 100 >= checkLen * 95;
    }

    private static bool LooksLikeImage(ReadOnlySpan<byte> data)
    {
        if (data.Length >= 3 && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF) return true; // JPEG
        if (data.Length >= 8 && data[0] == 0x89 && data[1] == (byte)'P' && data[2] == (byte)'N' && data[3] == (byte)'G') return true; // PNG
        if (data.Length >= 6 && data[0] == (byte)'G' && data[1] == (byte)'I' && data[2] == (byte)'F' && data[3] == (byte)'8') return true; // GIF
        if (data.Length >= 12 &&
            data[0] == (byte)'R' && data[1] == (byte)'I' && data[2] == (byte)'F' && data[3] == (byte)'F' &&
            data[8] == (byte)'W' && data[9] == (byte)'E' && data[10] == (byte)'B' && data[11] == (byte)'P') return true; // WebP
        return false;
    }

    private static bool LooksLikeObviousVideoContainer(ReadOnlySpan<byte> header, ReadOnlySpan<byte> tail)
    {
        if (header.Length >= 4 && header[0] == (byte)'F' && header[1] == (byte)'L' && header[2] == (byte)'V' && header[3] == 0x01)
            return true;
        if (header.Length >= 12 &&
            header[0] == (byte)'R' && header[1] == (byte)'I' && header[2] == (byte)'F' && header[3] == (byte)'F' &&
            header[8] == (byte)'A' && header[9] == (byte)'V' && header[10] == (byte)'I' && header[11] == (byte)' ')
            return true;
        if (header.Length >= 4 && header[0] == 0x30 && header[1] == 0x26 && header[2] == 0xB2 && header[3] == 0x75)
            return true; // ASF/WMV
        if (IsMpegTs(header))
            return true;
        return false;
    }

    private static bool IsMpegTs(ReadOnlySpan<byte> header)
    {
        return header.Length >= 377 && header[0] == 0x47 && header[188] == 0x47 && header[376] == 0x47;
    }

    private static bool IsIsoBmff(ReadOnlySpan<byte> header)
    {
        return header.Length >= 12 &&
               header[4] == (byte)'f' && header[5] == (byte)'t' && header[6] == (byte)'y' && header[7] == (byte)'p';
    }

    private static bool IsEbml(ReadOnlySpan<byte> header)
    {
        return header.Length >= 4 &&
               header[0] == 0x1A && header[1] == 0x45 && header[2] == 0xDF && header[3] == 0xA3;
    }

    private static bool IsAdtsAacFrame(ReadOnlySpan<byte> header)
    {
        return header.Length >= 7 &&
               header[0] == 0xFF &&
               (header[1] & 0xF6) == 0xF0;
    }

    private static bool IsMp3FrameSync(ReadOnlySpan<byte> header)
    {
        if (header.Length < 4) return false;
        if (header[0] != 0xFF || (header[1] & 0xE0) != 0xE0) return false;
        var versionBits = (header[1] >> 3) & 0x03;
        var layerBits = (header[1] >> 1) & 0x03;
        var bitrateIndex = (header[2] >> 4) & 0x0F;
        var sampleRateIndex = (header[2] >> 2) & 0x03;
        return versionBits != 0x01 && layerBits != 0x00 && bitrateIndex != 0x0F && sampleRateIndex != 0x03;
    }

    private static bool HasIsoBmffAudioOnlyMajorBrand(ReadOnlySpan<byte> header)
    {
        if (header.Length < 12) return false;
        var brand = header.Slice(8, 4);
        return MatchesFourCc(brand, "M4A ") || MatchesFourCc(brand, "M4B ") || MatchesFourCc(brand, "F4A ");
    }

    private static bool HasIsoBmffAudioBrand(ReadOnlySpan<byte> header)
    {
        if (HasIsoBmffAudioOnlyMajorBrand(header)) return true;
        if (header.Length < 16) return false;
        int boxSize = (header[0] << 24) | (header[1] << 16) | (header[2] << 8) | header[3];
        int limit = Math.Min(header.Length, boxSize > 16 && boxSize <= 256 ? boxSize : 64);
        for (int offset = 16; offset + 4 <= limit; offset += 4)
        {
            var compat = header.Slice(offset, 4);
            if (MatchesFourCc(compat, "M4A ") || MatchesFourCc(compat, "M4B ") || MatchesFourCc(compat, "F4A "))
            {
                return true;
            }
        }
        return false;
    }

    private static bool HasIsoBmffVideoTrackMarker(ReadOnlySpan<byte> header, ReadOnlySpan<byte> tail)
    {
        return ContainsAscii(header, "vide") || ContainsAscii(tail, "vide") ||
               ContainsAscii(header, "avc1") || ContainsAscii(tail, "avc1") ||
               ContainsAscii(header, "hvc1") || ContainsAscii(tail, "hvc1") ||
               ContainsAscii(header, "hev1") || ContainsAscii(tail, "hev1") ||
               ContainsAscii(header, "vp09") || ContainsAscii(tail, "vp09") ||
               ContainsAscii(header, "av01") || ContainsAscii(tail, "av01");
    }

    private static bool HasIsoBmffVideoIndicators(ReadOnlySpan<byte> header, ReadOnlySpan<byte> tail)
    {
        if (header.Length >= 12)
        {
            var major = header.Slice(8, 4);
            if (MatchesFourCc(major, "qt  ") || MatchesFourCc(major, "M4V ") ||
                MatchesFourCc(major, "avc1") || MatchesFourCc(major, "hev1") || MatchesFourCc(major, "hvc1"))
            {
                return true;
            }
        }
        return HasIsoBmffVideoTrackMarker(header, tail);
    }

    private static bool ContainsEbmlVideoCodec(ReadOnlySpan<byte> data)
    {
        return ContainsAscii(data, "V_VP8") || ContainsAscii(data, "V_VP9") ||
               ContainsAscii(data, "V_AV1") || ContainsAscii(data, "V_MPEG4");
    }

    private static bool ContainsEbmlAudioCodec(ReadOnlySpan<byte> data)
    {
        return ContainsAscii(data, "A_OPUS") || ContainsAscii(data, "A_VORBIS") ||
               ContainsAscii(data, "A_AAC") || ContainsAscii(data, "A_MPEG");
    }

    private static bool MatchesFourCc(ReadOnlySpan<byte> span, string fourCc)
    {
        return span.Length == 4 &&
               span[0] == (byte)fourCc[0] &&
               span[1] == (byte)fourCc[1] &&
               span[2] == (byte)fourCc[2] &&
               span[3] == (byte)fourCc[3];
    }

    private static bool ContainsAscii(ReadOnlySpan<byte> haystack, string needle)
    {
        if (haystack.Length < needle.Length || needle.Length == 0) return false;
        Span<byte> pattern = stackalloc byte[needle.Length];
        for (int i = 0; i < needle.Length; i++) pattern[i] = (byte)needle[i];
        return haystack.IndexOf(pattern) >= 0;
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
