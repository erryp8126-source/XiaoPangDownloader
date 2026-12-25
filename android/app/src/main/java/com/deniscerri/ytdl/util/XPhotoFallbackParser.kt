package com.deniscerri.ytdl.util

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.util.Locale

/**
 * Pure-JVM X / Twitter pure-photo fallback parser (FxTwitter -> VxTwitter).
 * Uses Gson JsonParser without reflection so it is both unit-testable on JVM and R8-safe.
 */
object XPhotoFallbackParser {

    data class XPhotoItem(
        val index: Int,
        val url: String,
        val ext: String,
        val width: Int? = null,
        val height: Int? = null,
    )

    data class XPhotoPost(
        val statusId: String,
        val title: String,
        val author: String,
        val sourceApi: String,
        val photos: List<XPhotoItem>,
    )

    private val allowedHosts = setOf(
        "x.com",
        "www.x.com",
        "mobile.x.com",
        "twitter.com",
        "www.twitter.com",
        "mobile.twitter.com",
        "fxtwitter.com",
        "vxtwitter.com",
    )

    private val urlRegex = Regex("""https?://[^\s<>"'\]）】」』]+""", RegexOption.IGNORE_CASE)
    private val statusPathRegex = Regex("""/(?:status|statuses)/(\d{5,25})(?:/|$)""", RegexOption.IGNORE_CASE)
    private val pbsMediaExtRegex = Regex("""^(https?://pbs\.twimg\.com/media/[A-Za-z0-9_-]+)\.(jpg|jpeg|png|webp)$""", RegexOption.IGNORE_CASE)
    private val pbsMediaBaseRegex = Regex("""^https?://pbs\.twimg\.com/media/[A-Za-z0-9_-]+$""", RegexOption.IGNORE_CASE)

    fun extractStatusId(rawInput: String?): String? {
        if (rawInput.isNullOrBlank()) return null
        val candidates = urlRegex.findAll(rawInput).map { it.value.trimEnd('.', ',', ';', ')', ']', '!') }.toList()
        val toInspect = if (candidates.isEmpty()) listOf(rawInput.trim()) else candidates
        for (candidate in toInspect) {
            val uri = runCatching { URI(candidate) }.getOrNull() ?: continue
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: continue
            if (scheme != "http" && scheme != "https") continue
            val host = uri.host?.lowercase(Locale.ROOT) ?: continue
            if (host !in allowedHosts) continue
            val path = uri.path ?: continue
            val match = statusPathRegex.find(path) ?: continue
            return match.groupValues[1]
        }
        return null
    }

    fun isNoVideoInTweetError(errorMessage: String?): Boolean {
        if (errorMessage.isNullOrBlank()) return false
        val lower = errorMessage.lowercase(Locale.ROOT)
        return lower.contains("no video could be found") ||
            lower.contains("unsupported url:") ||
            lower.contains("no video found") ||
            lower.contains("no media found") ||
            lower.contains("could not find any video")
    }

    fun buildFxTwitterUrl(statusId: String): String =
        "https://api.fxtwitter.com/status/$statusId"

    fun buildVxTwitterUrl(statusId: String): String =
        "https://api.vxtwitter.com/Twitter/status/$statusId"

    fun upgradePhotoToOrigUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        val noHash = trimmed.substringBefore('#')
        val qIdx = noHash.indexOf('?')
        val basePart = if (qIdx >= 0) noHash.substring(0, qIdx) else noHash
        val queryPart = if (qIdx >= 0) noHash.substring(qIdx + 1) else ""

        val extMatch = pbsMediaExtRegex.matchEntire(basePart)
        if (extMatch != null) {
            val mediaBase = extMatch.groupValues[1].replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
            val ext = normalizePhotoExt(extMatch.groupValues[2])
            return "$mediaBase?format=$ext&name=orig"
        }

        if (pbsMediaBaseRegex.matches(basePart)) {
            val secureBase = basePart.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
            val params = LinkedHashMap<String, String>()
            if (queryPart.isNotEmpty()) {
                for (pair in queryPart.split('&')) {
                    if (pair.isBlank()) continue
                    val eq = pair.indexOf('=')
                    if (eq > 0) {
                        params[pair.substring(0, eq)] = pair.substring(eq + 1)
                    }
                }
            }
            val fmt = normalizePhotoExt(params["format"] ?: "jpg")
            params["format"] = fmt
            params["name"] = "orig"
            val rebuilt = params.entries.joinToString("&") { "${it.key}=${it.value}" }
            return "$secureBase?$rebuilt"
        }

        return trimmed
    }

    fun isAllowedApiUrl(raw: String?): Boolean {
        val uri = parseStrictHttpsUri(raw) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "api.fxtwitter.com" || host == "api.vxtwitter.com"
    }

    fun isAllowedPhotoUrl(raw: String?): Boolean {
        val uri = parseStrictHttpsUri(raw) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "pbs.twimg.com" || host.endsWith(".twimg.com")
    }

    private fun parseStrictHttpsUri(raw: String?): URI? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.any { it == '\r' || it == '\n' || it == '\u0000' }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        if (!uri.rawUserInfo.isNullOrEmpty()) return null
        if (uri.host.isNullOrBlank()) return null
        return uri
    }

    fun guessPhotoExtension(url: String): String {
        val lower = url.lowercase(Locale.ROOT)
        val formatMatch = Regex("""[?&]format=(jpg|jpeg|png|webp)""").find(lower)
        if (formatMatch != null) {
            return normalizePhotoExt(formatMatch.groupValues[1])
        }
        val path = lower.substringBefore('?').substringBefore('#')
        return when {
            path.endsWith(".png") -> "png"
            path.endsWith(".webp") -> "webp"
            else -> "jpg"
        }
    }

    fun parseFxTwitterJson(statusId: String, json: String): XPhotoPost? {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return null
        val tweet = root.objOrNull("tweet") ?: return null
        val authorObj = tweet.objOrNull("author")
        val author = authorObj.strOrEmpty("name")
            .ifBlank { authorObj.strOrEmpty("screen_name") }
            .ifBlank { "X" }
        val text = tweet.strOrEmpty("text").trim()
        val media = tweet.objOrNull("media") ?: return null

        val seen = LinkedHashSet<String>()
        val items = mutableListOf<XPhotoItem>()

        fun collectPhotoObject(obj: JsonObject) {
            val type = obj.strOrEmpty("type").lowercase(Locale.ROOT)
            if (type.isNotEmpty() && type != "photo" && type != "image") return
            val rawUrl = obj.strOrEmpty("url")
            if (!isSafeHttpUrl(rawUrl)) return
            val upgraded = upgradePhotoToOrigUrl(rawUrl)
            if (!isAllowedPhotoUrl(upgraded)) return
            if (!seen.add(upgraded)) return
            items.add(
                XPhotoItem(
                    index = items.size + 1,
                    url = upgraded,
                    ext = guessPhotoExtension(upgraded),
                    width = obj.intOrNull("width"),
                    height = obj.intOrNull("height"),
                )
            )
        }

        media.arrayOrNull("photos")?.forEach { el ->
            if (el.isJsonObject) collectPhotoObject(el.asJsonObject)
        }
        media.arrayOrNull("all")?.forEach { el ->
            if (el.isJsonObject) {
                val obj = el.asJsonObject
                val type = obj.strOrEmpty("type").lowercase(Locale.ROOT)
                if (type == "photo" || type == "image") {
                    collectPhotoObject(obj)
                }
            }
        }

        if (items.isEmpty()) return null
        return XPhotoPost(
            statusId = statusId,
            title = text.ifBlank { "$author · $statusId" },
            author = author,
            sourceApi = "FxTwitter",
            photos = items,
        )
    }

    fun parseVxTwitterJson(statusId: String, json: String): XPhotoPost? {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return null
        val author = root.strOrEmpty("user_name")
            .ifBlank { root.strOrEmpty("user_screen_name") }
            .ifBlank { "X" }
        val text = root.strOrEmpty("text").trim()

        val seen = LinkedHashSet<String>()
        val items = mutableListOf<XPhotoItem>()

        root.arrayOrNull("media_extended")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val obj = el.asJsonObject
            val type = obj.strOrEmpty("type").lowercase(Locale.ROOT)
            if (type != "image" && type != "photo") return@forEach
            val rawUrl = obj.strOrEmpty("url")
            if (!isSafeHttpUrl(rawUrl)) return@forEach
            val upgraded = upgradePhotoToOrigUrl(rawUrl)
            if (!isAllowedPhotoUrl(upgraded)) return@forEach
            if (!seen.add(upgraded)) return@forEach
            val sizeObj = obj.objOrNull("size")
            items.add(
                XPhotoItem(
                    index = items.size + 1,
                    url = upgraded,
                    ext = guessPhotoExtension(upgraded),
                    width = sizeObj?.intOrNull("width"),
                    height = sizeObj?.intOrNull("height"),
                )
            )
        }

        if (items.isEmpty()) {
            root.arrayOrNull("mediaURLs")?.forEach { el ->
                val rawUrl = el.asStringOrEmpty()
                if (!isSafeHttpUrl(rawUrl)) return@forEach
                val lower = rawUrl.lowercase(Locale.ROOT)
                if (lower.contains(".mp4") || lower.contains("/tweet_video/")) return@forEach
                val upgraded = upgradePhotoToOrigUrl(rawUrl)
                if (!isAllowedPhotoUrl(upgraded)) return@forEach
                if (!seen.add(upgraded)) return@forEach
                items.add(
                    XPhotoItem(
                        index = items.size + 1,
                        url = upgraded,
                        ext = guessPhotoExtension(upgraded),
                    )
                )
            }
        }

        if (items.isEmpty()) return null
        return XPhotoPost(
            statusId = statusId,
            title = text.ifBlank { "$author · $statusId" },
            author = author,
            sourceApi = "VxTwitter",
            photos = items,
        )
    }

    fun buildSuggestedFileName(post: XPhotoPost, photo: XPhotoItem): String {
        val safeAuthor = post.author
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
            .trim('_', '.', ' ')
            .take(24)
        val safeId = post.statusId.filter { it.isDigit() }.ifEmpty { "post" }
        val ext = normalizePhotoExt(photo.ext)
        val prefix = if (safeAuthor.isNotEmpty()) "X_${safeAuthor}_${safeId}" else "X_${safeId}"
        return "${prefix}_p${photo.index}.$ext"
    }

    private fun normalizePhotoExt(raw: String): String = when (raw.lowercase(Locale.ROOT)) {
        "jpeg", "jpg" -> "jpg"
        "png" -> "png"
        "webp" -> "webp"
        else -> "jpg"
    }

    private fun isSafeHttpUrl(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    private fun JsonObject?.strOrEmpty(key: String): String {
        val el = this?.get(key) ?: return ""
        return el.asStringOrEmpty()
    }

    private fun JsonElement.asStringOrEmpty(): String =
        if (isJsonPrimitive && asJsonPrimitive.isString) asString else ""

    private fun JsonObject?.intOrNull(key: String): Int? {
        val el = this?.get(key) ?: return null
        if (!el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) return null
        return runCatching { el.asInt }.getOrNull()?.takeIf { it > 0 }
    }

    private fun JsonObject?.objOrNull(key: String): JsonObject? {
        val el = this?.get(key) ?: return null
        return if (el.isJsonObject) el.asJsonObject else null
    }

    private fun JsonObject?.arrayOrNull(key: String) =
        this?.get(key)?.takeIf { it.isJsonArray }?.asJsonArray
}
