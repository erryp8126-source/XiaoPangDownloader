package com.deniscerri.ytdl.util

import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.models.ResultItem
import java.net.URI
import java.util.Locale

/**
 * Resolves stable per-media duplicate identity for multi-video / multi-GIF posts on X (Twitter)
 * while preserving legacy single-video records and unchanged behavior for all other sites.
 */
internal object MediaDuplicateIdentity {

    internal data class ParsedTwitterUrl(
        val tweetId: String,
        val screenName: String?,
        val urlSubIndex: Int?
    )

    internal data class TwitterMediaIdentity(
        val tweetId: String,
        val mediaKey: String?,
        val subIndex: Int?,
        val title: String
    ) {
        val rawArchiveMediaToken: String?
            get() = mediaKey?.substringAfter(':', missingDelimiterValue = "")?.takeIf { it.isNotBlank() }
    }

    private val twitterHosts = setOf(
        "x.com", "www.x.com", "mobile.x.com", "m.x.com",
        "twitter.com", "www.twitter.com", "mobile.twitter.com", "m.twitter.com",
        "fxtwitter.com", "vxtwitter.com", "fixupx.com"
    )

    private val iStatusRegex = Regex("""^/i/(?:web/)?status/(\d+)(?:/(?:video|photo)/(\d+))?(?:/.*)?$""", RegexOption.IGNORE_CASE)
    private val userStatusRegex = Regex("""^/([^/]+)/status/(\d+)(?:/(?:video|photo)/(\d+))?(?:/.*)?$""", RegexOption.IGNORE_CASE)

    // Matches pbs.twimg.com / video.twimg.com media IDs across mp4, m3u8/ts, thumbs, and tweet_video GIFs.
    private val twimgVideoIdRegex = Regex(
        """/(?:ext_tw_video|ext_tw_video_thumb|amplify_video|amplify_video_thumb)/(\d+)(?:/|\?|$)""",
        RegexOption.IGNORE_CASE
    )
    private val twimgGifTokenRegex = Regex(
        """/(?:tweet_video|tweet_video_thumb)/([A-Za-z0-9_-]+)(?:\.[A-Za-z0-9]+)?(?:\?|$)""",
        RegexOption.IGNORE_CASE
    )
    private val commandIndexDashIRegex = Regex("""(?:^|\s)-I\s+"?(\d+)"?(?:\s|$)""")
    private val commandPlaylistIndexMetaRegex = Regex("""(?:^|\s)"?\s*(\d+)\s*:\s*%\(playlist_index\)s"?""")

    fun parseTwitterStatusUrl(rawUrl: String?): ParsedTwitterUrl? {
        val candidate = rawUrl?.trim().orEmpty()
        if (candidate.isBlank()) return null
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.US) ?: return null
        if (host !in twitterHosts) return null
        val path = uri.path ?: return null

        iStatusRegex.matchEntire(path)?.let { match ->
            val tweetId = match.groupValues[1]
            val subIdx = match.groupValues.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 }
            return ParsedTwitterUrl(tweetId = tweetId, screenName = null, urlSubIndex = subIdx)
        }
        userStatusRegex.matchEntire(path)?.let { match ->
            val user = match.groupValues[1].takeIf { it.isNotBlank() && !it.equals("i", ignoreCase = true) }
            val tweetId = match.groupValues[2]
            val subIdx = match.groupValues.getOrNull(3)?.toIntOrNull()?.takeIf { it > 0 }
            return ParsedTwitterUrl(tweetId = tweetId, screenName = user, urlSubIndex = subIdx)
        }
        return null
    }

    fun isTwitterStatusUrl(rawUrl: String?): Boolean = parseTwitterStatusUrl(rawUrl) != null

    fun extractStableMediaKey(urls: Iterable<String?>): String? {
        for (raw in urls) {
            val u = raw?.trim().orEmpty()
            if (u.isEmpty()) continue
            twimgVideoIdRegex.find(u)?.groupValues?.getOrNull(1)?.let { id ->
                return "vid:$id"
            }
            twimgGifTokenRegex.find(u)?.groupValues?.getOrNull(1)?.let { token ->
                return "gif:$token"
            }
        }
        return null
    }

    fun extractSubIndexFromCommand(command: String?): Int? {
        val cmd = command.orEmpty()
        if (cmd.isBlank()) return null
        commandIndexDashIRegex.find(cmd)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }?.let {
            return it
        }
        commandPlaylistIndexMetaRegex.find(cmd)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }?.let {
            return it
        }
        return null
    }

    fun extractIdentity(
        url: String,
        thumb: String = "",
        formatUrls: Iterable<String?> = emptyList(),
        playlistIndex: Int? = null,
        command: String? = null,
        title: String = ""
    ): TwitterMediaIdentity? {
        val parsed = parseTwitterStatusUrl(url) ?: return null
        val candidateUrls = sequence {
            yield(thumb)
            formatUrls.forEach { yield(it) }
            yield(url)
        }.asIterable()
        val mediaKey = extractStableMediaKey(candidateUrls)
        val subIndex = parsed.urlSubIndex
            ?: playlistIndex?.takeIf { it > 0 }
            ?: extractSubIndexFromCommand(command)
        return TwitterMediaIdentity(
            tweetId = parsed.tweetId,
            mediaKey = mediaKey,
            subIndex = subIndex,
            title = title.trim()
        )
    }

    fun fromDownloadItem(item: DownloadItem): TwitterMediaIdentity? {
        val urls = buildList {
            add(item.format.url)
            item.allFormats.forEach { add(it.url) }
        }
        return extractIdentity(
            url = item.url,
            thumb = item.thumb,
            formatUrls = urls,
            playlistIndex = item.playlistIndex,
            command = item.extraCommands,
            title = item.title
        )
    }

    fun fromHistoryItem(item: HistoryItem): TwitterMediaIdentity? {
        return extractIdentity(
            url = item.url,
            thumb = item.thumb,
            formatUrls = listOf(item.format.url),
            playlistIndex = null,
            command = item.command,
            title = item.title
        )
    }

    fun fromResultItem(item: ResultItem): TwitterMediaIdentity? {
        val urls = buildList {
            item.formats.forEach { add(it.url) }
            if (item.urls.isNotBlank()) addAll(item.urls.lineSequence().toList())
        }
        return extractIdentity(
            url = item.url,
            thumb = item.thumb,
            formatUrls = urls,
            playlistIndex = item.playlistIndex,
            command = null,
            title = item.title
        )
    }

    fun matchesTwitterIdentities(left: TwitterMediaIdentity, right: TwitterMediaIdentity): Boolean {
        if (left.tweetId != right.tweetId) return false
        if (left.mediaKey != null && right.mediaKey != null) {
            return left.mediaKey == right.mediaKey
        }
        if (left.subIndex != null && right.subIndex != null) {
            return left.subIndex == right.subIndex
        }
        val leftBare = left.mediaKey == null && left.subIndex == null
        val rightBare = right.mediaKey == null && right.subIndex == null
        if (leftBare && rightBare) {
            return true
        }
        // One side is a stripped/minimal legacy single-video record: match if the other side is also
        // unindexed (single video post) or carries an identical non-blank title.
        if (leftBare) {
            return right.subIndex == null || (left.title.isNotBlank() && left.title == right.title)
        }
        if (rightBare) {
            return left.subIndex == null || (right.title.isNotBlank() && left.title == right.title)
        }
        // E.g. one side only has mediaKey (subIndex == null) and the other only has subIndex (mediaKey == null):
        // do not treat them as the same item unless titles explicitly match, preventing false blocks across sub-items.
        return left.title.isNotBlank() && left.title == right.title
    }

    fun matchesDownloads(a: DownloadItem, b: DownloadItem): Boolean {
        if (a.type != b.type) return false
        val idA = fromDownloadItem(a)
        val idB = fromDownloadItem(b)
        if (idA != null && idB != null) {
            return matchesTwitterIdentities(idA, idB)
        }
        return a.url == b.url
    }

    fun matchesDownloadAndHistory(download: DownloadItem, history: HistoryItem): Boolean {
        if (download.type != history.type) return false
        val idD = fromDownloadItem(download)
        val idH = fromHistoryItem(history)
        if (idD != null && idH != null) {
            return matchesTwitterIdentities(idD, idH)
        }
        return download.url == history.url
    }

    fun matchesResultAndDownload(result: ResultItem, type: DownloadType, download: DownloadItem): Boolean {
        if (download.type != type) return false
        val idR = fromResultItem(result)
        val idD = fromDownloadItem(download)
        if (idR != null && idD != null) {
            return matchesTwitterIdentities(idR, idD)
        }
        return download.url == result.url &&
            (result.playlistIndex == null || download.playlistIndex == null || download.playlistIndex == result.playlistIndex)
    }

    fun matchesResultAndHistory(result: ResultItem, type: DownloadType, history: HistoryItem): Boolean {
        if (history.type != type) return false
        val idR = fromResultItem(result)
        val idH = fromHistoryItem(history)
        if (idR != null && idH != null) {
            return matchesTwitterIdentities(idR, idH)
        }
        return history.url == result.url
    }

    fun matchesArchive(
        url: String,
        thumb: String = "",
        formatUrls: Iterable<String?> = emptyList(),
        playlistIndex: Int? = null,
        command: String? = null,
        archiveTokens: Collection<String>
    ): Boolean {
        if (archiveTokens.isEmpty()) return false
        val identity = extractIdentity(
            url = url,
            thumb = thumb,
            formatUrls = formatUrls,
            playlistIndex = playlistIndex,
            command = command
        )
        if (identity != null) {
            val token = identity.rawArchiveMediaToken
            if (token != null) {
                if (archiveTokens.any { it == token }) return true
                // Specific sub-video archive records store the sub-media ID; do not match parent tweetId alone
                // when subIndex or mediaKey identifies an individual child video.
                if (identity.subIndex != null) return false
            }
            if (identity.subIndex != null) {
                return false
            }
            return archiveTokens.any { it.isNotBlank() && (it == identity.tweetId || url.contains(it)) }
        }
        return archiveTokens.any { token -> token.isNotBlank() && url.contains(token) }
    }

    /**
     * Generates candidate URLs for `historyRepository.getAllByURL(...)` so records stored under
     * `x.com` vs `twitter.com` or query-suffixed URLs are found without modifying DB schemas.
     */
    fun equivalentHistoryQueryUrls(url: String): List<String> {
        val parsed = parseTwitterStatusUrl(url) ?: return listOf(url)
        return buildList {
            add(url)
            val withoutQuery = url.substringBefore('?').substringBefore('#')
            if (withoutQuery.isNotBlank()) add(withoutQuery)
            val id = parsed.tweetId
            val user = parsed.screenName
            val suffix = parsed.urlSubIndex?.let { "/video/$it" }.orEmpty()
            if (user != null) {
                add("https://x.com/$user/status/$id")
                add("https://twitter.com/$user/status/$id")
                if (suffix.isNotEmpty()) {
                    add("https://x.com/$user/status/$id$suffix")
                    add("https://twitter.com/$user/status/$id$suffix")
                }
            }
            add("https://x.com/i/status/$id")
            add("https://twitter.com/i/status/$id")
            add("https://x.com/i/web/status/$id")
            add("https://twitter.com/i/web/status/$id")
        }.distinct()
    }
}
