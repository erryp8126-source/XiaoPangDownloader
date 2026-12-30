/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.network.video

import com.yunx.app.data.download.DownloadPlatform
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

enum class AudioPayloadRejectReason {
    EMPTY,
    HTML_OR_XML,
    JSON,
    PLAIN_TEXT,
    IMAGE,
    VIDEO,
    UNSUPPORTED_OR_INVALID
}

data class AudioPayloadValidationResult(
    val isValid: Boolean,
    val detectedExtension: String? = null,
    val rejectReason: AudioPayloadRejectReason? = null
)

sealed interface DownloadedMediaGuardDecision {
    /** 允许保存，[resolvedFileName] 为按真实内容修正后的最终相对文件名。 */
    data class Allow(val resolvedFileName: String) : DownloadedMediaGuardDecision

    /** 仅针对视频平台音频任务在真实内容不合格时拒绝落盘，不污染网盘/普通文件。 */
    data class Reject(val reason: AudioPayloadRejectReason) : DownloadedMediaGuardDecision
}

/**
 * 纯 Kotlin 媒体轨道样本读取抽象（兼容 Android API 24+ `MediaExtractor`，不使用 API 28+ `sampleSize`）。
 */
interface VideoTrackSampleSource : AutoCloseable {
    val trackCount: Int
    fun getTrackMime(trackIndex: Int): String?
    fun getTrackMaxInputSize(trackIndex: Int): Int = -1
    fun selectTrack(trackIndex: Int)
    fun unselectTrack(trackIndex: Int)
    val sampleTrackIndex: Int
    fun readSampleData(buffer: java.nio.ByteBuffer): Int
    fun advance(): Boolean
    override fun close()
}

/**
 * 音频类型防护（纯 Kotlin，不依赖 Android/OkHttp）：
 *
 * 1. 任何解析器拿到的 URL，若响应 `Content-Type` 以 `audio/` 开头，或 URL 路径扩展名是
 *    `.mp3` / `.m4a` / `.aac`，一律不得当作视频处理，不得进入视频下载路径，也不得以 `.mp4` 命名保存。
 * 2. 背景音乐 / 音频文件落盘前按真实字节容器校验并决定最终扩展名，拒绝 HTTP 200 HTML/JSON/纯文本/图片/视频，
 *    同时绝不将其他容器仅靠改后缀冒充 `.mp3`/`.m4a`。
 */
object AudioMediaGuard {

    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac")
    private val AUDIO_FILE_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "flac", "wav", "mka")
    private val REPLACEABLE_MEDIA_EXTENSIONS = setOf(
        "mp4", "mov", "flv", "mkv", "webm", "m4v", "ts",
        "mp3", "m4a", "aac", "ogg", "flac", "wav", "mka"
    )

    private const val HEAD_SCAN_BYTES = 65_536
    private const val TAIL_SCAN_BYTES = 262_144

    internal const val MIN_VIDEO_SAMPLE_BUFFER_BYTES = 64 * 1024
    internal const val DEFAULT_INITIAL_VIDEO_SAMPLE_BUFFER_BYTES = 256 * 1024
    internal const val MAX_VIDEO_SAMPLE_BUFFER_BYTES = 8 * 1024 * 1024
    internal const val MAX_VIDEO_SAMPLE_PROBE_STEPS = 8

    /** 提取 URL 路径末段的文件扩展名（小写、不含点；无扩展名返回空串）。 */
    fun extractUrlExtension(url: String): String {
        val clean = url.trim().substringBefore('#').substringBefore('?')
        if (clean.isEmpty()) return ""
        val afterScheme = clean.substringAfter("://", clean)
        val slash = afterScheme.lastIndexOf('/')
        if (slash < 0 || slash == afterScheme.lastIndex) return ""
        val segment = afterScheme.substring(slash + 1)
        val dot = segment.lastIndexOf('.')
        if (dot <= 0 || dot == segment.lastIndex) return ""
        return segment.substring(dot + 1).lowercase(Locale.ROOT)
    }

    /** URL 扩展名是否明确为音频（mp3 / m4a / aac）。 */
    fun isAudioExtension(url: String): Boolean = extractUrlExtension(url) in AUDIO_EXTENSIONS

    /** HTTP `Content-Type` 是否以 `audio/` 开头（忽略参数与大小写）。 */
    fun isAudioContentType(contentType: String?): Boolean {
        val mediaType = normalizeMediaType(contentType)
        return mediaType.startsWith("audio/")
    }

    /** 任一命中（Content-Type 以 `audio/` 开头或 URL 扩展名为 mp3/m4a/aac）即视为音频资源。 */
    fun isAudioResource(url: String, contentType: String? = null): Boolean =
        isAudioContentType(contentType) || isAudioExtension(url)

    /** 文件名是否以音频扩展名结尾（保留目录前缀，只看末段文件名）。 */
    fun isAudioFileName(fileName: String): Boolean {
        val leaf = fileName.trim().substringAfterLast('/').substringAfterLast('\\')
        val dot = leaf.lastIndexOf('.')
        if (dot <= 0 || dot == leaf.lastIndex) return false
        return leaf.substring(dot + 1).lowercase(Locale.ROOT) in AUDIO_FILE_EXTENSIONS
    }

    /**
     * 判断音频保存扩展名（返回 `"mp3"` 或 `"m4a"`，绝不返回 `"mp4"`）：
     * 1. 优先依据 `Content-Type`（`audio/mpeg` / `audio/mp3` → `mp3`；`audio/mp4` / `audio/m4a` / `audio/x-m4a` / `audio/aac` → `m4a`）；
     * 2. 其次依据 URL 扩展名（`mp3` → `mp3`；`m4a` / `aac` → `m4a`）；
     * 3. 均无法判定时回退 `mp3`。
     */
    fun resolveAudioExtension(url: String, contentType: String? = null): String {
        val mediaType = normalizeMediaType(contentType)
        when (mediaType) {
            "audio/mpeg", "audio/mp3", "audio/x-mpeg", "audio/mpeg3" -> return "mp3"
            "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/aacp", "audio/x-aac" -> return "m4a"
        }
        if (mediaType.startsWith("audio/")) {
            if ("mp4" in mediaType || "m4a" in mediaType || "aac" in mediaType) return "m4a"
            if ("mpeg" in mediaType || "mp3" in mediaType) return "mp3"
        }
        return when (extractUrlExtension(url)) {
            "mp3" -> "mp3"
            "m4a", "aac" -> "m4a"
            else -> "mp3"
        }
    }

    /** 若音频文件名误带 `.mp4` 等视频后缀，强制改写为 `.mp3` 或 `.m4a`（保留相对目录前缀）。 */
    fun ensureAudioFileName(fileName: String, url: String, contentType: String? = null): String {
        val ext = resolveAudioExtension(url, contentType)
        return applyDetectedAudioExtension(fileName, ext)
    }

    /**
     * 用校验出的实际容器扩展名改写文件名（保留相对目录前缀，例如 `专辑/bgm.mp3` → `专辑/bgm.m4a`）。
     */
    fun applyDetectedAudioExtension(fileName: String, detectedExtension: String): String {
        val cleanExt = detectedExtension.trim().trimStart('.').lowercase(Locale.ROOT)
        if (cleanExt.isEmpty()) return fileName
        val trimmed = fileName.trim().ifEmpty { "audio" }
        val slash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        val dirPrefix = if (slash >= 0) trimmed.substring(0, slash + 1) else ""
        val leaf = if (slash >= 0) trimmed.substring(slash + 1).ifEmpty { "audio" } else trimmed
        val dot = leaf.lastIndexOf('.')
        val stem = if (dot > 0) {
            val currentExt = leaf.substring(dot + 1).lowercase(Locale.ROOT)
            if (currentExt in REPLACEABLE_MEDIA_EXTENSIONS) {
                leaf.substring(0, dot)
            } else {
                leaf
            }
        } else {
            leaf
        }
        return "$dirPrefix$stem.$cleanExt"
    }

    /**
     * 对任意解析结果执行 `audio/` 防护（保持原有单回调源兼容：`sanitizeParseResult(raw) { ... }` 与
     * `sanitizeParseResult(raw, { ... })` 均唯一绑定到 [contentTypeProvider]）。
     */
    fun sanitizeParseResult(
        result: VideoParseResult,
        contentTypeProvider: (VideoMedia) -> String? = { null }
    ): VideoParseResult = sanitizeParseResult(
        result = result,
        contentTypeProvider = contentTypeProvider,
        motionContentTypeProvider = { null }
    )

    /**
     * 对任意解析结果执行 `audio/` 防护（显式三参重载，无多余默认值以免与双参调用产生重载歧义）：
     * - [contentTypeProvider] 仅用于探测 [VideoMediaKind.VIDEO] / [VideoMediaKind.AUDIO] 主资源类型；
     * - [motionContentTypeProvider] 独立用于探测无扩展名 [VideoMediaKind.IMAGE] 的 `motionUrl` 响应类型。
     */
    fun sanitizeParseResult(
        result: VideoParseResult,
        contentTypeProvider: (VideoMedia) -> String?,
        motionContentTypeProvider: (VideoMedia) -> String?
    ): VideoParseResult {
        val cleaned = result.medias.mapNotNull { media ->
            when (media.kind) {
                VideoMediaKind.VIDEO -> {
                    val ct = contentTypeProvider(media)
                    if (isAudioResource(media.url, ct)) null else media
                }
                VideoMediaKind.IMAGE -> {
                    val motionCt = if (media.motionUrl.isNotBlank()) motionContentTypeProvider(media) else null
                    if (media.motionUrl.isNotBlank() && isAudioResource(media.motionUrl, motionCt)) {
                        media.copy(motionUrl = "", quality = "")
                    } else {
                        media
                    }
                }
                VideoMediaKind.AUDIO -> {
                    val ct = contentTypeProvider(media)
                    if (media.fileName.endsWith(".mp4", ignoreCase = true)) {
                        media.copy(fileName = ensureAudioFileName(media.fileName, media.url, ct))
                    } else {
                        media
                    }
                }
            }
        }
        return if (cleaned == result.medias) result else result.copy(medias = cleaned)
    }

    /**
     * 动态照片动图轨道选择与校验：
     * 1. 单次有界容器结构预检 + [hasVideoTrack]（`MediaExtractor` 可读视频样本校验），拒绝纯音频伪装、
     *    空视频样本表与不可读视频流；
     * 2. 对结构确认的普通非分片标准 MP4（具备 `ftyp` 标准 MP4 品牌、`moov`、非空 `mdat`、无 `moof`/`mvex`/`styp`
     *    分片与 QuickTime `qt  ` 特征，且每条 `vide`/`soun` 轨均含有效 `stsd` 及 `stsz`/`stz2` `sample_count > 0`），
     *    直接原样采用 [motionFile]，不执行二次重封装，完整保留原始音视频轨与时间戳；
     * 3. 其余容器（如微博 `.mov` 或分片容器）尝试 [remuxToMp4] 换封装，仅当换封装产物不含空 `stbl`/零样本异常媒体轨、
     *    未丢失原件已确认存在的音轨、且具备可读视频轨及样本时采用；若换封装失败、产出空 `stbl` 异常轨或丢掉原件音轨，
     *    回退至已验证的 [motionFile]。
     */
    fun selectValidatedMotionVideoFile(
        motionFile: File,
        remuxedFile: File,
        remuxToMp4: (File, File) -> Boolean,
        hasVideoTrack: (File) -> Boolean
    ): File? {
        val motionCheck = inspectMotionContainer(motionFile)
        if (!motionCheck.passesPrecheck) return null
        if (!hasVideoTrack(motionFile)) return null
        if (motionCheck.isDirectStandardMp4) {
            return motionFile
        }
        if (remuxToMp4(motionFile, remuxedFile) &&
            remuxedFile.exists() &&
            remuxedFile.length() > 0L
        ) {
            val remuxCheck = inspectMotionContainer(remuxedFile)
            val lostOriginalAudioTrack = motionCheck.hasAudioTrack && !remuxCheck.hasAudioTrack
            if (remuxCheck.isAcceptableRemuxOutput &&
                !lostOriginalAudioTrack &&
                hasVideoTrack(remuxedFile)
            ) {
                return remuxedFile
            }
        }
        return motionFile
    }

    /**
     * API 24+ 兼容的视频轨可读性判定（不依赖 API 28+ `MediaExtractor.getSampleSize`）：
     * - 必须存在 `video/` 轨道，且通过 `selectTrack`、`sampleTrackIndex`、`readSampleData` 真实读出正数样本字节（`> 0`）；
     * - 按需从较小初始缓冲阶梯扩容至有界上限 [maxBufferBytes]（容量不足时绝不直接放行；若首帧超限则尝试后续帧，仍读不到正数样本则返回 false）；
     * - 始终在 `finally` 中调用 `unselectTrack` 与 `close()` 释放底层 `MediaExtractor`。
     */
    fun hasReadableVideoSample(
        openSource: () -> VideoTrackSampleSource,
        initialBufferBytes: Int = DEFAULT_INITIAL_VIDEO_SAMPLE_BUFFER_BYTES,
        maxBufferBytes: Int = MAX_VIDEO_SAMPLE_BUFFER_BYTES,
        maxSamplesPerTrack: Int = MAX_VIDEO_SAMPLE_PROBE_STEPS
    ): Boolean {
        val safeMax = maxBufferBytes.coerceAtLeast(MIN_VIDEO_SAMPLE_BUFFER_BYTES)
        val safeInit = initialBufferBytes.coerceIn(MIN_VIDEO_SAMPLE_BUFFER_BYTES, safeMax)
        val maxSteps = maxSamplesPerTrack.coerceAtLeast(1)
        val source = try {
            openSource()
        } catch (_: Exception) {
            return false
        }
        return try {
            var buffer: java.nio.ByteBuffer? = null
            val count = source.trackCount
            for (trackIndex in 0 until count) {
                val mime = source.getTrackMime(trackIndex).orEmpty()
                if (!mime.startsWith("video/", ignoreCase = true)) continue

                val hint = source.getTrackMaxInputSize(trackIndex)
                val targetCap = if (hint > 0) {
                    hint.coerceIn(MIN_VIDEO_SAMPLE_BUFFER_BYTES, safeMax)
                } else {
                    safeInit
                }
                if (buffer == null || buffer.capacity() < targetCap) {
                    buffer = java.nio.ByteBuffer.allocate(targetCap)
                }

                source.selectTrack(trackIndex)
                try {
                    var step = 0
                    while (step < maxSteps) {
                        val currentTrack = source.sampleTrackIndex
                        if (currentTrack < 0) break
                        if (currentTrack != trackIndex) {
                            if (!source.advance()) break
                            step++
                            continue
                        }

                        var sampleAttemptDone = false
                        while (!sampleAttemptDone) {
                            val activeBuf = buffer!!
                            activeBuf.clear()
                            var grew = false
                            try {
                                val bytesRead = source.readSampleData(activeBuf)
                                if (bytesRead > 0) {
                                    return true
                                }
                                if (bytesRead < 0 && activeBuf.capacity() < safeMax) {
                                    val nextCap = minOf(safeMax, activeBuf.capacity() * 2)
                                    if (nextCap > activeBuf.capacity()) {
                                        buffer = java.nio.ByteBuffer.allocate(nextCap)
                                        grew = true
                                    }
                                }
                            } catch (_: IllegalArgumentException) {
                                if (activeBuf.capacity() < safeMax) {
                                    val nextCap = minOf(safeMax, activeBuf.capacity() * 2)
                                    if (nextCap > activeBuf.capacity()) {
                                        buffer = java.nio.ByteBuffer.allocate(nextCap)
                                        grew = true
                                    }
                                }
                            }
                            if (!grew) {
                                sampleAttemptDone = true
                            }
                        }

                        if (!source.advance()) break
                        step++
                    }
                } finally {
                    runCatching { source.unselectTrack(trackIndex) }
                }
            }
            false
        } catch (_: Exception) {
            false
        } finally {
            runCatching { source.close() }
        }
    }

    /**
     * 下载落盘前按来源 [platform] 决定是否执行音频真实内容校验与真实类型改名：
     * - 非 [DownloadPlatform.VIDEO] 来源（所有网盘、普通手动链接、GitHub、磁力）：直接放行，绝不误伤网盘 `.mp3` 或删除分片；
     * - [DownloadPlatform.VIDEO] 音频任务：校验真实字节容器，不合格则拒绝保存；合格则按真实容器类型修正最终扩展名；
     * - [DownloadPlatform.VIDEO] 普通 `.mp4` 视频任务（解析探测缺失/失败时的兜底）：若实际收到纯音频字节，修正为真实音频后缀，绝不把纯音频存成 `.mp4`。
     */
    fun evaluateDownloadedMedia(
        platform: String,
        fileName: String,
        url: String,
        isSpecialPostProcess: Boolean,
        chunkFiles: List<File>
    ): DownloadedMediaGuardDecision {
        if (platform != DownloadPlatform.VIDEO || isSpecialPostProcess) {
            return DownloadedMediaGuardDecision.Allow(fileName)
        }
        if (isAudioFileName(fileName) || isAudioExtension(url)) {
            val validation = validateAudioChunks(chunkFiles, contentType = null, url = url)
            if (!validation.isValid) {
                return DownloadedMediaGuardDecision.Reject(
                    validation.rejectReason ?: AudioPayloadRejectReason.UNSUPPORTED_OR_INVALID
                )
            }
            val resolvedName = validation.detectedExtension
                ?.takeIf { it.isNotBlank() }
                ?.let { applyDetectedAudioExtension(fileName, it) }
                ?: fileName
            return DownloadedMediaGuardDecision.Allow(resolvedName)
        }
        if (fileName.endsWith(".mp4", ignoreCase = true)) {
            val detectedAudioExt = detectPureAudioFromChunks(chunkFiles)
            if (!detectedAudioExt.isNullOrBlank()) {
                return DownloadedMediaGuardDecision.Allow(
                    applyDetectedAudioExtension(fileName, detectedAudioExt)
                )
            }
        }
        return DownloadedMediaGuardDecision.Allow(fileName)
    }

    /** 是否应将此入队任务保留给内置下载器执行本地音频校验（仅限 VIDEO 平台音频任务，不影响网盘/磁力/普通视频）。 */
    fun requiresBuiltInAudioValidation(
        platform: String,
        fileName: String,
        url: String,
        isSpecialPostProcess: Boolean
    ): Boolean = platform == DownloadPlatform.VIDEO &&
        !isSpecialPostProcess &&
        (isAudioFileName(fileName) || isAudioExtension(url))

    fun validateAudioContentTypeHeader(contentType: String?): AudioPayloadValidationResult {
        val mediaType = normalizeMediaType(contentType)
        if (mediaType.isEmpty()) return AudioPayloadValidationResult(isValid = true)
        if (mediaType in setOf("application/json", "application/ld+json")) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.JSON)
        }
        if (mediaType.startsWith("text/html") ||
            mediaType in setOf("application/xml", "application/xhtml+xml")
        ) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.HTML_OR_XML)
        }
        if (mediaType.startsWith("text/") ||
            mediaType in setOf("application/javascript", "application/x-javascript")
        ) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.PLAIN_TEXT)
        }
        if (mediaType.startsWith("image/")) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.IMAGE)
        }
        if (mediaType.startsWith("video/")) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.VIDEO)
        }
        return AudioPayloadValidationResult(isValid = true)
    }

    /**
     * 基于真实字节头（及可选文件尾）与 Content-Type 校验音频内容，并返回真实容器扩展名：
     * - 明确拒绝 HTTP 200 HTML/XML、JSON、纯文本、图片、视频容器；
     * - 真实返回检测到的容器后缀（`mp3` / `m4a` / `aac` / `ogg` / `flac` / `wav` / `webm` / `mka`），
     *   绝不把 Ogg/FLAC/WAV/WebM 等其他容器伪装改名为 `mp3`/`m4a`。
     */
    fun validateAudioPayload(
        headerBytes: ByteArray,
        contentType: String? = null,
        url: String = "",
        tailBytes: ByteArray = ByteArray(0)
    ): AudioPayloadValidationResult {
        if (headerBytes.isEmpty()) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.EMPTY)
        }
        val ctCheck = validateAudioContentTypeHeader(contentType)
        if (!ctCheck.isValid) return ctCheck

        if (looksLikeHtmlOrXml(headerBytes)) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.HTML_OR_XML)
        }
        if (looksLikeJson(headerBytes)) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.JSON)
        }
        if (looksLikeImage(headerBytes)) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.IMAGE)
        }
        if (looksLikeObviousVideoContainer(headerBytes)) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.VIDEO)
        }

        // ID3v2 MP3（严格校验版本号 2..4 与 syncsafe 长度，避免以 "ID3" 开头的纯文本误判）
        if (isValidId3Header(headerBytes)) {
            return AudioPayloadValidationResult(true, "mp3")
        }

        // Ogg（真实返回 ogg，不冒充 mp3/m4a）
        if (headerBytes.size >= 4 && matchesFourCc(headerBytes, 0, "OggS")) {
            if (containsAscii(headerBytes, "theora") || containsAscii(headerBytes, "VP80")) {
                return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.VIDEO)
            }
            return AudioPayloadValidationResult(true, "ogg")
        }

        // FLAC（真实返回 flac）
        if (headerBytes.size >= 4 && matchesFourCc(headerBytes, 0, "fLaC")) {
            return AudioPayloadValidationResult(true, "flac")
        }

        // WAV（真实返回 wav）
        if (headerBytes.size >= 12 &&
            matchesFourCc(headerBytes, 0, "RIFF") &&
            matchesFourCc(headerBytes, 8, "WAVE")
        ) {
            return AudioPayloadValidationResult(true, "wav")
        }

        // ISO BMFF / QuickTime（按结构化 moov/trak/mdia/hdlr 的 handler 判定真实轨道，禁止凭任意字符串误判）
        if (IsoBmffTrackInspector.looksLikeIsoBmffHeader(headerBytes)) {
            val summary = IsoBmffTrackInspector.inspectBytes(headerBytes, tailBytes)
            return evaluateIsoBmffAudioSummary(summary)
        }

        // UTF-16 LE/BE 带 BOM 纯文本（如 FF FE 7B 00）必须在 ADTS/MP3 帧同步前拦截
        if (looksLikeUtf16PlainText(headerBytes)) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.PLAIN_TEXT)
        }

        // ADTS AAC 裸流（真实返回 aac，不冒充 mp3/m4a）
        if (isAdtsAacFrame(headerBytes)) {
            return AudioPayloadValidationResult(true, "aac")
        }

        // 无 ID3 头的 MP3 帧同步（支持开头少量零字节填充）
        if (isMp3Stream(headerBytes)) {
            return AudioPayloadValidationResult(true, "mp3")
        }

        // EBML (WebM/MKV 音频流：真实返回 webm / mka，不冒充 mp3/m4a)
        if (isEbml(headerBytes)) {
            if (containsEbmlVideoCodec(headerBytes) || containsEbmlVideoCodec(tailBytes)) {
                return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.VIDEO)
            }
            if (containsEbmlAudioCodec(headerBytes) || containsEbmlAudioCodec(tailBytes)) {
                val ext = if (containsAscii(headerBytes, "webm")) "webm" else "mka"
                return AudioPayloadValidationResult(true, ext)
            }
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.UNSUPPORTED_OR_INVALID)
        }

        if (looksLikePlainText(headerBytes)) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.PLAIN_TEXT)
        }

        return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.UNSUPPORTED_OR_INVALID)
    }

    fun validateAudioFile(
        file: File,
        contentType: String? = null,
        url: String = ""
    ): AudioPayloadValidationResult {
        if (!file.exists() || file.length() <= 0L) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.EMPTY)
        }
        return validateAudioChunks(listOf(file), contentType, url)
    }

    fun validateAudioChunks(
        chunkFiles: List<File>,
        contentType: String? = null,
        url: String = ""
    ): AudioPayloadValidationResult {
        val validFiles = chunkFiles.filter { it.exists() && it.length() > 0L }
        if (validFiles.isEmpty()) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.EMPTY)
        }
        val ctCheck = validateAudioContentTypeHeader(contentType)
        if (!ctCheck.isValid) return ctCheck

        val head = readHeadAcrossFiles(validFiles, HEAD_SCAN_BYTES)
        if (head.isEmpty()) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.EMPTY)
        }
        if (IsoBmffTrackInspector.looksLikeIsoBmffHeader(head)) {
            val summary = IsoBmffTrackInspector.inspectChunks(validFiles)
            return evaluateIsoBmffAudioSummary(summary)
        }
        val (_, tail) = readHeadAndTailAcrossFiles(validFiles, HEAD_SCAN_BYTES, TAIL_SCAN_BYTES)
        return validateAudioPayload(head, contentType, url, tail)
    }

    /**
     * 针对 `.mp4` 视频任务在解析探测缺失/失败时的严格兜底检测：
     * - ISO-BMFF 容器仅当结构化 `moov/trak/mdia/hdlr` 确认为含真实 `soun` 音轨且不含任何 `vide` 视频轨时才判定为 `"m4a"`；
     * - 对任何含视频轨的 MP4/MOV（含带音轨视频、尾置 `moov`、跨片 `moov`、超大文件）绝不误判。
     */
    fun detectPureAudioFromChunks(chunkFiles: List<File>): String? {
        val validFiles = chunkFiles.filter { it.exists() && it.length() > 0L }
        if (validFiles.isEmpty()) return null
        val head = readHeadAcrossFiles(validFiles, HEAD_SCAN_BYTES)
        if (head.isEmpty()) return null

        if (IsoBmffTrackInspector.looksLikeIsoBmffHeader(head)) {
            val summary = IsoBmffTrackInspector.inspectChunks(validFiles)
            return if (summary.isIsoBmff &&
                summary.hasMoov &&
                summary.hasAudioTrack &&
                !summary.hasVideoTrack &&
                summary.majorBrand !in IsoBmffTrackInspector.VIDEO_MAJOR_BRANDS
            ) {
                "m4a"
            } else {
                null
            }
        }

        val (_, tail) = readHeadAndTailAcrossFiles(validFiles, HEAD_SCAN_BYTES, TAIL_SCAN_BYTES)
        val validation = validateAudioPayload(head, contentType = null, url = "", tailBytes = tail)
        return if (validation.isValid) validation.detectedExtension else null
    }

    fun detectPureAudioFromFile(file: File): String? =
        if (file.exists() && file.length() > 0L) detectPureAudioFromChunks(listOf(file)) else null

    /** 归一化抖音等平台偶发的毫秒时长字段（> 36000 视为毫秒，转为秒）。 */
    fun normalizeDurationSeconds(rawDuration: Long): Int {
        if (rawDuration <= 0L) return 0
        val seconds = if (rawDuration > 36_000L) (rawDuration + 500L) / 1000L else rawDuration
        return seconds.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private data class MotionContainerInspection(
        val passesPrecheck: Boolean,
        val isDirectStandardMp4: Boolean = false,
        val isAcceptableRemuxOutput: Boolean = false,
        val hasAudioTrack: Boolean = false
    )

    internal fun passesMotionContainerPrecheck(file: File): Boolean =
        inspectMotionContainer(file).passesPrecheck

    private fun inspectMotionContainer(file: File): MotionContainerInspection {
        if (!file.exists() || file.length() <= 0L) {
            return MotionContainerInspection(passesPrecheck = false)
        }
        val head = readHeadAcrossFiles(listOf(file), HEAD_SCAN_BYTES)
        if (head.isEmpty()) return MotionContainerInspection(passesPrecheck = false)
        if (looksLikeHtmlOrXml(head) || looksLikeJson(head)) {
            return MotionContainerInspection(passesPrecheck = false)
        }
        if (head.size >= 3 && head[0] == 'I'.code.toByte() &&
            head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()
        ) return MotionContainerInspection(passesPrecheck = false)
        if (head.size >= 4 && matchesFourCc(head, 0, "fLaC")) {
            return MotionContainerInspection(passesPrecheck = false)
        }
        if (head.size >= 4 && matchesFourCc(head, 0, "OggS") &&
            !containsAscii(head, "theora") && !containsAscii(head, "VP80")
        ) return MotionContainerInspection(passesPrecheck = false)
        if (head.size >= 12 && matchesFourCc(head, 0, "RIFF") && matchesFourCc(head, 8, "WAVE")) {
            return MotionContainerInspection(passesPrecheck = false)
        }
        if (isAdtsAacFrame(head) || isMp3Stream(head)) {
            return MotionContainerInspection(passesPrecheck = false)
        }

        if (IsoBmffTrackInspector.looksLikeIsoBmffHeader(head)) {
            val summary = IsoBmffTrackInspector.inspectFile(file)
            val passesPrecheck = summary.isIsoBmff &&
                summary.hasMoov &&
                summary.hasVideoTrack &&
                !summary.allVideoTracksExplicitlyEmpty
            if (!passesPrecheck) {
                return MotionContainerInspection(passesPrecheck = false)
            }
            return MotionContainerInspection(
                passesPrecheck = true,
                isDirectStandardMp4 = summary.isStandardUnfragmentedMp4Video,
                isAcceptableRemuxOutput = !summary.hasExplicitlyEmptyMediaTrack && !summary.hasQuickTimeBrand,
                hasAudioTrack = summary.hasAudioTrack
            )
        }
        return MotionContainerInspection(
            passesPrecheck = true,
            isDirectStandardMp4 = false,
            isAcceptableRemuxOutput = true
        )
    }

    private fun evaluateIsoBmffAudioSummary(summary: IsoBmffTrackSummary): AudioPayloadValidationResult {
        if (!summary.isIsoBmff) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.UNSUPPORTED_OR_INVALID)
        }
        if (summary.hasVideoTrack || summary.majorBrand in IsoBmffTrackInspector.VIDEO_MAJOR_BRANDS) {
            return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.VIDEO)
        }
        if (summary.hasMoov && summary.hasAudioTrack) {
            return AudioPayloadValidationResult(true, "m4a")
        }
        return AudioPayloadValidationResult(false, rejectReason = AudioPayloadRejectReason.UNSUPPORTED_OR_INVALID)
    }

    private fun readHeadAcrossFiles(files: List<File>, maxHead: Int): ByteArray {
        val totalSize = files.sumOf { it.length() }
        if (totalSize <= 0L) return ByteArray(0)
        val headLen = minOf(totalSize, maxHead.toLong()).toInt()
        val head = ByteArray(headLen)
        var headPos = 0
        for (file in files) {
            if (headPos >= headLen) break
            file.inputStream().use { input ->
                while (headPos < headLen) {
                    val n = input.read(head, headPos, headLen - headPos)
                    if (n <= 0) break
                    headPos += n
                }
            }
        }
        return if (headPos == headLen) head else head.copyOf(headPos)
    }

    private fun readHeadAndTailAcrossFiles(
        files: List<File>,
        maxHead: Int,
        maxTail: Int
    ): Pair<ByteArray, ByteArray> {
        val totalSize = files.sumOf { it.length() }
        if (totalSize <= 0L) return ByteArray(0) to ByteArray(0)
        val headSlice = readHeadAcrossFiles(files, maxHead)
        if (totalSize <= headSlice.size.toLong()) {
            return headSlice to ByteArray(0)
        }

        val tailLen = minOf(totalSize - headSlice.size.toLong(), maxTail.toLong()).toInt()
        val tail = ByteArray(tailLen)
        var remaining = tailLen
        for (idx in files.lastIndex downTo 0) {
            if (remaining <= 0) break
            val file = files[idx]
            val fLen = file.length()
            if (fLen <= 0L) continue
            val toRead = minOf(fLen, remaining.toLong()).toInt()
            val destOffset = remaining - toRead
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(fLen - toRead)
                raf.readFully(tail, destOffset, toRead)
            }
            remaining -= toRead
        }
        val tailSlice = if (remaining == 0) tail else tail.copyOfRange(remaining, tailLen)
        return headSlice to tailSlice
    }

    private fun normalizeMediaType(contentType: String?): String =
        contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()

    private fun trimLeadingBomAndWhitespaceOffset(data: ByteArray): Int {
        var i = 0
        if (data.size >= 3 &&
            (data[0].toInt() and 0xFF) == 0xEF &&
            (data[1].toInt() and 0xFF) == 0xBB &&
            (data[2].toInt() and 0xFF) == 0xBF
        ) {
            i = 3
        }
        while (i < data.size) {
            val b = data[i].toInt() and 0xFF
            if (b == ' '.code || b == '\t'.code || b == '\r'.code || b == '\n'.code) i++ else break
        }
        return i
    }

    private fun startsWithAsciiIgnoreCase(data: ByteArray, offset: Int, prefix: String): Boolean {
        if (offset + prefix.length > data.size) return false
        for (i in prefix.indices) {
            var b = data[offset + i].toInt() and 0xFF
            if (b in 'A'.code..'Z'.code) b += 32
            var p = prefix[i].code
            if (p in 'A'.code..'Z'.code) p += 32
            if (b != p) return false
        }
        return true
    }

    private fun looksLikeHtmlOrXml(data: ByteArray): Boolean {
        val off = trimLeadingBomAndWhitespaceOffset(data)
        return startsWithAsciiIgnoreCase(data, off, "<!doctype") ||
            startsWithAsciiIgnoreCase(data, off, "<html") ||
            startsWithAsciiIgnoreCase(data, off, "<head") ||
            startsWithAsciiIgnoreCase(data, off, "<body") ||
            startsWithAsciiIgnoreCase(data, off, "<script") ||
            startsWithAsciiIgnoreCase(data, off, "<?xml") ||
            startsWithAsciiIgnoreCase(data, off, "<svg") ||
            startsWithAsciiIgnoreCase(data, off, "<meta") ||
            startsWithAsciiIgnoreCase(data, off, "<error")
    }

    private fun looksLikeJson(data: ByteArray): Boolean {
        val off = trimLeadingBomAndWhitespaceOffset(data)
        if (off + 2 > data.size) return false
        val first = data[off].toInt() and 0xFF
        if (first != '{'.code && first != '['.code) return false
        val limit = minOf(data.size, off + 256)
        for (i in off until limit) {
            val b = data[i].toInt() and 0xFF
            if (b < 0x20 && b != '\r'.code && b != '\n'.code && b != '\t'.code) return false
        }
        return true
    }

    private fun looksLikePlainText(data: ByteArray): Boolean {
        if (data.size < 16) return false
        val limit = minOf(data.size, 256)
        var printable = 0
        for (i in 0 until limit) {
            val b = data[i].toInt() and 0xFF
            if ((b in 0x20..0x7E) || b == '\r'.code || b == '\n'.code || b == '\t'.code) printable++
        }
        return printable * 100 >= limit * 95
    }

    private fun looksLikeImage(data: ByteArray): Boolean {
        if (data.size >= 3 && (data[0].toInt() and 0xFF) == 0xFF &&
            (data[1].toInt() and 0xFF) == 0xD8 && (data[2].toInt() and 0xFF) == 0xFF
        ) return true
        if (data.size >= 8 && (data[0].toInt() and 0xFF) == 0x89 &&
            data[1] == 'P'.code.toByte() && data[2] == 'N'.code.toByte() && data[3] == 'G'.code.toByte()
        ) return true
        if (data.size >= 6 && matchesFourCc(data, 0, "GIF8")) return true
        if (data.size >= 12 && matchesFourCc(data, 0, "RIFF") && matchesFourCc(data, 8, "WEBP")) return true
        return false
    }

    private fun looksLikeObviousVideoContainer(header: ByteArray): Boolean {
        if (header.size >= 4 && header[0] == 'F'.code.toByte() &&
            header[1] == 'L'.code.toByte() && header[2] == 'V'.code.toByte() && header[3] == 0x01.toByte()
        ) return true
        if (header.size >= 12 && matchesFourCc(header, 0, "RIFF") && matchesFourCc(header, 8, "AVI ")) return true
        if (header.size >= 4 && (header[0].toInt() and 0xFF) == 0x30 &&
            (header[1].toInt() and 0xFF) == 0x26 && (header[2].toInt() and 0xFF) == 0xB2 &&
            (header[3].toInt() and 0xFF) == 0x75
        ) return true
        if (header.size >= 377 && (header[0].toInt() and 0xFF) == 0x47 &&
            (header[188].toInt() and 0xFF) == 0x47 && (header[376].toInt() and 0xFF) == 0x47
        ) return true
        return false
    }

    private fun isEbml(header: ByteArray): Boolean =
        header.size >= 4 && (header[0].toInt() and 0xFF) == 0x1A &&
            (header[1].toInt() and 0xFF) == 0x45 &&
            (header[2].toInt() and 0xFF) == 0xDF &&
            (header[3].toInt() and 0xFF) == 0xA3

    private fun isValidId3Header(data: ByteArray): Boolean {
        if (data.size < 10) return false
        if (data[0] != 'I'.code.toByte() || data[1] != 'D'.code.toByte() || data[2] != '3'.code.toByte()) {
            return false
        }
        val major = data[3].toInt() and 0xFF
        val minor = data[4].toInt() and 0xFF
        if (major !in 2..4 || minor == 0xFF) return false
        return (data[6].toInt() and 0x80) == 0 &&
            (data[7].toInt() and 0x80) == 0 &&
            (data[8].toInt() and 0x80) == 0 &&
            (data[9].toInt() and 0x80) == 0
    }

    private fun looksLikeUtf16PlainText(data: ByteArray): Boolean {
        if (data.size < 6) return false
        val b0 = data[0].toInt() and 0xFF
        val b1 = data[1].toInt() and 0xFF
        val isLe = b0 == 0xFF && b1 == 0xFE
        val isBe = b0 == 0xFE && b1 == 0xFF
        if (!isLe && !isBe) return false
        val limit = minOf(data.size, 256)
        var pairs = 0
        var printable = 0
        var i = 2
        while (i + 1 < limit) {
            val ch = if (isLe) {
                (data[i].toInt() and 0xFF) or ((data[i + 1].toInt() and 0xFF) shl 8)
            } else {
                ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            }
            pairs++
            if (ch in 0x20..0x7E || ch == 0x09 || ch == 0x0A || ch == 0x0D) {
                printable++
            }
            i += 2
        }
        return pairs >= 2 && printable * 100 >= pairs * 85
    }

    private fun isAdtsAacFrame(header: ByteArray): Boolean {
        if (header.size < 7) return false
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return false
        val sampleFreqIdx = (b2 ushr 2) and 0x0F
        if (sampleFreqIdx >= 13) return false
        val b3 = header[3].toInt() and 0xFF
        val b4 = header[4].toInt() and 0xFF
        val b5 = header[5].toInt() and 0xFF
        val frameLen = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)
        if (frameLen < 7) return false
        if (frameLen + 2 <= header.size) {
            val next0 = header[frameLen].toInt() and 0xFF
            val next1 = header[frameLen + 1].toInt() and 0xFF
            if (next0 != 0xFF || (next1 and 0xF6) != 0xF0) return false
        }
        return true
    }

    private fun isMp3Stream(header: ByteArray): Boolean {
        if (isMp3FrameSyncAt(header, 0)) return true
        // 兼容开头有少量 0x00 填充字节的合法 MP3
        var off = 0
        val maxZeroScan = minOf(header.size - 4, 1024)
        while (off < maxZeroScan && header[off] == 0.toByte()) off++
        return off > 0 && isMp3FrameSyncAt(header, off)
    }

    private fun isMp3FrameSyncAt(header: ByteArray, offset: Int): Boolean {
        if (offset + 4 > header.size) return false
        val b0 = header[offset].toInt() and 0xFF
        val b1 = header[offset + 1].toInt() and 0xFF
        val b2 = header[offset + 2].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return false
        val versionBits = (b1 ushr 3) and 0x03
        val layerBits = (b1 ushr 1) and 0x03
        val bitrateIndex = (b2 ushr 4) and 0x0F
        val sampleRateIndex = (b2 ushr 2) and 0x03
        return versionBits != 0x01 && layerBits != 0x00 && bitrateIndex != 0x00 &&
            bitrateIndex != 0x0F && sampleRateIndex != 0x03
    }

    private fun containsEbmlVideoCodec(data: ByteArray): Boolean =
        containsAscii(data, "V_VP8") || containsAscii(data, "V_VP9") ||
            containsAscii(data, "V_AV1") || containsAscii(data, "V_MPEG4") ||
            containsAscii(data, "V_MPEGH") || containsAscii(data, "V_MPEG2") ||
            containsAscii(data, "V_THEORA")

    private fun containsEbmlAudioCodec(data: ByteArray): Boolean =
        containsAscii(data, "A_OPUS") || containsAscii(data, "A_VORBIS") ||
            containsAscii(data, "A_AAC") || containsAscii(data, "A_MPEG")

    private fun matchesFourCc(data: ByteArray, offset: Int, fourCc: String): Boolean =
        offset + 4 <= data.size &&
            data[offset] == fourCc[0].code.toByte() &&
            data[offset + 1] == fourCc[1].code.toByte() &&
            data[offset + 2] == fourCc[2].code.toByte() &&
            data[offset + 3] == fourCc[3].code.toByte()

    private fun containsAscii(haystack: ByteArray, needle: String): Boolean {
        if (needle.isEmpty() || haystack.size < needle.length) return false
        val first = needle[0].code.toByte()
        val maxStart = haystack.size - needle.length
        outer@ for (i in 0..maxStart) {
            if (haystack[i] != first) continue
            for (j in 1 until needle.length) {
                if (haystack[i + j] != needle[j].code.toByte()) continue@outer
            }
            return true
        }
        return false
    }
}
