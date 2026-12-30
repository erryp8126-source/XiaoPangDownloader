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
        "vtt", "srt", "ass", "ttml", "srv1", "srv2", "srv3", "json3",
        "html", "htm", "xhtml", "php", "asp", "aspx", "jsp", "txt", "xml", "json"
    )

    private val webpageExtensions = setOf(
        ".html", ".htm", ".xhtml", ".php", ".asp", ".aspx", ".jsp"
    )

    private val previewVideoContainers = setOf("mp4", "webm", "mov", "m4v", "mkv", "3gp", "ts")

    private val previewAudioContainers = setOf("m4a", "mp3", "aac", "opus", "ogg", "flac", "wav", "oga", "weba")

    private val allowedPreviewProtocols = setOf("", "http", "https", "m3u8", "m3u8_native")

    data class TopLevelMediaCandidate(
        val url: String = "",
        val ext: String = "",
        val protocol: String = "",
        val vcodec: String = "",
        val acodec: String = "",
        val hasDrm: Boolean = false,
        val type: String = "",
        val webpageUrl: String = "",
        val originalUrl: String = "",
        val headers: Map<String, String> = emptyMap(),
    )

    data class LocalResolution(
        val tracks: List<YTDLPUtil.PreviewTrack>,
        val fromCache: Boolean,
        val isLoopingAnimation: Boolean,
    )

    data class PlaybackResolution(
        val tracks: List<YTDLPUtil.PreviewTrack>,
        val usedLocalTracks: Boolean,
        val isLoopingAnimation: Boolean,
    )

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
    ): List<YTDLPUtil.PreviewTrack> = selectPreviewTracksFromFormats(
        formats = formats,
        urlAllowed = { true },
        headerLookup = headerLookup,
    )

    fun selectPreviewTracksFromFormats(
        formats: List<Format>,
        urlAllowed: (String) -> Boolean,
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
            if (!urlAllowed(cleanUrl)) return@mapNotNull null
            if (isWebpageUrlPath(cleanUrl)) return@mapNotNull null

            val protocol = format.protocol.orEmpty().trim().lowercase(Locale.ROOT)
            if (protocol !in allowedPreviewProtocols) return@mapNotNull null

            val ext = format.container.trim().lowercase(Locale.ROOT)
            if (ext in excludedPreviewContainers) return@mapNotNull null

            if (format.format_note.contains("storyboard", ignoreCase = true)) return@mapNotNull null

            val vcodec = format.vcodec.trim()
            val acodec = format.acodec.trim()
            val vcodecNone = vcodec.equals("none", ignoreCase = true)
            val vcodecMissing = vcodec.isEmpty() ||
                vcodec.equals("null", ignoreCase = true) ||
                vcodec.equals("unknown", ignoreCase = true)
            val vcodecPresent = !vcodecNone && !vcodecMissing
            val acodecNone = acodec.equals("none", ignoreCase = true)
            val acodecMissing = acodec.isEmpty() ||
                acodec.equals("null", ignoreCase = true) ||
                acodec.equals("unknown", ignoreCase = true)
            val hasAudio = !acodecMissing && !acodecNone

            // Supports silent tweet_video MP4 where acodec="none" and vcodec is missing/unknown,
            // while still rejecting explicit vcodec="none" (non-video) or audio-only containers.
            val hasVideo = when {
                vcodecNone -> false
                vcodecPresent -> ext !in previewAudioContainers
                else -> ext in previewVideoContainers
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

    /**
     * Safely selects a top-level direct media URL when both `formats` and `requested_formats`
     * are missing or empty. Strictly rejects webpages, DRM, playlists, non-HTTP, and credentialed URLs.
     */
    fun selectTopLevelPreviewTracks(
        candidate: TopLevelMediaCandidate,
        headerLookup: (String) -> Map<String, String> = { emptyMap() },
        urlAllowed: (String) -> Boolean = { true },
    ): List<YTDLPUtil.PreviewTrack> {
        if (candidate.hasDrm) return emptyList()
        val type = candidate.type.trim().lowercase(Locale.ROOT)
        if (type in setOf("playlist", "url", "url_transparent", "multi_video")) return emptyList()

        val cleanUrl = candidate.url.trim()
        if (!isHttpUrl(cleanUrl) || !hasNoUserInfo(cleanUrl)) return emptyList()
        if (!urlAllowed(cleanUrl)) return emptyList()
        if (isWebpageUrlPath(cleanUrl)) return emptyList()

        val protocol = candidate.protocol.trim().lowercase(Locale.ROOT)
        if (protocol !in allowedPreviewProtocols) return emptyList()

        val ext = candidate.ext.trim().lowercase(Locale.ROOT)
        if (ext in excludedPreviewContainers) return emptyList()

        val matchesPageUrl = sameNormalizedUrl(cleanUrl, candidate.webpageUrl) ||
            sameNormalizedUrl(cleanUrl, candidate.originalUrl)
        if (matchesPageUrl && !isDirectMediaUrlPath(cleanUrl)) {
            return emptyList()
        }

        val vcodec = candidate.vcodec.trim()
        val acodec = candidate.acodec.trim()
        val vcodecNone = vcodec.equals("none", ignoreCase = true)
        val acodecNone = acodec.equals("none", ignoreCase = true)
        if (vcodecNone && acodecNone) return emptyList()

        val vcodecPresent = !vcodecNone && vcodec.isNotEmpty() &&
            !vcodec.equals("null", ignoreCase = true) && !vcodec.equals("unknown", ignoreCase = true)
        val acodecPresent = !acodecNone && acodec.isNotEmpty() &&
            !acodec.equals("null", ignoreCase = true) && !acodec.equals("unknown", ignoreCase = true)

        val hasMediaSignal = ext in previewVideoContainers ||
            ext in previewAudioContainers ||
            protocol.startsWith("m3u8") ||
            isDirectMediaUrlPath(cleanUrl) ||
            vcodecPresent ||
            acodecPresent
        if (!hasMediaSignal) return emptyList()

        val safeHeaders = filterAllowedHeaders(candidate.headers, headerLookup(cleanUrl))
        return listOf(
            YTDLPUtil.PreviewTrack(
                url = cleanUrl,
                protocol = candidate.protocol.trim(),
                headers = safeHeaders
            )
        )
    }

    /**
     * Computes a deterministic seed cache key during initial JSON parsing (before the full sibling
     * list is assembled). When [isMultiEntry] is true and a positive playlistIndex exists on a
     * shared/container URL (including query-variant or x.com/twitter.com container URLs), always
     * keys by `playlist:<containerUrl>#<index>` so entries never overwrite each other under
     * `direct:<sharedUrl>`.
     */
    fun resolveSeedCacheKey(item: ResultItem, isMultiEntry: Boolean = false): String? {
        val rawUrl = item.url.trim()
        if (!isHttpUrl(rawUrl)) return null
        val playlistUrl = item.playlistURL?.trim().orEmpty()
        val idx = item.playlistIndex?.takeIf { it > 0 }
        val hasValidPlaylistUrl = playlistUrl.isNotBlank() && isHttpUrl(playlistUrl)

        if (hasValidPlaylistUrl && sameContainerUrl(rawUrl, playlistUrl)) {
            return if (idx != null) PreviewTarget.PlaylistItem(playlistUrl, idx).cacheKey else null
        }

        if (idx != null) {
            if (isMultiEntry && playlistUrl.isBlank()) {
                return PreviewTarget.PlaylistItem(rawUrl, idx).cacheKey
            }
            if (isMultiEntry && hasValidPlaylistUrl) {
                return PreviewTarget.PlaylistItem(playlistUrl, idx).cacheKey
            }
        }
        return resolveTarget(item).cacheKey
    }

    /**
     * Seeds [cache] from a single parsed yt-dlp entry, checking `formats`, then `requested_formats`,
     * then top-level direct media `url` while preserving strict header allowlisting and DRM/webpage guards.
     *
     * When [isMultiEntry] has a non-empty [ResultItem.playlistURL] whose path differs from [ResultItem.url]
     * (could be either an independent playlist video like YouTube `watch?v=...` or a shared raw URL with
     * a distinct container URL), seeds `playlist:<playlistURL>#<index>` and only populates `direct:<rawUrl>`
     * while `<rawUrl>` remains unshared; if a second index shares `<rawUrl>`, `direct:<rawUrl>` is evicted
     * so no wrong item ever resides under an ambiguous `direct:` key.
     */
    fun seedFromParsedEntry(
        item: ResultItem,
        isMultiEntry: Boolean,
        formats: List<Format>,
        requestedFormats: List<Format> = emptyList(),
        topLevel: TopLevelMediaCandidate? = null,
        cache: PreviewTrackSessionCache = PreviewTrackSessionCache.shared,
    ): List<YTDLPUtil.PreviewTrack> {
        val cacheKey = resolveSeedCacheKey(item, isMultiEntry = isMultiEntry) ?: return emptyList()
        val headerLookup: (String) -> Map<String, String> = { cache.getHeaders(it) }

        val selected = selectPreviewTracksFromFormats(formats, headerLookup = headerLookup)
            .ifEmpty { selectPreviewTracksFromFormats(requestedFormats, headerLookup = headerLookup) }
            .ifEmpty {
                if (topLevel != null) {
                    selectTopLevelPreviewTracks(topLevel, headerLookup = headerLookup)
                } else {
                    emptyList()
                }
            }

        if (selected.isNotEmpty()) {
            selected.forEach { track ->
                if (track.headers.isNotEmpty()) {
                    cache.rememberHeaders(track.url, track.headers)
                }
            }
            cache.put(cacheKey, selected)

            val rawUrl = item.url.trim()
            val playlistUrl = item.playlistURL?.trim().orEmpty()
            val idx = item.playlistIndex?.takeIf { it > 0 }
            if (isMultiEntry && idx != null && playlistUrl.isNotBlank() && isHttpUrl(playlistUrl) &&
                isHttpUrl(rawUrl) && !sameContainerUrl(rawUrl, playlistUrl)
            ) {
                cache.putDirectIfUnshared(
                    directKey = PreviewTarget.DirectUrl(rawUrl).cacheKey!!,
                    ownerKey = cacheKey,
                    tracks = selected,
                )
            }
        }
        return selected
    }

    /**
     * Resolves preview tracks strictly from in-memory session cache or already-parsed item formats
     * (zero network / API calls). Never re-picks expired or previously-failed URLs.
     */
    fun resolveLocalTracks(
        item: ResultItem,
        siblings: List<ResultItem> = emptyList(),
        cache: PreviewTrackSessionCache = PreviewTrackSessionCache.shared,
    ): LocalResolution? {
        val target = resolveTarget(item, siblings = siblings)
        val cacheKey = target.cacheKey ?: return null

        val cached = cache.get(cacheKey)
        if (!cached.isNullOrEmpty()) {
            return LocalResolution(
                tracks = cached,
                fromCache = true,
                isLoopingAnimation = isLoopingAnimation(item, cached),
            )
        }

        // If this key previously expired or failed playback, do NOT re-pick stale URLs from item.formats.
        if (cache.isLocalFallbackBlocked(cacheKey)) {
            return null
        }

        val preParsed = selectPreviewTracksFromFormats(
            formats = item.formats,
            headerLookup = { url -> cache.getHeaders(url) },
            urlAllowed = { url -> !cache.isUrlRejected(url) },
        )
        if (preParsed.isEmpty()) return null

        cache.put(cacheKey, preParsed)
        return LocalResolution(
            tracks = preParsed,
            fromCache = false,
            isLoopingAnimation = isLoopingAnimation(item, preParsed),
        )
    }

    /**
     * Unified playback track resolver shared by MultiResultPreviewDialog and unit tests:
     * 1. When `!forceRefresh`, prefers [preloader] / [cache] / local formats (0 network calls).
     * 2. When `forceRefresh` or no valid local track exists, invokes [remoteFetcher] once and caches.
     */
    suspend fun resolvePlaybackTracks(
        item: ResultItem,
        siblings: List<ResultItem> = emptyList(),
        forceRefresh: Boolean = false,
        cache: PreviewTrackSessionCache = PreviewTrackSessionCache.shared,
        preloader: MultiResultPreviewPreloader? = null,
        remoteFetcher: suspend (PreviewTarget) -> List<YTDLPUtil.PreviewTrack>,
    ): PlaybackResolution {
        val target = resolveTarget(item, siblings = siblings)
        if (target is PreviewTarget.Ambiguous) {
            throw IllegalStateException(target.reason)
        }
        val cacheKey = target.cacheKey

        if (forceRefresh && cacheKey != null) {
            cache.invalidate(cacheKey)
            preloader?.invalidate(cacheKey)
        }

        if (!forceRefresh && cacheKey != null) {
            val preloaded = preloader?.consumePrepared(cacheKey)
            if (preloaded != null && preloaded.tracks.isNotEmpty()) {
                return PlaybackResolution(
                    tracks = preloaded.tracks,
                    usedLocalTracks = true,
                    isLoopingAnimation = preloaded.isLoopingAnimation,
                )
            }

            val local = resolveLocalTracks(item, siblings = siblings, cache = cache)
            if (local != null && local.tracks.isNotEmpty()) {
                return PlaybackResolution(
                    tracks = local.tracks,
                    usedLocalTracks = true,
                    isLoopingAnimation = local.isLoopingAnimation,
                )
            }
        }

        val remoteTracks = remoteFetcher(target)
        if (cacheKey != null && remoteTracks.isNotEmpty()) {
            cache.put(cacheKey, remoteTracks)
        }
        return PlaybackResolution(
            tracks = remoteTracks,
            usedLocalTracks = false,
            isLoopingAnimation = isLoopingAnimation(item, remoteTracks),
        )
    }

    private fun isWebpageUrlPath(rawUrl: String): Boolean {
        val cleanPath = rawUrl.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return webpageExtensions.any { cleanPath.endsWith(it) }
    }

    private fun isDirectMediaUrlPath(rawUrl: String): Boolean {
        val cleanPath = rawUrl.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        if (cleanPath.contains("/tweet_video/")) return true
        val ext = cleanPath.substringAfterLast('.', "")
        return ext == "m3u8" || ext in previewVideoContainers || ext in previewAudioContainers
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
            sibling !== item && sameContainerUrl(sibling.url, rawUrl)
        } > 0
        val matchesPlaylistUrl = playlistUrl.isNotBlank() && isHttpUrl(playlistUrl) && sameContainerUrl(rawUrl, playlistUrl)

        if (hasSameUrlSibling || matchesPlaylistUrl) {
            val idx = item.playlistIndex?.takeIf { it > 0 }
                ?: return PreviewTarget.Ambiguous("Shared multi-video URL is missing a valid playlist index.")

            val duplicateIndexSibling = siblings.any { sibling ->
                sibling !== item && sameContainerUrl(sibling.url, rawUrl) && sibling.playlistIndex == idx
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

    private val xEquivalentHosts = setOf("x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com")
    private val xStatusPathRegex = Regex("^/(?:[^/]+/status|i/web/status|i/status)/[0-9]+$")
    private val xShareTrackingParams = setOf(
        "s", "t", "a", "ref_src", "ref_url", "src",
        "utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_term"
    )

    private fun sameNormalizedUrl(a: String?, b: String?): Boolean {
        val na = a.orEmpty().trim().trimEnd('/')
        val nb = b.orEmpty().trim().trimEnd('/')
        return na.isNotEmpty() && na == nb
    }

    /**
     * Exact normalized URL equality for all sites, plus narrow canonical matching ONLY for genuine
     * X/Twitter status URLs (`/<user>/status/<digits>` or `/i/(web/)?status/<digits>`) with the exact
     * same path, no credentials, standard port, and only known X share-tracking query parameters.
     * All other hosts, paths, non-standard ports, or unknown query parameters use exact equality.
     */
    internal fun sameContainerUrl(a: String?, b: String?): Boolean {
        if (sameNormalizedUrl(a, b)) return true
        val canonA = canonicalizeXStatusUrl(a) ?: return false
        val canonB = canonicalizeXStatusUrl(b) ?: return false
        return canonA == canonB
    }

    private fun canonicalizeXStatusUrl(raw: String?): String? {
        val trimmed = raw.orEmpty().trim()
        if (!isHttpUrl(trimmed) || !hasNoUserInfo(trimmed)) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host !in xEquivalentHosts) return null

        val isStandardPort = uri.port == -1 ||
            (scheme == "http" && uri.port == 80) ||
            (scheme == "https" && uri.port == 443)
        if (!isStandardPort) return null

        val path = uri.path.orEmpty().trimEnd('/')
        if (!xStatusPathRegex.matches(path)) return null

        val rawQuery = uri.rawQuery
        if (!rawQuery.isNullOrBlank()) {
            for (part in rawQuery.split('&')) {
                if (part.isBlank()) continue
                val eq = part.indexOf('=')
                val key = (if (eq >= 0) part.substring(0, eq) else part).trim().lowercase(Locale.ROOT)
                if (key !in xShareTrackingParams) {
                    return null
                }
            }
        }
        return "https://x.com$path"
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

    private data class DirectOwnerEntry(
        val ownerKey: String?,
        val savedAtMs: Long,
    )

    private val lock = Any()
    private val store = LinkedHashMap<String, Entry>(maxEntries + 1, 0.75f, true)
    private val headerStore = LinkedHashMap<String, HeaderEntry>(maxHeaderEntries + 1, 0.75f, true)
    private val blockedLocalKeys = LinkedHashMap<String, Long>(maxEntries + 1, 0.75f, true)
    private val rejectedUrls = LinkedHashMap<String, Long>(maxHeaderEntries + 1, 0.75f, true)
    private val directKeyOwners = LinkedHashMap<String, DirectOwnerEntry>(maxEntries + 1, 0.75f, true)

    fun get(key: String): List<YTDLPUtil.PreviewTrack>? = synchronized(lock) {
        val entry = store[key] ?: return null
        if (clockMs() - entry.savedAtMs > ttlMs) {
            store.remove(key)
            val now = clockMs()
            markBlockedLocked(key, entry.tracks.map { it.url }, now)
            return null
        }
        entry.tracks
    }

    fun put(key: String, tracks: List<YTDLPUtil.PreviewTrack>) {
        if (tracks.isEmpty()) return
        synchronized(lock) {
            putLocked(key, tracks)
        }
    }

    /**
     * Populates a `direct:<url>` cache key during multi-entry seeding only while `<url>` is unique.
     * If a second distinct [ownerKey] shares the same [directKey], evicts [directKey] and marks it
     * as shared (`null` owner) so no ambiguous `direct:` entry can ever serve the wrong item.
     */
    fun putDirectIfUnshared(directKey: String, ownerKey: String, tracks: List<YTDLPUtil.PreviewTrack>) {
        if (tracks.isEmpty()) return
        synchronized(lock) {
            val now = clockMs()
            val existing = directKeyOwners[directKey]
            if (existing != null && now - existing.savedAtMs <= ttlMs) {
                if (existing.ownerKey != ownerKey) {
                    directKeyOwners[directKey] = DirectOwnerEntry(ownerKey = null, savedAtMs = now)
                    store.remove(directKey)
                    return
                }
                directKeyOwners[directKey] = DirectOwnerEntry(ownerKey = ownerKey, savedAtMs = now)
            } else {
                directKeyOwners[directKey] = DirectOwnerEntry(ownerKey = ownerKey, savedAtMs = now)
                while (directKeyOwners.size > maxEntries * 2) {
                    val eldest = directKeyOwners.entries.iterator().next().key
                    directKeyOwners.remove(eldest)
                }
            }
            putLocked(directKey, tracks)
        }
    }

    private fun putLocked(key: String, tracks: List<YTDLPUtil.PreviewTrack>) {
        val now = clockMs()
        store[key] = Entry(tracks = tracks, savedAtMs = now)
        blockedLocalKeys.remove(key)
        for (track in tracks) {
            rejectedUrls.remove(track.url.trim())
        }
        while (store.size > maxEntries) {
            val eldest = store.entries.iterator().next().key
            store.remove(eldest)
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

    fun invalidate(key: String, failedUrls: Collection<String> = emptyList()) {
        synchronized(lock) {
            val removed = store.remove(key)
            val allFailed = LinkedHashSet<String>()
            removed?.tracks?.forEach { allFailed.add(it.url.trim()) }
            failedUrls.forEach { u ->
                val clean = u.trim()
                if (clean.isNotEmpty()) allFailed.add(clean)
            }
            for (u in allFailed) {
                headerStore.remove(u)
            }
            directKeyOwners.remove(key)
            val ownerIter = directKeyOwners.entries.iterator()
            while (ownerIter.hasNext()) {
                if (ownerIter.next().value.ownerKey == key) {
                    ownerIter.remove()
                }
            }
            markBlockedLocked(key, allFailed, clockMs())
        }
    }

    fun isLocalFallbackBlocked(key: String): Boolean = synchronized(lock) {
        key in blockedLocalKeys
    }

    fun isUrlRejected(url: String): Boolean = synchronized(lock) {
        url.trim() in rejectedUrls
    }

    private fun markBlockedLocked(key: String, urls: Collection<String>, nowMs: Long) {
        blockedLocalKeys[key] = nowMs
        while (blockedLocalKeys.size > maxEntries * 2) {
            val eldest = blockedLocalKeys.entries.iterator().next().key
            blockedLocalKeys.remove(eldest)
        }
        for (raw in urls) {
            val clean = raw.trim()
            if (clean.isEmpty()) continue
            rejectedUrls[clean] = nowMs
        }
        while (rejectedUrls.size > maxHeaderEntries * 2) {
            val eldest = rejectedUrls.entries.iterator().next().key
            rejectedUrls.remove(eldest)
        }
    }

    fun clear() = synchronized(lock) {
        store.clear()
        headerStore.clear()
        blockedLocalKeys.clear()
        rejectedUrls.clear()
        directKeyOwners.clear()
    }

    val size: Int
        get() = synchronized(lock) { store.size }

    val headerSize: Int
        get() = synchronized(lock) { headerStore.size }

    companion object {
        val shared = PreviewTrackSessionCache()
    }
}

/**
 * Bounded, cancellable in-memory adjacent preloader for multi-item preview.
 *
 * Preload layer: Track selection & playback-plan preparation strictly ABOVE ExoPlayer.
 * - Preloads ONLY the immediate previous and next items (`currentIndex - 1`, `currentIndex + 1`).
 * - Reuses [PreviewPlaybackLogic.resolveLocalTracks] (session cache / parsed formats, ZERO extra API calls).
 * - Strictly bounded to at most 2 prepared entries; non-adjacent entries are evicted on slide.
 * - Never auto-plays, never pre-downloads media segments, never creates a second ExoPlayer.
 * - Generation-guarded so stale/cancelled preload tasks can never pollute the current page.
 */
internal class MultiResultPreviewPreloader(
    private val cache: PreviewTrackSessionCache = PreviewTrackSessionCache.shared,
    private val maxPrepared: Int = 3,
) {
    data class PreparedPlan(
        val cacheKey: String,
        val tracks: List<YTDLPUtil.PreviewTrack>,
        val isLoopingAnimation: Boolean,
        val generation: Long,
    )

    private val lock = Any()
    private val prepared = LinkedHashMap<String, PreparedPlan>(maxPrepared + 1, 0.75f, true)
    private var activeGeneration: Long = 0L

    fun nextGeneration(): Long = synchronized(lock) {
        ++activeGeneration
    }

    fun currentGeneration(): Long = synchronized(lock) { activeGeneration }

    fun adjacentIndices(currentIndex: Int, totalCount: Int): List<Int> {
        if (totalCount <= 1 || currentIndex !in 0 until totalCount) return emptyList()
        val out = ArrayList<Int>(2)
        if (currentIndex + 1 < totalCount) out.add(currentIndex + 1)
        if (currentIndex - 1 >= 0) out.add(currentIndex - 1)
        return out
    }

    fun preloadAdjacent(
        currentIndex: Int,
        items: List<ResultItem>,
        generation: Long,
        isCancelled: () -> Boolean = { false },
    ): List<String> {
        if (isCancelled() || generation != currentGeneration()) return emptyList()
        val indices = adjacentIndices(currentIndex, items.size)
        val allowedKeys = LinkedHashSet<String>()
        val currentKey = items.getOrNull(currentIndex)?.let { currentItem ->
            PreviewPlaybackLogic.resolveTarget(currentItem, siblings = items).cacheKey
        }
        if (currentKey != null) {
            // Preserve an already-prepared plan for the newly landed current page until Play consumes it
            allowedKeys.add(currentKey)
        }
        val preparedNow = ArrayList<String>(2)

        for (idx in indices) {
            if (isCancelled() || generation != currentGeneration()) return preparedNow
            val item = items.getOrNull(idx) ?: continue
            val key = PreviewPlaybackLogic.resolveTarget(item, siblings = items).cacheKey ?: continue
            allowedKeys.add(key)

            val local = PreviewPlaybackLogic.resolveLocalTracks(item, siblings = items, cache = cache) ?: continue
            if (isCancelled() || generation != currentGeneration()) return preparedNow

            synchronized(lock) {
                if (generation != activeGeneration) return preparedNow
                prepared[key] = PreparedPlan(
                    cacheKey = key,
                    tracks = local.tracks,
                    isLoopingAnimation = local.isLoopingAnimation,
                    generation = generation,
                )
                preparedNow.add(key)
            }
        }

        synchronized(lock) {
            if (generation != activeGeneration) return preparedNow
            // Touch currentKey if already prepared so LRU eviction prefers keeping current + newly prepared neighbors
            if (currentKey != null) {
                prepared[currentKey]
            }
            // Retain only current + adjacent window and respect strict upper bound
            val iter = prepared.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key !in allowedKeys) {
                    iter.remove()
                }
            }
            while (prepared.size > maxPrepared) {
                val eldest = prepared.entries.iterator().next().key
                prepared.remove(eldest)
            }
        }
        return preparedNow
    }

    fun peekPrepared(cacheKey: String): PreparedPlan? = synchronized(lock) {
        prepared[cacheKey]
    }

    fun consumePrepared(cacheKey: String): PreparedPlan? {
        val plan = synchronized(lock) { prepared.remove(cacheKey) } ?: return null
        val currentTracks = cache.get(cacheKey) ?: return null
        if (currentTracks != plan.tracks) return null
        return plan
    }

    fun invalidate(cacheKey: String) = synchronized(lock) {
        prepared.remove(cacheKey)
    }

    fun clear() = synchronized(lock) {
        activeGeneration++
        prepared.clear()
    }

    val preparedSize: Int
        get() = synchronized(lock) { prepared.size }
}
