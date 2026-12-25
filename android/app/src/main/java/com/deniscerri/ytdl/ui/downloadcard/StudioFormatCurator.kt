package com.deniscerri.ytdl.ui.downloadcard

import android.content.Context
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.FileUtil
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin format curation, resolution grouping, candidate ranking,
 * and plain-language label builder for the format selection sheet and quality card.
 */
object StudioFormatCurator {

    enum class ProtocolKind { DIRECT, HLS, DASH, UNKNOWN }
    enum class VideoCodecFamily { H264, HEVC, VP9, AV1, VP8, MPEG4, OTHER, UNKNOWN }
    enum class AudioCodecFamily { AAC, OPUS, MP3, FLAC, VORBIS, OTHER, UNKNOWN }

    data class Labels(
        val direct: String = "直链",
        val stream: String = "流媒体",
        val compatible: String = "兼容性好",
        val sizeUnknown: String = "大小未知",
        val estimateTemplate: String = "约 %1\$s",
        val fpsTemplate: String = "%1\$d帧",
        val uhdTemplate: String = "%1\$s 超清",
        val hdTemplate: String = "%1\$s 高清",
        val sdTemplate: String = "%1\$s 标清",
        val audioHigh: String = "高音质音频",
        val audioMedium: String = "标准音质",
        val audioLow: String = "省流音质",
        val badgeAuto: String = "自动",
        val badgeSaver: String = "省流",
        val defaultLabel: String = "默认"
    ) {
        companion object {
            fun from(context: Context): Labels = Labels(
                direct = context.getString(R.string.studio_format_direct),
                stream = context.getString(R.string.studio_format_stream),
                compatible = context.getString(R.string.studio_format_compatible),
                sizeUnknown = context.getString(R.string.studio_format_size_unknown),
                estimateTemplate = context.getString(R.string.studio_estimate),
                fpsTemplate = context.getString(R.string.studio_format_fps),
                uhdTemplate = context.getString(R.string.studio_format_uhd_label),
                hdTemplate = context.getString(R.string.studio_format_hd_label),
                sdTemplate = context.getString(R.string.studio_format_sd_label),
                audioHigh = context.getString(R.string.studio_format_audio_high),
                audioMedium = context.getString(R.string.studio_format_audio_medium),
                audioLow = context.getString(R.string.studio_format_audio_low),
                badgeAuto = context.getString(R.string.studio_format_badge_auto),
                badgeSaver = context.getString(R.string.studio_format_badge_saver),
                defaultLabel = context.getString(R.string.defaultValue)
            )
        }
    }

    data class CuratedFormats(
        val curated: List<Format>,
        val allSorted: List<Format>,
        val recommendedFormatId: String?,
        val suspiciousApproxIds: Set<String>
    ) {
        val hasCollapsedVariants: Boolean get() = allSorted.size > curated.size
    }

    data class RowPresentation(
        val badgeText: String,
        val titleText: String,
        val subtitleText: String,
        val sizeText: String,
        val isSizeApprox: Boolean,
        val isSizeUnknown: Boolean,
        val isRecommended: Boolean
    )

    private val pResRegex = Regex("""(?<!\d)(\d{2,4})p(\d{2,3})?(?!\w)""", RegexOption.IGNORE_CASE)
    private val dimRegex = Regex("""(\d{2,5})\s*[xX×]\s*(\d{2,5})""")
    private val kbpsRegex = Regex("""(\d+(?:\.\d+)?)\s*k(?:bps)?""", RegexOption.IGNORE_CASE)
    private val containerNames = setOf("mp4", "m4v", "mkv", "webm", "mov", "flv", "avi", "ts", "3gp", "m4a", "mp3", "ogg", "wav", "opus", "flac", "unknown", "none", "null", "default")
    private val genericIds = setOf("best", "worst", "ba", "wa", "bv", "wv", "0")

    fun isVideo(format: Format): Boolean =
        format.vcodec.isNotBlank() && !format.vcodec.equals("none", ignoreCase = true)

    fun hasAudio(format: Format): Boolean =
        format.acodec.isNotBlank() && !format.acodec.equals("none", ignoreCase = true)

    fun isGenericPlaceholder(format: Format): Boolean {
        val id = format.format_id.lowercase(Locale.ROOT)
        if (id.contains("_ytdlnisgeneric")) return true
        if (format.filesize <= 1L && format.url.isNullOrBlank()) {
            if (id in genericIds) return true
            val note = format.format_note.lowercase(Locale.ROOT)
            if (note == "best" || note == "worst" || format.filesize == 0L) return true
        }
        return false
    }

    fun detectProtocol(format: Format): ProtocolKind {
        val proto = format.protocol.orEmpty().trim().lowercase(Locale.ROOT)
        if (proto.isNotEmpty()) {
            return when {
                proto.contains("m3u8") || proto.contains("hls") -> ProtocolKind.HLS
                proto.contains("dash") -> ProtocolKind.DASH
                proto == "http" || proto == "https" -> ProtocolKind.DIRECT
                else -> ProtocolKind.UNKNOWN
            }
        }
        val id = format.format_id.lowercase(Locale.ROOT)
        val url = format.url.orEmpty().lowercase(Locale.ROOT)
        return when {
            id.startsWith("hls") || url.contains(".m3u8") -> ProtocolKind.HLS
            id.startsWith("dash") || url.contains(".mpd") -> ProtocolKind.DASH
            id.startsWith("http") || (url.startsWith("http") && !url.contains("m3u8") && !url.contains(".mpd")) -> ProtocolKind.DIRECT
            else -> ProtocolKind.UNKNOWN
        }
    }

    fun detectVideoCodec(format: Format): VideoCodecFamily {
        val raw = (if (format.encoding.isNotBlank()) format.encoding else format.vcodec)
            .trim()
            .lowercase(Locale.ROOT)
        if (raw.isEmpty() || raw in containerNames || raw.equals(format.container.trim(), ignoreCase = true)) {
            return VideoCodecFamily.UNKNOWN
        }
        return when {
            raw.startsWith("avc") || raw.contains("h264") || raw.contains("x264") -> VideoCodecFamily.H264
            raw.startsWith("hev") || raw.startsWith("hvc") || raw.contains("h265") || raw.contains("hevc") -> VideoCodecFamily.HEVC
            raw.startsWith("vp09") || raw.startsWith("vp9") -> VideoCodecFamily.VP9
            raw.startsWith("av01") || raw.startsWith("av1") -> VideoCodecFamily.AV1
            raw.startsWith("vp8") -> VideoCodecFamily.VP8
            raw.startsWith("mp4v") -> VideoCodecFamily.MPEG4
            else -> VideoCodecFamily.OTHER
        }
    }

    fun detectAudioCodec(format: Format): AudioCodecFamily {
        val raw = format.acodec.trim().lowercase(Locale.ROOT)
        if (raw.isEmpty() || raw in containerNames) return AudioCodecFamily.UNKNOWN
        return when {
            raw.startsWith("mp4a") || raw.contains("aac") -> AudioCodecFamily.AAC
            raw.contains("opus") -> AudioCodecFamily.OPUS
            raw.contains("mp3") || raw.contains("mp4a.40.34") -> AudioCodecFamily.MP3
            raw.contains("flac") -> AudioCodecFamily.FLAC
            raw.contains("vorbis") -> AudioCodecFamily.VORBIS
            else -> AudioCodecFamily.OTHER
        }
    }

    fun videoCodecLabel(family: VideoCodecFamily, rawFallback: String = ""): String? = when (family) {
        VideoCodecFamily.H264 -> "H.264"
        VideoCodecFamily.HEVC -> "H.265"
        VideoCodecFamily.VP9 -> "VP9"
        VideoCodecFamily.AV1 -> "AV1"
        VideoCodecFamily.VP8 -> "VP8"
        VideoCodecFamily.MPEG4 -> "MPEG-4"
        VideoCodecFamily.OTHER -> rawFallback.substringBefore('.').uppercase(Locale.ROOT).takeIf { it.isNotBlank() && it.lowercase(Locale.ROOT) !in containerNames }
        VideoCodecFamily.UNKNOWN -> null
    }

    fun audioCodecLabel(family: AudioCodecFamily, rawFallback: String = ""): String? = when (family) {
        AudioCodecFamily.AAC -> "AAC"
        AudioCodecFamily.OPUS -> "Opus"
        AudioCodecFamily.MP3 -> "MP3"
        AudioCodecFamily.FLAC -> "FLAC"
        AudioCodecFamily.VORBIS -> "Vorbis"
        AudioCodecFamily.OTHER -> rawFallback.substringBefore('.').uppercase(Locale.ROOT).takeIf { it.isNotBlank() && it.lowercase(Locale.ROOT) !in containerNames }
        AudioCodecFamily.UNKNOWN -> null
    }

    fun extractDimensions(format: Format): Pair<Int, Int>? {
        val w = format.width
        val h = format.height
        if (w != null && h != null && w > 0 && h > 0) return w to h
        val match = dimRegex.find(format.format_note) ?: return null
        val mw = match.groupValues[1].toIntOrNull() ?: return null
        val mh = match.groupValues[2].toIntOrNull() ?: return null
        return if (mw > 0 && mh > 0) mw to mh else null
    }

    fun resolutionTier(format: Format): Int? {
        pResRegex.find(format.format_id)?.groupValues?.get(1)?.toIntOrNull()?.let { if (it > 0) return it }
        pResRegex.find(format.format_note)?.groupValues?.get(1)?.toIntOrNull()?.let { if (it > 0) return it }
        extractDimensions(format)?.let { (w, h) ->
            return min(w, h)
        }
        format.height?.takeIf { it > 0 }?.let { return it }
        return null
    }

    fun fpsInt(format: Format): Int? {
        format.fps?.toDoubleOrNull()?.roundToInt()?.takeIf { it > 0 }?.let { return it }
        pResRegex.find(format.format_note)?.groupValues?.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        return null
    }

    fun audioBitrateKbps(format: Format): Int? {
        kbpsRegex.find(format.tbr.orEmpty())?.groupValues?.get(1)?.toDoubleOrNull()?.roundToInt()?.takeIf { it > 0 }?.let { return it }
        kbpsRegex.find(format.format_id)?.groupValues?.get(1)?.toDoubleOrNull()?.roundToInt()?.takeIf { it > 0 }?.let { return it }
        kbpsRegex.find(format.format_note)?.groupValues?.get(1)?.toDoubleOrNull()?.roundToInt()?.takeIf { it > 0 }?.let { return it }
        return null
    }

    fun badgeLabel(format: Format, labels: Labels = Labels()): String {
        val idLower = format.format_id.lowercase(Locale.ROOT)
        val noteLower = format.format_note.lowercase(Locale.ROOT)
        if (isGenericPlaceholder(format)) {
            if (idLower == "best" || idLower == "ba" || idLower == "bv" || noteLower == "best") {
                return labels.badgeAuto
            }
            if (idLower == "worst" || idLower == "wa" || idLower == "wv" || noteLower == "worst") {
                return labels.badgeSaver
            }
        }
        if (isVideo(format)) {
            resolutionTier(format)?.let { tier ->
                return when {
                    tier >= 4320 -> "8K"
                    tier >= 2160 -> "4K"
                    tier >= 1440 -> "2K"
                    else -> "${tier}P"
                }
            }
        } else {
            audioBitrateKbps(format)?.let { kbps ->
                return "${kbps}K"
            }
        }
        val cleanContainer = format.container.trim().uppercase(Locale.ROOT)
            .takeUnless { it.isEmpty() || it == "DEFAULT" || it == "NONE" || it == "?" }
        return cleanContainer ?: labels.badgeAuto
    }

    /**
     * Comparator where BETTER candidate comes FIRST (negative return means [a] wins over [b]).
     */
    fun compareVideoCandidates(
        a: Format,
        b: Format,
        hasSeparateAudio: Boolean,
        preferCompatibility: Boolean = false
    ): Int {
        val scoreA = videoCandidateScore(a, hasSeparateAudio, preferCompatibility)
        val scoreB = videoCandidateScore(b, hasSeparateAudio, preferCompatibility)
        if (scoreA != scoreB) return scoreB.compareTo(scoreA)
        if (a.filesize != b.filesize) return b.filesize.compareTo(a.filesize)
        val tbrA = audioBitrateKbps(a) ?: 0
        val tbrB = audioBitrateKbps(b) ?: 0
        return tbrB.compareTo(tbrA)
    }

    fun videoCandidateScore(
        format: Format,
        hasSeparateAudio: Boolean,
        preferCompatibility: Boolean = false
    ): Int {
        var score = 0
        val proto = detectProtocol(format)
        val isStreaming = proto == ProtocolKind.HLS || proto == ProtocolKind.DASH
        val codec = detectVideoCodec(format)
        val container = format.container.trim().lowercase(Locale.ROOT)

        // 1. Prefer direct HTTP/HTTPS over HLS/DASH segmented manifests.
        if (!isStreaming) {
            score += 10_000
        }
        if (!hasSeparateAudio) {
            // On standalone/muxed sites (e.g. Twitter), direct HTTP progressive or streams with audio beat video-only streams.
            if (proto == ProtocolKind.DIRECT && !format.acodec.equals("none", ignoreCase = true)) {
                score += 5_000
            } else if (hasAudio(format)) {
                score += 3_000
            }
        }

        // 2. Codec universality & hardware compatibility.
        score += when (codec) {
            VideoCodecFamily.H264 -> if (preferCompatibility) 5_000 else 3_000
            VideoCodecFamily.UNKNOWN -> if (container == "mp4" && !isStreaming) 2_800 else 1_000
            VideoCodecFamily.HEVC -> 2_200
            VideoCodecFamily.VP9 -> 2_000
            VideoCodecFamily.AV1 -> 1_500
            VideoCodecFamily.VP8, VideoCodecFamily.MPEG4, VideoCodecFamily.OTHER -> 800
        }

        // 3. Container compatibility.
        score += when (container) {
            "mp4", "m4v" -> 800
            "mkv" -> 400
            "webm" -> 300
            else -> 0
        }

        // 4. High frame rate bonus within the same resolution tier.
        if ((fpsInt(format) ?: 0) >= 50) {
            score += 500
        }

        // 5. Exact or known file size bonus.
        if (!format.isFilesizeApprox && format.filesize > 1L) {
            score += 200
        } else if (format.filesize > 1L) {
            score += 50
        }

        return score
    }

    /**
     * Comparator for default automatic video selection:
     * compares resolution descending (no 1080p upper cap), breaking same-resolution ties via [compareVideoCandidates].
     */
    fun compareDefaultAutoVideo(
        a: Format,
        b: Format,
        hasSeparateAudio: Boolean,
        preferCompatibility: Boolean = false,
        @Suppress("UNUSED_PARAMETER") capAt1080p: Boolean = false
    ): Int {
        val tierA = resolutionTier(a)
        val tierB = resolutionTier(b)
        if (tierA != null && tierB != null && tierA != tierB) {
            return tierB.compareTo(tierA)
        }
        return compareVideoCandidates(a, b, hasSeparateAudio, preferCompatibility)
    }

    fun findSuspiciousApproxIds(formats: List<Format>): Set<String> {
        val suspicious = mutableSetOf<String>()
        val byTier = formats.filter { isVideo(it) }.groupBy { resolutionTier(it) }
        for ((tier, group) in byTier) {
            if (tier == null) continue
            val maxDirectSize = group
                .filter { detectProtocol(it) == ProtocolKind.DIRECT && it.filesize > 1L }
                .maxOfOrNull { it.filesize } ?: continue
            for (f in group) {
                val proto = detectProtocol(f)
                val isStream = proto == ProtocolKind.HLS || proto == ProtocolKind.DASH
                if (isStream && f.isFilesizeApprox && f.filesize > 1L && f.filesize * 5L < maxDirectSize * 2L) {
                    suspicious.add(f.format_id)
                }
            }
        }
        return suspicious
    }

    fun curateVideoFormats(
        formats: List<Format>,
        hasSeparateAudio: Boolean,
        preferCompatibility: Boolean = false
    ): CuratedFormats {
        if (formats.isEmpty()) {
            return CuratedFormats(emptyList(), emptyList(), null, emptySet())
        }
        val suspicious = findSuspiciousApproxIds(formats)
        if (formats.all { isGenericPlaceholder(it) }) {
            val rec = formats.firstOrNull { resolutionTier(it) == 1080 }?.format_id
                ?: formats.firstOrNull()?.format_id
            return CuratedFormats(formats, formats, rec, suspicious)
        }

        val comparator = Comparator<Format> { a, b ->
            val tierA = resolutionTier(a) ?: -1
            val tierB = resolutionTier(b) ?: -1
            if (tierA != tierB) {
                tierB.compareTo(tierA)
            } else {
                compareVideoCandidates(a, b, hasSeparateAudio, preferCompatibility)
            }
        }
        val allSorted = formats.sortedWith(comparator)

        val withTier = allSorted.filter { resolutionTier(it) != null }
        val withoutTier = allSorted.filter { resolutionTier(it) == null }

        val curatedTiered = withTier
            .groupBy { resolutionTier(it)!! }
            .entries
            .sortedByDescending { it.key }
            .map { (_, candidates) ->
                candidates.sortedWith { a, b -> compareVideoCandidates(a, b, hasSeparateAudio, preferCompatibility) }.first()
            }

        val curatedUntiered = withoutTier
            .distinctBy { Triple(detectProtocol(it), detectVideoCodec(it), it.container.lowercase(Locale.ROOT)) }

        val curated = curatedTiered + curatedUntiered

        val recommended = curatedTiered.firstOrNull { (resolutionTier(it) ?: 0) <= 1080 }
            ?: curatedTiered.lastOrNull()
            ?: curated.firstOrNull()

        return CuratedFormats(
            curated = curated,
            allSorted = allSorted,
            recommendedFormatId = recommended?.format_id,
            suspiciousApproxIds = suspicious
        )
    }

    fun curateAudioFormats(formats: List<Format>): CuratedFormats {
        if (formats.isEmpty()) {
            return CuratedFormats(emptyList(), emptyList(), null, emptySet())
        }
        if (formats.all { isGenericPlaceholder(it) }) {
            return CuratedFormats(formats, formats, formats.firstOrNull()?.format_id, emptySet())
        }

        val comparator = Comparator<Format> { a, b ->
            val origA = a.format_note.contains("original", ignoreCase = true) || a.format_note.contains("default", ignoreCase = true)
            val origB = b.format_note.contains("original", ignoreCase = true) || b.format_note.contains("default", ignoreCase = true)
            if (origA != origB) return@Comparator origB.compareTo(origA)

            val streamA = detectProtocol(a).let { it == ProtocolKind.HLS || it == ProtocolKind.DASH }
            val streamB = detectProtocol(b).let { it == ProtocolKind.HLS || it == ProtocolKind.DASH }
            val kbpsA = audioBitrateKbps(a) ?: 0
            val kbpsB = audioBitrateKbps(b) ?: 0
            if (kbpsA != kbpsB) return@Comparator kbpsB.compareTo(kbpsA)
            if (streamA != streamB) return@Comparator streamA.compareTo(streamB)
            b.filesize.compareTo(a.filesize)
        }

        val allSorted = formats.sortedWith(comparator)
        val curated = allSorted.distinctBy { f ->
            val bucket = ((audioBitrateKbps(f) ?: 0) + 15) / 32
            val lang = f.lang.orEmpty().lowercase(Locale.ROOT)
            val codec = detectAudioCodec(f)
            Triple(lang, bucket, codec)
        }

        val recommended = curated.firstOrNull {
            val c = detectAudioCodec(it)
            val ext = it.container.lowercase(Locale.ROOT)
            (c == AudioCodecFamily.AAC || ext == "m4a" || c == AudioCodecFamily.MP3) && (audioBitrateKbps(it) ?: 128) >= 96
        } ?: curated.firstOrNull()

        return CuratedFormats(
            curated = curated,
            allSorted = allSorted,
            recommendedFormatId = recommended?.format_id,
            suspiciousApproxIds = emptySet()
        )
    }

    fun describeRow(
        format: Format,
        isRecommended: Boolean,
        isSuspiciousApprox: Boolean,
        hasSeparateAudio: Boolean,
        additionalAudioFormats: List<Format> = emptyList(),
        showSize: Boolean = true,
        labels: Labels = Labels()
    ): RowPresentation {
        val placeholder = isGenericPlaceholder(format)
        val badge = badgeLabel(format, labels)
        val video = isVideo(format)

        val title = if (placeholder) {
            when {
                format.format_note.equals("best", ignoreCase = true) -> labels.badgeAuto
                format.format_note.equals("worst", ignoreCase = true) -> labels.badgeSaver
                format.format_note.isNotBlank() -> format.format_note
                else -> labels.defaultLabel
            }
        } else if (video) {
            val dims = extractDimensions(format)?.let { (w, h) -> "${w}×${h}" }
            val fps = fpsInt(format)?.takeIf { it >= 50 }?.let { String.format(Locale.getDefault(), labels.fpsTemplate, it) }
            val baseTitle = dims ?: resolutionTier(format)?.let { tier ->
                when {
                    tier >= 1440 -> String.format(Locale.getDefault(), labels.uhdTemplate, badge)
                    tier >= 720 -> String.format(Locale.getDefault(), labels.hdTemplate, badge)
                    else -> String.format(Locale.getDefault(), labels.sdTemplate, badge)
                }
            } ?: format.format_note.ifBlank { labels.defaultLabel }
            if (fps != null) "$baseTitle · $fps" else baseTitle
        } else {
            buildAudioTitle(format, labels)
        }

        val tags = mutableListOf<String>()
        val containerUpper = format.container.trim().uppercase(Locale.ROOT)
            .takeUnless { it.isEmpty() || it == "DEFAULT" || it == "NONE" || it == "?" }

        if (video) {
            if (containerUpper != null && containerUpper != "MP4") {
                tags.add(containerUpper)
            }
            if (!placeholder) {
                when (detectProtocol(format)) {
                    ProtocolKind.HLS, ProtocolKind.DASH -> tags.add(labels.stream)
                    ProtocolKind.DIRECT -> {
                        if (!hasSeparateAudio || hasAudio(format)) {
                            tags.add(labels.direct)
                        }
                    }
                    ProtocolKind.UNKNOWN -> {}
                }
            }
            if (!placeholder) {
                val codecFam = detectVideoCodec(format)
                videoCodecLabel(codecFam, format.vcodec)?.let {
                    if (!it.equals(labels.defaultLabel, ignoreCase = true)) tags.add(it)
                }

                val proto = detectProtocol(format)
                val isStream = proto == ProtocolKind.HLS || proto == ProtocolKind.DASH
                val isMp4 = containerUpper == null || containerUpper == "MP4"
                val isCompat = !isStream && isMp4 && (
                    codecFam == VideoCodecFamily.H264 ||
                        (codecFam == VideoCodecFamily.UNKNOWN && proto == ProtocolKind.DIRECT)
                    )
                if (isCompat) {
                    tags.add(labels.compatible)
                }
            }
        } else {
            if (containerUpper != null) tags.add(containerUpper)
            val aCodec = detectAudioCodec(format)
            audioCodecLabel(aCodec, format.acodec)?.let {
                if (!it.equals(containerUpper, ignoreCase = true)) tags.add(it)
            }
            if (!placeholder && (containerUpper == "M4A" || containerUpper == "MP3" || aCodec == AudioCodecFamily.AAC || aCodec == AudioCodecFamily.MP3)) {
                tags.add(labels.compatible)
            }
            format.lang?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) }?.let {
                tags.add(it.uppercase(Locale.ROOT))
            }
        }

        var totalBytes = format.filesize
        if (additionalAudioFormats.isNotEmpty() && totalBytes > 10L) {
            totalBytes += additionalAudioFormats.sumOf { it.filesize.coerceAtLeast(0L) }
        }
        val approx = format.isFilesizeApprox || additionalAudioFormats.any { it.isFilesizeApprox }

        val (sizeText, isUnknown) = when {
            placeholder && totalBytes <= 1L -> "" to false
            !showSize || totalBytes <= 1L || isSuspiciousApprox -> labels.sizeUnknown to true
            else -> {
                val converted = FileUtil.convertFileSize(totalBytes)
                if (converted == "?") {
                    labels.sizeUnknown to true
                } else if (approx) {
                    String.format(Locale.getDefault(), labels.estimateTemplate, converted) to false
                } else {
                    converted to false
                }
            }
        }

        return RowPresentation(
            badgeText = badge,
            titleText = title,
            subtitleText = tags.distinct().joinToString(" · "),
            sizeText = sizeText,
            isSizeApprox = approx && !isUnknown && sizeText.isNotEmpty(),
            isSizeUnknown = isUnknown,
            isRecommended = isRecommended
        )
    }

    fun confirmButtonLabel(
        context: Context,
        selectedFormat: Format?,
        additionalAudioFormats: List<Format> = emptyList(),
        suspiciousApproxIds: Set<String> = emptySet()
    ): String {
        if (selectedFormat == null) return context.getString(R.string.studio_format_confirm)
        val labels = Labels.from(context)
        val badge = badgeLabel(selectedFormat, labels)
        val row = describeRow(
            format = selectedFormat,
            isRecommended = false,
            isSuspiciousApprox = selectedFormat.format_id in suspiciousApproxIds,
            hasSeparateAudio = additionalAudioFormats.isNotEmpty(),
            additionalAudioFormats = additionalAudioFormats,
            showSize = true,
            labels = labels
        )
        return if (row.sizeText.isNotBlank() && !row.isSizeUnknown) {
            context.getString(R.string.studio_format_confirm_detail_size, badge, row.sizeText)
        } else {
            context.getString(R.string.studio_format_confirm_detail, badge)
        }
    }

    /**
     * Concise, plain-language clarity summary for the quality card and compact rows:
     * highlights recommendation, resolution/bitrate, format container, and known size without codec/ID clutter.
     */
    fun formatSimpleSummary(
        format: Format,
        additionalAudioFormats: List<Format> = emptyList(),
        isRecommended: Boolean = false,
        showSize: Boolean = true,
        recommendedLabel: String = "推荐",
        autoLabel: String = "自动最高画质",
        labels: Labels = Labels()
    ): String {
        val idLower = format.format_id.lowercase(Locale.ROOT)
        val isAutoGeneric = idLower in setOf("", "0", "best", "ba", "bv") ||
            format.format_note.equals("best", ignoreCase = true)
        val isWorstGeneric = idLower in setOf("worst", "wa", "wv") ||
            format.format_note.equals("worst", ignoreCase = true)

        val primaryTier = when {
            isAutoGeneric -> null
            isWorstGeneric -> labels.badgeSaver
            isVideo(format) -> resolutionTier(format)?.let { tier ->
                val base = when {
                    tier >= 4320 -> "8K"
                    tier >= 2160 -> "4K"
                    tier >= 1440 -> "2K"
                    else -> "${tier}P"
                }
                val fps = fpsInt(format)?.takeIf { it >= 50 }
                if (fps != null) "$base ${fps}fps" else base
            }
            else -> audioBitrateKbps(format)?.let { "${it} kbps" }
        }

        val container = format.container.trim().uppercase(Locale.ROOT)
            .takeUnless { it in setOf("", "?", "DEFAULT", "NONE", "NA") }

        val totalSize = format.filesize.let {
            if (it > 10L) it + additionalAudioFormats.sumOf { a -> a.filesize.coerceAtLeast(0L) } else it
        }
        val approx = format.isFilesizeApprox || additionalAudioFormats.any { it.isFilesizeApprox }
        val knownSize = if (showSize && totalSize > 1L) {
            val converted = FileUtil.convertFileSize(totalSize)
            if (converted == "?") null
            else if (approx) String.format(Locale.getDefault(), labels.estimateTemplate, converted)
            else converted
        } else null

        val parts = buildList {
            if (isRecommended && !isAutoGeneric) add(recommendedLabel)
            if (primaryTier != null) add(primaryTier)
            if (container != null) add(container)
            if (knownSize != null) add(knownSize)
        }.distinctBy { it.uppercase(Locale.ROOT) }

        return parts.joinToString(" · ").ifEmpty { autoLabel }
    }

    private fun buildAudioTitle(format: Format, labels: Labels): String {
        val rawNote = format.format_note.trim()
        val noteLower = rawNote.lowercase(Locale.ROOT)
        val kbps = audioBitrateKbps(format)
        val qualityName = when {
            noteLower.contains("high") || (kbps != null && kbps >= 150) -> labels.audioHigh
            noteLower.contains("ultralow") || noteLower.contains("low") || (kbps != null && kbps <= 70) -> labels.audioLow
            noteLower.contains("medium") || kbps != null -> labels.audioMedium
            rawNote.isNotEmpty() -> rawNote.replace(Regex("""\baudio\b""", RegexOption.IGNORE_CASE), "").trim().ifEmpty { labels.audioMedium }
            else -> labels.audioMedium
        }
        return if (kbps != null) "$qualityName · ${kbps} kbps" else qualityName
    }
}
