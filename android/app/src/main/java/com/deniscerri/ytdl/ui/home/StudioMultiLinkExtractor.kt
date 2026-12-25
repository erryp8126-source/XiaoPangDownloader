package com.deniscerri.ytdl.ui.home

import java.net.URI
import java.util.Locale

/**
 * Pure-JVM multi-link extractor for Android Home input, aligning with Desktop BatchLinkExtractor.
 * Keeps `LinkRouter.route(...)` intact while letting the UI offer batch queue / batch favorite
 * when 2+ valid links are pasted together.
 */
internal object StudioMultiLinkExtractor {

    enum class TargetEngine { YT_DLP, YUNX }

    data class ExtractedEntry(
        val url: String,
        val host: String,
        val engine: TargetEngine,
        val route: LinkRouter.Result,
    )

    private val linkRegex = Regex(
        """(?:https?://|magnet:\?)[^\s<>“”「」『』，。；、]+""",
        RegexOption.IGNORE_CASE
    )
    private val trailingPunctuation = charArrayOf(',', ';', '.', ')', ']', '}', '"', '\'', '！', '？', '…')

    fun extract(input: String, preferYunxVideo: Boolean = true, maxItems: Int = 50): List<ExtractedEntry> {
        if (input.isBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<ExtractedEntry>()
        for (match in linkRegex.findAll(input)) {
            if (results.size >= maxItems) break
            val cleaned = match.value.trimEnd(*trailingPunctuation)
            if (cleaned.isEmpty()) continue
            val route = LinkRouter.route(cleaned, preferYunxVideo)
            when (route) {
                is LinkRouter.Result.YtDlp -> {
                    if (seen.add(route.url)) {
                        results.add(ExtractedEntry(route.url, route.host, TargetEngine.YT_DLP, route))
                    }
                }
                is LinkRouter.Result.Yunx -> {
                    val key = route.text.trim()
                    if (seen.add(key)) {
                        val hostLabel = route.host ?: extractHostFallback(cleaned)
                        results.add(ExtractedEntry(cleaned, hostLabel, TargetEngine.YUNX, route))
                    }
                }
                is LinkRouter.Result.Invalid -> Unit
            }
        }
        return results
    }

    private fun extractHostFallback(raw: String): String {
        if (raw.startsWith("magnet:?", ignoreCase = true)) return "magnet"
        return runCatching { URI(raw).host?.lowercase(Locale.ROOT)?.trimEnd('.') }.getOrNull().orEmpty()
            .ifBlank { "link" }
    }
}
