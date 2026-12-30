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

using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Platforms;

namespace XiaoPang.Core.Douyin;

public sealed record AudioPayloadValidationResult(
    bool IsValid,
    string? DetectedExtension = null,
    string? RejectReason = null);

public readonly record struct IsoBmffTrackSummary(
    bool IsIsoBmff,
    bool HasMoov,
    bool HasVideoTrack,
    bool HasAudioTrack,
    string MajorBrand,
    bool HasAudioOnlyBrand);

/// <summary>
/// 音频类型防护与媒体容器校验（纯逻辑，无 UI/网络/外部进程依赖）：
/// 1. 任何解析器拿到的 URL，若响应 Content-Type 以 <c>audio/</c> 开头或扩展名是
///    <c>mp3</c> / <c>m4a</c> / <c>aac</c>，一律不得当作视频处理，不得进入视频下载路径或保存为 <c>.mp4</c>。
/// 2. 对本地 MP4/MOV 文件进行有界 ISO-BMFF (<c>moov/trak/mdia/hdlr</c>) 容器解析（支持大文件跳过 <c>mdat</c> 与尾部 <c>moov</c>），
///    正向确认真实视频轨 (<c>hdlr=vide</c>) 或纯音频轨 (<c>hdlr=soun</c>)，防止通用 <c>isom</c> 音频 MP4 伪装成视频或视频伪装成音频。
/// 3. 按真实检测到的容器格式决定最终音频扩展名（不将 FLAC/OGG/WAV/AAC/WebM 冒充为 mp3/m4a），拒绝 HTML/JSON/文本/视频/随机数据。
/// 4. 统一校验 URL 动图缓存路径与 Pixiv Ugoira 本地合成路径。
/// </summary>
public static class AudioMediaGuard
{
    private static readonly HashSet<string> AudioExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "mp3", "m4a", "aac"
    };

    private static readonly HashSet<string> ReplaceableMediaExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "mp4", "mov", "flv", "mkv", "webm", "m4v", "ts",
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "mka", "audio"
    };

    private static readonly HashSet<string> ValidIsoBmffTopLevelTypes = new(StringComparer.Ordinal)
    {
        "ftyp", "moov", "mdat", "free", "skip", "wide", "pnot", "uuid",
        "meta", "styp", "moof", "mfra", "pdin", "emsg", "sidx", "prft"
    };

    private const int MaxIsoBmffBoxesVisited = 1024;
    private const int MaxIsoBmffDepth = 6;
    private const int HeaderReadBytes = 65_536;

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
        return ApplyDetectedAudioExtension(fileName, ext);
    }

    /// <summary>
    /// 用真实探测到的音频容器扩展名生成最终文件名（不将其他容器强行改名为 mp3/m4a）。
    /// </summary>
    public static string ApplyDetectedAudioExtension(string? fileName, string detectedExtension)
    {
        var cleanExt = (detectedExtension ?? string.Empty).Trim().TrimStart('.').ToLowerInvariant();
        var trimmed = string.IsNullOrWhiteSpace(fileName) ? "audio" : fileName.Trim();
        if (string.IsNullOrEmpty(cleanExt))
        {
            return trimmed;
        }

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

        return $"{stem}.{cleanExt}";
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

    /// <summary>生成 Pixiv Ugoira 本地合成动图在预览缓存目录内的准确文件名。</summary>
    public static string BuildPixivUgoiraCacheFileName(string workId)
    {
        var safeWorkId = SaveArchivePolicy.SanitizePathSegment(workId, "ugoira", maxLength: 32);
        return $"pixiv_ugoira_{safeWorkId}.mp4";
    }

    public static bool IsPathInsideDirectory(string? candidatePath, string? rootDir)
    {
        if (string.IsNullOrWhiteSpace(candidatePath) || string.IsNullOrWhiteSpace(rootDir))
        {
            return false;
        }

        try
        {
            var fullRoot = Path.GetFullPath(rootDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                + Path.DirectorySeparatorChar;
            var fullCandidate = Path.GetFullPath(candidatePath);
            return fullCandidate.StartsWith(fullRoot, StringComparison.OrdinalIgnoreCase);
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// 共用的可信本地动图缓存路径核验（预览加载与保存复用共走此路径）：
    /// - 有 <paramref name="motionUrl"/> 时：仅允许预览目录内对应「平台 + 作品 + 页码 + URL 哈希」的准确文件，且通过真实视频轨校验；
    /// - 无 <paramref name="motionUrl"/> 时：仅允许 Pixiv 平台第 1 页且匹配当前作品 <c>pixiv_ugoira_{safeWorkId}.mp4</c> 的准确文件，且通过真实视频轨校验；
    /// - 任何目录外路径、跨平台/跨作品/错页路径或伪视频文件均返回 null。
    /// </summary>
    public static string? ResolveTrustedLocalMotionFile(
        GalleryPlatform platform,
        string workId,
        int pageIndex,
        string? motionUrl,
        string? candidatePath,
        string previewCacheDir)
    {
        if (string.IsNullOrWhiteSpace(candidatePath) ||
            string.IsNullOrWhiteSpace(previewCacheDir) ||
            string.IsNullOrWhiteSpace(workId) ||
            pageIndex <= 0 ||
            string.IsNullOrEmpty(SaveArchivePolicy.SanitizePathSegment(workId, string.Empty, maxLength: 32)))
        {
            return null;
        }

        if (!IsPathInsideDirectory(candidatePath, previewCacheDir))
        {
            return null;
        }

        string expectedFileName;
        if (!string.IsNullOrWhiteSpace(motionUrl))
        {
            if (IsAudioExtension(motionUrl))
            {
                return null;
            }
            expectedFileName = BuildMotionCacheFileName(platform, workId, pageIndex, motionUrl);
        }
        else
        {
            // 无 URL 的本地合成动图仅放行 Pixiv Ugoira 当前作品第 1 页
            if (platform != GalleryPlatform.Pixiv || pageIndex != 1)
            {
                return null;
            }
            expectedFileName = BuildPixivUgoiraCacheFileName(workId);
        }

        try
        {
            var expectedFullPath = Path.GetFullPath(Path.Combine(previewCacheDir, expectedFileName));
            var candidateFullPath = Path.GetFullPath(candidatePath);
            if (!string.Equals(candidateFullPath, expectedFullPath, StringComparison.OrdinalIgnoreCase))
            {
                return null;
            }

            return IsValidMotionVideoFile(candidateFullPath) ? candidateFullPath : null;
        }
        catch
        {
            return null;
        }
    }

    /// <summary>
    /// 校验已落盘的音频临时文件并按真实容器格式生成最终文件名（不信任 URL/MIME 后缀）；不合格时抛 <see cref="InvalidDataException"/>。
    /// </summary>
    public static string ResolveValidatedAudioFileName(string tempPath, string? fileStem, string? contentType, string? url)
    {
        var validation = ValidateAudioFile(tempPath, contentType, url);
        if (!validation.IsValid || string.IsNullOrWhiteSpace(validation.DetectedExtension))
        {
            throw new InvalidDataException(validation.RejectReason ?? "背景音乐内容校验失败，已取消保存。");
        }
        return ApplyDetectedAudioExtension(fileStem, validation.DetectedExtension);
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
    /// 基于文件头（及可选文件尾）字节与 Content-Type 校验真实音频内容并返回真实容器扩展名：
    /// 拒绝 HTML/JSON/纯文本/图片/视频/不可识别随机数据，且不把 FLAC/OGG/WAV/AAC/WebM 冒充为 mp3/m4a。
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

        if (LooksLikeObviousVideoContainer(headerBytes))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为视频流/视频容器，已拒绝按音频保存。");
        }

        // ID3v2 MP3
        if (IsValidId3Header(headerBytes))
        {
            return new AudioPayloadValidationResult(true, "mp3");
        }

        // Ogg（返回真实 ogg，绝不改后缀冒充 mp3/m4a）
        if (headerBytes.Length >= 4 && MatchesFourCc(headerBytes[..4], "OggS"))
        {
            if (ContainsAscii(headerBytes, "theora") || ContainsAscii(headerBytes, "VP80"))
            {
                return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为 Ogg 视频，不是纯音频。");
            }
            return new AudioPayloadValidationResult(true, "ogg");
        }

        // FLAC（返回真实 flac）
        if (headerBytes.Length >= 4 && MatchesFourCc(headerBytes[..4], "fLaC"))
        {
            return new AudioPayloadValidationResult(true, "flac");
        }

        // WAV（返回真实 wav）
        if (headerBytes.Length >= 12 &&
            MatchesFourCc(headerBytes[..4], "RIFF") &&
            MatchesFourCc(headerBytes.Slice(8, 4), "WAVE"))
        {
            return new AudioPayloadValidationResult(true, "wav");
        }

        // ISO BMFF (M4A / 通用 isom/mp42 音频容器，严格按 moov/trak/mdia/hdlr 判定)
        if (LooksLikeIsoBmffHeader(headerBytes))
        {
            var summary = InspectIsoBmffSpan(headerBytes, tailBytes);
            return EvaluateIsoBmffAudioSummary(summary);
        }

        // UTF-16 LE/BE 带 BOM 纯文本必须在 ADTS/MP3 帧同步前拦截（如 FF FE 7B 00）
        if (LooksLikeUtf16PlainText(headerBytes))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为纯文本，不是有效音频。");
        }

        // ADTS AAC 裸流（返回真实 aac，不冒充 mp3/m4a）
        if (IsAdtsAacFrame(headerBytes))
        {
            return new AudioPayloadValidationResult(true, "aac");
        }

        // 无 ID3 头的 MP3 帧同步（支持少量前导零填充）
        if (IsMp3Stream(headerBytes))
        {
            return new AudioPayloadValidationResult(true, "mp3");
        }

        // EBML (WebM/MKV 音频流：返回真实 webm/mka，不冒充 mp3/m4a)
        if (IsEbml(headerBytes))
        {
            if (ContainsEbmlVideoCodec(headerBytes) || ContainsEbmlVideoCodec(tailBytes))
            {
                return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为 WebM/MKV 视频，已拒绝按音频保存。");
            }
            if (ContainsEbmlAudioCodec(headerBytes) || ContainsEbmlAudioCodec(tailBytes))
            {
                var ext = ContainsAscii(headerBytes, "webm") ? "webm" : "mka";
                return new AudioPayloadValidationResult(true, ext);
            }
            return new AudioPayloadValidationResult(false, RejectReason: "响应容器未包含音频轨道标识。");
        }

        if (LooksLikePlainText(headerBytes))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为纯文本，不是有效音频。");
        }

        return new AudioPayloadValidationResult(false, RejectReason: "无法识别为有效音频内容，已拒绝保存。");
    }

    /// <summary>
    /// 校验本地音频临时文件（避免整读大文件：ISO-BMFF 通过 seek 直接定位 moov/trak/mdia/hdlr，其余格式仅读 64KB 头）。
    /// </summary>
    public static AudioPayloadValidationResult ValidateAudioFile(string filePath, string? contentType, string? url)
    {
        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath))
        {
            return new AudioPayloadValidationResult(false, RejectReason: "音频临时文件不存在。");
        }

        var headerCheck = ValidateAudioContentTypeHeader(contentType);
        if (!headerCheck.IsValid)
        {
            return headerCheck;
        }

        try
        {
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read);
            if (fs.Length <= 0)
            {
                return new AudioPayloadValidationResult(false, RejectReason: "音频内容为空。");
            }

            var head = ReadPrefix(fs, HeaderReadBytes);
            if (LooksLikeIsoBmffHeader(head))
            {
                fs.Position = 0;
                var summary = InspectIsoBmffTracks(fs);
                return EvaluateIsoBmffAudioSummary(summary);
            }

            var tail = IsEbml(head) && fs.Length > head.Length
                ? ReadSuffix(fs, HeaderReadBytes, head.Length)
                : Array.Empty<byte>();
            return ValidateAudioPayload(head, contentType, url, tail);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            return new AudioPayloadValidationResult(false, RejectReason: "无法读取音频临时文件进行校验。");
        }
    }

    /// <summary>
    /// 校验动图字节是否为真实视频：
    /// - MP4/MOV 等 ISO-BMFF 容器必须正向解析出 <c>moov/trak/mdia/hdlr=vide</c>（不认兼容品牌或随意字符串）；
    /// - 保留 GIF / WebM / FLV / AVI / MPEG-TS 正常校验，拒绝音频/HTML/JSON/文本/随机数据。
    /// </summary>
    public static bool IsValidMotionVideoPayload(ReadOnlySpan<byte> headerBytes, ReadOnlySpan<byte> tailBytes = default)
    {
        if (headerBytes.Length < 12)
        {
            return false;
        }

        if (LooksLikeHtmlOrXml(headerBytes) || LooksLikeJson(headerBytes))
        {
            return false;
        }

        // Reject known audio-only formats
        if (IsValidId3Header(headerBytes)) return false;
        if (MatchesFourCc(headerBytes[..4], "fLaC")) return false;
        if (MatchesFourCc(headerBytes[..4], "OggS") && !ContainsAscii(headerBytes, "theora") && !ContainsAscii(headerBytes, "VP80")) return false;
        if (MatchesFourCc(headerBytes[..4], "RIFF") && MatchesFourCc(headerBytes.Slice(8, 4), "WAVE")) return false;
        if (IsAdtsAacFrame(headerBytes) || IsMp3Stream(headerBytes)) return false;

        if (LooksLikeIsoBmffHeader(headerBytes))
        {
            var summary = InspectIsoBmffSpan(headerBytes, tailBytes);
            return summary.IsIsoBmff && summary.HasMoov && summary.HasVideoTrack;
        }

        if (IsEbml(headerBytes))
        {
            if (ContainsEbmlVideoCodec(headerBytes) || ContainsEbmlVideoCodec(tailBytes))
            {
                return true;
            }
            if (ContainsEbmlAudioCodec(headerBytes) || ContainsEbmlAudioCodec(tailBytes))
            {
                return false;
            }
            return ContainsAscii(headerBytes, "webm") || ContainsAscii(headerBytes, "matroska");
        }

        // FLV / AVI / MPEG-TS / GIF
        if (headerBytes[0] == (byte)'F' && headerBytes[1] == (byte)'L' && headerBytes[2] == (byte)'V' && headerBytes[3] == 0x01) return true;
        if (MatchesFourCc(headerBytes[..4], "RIFF") && MatchesFourCc(headerBytes.Slice(8, 4), "AVI ")) return true;
        if (IsMpegTs(headerBytes)) return true;
        if (headerBytes.Length >= 6 && MatchesFourCc(headerBytes[..4], "GIF8") &&
            (headerBytes[4] == (byte)'7' || headerBytes[4] == (byte)'9') && headerBytes[5] == (byte)'a')
        {
            return true;
        }

        return false;
    }

    /// <summary>
    /// 校验本地动图/视频文件（避免整读大文件：ISO-BMFF 通过 seek 跳过 mdat 直接解析 moov/trak/mdia/hdlr）。
    /// </summary>
    public static bool IsValidMotionVideoFile(string? filePath)
    {
        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath))
        {
            return false;
        }

        try
        {
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read);
            if (fs.Length < 12) return false;

            var head = ReadPrefix(fs, HeaderReadBytes);
            if (LooksLikeIsoBmffHeader(head))
            {
                fs.Position = 0;
                var summary = InspectIsoBmffTracks(fs);
                return summary.IsIsoBmff && summary.HasMoov && summary.HasVideoTrack;
            }

            if (IsEbml(head))
            {
                var tail = fs.Length > head.Length ? ReadSuffix(fs, 65_536, head.Length) : Array.Empty<byte>();
                return IsValidMotionVideoPayload(head, tail);
            }

            return IsValidMotionVideoPayload(head);
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// 有界 ISO-BMFF 容器解析：仅遍历顶层 box 并进入 <c>moov -> trak -> mdia -> hdlr</c>，
    /// 使用 <see cref="Stream.Seek"/> 跳过任意大小的 <c>mdat</c>（不整读大文件），支持尾部 <c>moov</c>。
    /// </summary>
    public static IsoBmffTrackSummary InspectIsoBmffTracks(Stream stream)
    {
        if (!stream.CanSeek || stream.Length < 12)
        {
            return default;
        }

        var state = new IsoBmffScanState();
        long fileLen = stream.Length;
        long pos = 0;
        bool sawFtyp = false;
        bool sawValidFirstBox = false;
        int topIndex = 0;

        while (pos + 8 <= fileLen && state.BoxesVisited < MaxIsoBmffBoxesVisited)
        {
            if (!TryReadBoxHeader(stream, pos, fileLen, out var type, out var headerSize, out var boxEnd))
            {
                break;
            }
            state.BoxesVisited++;

            if (topIndex == 0)
            {
                sawValidFirstBox = ValidIsoBmffTopLevelTypes.Contains(type);
                if (!sawValidFirstBox)
                {
                    return default;
                }
            }
            topIndex++;

            if (type == "ftyp")
            {
                sawFtyp = true;
                ReadFtypBrands(stream, pos + headerSize, boxEnd, ref state);
            }
            else if (type == "moov")
            {
                state.HasMoov = true;
                ScanMoovChildren(stream, pos + headerSize, boxEnd, depth: 1, ref state);
            }

            if (boxEnd <= pos) break;
            pos = boxEnd;
        }

        bool isIsoBmff = sawFtyp || (sawValidFirstBox && state.HasMoov);
        return new IsoBmffTrackSummary(
            IsIsoBmff: isIsoBmff,
            HasMoov: state.HasMoov,
            HasVideoTrack: state.HasVideoTrack,
            HasAudioTrack: state.HasAudioTrack,
            MajorBrand: state.MajorBrand ?? string.Empty,
            HasAudioOnlyBrand: state.HasAudioOnlyBrand);
    }

    private struct IsoBmffScanState
    {
        public int BoxesVisited;
        public bool HasMoov;
        public bool HasVideoTrack;
        public bool HasAudioTrack;
        public string? MajorBrand;
        public bool HasAudioOnlyBrand;
    }

    private static IsoBmffTrackSummary InspectIsoBmffSpan(ReadOnlySpan<byte> headerBytes, ReadOnlySpan<byte> tailBytes)
    {
        IsoBmffTrackSummary summary;
        using (var headMs = new MemoryStream(headerBytes.ToArray(), writable: false))
        {
            summary = InspectIsoBmffTracks(headMs);
        }

        if (!summary.HasMoov && tailBytes.Length >= 8)
        {
            var tailArray = tailBytes.ToArray();
            if (TryFindAndScanMoovInBuffer(tailArray, out var tailHasVideo, out var tailHasAudio))
            {
                summary = summary with
                {
                    IsIsoBmff = summary.IsIsoBmff || LooksLikeIsoBmffHeader(headerBytes),
                    HasMoov = true,
                    HasVideoTrack = summary.HasVideoTrack || tailHasVideo,
                    HasAudioTrack = summary.HasAudioTrack || tailHasAudio
                };
            }
        }

        return summary;
    }

    private static bool TryFindAndScanMoovInBuffer(byte[] buffer, out bool hasVideo, out bool hasAudio)
    {
        hasVideo = false;
        hasAudio = false;
        Span<byte> moovTag = [(byte)'m', (byte)'o', (byte)'o', (byte)'v'];
        var span = buffer.AsSpan();
        int searchFrom = 4;
        while (searchFrom + 4 <= span.Length)
        {
            int rel = span[searchFrom..].IndexOf(moovTag);
            if (rel < 0) break;
            int boxStart = searchFrom + rel - 4;
            uint size32 = BinaryPrimitives.ReadUInt32BigEndian(span.Slice(boxStart, 4));
            long headerSize;
            long boxEnd;
            if (size32 == 0)
            {
                headerSize = 8;
                boxEnd = buffer.Length;
            }
            else if (size32 == 1)
            {
                if (boxStart + 16 > buffer.Length)
                {
                    searchFrom = searchFrom + rel + 1;
                    continue;
                }
                ulong size64 = BinaryPrimitives.ReadUInt64BigEndian(span.Slice(boxStart + 8, 8));
                if (size64 < 16 || size64 > (ulong)(buffer.Length - boxStart))
                {
                    searchFrom = searchFrom + rel + 1;
                    continue;
                }
                headerSize = 16;
                boxEnd = boxStart + (long)size64;
            }
            else if (size32 >= 8 && boxStart + (long)size32 <= buffer.Length)
            {
                headerSize = 8;
                boxEnd = boxStart + (long)size32;
            }
            else
            {
                searchFrom = searchFrom + rel + 1;
                continue;
            }

            if (boxEnd > boxStart + headerSize)
            {
                using var ms = new MemoryStream(buffer, writable: false);
                var state = new IsoBmffScanState { HasMoov = true };
                ScanMoovChildren(ms, boxStart + headerSize, boxEnd, depth: 1, ref state);
                if (state.HasVideoTrack || state.HasAudioTrack)
                {
                    hasVideo = state.HasVideoTrack;
                    hasAudio = state.HasAudioTrack;
                    return true;
                }
            }
            searchFrom = searchFrom + rel + 1;
        }
        return false;
    }

    private static AudioPayloadValidationResult EvaluateIsoBmffAudioSummary(IsoBmffTrackSummary summary)
    {
        if (!summary.IsIsoBmff)
        {
            return new AudioPayloadValidationResult(false, RejectReason: "容器结构损坏，无法识别为有效音频。");
        }

        if (summary.HasVideoTrack ||
            summary.MajorBrand is "qt  " or "M4V " or "avc1" or "hev1" or "hvc1")
        {
            return new AudioPayloadValidationResult(false, RejectReason: "响应实际内容为 MP4/MOV 视频，已拒绝按音频保存。");
        }

        if (summary.HasMoov && summary.HasAudioTrack)
        {
            return new AudioPayloadValidationResult(true, "m4a");
        }

        return new AudioPayloadValidationResult(false, RejectReason: "MP4 容器未包含可识别的纯音频轨，已拒绝保存。");
    }

    private static void ReadFtypBrands(Stream stream, long payloadStart, long boxEnd, ref IsoBmffScanState state)
    {
        if (boxEnd - payloadStart < 4) return;
        Span<byte> brandBuf = stackalloc byte[4];
        stream.Position = payloadStart;
        if (ReadExact(stream, brandBuf) != 4) return;
        var major = Encoding.ASCII.GetString(brandBuf);
        state.MajorBrand = major;
        if (major is "M4A " or "M4B " or "F4A ")
        {
            state.HasAudioOnlyBrand = true;
        }

        long compatEnd = Math.Min(boxEnd, payloadStart + 128);
        for (long off = payloadStart + 8; off + 4 <= compatEnd; off += 4)
        {
            stream.Position = off;
            if (ReadExact(stream, brandBuf) != 4) break;
            var compat = Encoding.ASCII.GetString(brandBuf);
            if (compat is "M4A " or "M4B " or "F4A ")
            {
                state.HasAudioOnlyBrand = true;
            }
        }
    }

    private static void ScanMoovChildren(Stream stream, long start, long end, int depth, ref IsoBmffScanState state)
    {
        if (depth > MaxIsoBmffDepth) return;
        long pos = start;
        while (pos + 8 <= end && state.BoxesVisited < MaxIsoBmffBoxesVisited)
        {
            if (!TryReadBoxHeader(stream, pos, end, out var type, out var headerSize, out var boxEnd))
            {
                break;
            }
            state.BoxesVisited++;

            if (type == "trak")
            {
                ScanTrakChildren(stream, pos + headerSize, boxEnd, depth + 1, ref state);
            }

            if (boxEnd <= pos) break;
            pos = boxEnd;
        }
    }

    private static void ScanTrakChildren(Stream stream, long start, long end, int depth, ref IsoBmffScanState state)
    {
        if (depth > MaxIsoBmffDepth) return;
        long pos = start;
        while (pos + 8 <= end && state.BoxesVisited < MaxIsoBmffBoxesVisited)
        {
            if (!TryReadBoxHeader(stream, pos, end, out var type, out var headerSize, out var boxEnd))
            {
                break;
            }
            state.BoxesVisited++;

            if (type == "mdia")
            {
                ScanMdiaChildren(stream, pos + headerSize, boxEnd, depth + 1, ref state);
            }

            if (boxEnd <= pos) break;
            pos = boxEnd;
        }
    }

    private static void ScanMdiaChildren(Stream stream, long start, long end, int depth, ref IsoBmffScanState state)
    {
        if (depth > MaxIsoBmffDepth) return;
        Span<byte> handlerType = stackalloc byte[4];
        long pos = start;
        while (pos + 8 <= end && state.BoxesVisited < MaxIsoBmffBoxesVisited)
        {
            if (!TryReadBoxHeader(stream, pos, end, out var type, out var headerSize, out var boxEnd))
            {
                break;
            }
            state.BoxesVisited++;

            if (type == "hdlr")
            {
                long payloadStart = pos + headerSize;
                // ISO 14496-12 hdlr FullBox: version(1) + flags(3) + pre_defined(4) + handler_type(4)
                if (boxEnd - payloadStart >= 12)
                {
                    stream.Position = payloadStart + 8;
                    if (ReadExact(stream, handlerType) == 4)
                    {
                        if (MatchesFourCc(handlerType, "vide"))
                        {
                            state.HasVideoTrack = true;
                        }
                        else if (MatchesFourCc(handlerType, "soun"))
                        {
                            state.HasAudioTrack = true;
                        }
                    }
                }
            }

            if (boxEnd <= pos) break;
            pos = boxEnd;
        }
    }

    private static bool TryReadBoxHeader(
        Stream stream,
        long pos,
        long parentEnd,
        out string type,
        out long headerSize,
        out long boxEnd)
    {
        type = string.Empty;
        headerSize = 0;
        boxEnd = pos;
        if (pos < 0 || parentEnd - pos < 8) return false;

        Span<byte> hdr = stackalloc byte[8];
        stream.Position = pos;
        if (ReadExact(stream, hdr) != 8) return false;

        uint size32 = BinaryPrimitives.ReadUInt32BigEndian(hdr[..4]);
        // Validate printable ASCII box type
        for (int i = 4; i < 8; i++)
        {
            if (hdr[i] < 0x20 || hdr[i] > 0x7E) return false;
        }
        type = Encoding.ASCII.GetString(hdr.Slice(4, 4));

        long boxSize;
        if (size32 == 1)
        {
            if (parentEnd - pos < 16) return false;
            Span<byte> ext = stackalloc byte[8];
            if (ReadExact(stream, ext) != 8) return false;
            ulong size64 = BinaryPrimitives.ReadUInt64BigEndian(ext);
            if (size64 < 16 || size64 > (ulong)(parentEnd - pos)) return false;
            headerSize = 16;
            boxSize = (long)size64;
        }
        else if (size32 == 0)
        {
            headerSize = 8;
            boxSize = parentEnd - pos;
        }
        else
        {
            if (size32 < 8 || size32 > parentEnd - pos) return false;
            headerSize = 8;
            boxSize = size32;
        }

        boxEnd = pos + boxSize;
        return true;
    }

    private static int ReadExact(Stream stream, Span<byte> buffer)
    {
        int total = 0;
        while (total < buffer.Length)
        {
            int n = stream.Read(buffer[total..]);
            if (n <= 0) break;
            total += n;
        }
        return total;
    }

    private static byte[] ReadPrefix(Stream stream, int maxBytes)
    {
        stream.Position = 0;
        int len = (int)Math.Min(stream.Length, maxBytes);
        var buf = new byte[len];
        int read = ReadExact(stream, buf);
        if (read != len) Array.Resize(ref buf, read);
        return buf;
    }

    private static byte[] ReadSuffix(Stream stream, int maxBytes, long alreadyReadPrefix)
    {
        long available = stream.Length - alreadyReadPrefix;
        if (available <= 0) return Array.Empty<byte>();
        int len = (int)Math.Min(available, maxBytes);
        stream.Position = stream.Length - len;
        var buf = new byte[len];
        int read = ReadExact(stream, buf);
        if (read != len) Array.Resize(ref buf, read);
        return buf;
    }

    private static bool LooksLikeIsoBmffHeader(ReadOnlySpan<byte> header)
    {
        if (header.Length < 12) return false;
        if (MatchesFourCc(header.Slice(4, 4), "ftyp")) return true;
        // QuickTime MOV without leading ftyp (starts with wide/mdat/free/moov/pnot)
        uint size32 = BinaryPrimitives.ReadUInt32BigEndian(header[..4]);
        if (size32 >= 8 || size32 == 0 || size32 == 1)
        {
            var type = header.Slice(4, 4);
            if (MatchesFourCc(type, "moov") || MatchesFourCc(type, "wide") ||
                MatchesFourCc(type, "mdat") || MatchesFourCc(type, "free") ||
                MatchesFourCc(type, "pnot"))
            {
                return true;
            }
        }
        return false;
    }

    private static bool IsValidId3Header(ReadOnlySpan<byte> data)
    {
        if (data.Length < 10) return false;
        return data[0] == (byte)'I' && data[1] == (byte)'D' && data[2] == (byte)'3' &&
               data[3] is >= 2 and <= 4 && data[4] < 0xFF &&
               (data[6] & 0x80) == 0 && (data[7] & 0x80) == 0 &&
               (data[8] & 0x80) == 0 && (data[9] & 0x80) == 0;
    }

    private static bool LooksLikeUtf16PlainText(ReadOnlySpan<byte> data)
    {
        if (data.Length < 6) return false;
        bool isLe = data[0] == 0xFF && data[1] == 0xFE;
        bool isBe = data[0] == 0xFE && data[1] == 0xFF;
        if (!isLe && !isBe) return false;
        int limit = Math.Min(data.Length, 256);
        int pairs = 0;
        int printable = 0;
        for (int i = 2; i + 1 < limit; i += 2)
        {
            int ch = isLe
                ? data[i] | (data[i + 1] << 8)
                : (data[i] << 8) | data[i + 1];
            pairs++;
            if ((ch >= 0x20 && ch <= 0x7E) || ch == '\t' || ch == '\r' || ch == '\n')
            {
                printable++;
            }
        }
        return pairs >= 2 && printable * 100 >= pairs * 85;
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
        if (data.Length >= 3 && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF) return true;
        if (data.Length >= 8 && data[0] == 0x89 && data[1] == (byte)'P' && data[2] == (byte)'N' && data[3] == (byte)'G') return true;
        if (data.Length >= 6 && MatchesFourCc(data[..4], "GIF8")) return true;
        if (data.Length >= 12 && MatchesFourCc(data[..4], "RIFF") && MatchesFourCc(data.Slice(8, 4), "WEBP")) return true;
        return false;
    }

    private static bool LooksLikeObviousVideoContainer(ReadOnlySpan<byte> header)
    {
        if (header.Length >= 4 && header[0] == (byte)'F' && header[1] == (byte)'L' && header[2] == (byte)'V' && header[3] == 0x01)
            return true;
        if (header.Length >= 12 && MatchesFourCc(header[..4], "RIFF") && MatchesFourCc(header.Slice(8, 4), "AVI "))
            return true;
        if (header.Length >= 4 && header[0] == 0x30 && header[1] == 0x26 && header[2] == 0xB2 && header[3] == 0x75)
            return true;
        if (IsMpegTs(header))
            return true;
        return false;
    }

    private static bool IsMpegTs(ReadOnlySpan<byte> header) =>
        header.Length >= 377 && header[0] == 0x47 && header[188] == 0x47 && header[376] == 0x47;

    private static bool IsEbml(ReadOnlySpan<byte> header) =>
        header.Length >= 4 && header[0] == 0x1A && header[1] == 0x45 && header[2] == 0xDF && header[3] == 0xA3;

    private static bool IsAdtsAacFrame(ReadOnlySpan<byte> header)
    {
        if (header.Length < 7) return false;
        if (header[0] != 0xFF || (header[1] & 0xF6) != 0xF0) return false;
        int sampleFreqIdx = (header[2] >> 2) & 0x0F;
        if (sampleFreqIdx >= 13) return false;
        int frameLen = ((header[3] & 0x03) << 11) | (header[4] << 3) | ((header[5] >> 5) & 0x07);
        if (frameLen < 7) return false;
        if (frameLen + 2 <= header.Length)
        {
            if (header[frameLen] != 0xFF || (header[frameLen + 1] & 0xF6) != 0xF0)
            {
                return false;
            }
        }
        return true;
    }

    private static bool IsMp3Stream(ReadOnlySpan<byte> header)
    {
        int offset = 0;
        if (!IsMp3FrameSyncAt(header, 0))
        {
            int maxZero = Math.Min(header.Length - 4, 1024);
            while (offset < maxZero && header[offset] == 0) offset++;
            if (offset == 0 || !IsMp3FrameSyncAt(header, offset)) return false;
        }

        // 若缓冲区足够长，进一步验证下一帧同步以防止随机数据偶发撞中 0xFF 0xFB
        int frameLen = TryComputeMpegAudioFrameLength(header, offset);
        if (frameLen > 0 && offset + frameLen + 4 <= header.Length)
        {
            return IsMp3FrameSyncAt(header, offset + frameLen);
        }

        return true;
    }

    private static bool IsMp3FrameSyncAt(ReadOnlySpan<byte> header, int offset)
    {
        if (offset + 4 > header.Length) return false;
        if (header[offset] != 0xFF || (header[offset + 1] & 0xE0) != 0xE0) return false;
        var versionBits = (header[offset + 1] >> 3) & 0x03;
        var layerBits = (header[offset + 1] >> 1) & 0x03;
        var bitrateIndex = (header[offset + 2] >> 4) & 0x0F;
        var sampleRateIndex = (header[offset + 2] >> 2) & 0x03;
        return versionBits != 0x01 && layerBits != 0x00 &&
               bitrateIndex != 0x00 && bitrateIndex != 0x0F &&
               sampleRateIndex != 0x03;
    }

    private static int TryComputeMpegAudioFrameLength(ReadOnlySpan<byte> header, int offset)
    {
        if (offset + 4 > header.Length) return -1;
        int versionBits = (header[offset + 1] >> 3) & 0x03;
        int layerBits = (header[offset + 1] >> 1) & 0x03;
        int bitrateIdx = (header[offset + 2] >> 4) & 0x0F;
        int srIdx = (header[offset + 2] >> 2) & 0x03;
        int padding = (header[offset + 2] >> 1) & 0x01;

        // Only compute exact frame size for MPEG-1 Layer III (most common MP3)
        if (versionBits != 0x03 || layerBits != 0x01) return -1;
        int[] bitrates = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0];
        int[] sampleRates = [44100, 48000, 32000, 0];
        int br = bitrates[bitrateIdx];
        int sr = sampleRates[srIdx];
        if (br <= 0 || sr <= 0) return -1;
        return (144_000 * br) / sr + padding;
    }

    private static bool ContainsEbmlVideoCodec(ReadOnlySpan<byte> data) =>
        ContainsAscii(data, "V_VP8") || ContainsAscii(data, "V_VP9") ||
        ContainsAscii(data, "V_AV1") || ContainsAscii(data, "V_MPEG4") ||
        ContainsAscii(data, "V_MPEGH") || ContainsAscii(data, "V_MPEG2") ||
        ContainsAscii(data, "V_THEORA");

    private static bool ContainsEbmlAudioCodec(ReadOnlySpan<byte> data) =>
        ContainsAscii(data, "A_OPUS") || ContainsAscii(data, "A_VORBIS") ||
        ContainsAscii(data, "A_AAC") || ContainsAscii(data, "A_MPEG");

    private static bool MatchesFourCc(ReadOnlySpan<byte> span, string fourCc) =>
        span.Length == 4 &&
        span[0] == (byte)fourCc[0] &&
        span[1] == (byte)fourCc[1] &&
        span[2] == (byte)fourCc[2] &&
        span[3] == (byte)fourCc[3];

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
