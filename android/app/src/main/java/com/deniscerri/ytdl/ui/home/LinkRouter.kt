package com.deniscerri.ytdl.ui.home

import com.yunx.app.data.network.C139KoulingParser
import com.yunx.app.data.network.ShareLinkParser
import com.yunx.app.data.network.XunleiKouling
import com.yunx.app.data.network.video.VideoLinkParser
import com.yunx.app.data.network.video.VideoPlatform
import com.yunx.linkparser.DeepLinkRules
import com.yunx.linkparser.ShareLinkHostRules
import java.net.URI
import java.util.Locale

internal object LinkRouter {
    sealed interface Result {
        sealed interface Yunx : Result {
            val text: String
            val host: String?

            data class Video(override val text: String, override val host: String, val platform: VideoPlatform) : Yunx
            data class NetDisk(override val text: String, override val host: String? = null) : Yunx
            data class Magnet(override val text: String) : Yunx {
                override val host: String? get() = null
            }
        }

        data class YtDlp(val url: String, val host: String) : Result
        data class Invalid(val reason: Reason) : Result
    }

    enum class Reason { Empty, MultipleLinks, UnsupportedScheme, InvalidLink }
    const val PREFER_YUNX_VIDEO = "studio_prefer_yunx_video"

    private val link = Regex("""(?:[a-z][a-z0-9+.-]*://|magnet:\?)[^\s<>“”「」『』，。；、]*""", RegexOption.IGNORE_CASE)
    private val webLink = Regex("""https?://""", RegexOption.IGNORE_CASE)
    private const val MAGNET_PREFIX = "magnet:?"
    private val bareCode = Regex("[a-zA-Z0-9]{4}")
    private val markedCode = Regex("""(提取码|访问码|密码|(?:access\s*)?code)\s*[:：]\s*[a-z0-9]{4,8}""", RegexOption.IGNORE_CASE)
    private val markedCommand = Regex("""(?:口令|share\s+command)\s*[:：]\s*\S.+""", RegexOption.IGNORE_CASE)
    private val wrappedCommand = Regex("""(?:「[^「」]+」|『[^『』]+』|【[^【】]+】|《[^《》]+》)""")

    fun clipboardSuggestion(input: String, preferYunxVideo: Boolean = true): Result? =
        when (val route = route(input, preferYunxVideo)) {
            is Result.Invalid -> null
            is Result.Yunx.Magnet -> route
            else -> route.takeIf {
                webLink.containsMatchIn(input) ||
                    markedCode.findAll(input).any { it.groupValues[1] != "密码" } ||
                    isCommand(input.trim())
            }
        }

    fun route(input: String, preferYunxVideo: Boolean = true): Result {
        val text = input.trim()
        if (text.isEmpty()) return Result.Invalid(Reason.Empty)
        val urls = link.findAll(text).take(2).toList()
        if (urls.size > 1) return Result.Invalid(Reason.MultipleLinks)
        if (urls.isEmpty()) {
            // ResolveViewModel also tries unmarked arbitrary text. Home only auto-routes
            // recognizable syntax so regular prose can get an actionable validation error.
            return if (bareCode.matches(text) || markedCode.containsMatchIn(text) || isCommand(text)) {
                Result.Yunx.NetDisk(text)
            } else {
                Result.Invalid(Reason.InvalidLink)
            }
        }

        val url = urls.single().value.trimEnd(',', ';', ')', ']', '}', '"', '\'', '！', '？', '…')
        if (url.startsWith(MAGNET_PREFIX, ignoreCase = true)) {
            val query = url.substring(MAGNET_PREFIX.length)
            return if (query.isNotBlank() && DeepLinkRules.isMagnet(url)) {
                Result.Yunx.Magnet(MAGNET_PREFIX + query)
            } else {
                Result.Invalid(Reason.InvalidLink)
            }
        }
        if (DeepLinkRules.isYunxResolveUri(url)) {
            val decoded = DeepLinkRules.unwrapYunxViewData(url)
                ?: return Result.Invalid(Reason.InvalidLink)
            return routeWeb(decoded, decoded, preferYunxVideo)
        }

        return routeWeb(url, text, preferYunxVideo)
    }

    private fun isCommand(text: String): Boolean =
        C139KoulingParser.parse(text) != null ||
            markedCommand.containsMatchIn(text) ||
            (wrappedCommand.matches(text) && XunleiKouling.looksLikeKouling(text))

    private fun routeWeb(url: String, shareText: String, preferYunxVideo: Boolean): Result {
        val scheme = url.substringBefore(':').lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") return Result.Invalid(Reason.UnsupportedScheme)
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host?.lowercase(Locale.ROOT)?.trimEnd('.')
            ?: return Result.Invalid(Reason.InvalidLink)
        if (uri.port == 0 || uri.port > 65535) return Result.Invalid(Reason.InvalidLink)

        val normalizedUrl = "$scheme:${url.substringAfter(':')}"
        VideoLinkParser.parse(normalizedUrl)?.let { video ->
            return if (preferYunxVideo) Result.Yunx.Video(video.url, host, video.platform)
            else Result.YtDlp(normalizedUrl, host)
        }

        val providerHost = ShareLinkHostRules.isSupportedCloudShareHost(host)
        return if (providerHost && ShareLinkParser.parse(normalizedUrl) != null) {
            // Preserve the extraction code when the share includes it outside the URL.
            Result.Yunx.NetDisk(shareText.replaceFirst(url, normalizedUrl), host)
        } else {
            Result.YtDlp(normalizedUrl, host)
        }
    }
}
