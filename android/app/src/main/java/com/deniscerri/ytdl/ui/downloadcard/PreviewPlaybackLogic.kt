package com.deniscerri.ytdl.ui.downloadcard

import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import java.net.URI
import java.util.Locale

internal object PreviewPlaybackLogic {

    sealed interface PreviewTarget {
        data class DirectUrl(val url: String) : PreviewTarget
        data class PlaylistItem(val url: String, val playlistIndex: Int) : PreviewTarget
        data class Ambiguous(val reason: String) : PreviewTarget

        val cacheKey: String?
            get() = when (this) {
                is DirectUrl -> "direct:$url"
                is PlaylistItem -> "playlist:$url#$playlistIndex"
                is Ambiguous -> null
            }
    }

    data class PreviewRequestPlan(
        val url: String,
        val useNoPlaylist: Boolean,
        val playlistItemsArg: String,
    )

    private val gifHosts = setOf(
        "giphy.com", "media.giphy.com", "i.giphy.com",
        "tenor.com", "media.tenor.com", "c.tenor.com",
        "gfycat.com", "redgifs.com", "www.redgifs.com"
    )

    private val gifWebsites = setOf("giphy", "tenor", "gfycat", "redgifs")

    private val allowedPreviewHeaders = setOf("referer", "origin", "user-agent", "accept")

    private val excludedPreviewContainers = setOf(
        "mhtml", "jpg", "jpeg", "png", "webp",
        "vtt", "srt", "ass", "ttml", "srv1", "srv2", "srv3", "json3"
    )

    private val previewVideoContainers = setOf("mp4", "webm", "mov", "m4v", "mkv", "3gp", "ts")

    private val previewAudioContainers = setOf("m4a", "mp3", "aac", "opus", "ogg", "flac", "wav", "oga", "weba")

    private val allowedPreviewProtocols = setOf("", "http", "https", "m3u8", "m3u8_native")

    /**
     * Filters header maps strictly to [allowedPreviewHeaders] (case-insensitive) and rejects
     * blank keys/values or any CR/LF characters to prevent header injection or credential leakage.
     */
    fun filterAllowedHeaders(vararg rawMaps: Map<String, String>?): Map<String, String> {
        val merged = LinkedHashMap<String, Pair<String, String>>()
        for (rawMap in rawMaps) {
            if (rawMap.isNullOrEmpty()) continue
            for ((rawKey, rawValue) in rawMap) {
                val key = rawKey.trim()
                val lowerKey = key.lowercase(Locale.ROOT)
                if (lowerKey !in allowedPreviewHeaders) continue
                if (key.contains('\r') || key.contains('\n')) continue
                if (rawValue.isBlank() || rawValue.contains('\r') || rawValue.contains('\n')) continue
                merged[lowerKey] = key to rawValue.trim()
            }
        }
        return LinkedHashMap<String, String>(merged.size).apply {
            for ((_, pair) in merged) {
                put(pair.first, pair.second)
            }
        }
    }

    /**
     * Selects playable preview tracks directly from formats already parsed in the initial yt-dlp JSON,
     * mirroring Desktop's PickPreview rules so preview avoids redundant secondary extractor calls.
     */
    fun selectPreviewTracksFromFormats(
        formats: List<Format>,
        headerLookup: (String) -> Map<String, String> = { emptyMap() },
    ): List<YTDLPUtil.PreviewTrack> {
        if (formats.isEmpty()) return emptyList()

        data class Candidate(
            val format: Format,
            val cleanUrl: String,
            val protocol: String,
            val ext: String,
            val hasVideo: Boolean,
            val hasAudio: Boolean,
            val muxedOrSingle: Boolean,
            val videoOnly: Boolean,
            val audioOnly: Boolean,
            val tbr: Double,
        )

        val candidates = formats.mapNotNull { format ->
            val cleanUrl = format.url.orEmpty().trim()
            if (!isHttpUrl(cleanUrl) || !hasNoUserInfo(cleanUrl)) return@mapNotNull null

            val protocol = format.protocol.orEmpty().trim().lowercase(Locale.ROOT)
            if (protocol !in allowedPreviewProtocols) return@mapNotNull null

            val ext = format.container.trim().lowercase(Locale.ROOT)
            if (ext in excludedPreviewContainers) return@mapNotNull null

            if (format.format_note.contains("storyboard", ignoreCase = true)) return@mapNotNull null

            val vcodec = format.vcodec.trim()
            val acodec = format.acodec.trim()
            val vcodecPresent = vcodec.isNotEmpty() && !vcodec.equals("none", ignoreCase = true) && !vcodec.equals("null", ignoreCase = true)
            val acodecNone = acodec.equals("none", ignoreCase = true)
            val acodecMissing = acodec.isEmpty() || acodec.equals("null", ignoreCase = true)
            val hasAudio = !acodecMissing && !acodecNone

            val hasVideo = when {
                vcodecPresent && vcodec.equals("unknown", ignoreCase = true) -> ext in previewVideoContainers
                vcodecPresent -> ext !in previewAudioContainers
                acodecMissing -> ext in previewVideoContainers
                else -> false
            }

            if (!hasVideo && !hasAudio) return@mapNotNull null

            Candidate(
                format = format,
                cleanUrl = cleanUrl,
                protocol = protocol,
                ext = ext,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                muxedOrSingle = hasVideo && (hasAudio || acodecMissing),
                videoOnly = hasVideo && acodecNone,
                audioOnly = !hasVideo && hasAudio,
                tbr = parseNumericTbr(format.tbr),
            )
        }

        if (candidates.isEmpty()) return emptyList()

        fun videoCodecRank(c: Candidate): Int {
            val isMp4 = c.ext == "mp4"
            val isH264 = c.format.vcodec.lowercase(Locale.ROOT).let { it.contains("avc1") || it.contains("h264") }
            return when {
                isMp4 && isH264 -> 2
                isMp4 || isH264 -> 1
                else -> 0
            }
        }

        fun audioCodecRank(c: Candidate): Int {
            val ac = c.format.acodec.lowercase(Locale.ROOT)
            return if (c.ext in setOf("m4a", "aac", "opus") || ac.contains("mp4a") || ac.contains("aac") || ac.contains("opus")) {
                1
            } else {
                0
            }
        }

        fun pickBestVideo(pool: List<Candidate>, preferUnder720: Boolean): Candidate? {
            if (pool.isEmpty()) return null
            return pool.maxWithOrNull(
                compareBy<Candidate>(
                    { if (!it.protocol.startsWith("m3u8")) 1 else 0 },
                    { videoCodecRank(it) },
                    {
                        val h = it.format.height ?: 0
                        if (preferUnder720) h else -kotlin.math.abs(h - 720)
                    },
                    { it.tbr }
                )
            )
        }

        fun pickBestAudio(pool: List<Candidate>): Candidate? {
            if (pool.isEmpty()) return null
            return pool.maxWithOrNull(
                compareBy<Candidate>(
                    { if (!it.protocol.startsWith("m3u8")) 1 else 0 },
                    { audioCodecRank(it) },
                    { it.tbr }
                )
            )
        }

        fun toTrack(c: Candidate): YTDLPUtil.PreviewTrack = YTDLPUtil.PreviewTrack(
            url = c.cleanUrl,
            protocol = c.format.protocol.orEmpty().trim(),
            headers = filterAllowedHeaders(headerLookup(c.cleanUrl))
        )

        val muxed = candidates.filter { it.muxedOrSingle }
        val videoOnly = candidates.filter { it.videoOnly }
        val audioOnly = candidates.filter { it.audioOnly }

        // 1. Best muxed/single <= 720p (unknown height treated as 0)
        pickBestVideo(muxed.filter { (it.format.height ?: 0) <= 720 }, preferUnder720 = true)?.let {
            return listOf(toTrack(it))
        }

        // 2. Best videoOnly <= 720p + best audioOnly
        val bestAudio = pickBestAudio(audioOnly)
        if (bestAudio != null) {
            pickBestVideo(videoOnly.filter { (it.format.height ?: 0) <= 720 }, preferUnder720 = true)?.let { v ->
                return listOf(toTrack(v), toTrack(bestAudio))
            }
        }

        // 3. Best muxed/single (any height)
        pickBestVideo(muxed, preferUnder720 = false)?.let {
            return listOf(toTrack(it))
        }

        // 4. Silent videoOnly when no audioOnly track exists (e.g. X tweet_video GIF)
        if (bestAudio == null && videoOnly.isNotEmpty()) {
            val under720 = pickBestVideo(videoOnly.filter { (it.format.height ?: 0) <= 720 }, preferUnder720 = true)
            val chosen = under720 ?: pickBestVideo(videoOnly, preferUnder720 = false)
            if (chosen != null) return listOf(toTrack(chosen))
        }

        // 5. Best videoOnly (any height) + best audioOnly
        if (bestAudio != null && videoOnly.isNotEmpty()) {
            pickBestVideo(videoOnly, preferUnder720 = false)?.let { v ->
                return listOf(toTrack(v), toTrack(bestAudio))
            }
        }

        // 6. Audio-only fallback
        if (bestAudio != null) {
            return listOf(toTrack(bestAudio))
        }

        return emptyList()
    }

    private fun parseNumericTbr(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        val cleaned = raw.trim().removeSuffix("k").removeSuffix("K").trim()
        return cleaned.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    }

    private fun hasNoUserInfo(rawUrl: String): Boolean {
        val parsed = runCatching { URI(rawUrl) }
        if (parsed.isSuccess) {
            return parsed.getOrThrow().userInfo.isNullOrEmpty()
        }
        val authority = rawUrl.substringAfter("://", "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        return authority.isNotEmpty() && !authority.contains('@')
    }

    /**
     * Resolves an unambiguous preview target for [item].
     * - Independent item URLs never inherit a global playlist index.
     * - Shared post/playlist URLs require a unique positive playlistIndex; otherwise fails explicitly.
     */
    fun resolveTarget(item: ResultItem, siblings: List<ResultItem> = emptyList()): PreviewTarget {
        val rawUrl = item.url.trim()
        if (!isHttpUrl(rawUrl)) {
            return PreviewTarget.Ambiguous("Invalid or unsupported preview URL scheme.")
        }

        val playlistUrl = item.playlistURL?.trim().orEmpty()
        val hasSameUrlSibling = siblings.count { sibling ->
            sibling !== item && sameNormalizedUrl(sibling.url, rawUrl)
        } > 0
        val matchesPlaylistUrl = playlistUrl.isNotBlank() && isHttpUrl(playlistUrl) && sameNormalizedUrl(rawUrl, playlistUrl)

        if (hasSameUrlSibling || matchesPlaylistUrl) {
            val idx = item.playlistIndex?.takeIf { it > 0 }
                ?: return PreviewTarget.Ambiguous("Shared multi-video URL is missing a valid playlist index.")

            val duplicateIndexSibling = siblings.any { sibling ->
                sibling !== item && sameNormalizedUrl(sibling.url, rawUrl) && sibling.playlistIndex == idx
            }
            if (duplicateIndexSibling) {
                return PreviewTarget.Ambiguous("Multiple entries share the same URL and playlist index $idx.")
            }

            val containerUrl = if (playlistUrl.isNotBlank() && isHttpUrl(playlistUrl)) playlistUrl else rawUrl
            return PreviewTarget.PlaylistItem(url = containerUrl, playlistIndex = idx)
        }

        return PreviewTarget.DirectUrl(url = rawUrl)
    }

    fun buildRequestPlan(url: String, playlistIndex: Int?): PreviewRequestPlan {
        return if (playlistIndex != null && playlistIndex > 0) {
            PreviewRequestPlan(
                url = url,
                useNoPlaylist = false,
                playlistItemsArg = playlistIndex.toString()
            )
        } else {
            PreviewRequestPlan(
                url = url,
                useNoPlaylist = true,
                playlistItemsArg = "1"
            )
        }
    }

    /**
     * Returns true ONLY when structured metadata or media URLs explicitly identify a GIF / animated video
     * (including X/Twitter tweet_video silent MP4). Never guesses from title text, short duration, or mute audio.
     */
    fun isLoopingAnimation(
        item: ResultItem,
        tracks: List<YTDLPUtil.PreviewTrack> = emptyList()
    ): Boolean {
        val website = item.website.trim().lowercase(Locale.ROOT)
        if (website in gifWebsites) return true

        if (isExplicitGifUrl(item.url) || isExplicitGifUrl(item.thumb)) return true

        if (tracks.any { isExplicitGifUrl(it.url) }) return true

        for (format in item.formats) {
            if (isExplicitGifFormat(format)) return true
        }
        return false
    }

    private fun isExplicitGifFormat(format: Format): Boolean {
        if (format.container.trim().equals("gif", ignoreCase = true)) return true
        if (format.vcodec.trim().equals("gif", ignoreCase = true)) return true
        val note = format.format_note.trim().lowercase(Locale.ROOT)
        if (note == "gif" || note == "animated_gif" || note == "animated-gif") return true
        if (isExplicitGifUrl(format.url.orEmpty())) return true
        return false
    }

    private fun isExplicitGifUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val cleanPath = trimmed.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        if (cleanPath.endsWith(".gif")) return true
        if (cleanPath.contains("/tweet_video/") || cleanPath.contains("/tweet_video_thumb/")) return true
        val host = runCatching { URI(trimmed).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        return host in gifHosts || host.endsWith(".giphy.com") || host.endsWith(".tenor.com")
    }

    private fun isHttpUrl(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun sameNormalizedUrl(a: String?, b: String?): Boolean {
        val na = a.orEmpty().trim().trimEnd('/')
        val nb = b.orEmpty().trim().trimEnd('/')
        return na.isNotEmpty() && na == nb
    }
}

/**
 * Strictly in-memory, short-TTL bounded session cache for resolved preview tracks.
 * Never persists signed URLs or extractor headers to disk or preferences.
 */
internal class PreviewTrackSessionCache(
    private val maxEntries: Int = 32,
    private val ttlMs: Long = 300_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val maxHeaderEntries: Int = 128,
) {
    private data class Entry(
        val tracks: List<YTDLPUtil.PreviewTrack>,
        val savedAtMs: Long,
    )

    private data class HeaderEntry(
        val headers: Map<String, String>,
        val savedAtMs: Long,
    )

    private val lock = Any()
    private val store = LinkedHashMap<String, Entry>(maxEntries + 1, 0.75f, true)
    private val headerStore = LinkedHashMap<String, HeaderEntry>(maxHeaderEntries + 1, 0.75f, true)

    fun get(key: String): List<YTDLPUtil.PreviewTrack>? = synchronized(lock) {
        val entry = store[key] ?: return null
        if (clockMs() - entry.savedAtMs > ttlMs) {
            store.remove(key)
            return null
        }
        entry.tracks
    }

    fun put(key: String, tracks: List<YTDLPUtil.PreviewTrack>) {
        if (tracks.isEmpty()) return
        synchronized(lock) {
            store[key] = Entry(tracks = tracks, savedAtMs = clockMs())
            while (store.size > maxEntries) {
                val eldest = store.entries.iterator().next().key
                store.remove(eldest)
            }
        }
    }

    fun rememberHeaders(url: String, headers: Map<String, String>) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val filtered = PreviewPlaybackLogic.filterAllowedHeaders(headers)
        if (filtered.isEmpty()) return
        synchronized(lock) {
            headerStore[cleanUrl] = HeaderEntry(headers = filtered, savedAtMs = clockMs())
            while (headerStore.size > maxHeaderEntries) {
                val eldest = headerStore.entries.iterator().next().key
                headerStore.remove(eldest)
            }
        }
    }

    fun getHeaders(url: String): Map<String, String> = synchronized(lock) {
        val cleanUrl = url.trim()
        val entry = headerStore[cleanUrl] ?: return emptyMap()
        if (clockMs() - entry.savedAtMs > ttlMs) {
            headerStore.remove(cleanUrl)
            return emptyMap()
        }
        entry.headers
    }

    fun invalidateHeaders(urls: Collection<String>) {
        if (urls.isEmpty()) return
        synchronized(lock) {
            for (url in urls) {
                headerStore.remove(url.trim())
            }
        }
    }

    fun invalidate(key: String) {
        synchronized(lock) {
            store.remove(key)
        }
    }

    fun clear() = synchronized(lock) {
        store.clear()
        headerStore.clear()
    }

    val size: Int
        get() = synchronized(lock) { store.size }

    val headerSize: Int
        get() = synchronized(lock) { headerStore.size }

    companion object {
        val shared = PreviewTrackSessionCache()
    }
}
