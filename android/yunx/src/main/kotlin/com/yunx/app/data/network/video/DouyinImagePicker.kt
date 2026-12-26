/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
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
 */

package com.yunx.app.data.network.video

import java.net.URLDecoder

/** 抖音 WebView 图片抓取来源。 */
enum class DouyinImageSource(val logName: String) {
    SSR("ssr"),
    HOOK("hook"),
    DOM("dom"),
    NONE("none")
}

/** 一条候选图片及其对齐的动图（Live Photo）直链。 */
data class DouyinImageItem(
    val url: String,
    val motionUrl: String = ""
)

/** 从抖音 SSR/详情数据中解析出的背景音乐元数据。 */
data class DouyinMusicInfo(
    val playUrl: String,
    val title: String = "",
    val author: String = "",
    val durationSeconds: Int = 0
)

/** 从抖音 SSR HTML 中提取出的结构化作品详情（供单测夹具与逻辑复用）。 */
data class DouyinSsrWorkDetail(
    val awemeId: String,
    val title: String,
    val author: String,
    val images: List<DouyinImageItem>,
    val videoUrl: String,
    val music: DouyinMusicInfo?
)

/**
 * [DouyinImagePicker.pickImages] 的最终决策结果。
 *
 * @property isIncomplete true 表示仅能通过 DOM 兜底拿到图片，结果可能残缺，必须附带非致命提示。
 * @property sourceCountMismatch true 表示 `ssr` 与 `hook` 同时有值但条数不一致，调用方需记诊断日志。
 */
data class DouyinImagePickResult(
    val source: DouyinImageSource,
    val items: List<DouyinImageItem>,
    val isIncomplete: Boolean,
    val sourceCountMismatch: Boolean = false,
    val ssrCount: Int = 0,
    val hookCount: Int = 0,
    val domCount: Int = 0
)

/**
 * 抖音多来源图片择优决策器（纯 Kotlin，不依赖 Android/org.json）。
 *
 * 规则：
 * 1. `ssr` 与 `hook` 优先，同时有值时取**数量更多**的那一份（条数相同时优先 `ssr`，
 *    因为网页 SSR 稳定携带动图资源），并标明条数是否不一致供上层写日志；
 * 2. 仅当 `ssr` 与 `hook` 都为空时，才允许退回 `dom`，并标记 [DouyinImagePickResult.isIncomplete] = true。
 */
object DouyinImagePicker {

    /** 退回 DOM 兜底前至少等待的毫秒数（给足 SSR / XHR 钩子挂载窗口，避免轮播首屏竞态截断）。 */
    const val DOM_FALLBACK_MIN_WAIT_MS: Long = 15_000L

    private val PATH_TYPE_REGEX = Regex("""/(?:share/)?(video|note|slides)/""", RegexOption.IGNORE_CASE)
    private val IS_SLIDES_QUERY_REGEX = Regex("""[?&]is_slides=1(?:&|$)""", RegexOption.IGNORE_CASE)

    /** 决定隐藏 WebView 打开 `www.douyin.com/{note|video}/{id}` 的路径类型：图文与实况图集（`note` / `slides`）统一走 `note` 以命中首屏 Pace SSR。 */
    fun webPathType(url: String, kind: String = ""): String {
        val normalizedKind = kind.trim().lowercase()
        if (normalizedKind == "note" || normalizedKind == "slides") return "note"
        val pathKind = PATH_TYPE_REGEX.find(url)?.groupValues?.getOrNull(1)?.lowercase()
        if (pathKind == "note" || pathKind == "slides") return "note"
        if (IS_SLIDES_QUERY_REGEX.containsMatchIn(url)) return "note"
        return "video"
    }

    fun pickImages(
        ssr: List<DouyinImageItem>,
        hook: List<DouyinImageItem>,
        dom: List<DouyinImageItem>
    ): DouyinImagePickResult {
        val cleanSsr = ssr.filter { it.url.isNotBlank() }
        val cleanHook = hook.filter { it.url.isNotBlank() }
        val cleanDom = dom.filter { it.url.isNotBlank() }

        return when {
            cleanSsr.isNotEmpty() && cleanHook.isNotEmpty() -> {
                val mismatch = cleanSsr.size != cleanHook.size
                if (cleanHook.size > cleanSsr.size) {
                    DouyinImagePickResult(
                        source = DouyinImageSource.HOOK,
                        items = cleanHook,
                        isIncomplete = false,
                        sourceCountMismatch = mismatch,
                        ssrCount = cleanSsr.size,
                        hookCount = cleanHook.size,
                        domCount = cleanDom.size
                    )
                } else {
                    DouyinImagePickResult(
                        source = DouyinImageSource.SSR,
                        items = cleanSsr,
                        isIncomplete = false,
                        sourceCountMismatch = mismatch,
                        ssrCount = cleanSsr.size,
                        hookCount = cleanHook.size,
                        domCount = cleanDom.size
                    )
                }
            }

            cleanSsr.isNotEmpty() -> DouyinImagePickResult(
                source = DouyinImageSource.SSR,
                items = cleanSsr,
                isIncomplete = false,
                sourceCountMismatch = false,
                ssrCount = cleanSsr.size,
                hookCount = cleanHook.size,
                domCount = cleanDom.size
            )

            cleanHook.isNotEmpty() -> DouyinImagePickResult(
                source = DouyinImageSource.HOOK,
                items = cleanHook,
                isIncomplete = false,
                sourceCountMismatch = false,
                ssrCount = cleanSsr.size,
                hookCount = cleanHook.size,
                domCount = cleanDom.size
            )

            cleanDom.isNotEmpty() -> DouyinImagePickResult(
                source = DouyinImageSource.DOM,
                items = cleanDom,
                isIncomplete = true,
                sourceCountMismatch = false,
                ssrCount = cleanSsr.size,
                hookCount = cleanHook.size,
                domCount = cleanDom.size
            )

            else -> DouyinImagePickResult(
                source = DouyinImageSource.NONE,
                items = emptyList(),
                isIncomplete = false,
                sourceCountMismatch = false,
                ssrCount = cleanSsr.size,
                hookCount = cleanHook.size,
                domCount = cleanDom.size
            )
        }
    }
}

/**
 * 纯 Kotlin SSR 页面片段解析器：用于单元测试验证真实页面 HTML（含 Pace RSC `self.__pace_f` 与
 * 旧版 `#RENDER_DATA`）能完整取出作品图片清单且只匹配当前作品 ID。
 */
object DouyinSsrHtmlExtractor {

    private val RENDER_DATA_REGEX = Regex(
        """<script\b[^>]*\bid=["']RENDER_DATA["'][^>]*>([\s\S]*?)</script>""",
        RegexOption.IGNORE_CASE
    )
    private val SCRIPT_TAG_REGEX = Regex(
        """<script\b[^>]*>([\s\S]*?)</script>""",
        RegexOption.IGNORE_CASE
    )

    fun extractImages(html: String, expectedAwemeId: String = ""): List<DouyinImageItem> {
        return extractWorkDetail(html, expectedAwemeId)?.images ?: emptyList()
    }

    /**
     * 提取整条作品的 SSR 结构化数据（图片列表、动图、顶层 `video` 链接、`music.playUrl` 元数据）。
     */
    fun extractWorkDetail(html: String, expectedAwemeId: String = ""): DouyinSsrWorkDetail? {
        extractDetailMapFromRenderData(html, expectedAwemeId)?.let { return buildWorkDetail(it, expectedAwemeId) }
        extractDetailMapFromPaceScripts(html, expectedAwemeId)?.let { return buildWorkDetail(it, expectedAwemeId) }
        return null
    }

    private fun extractDetailMapFromRenderData(html: String, expectedAwemeId: String): Map<*, *>? {
        val raw = RENDER_DATA_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim() ?: return null
        if (raw.isEmpty()) return null
        val decoded = runCatching {
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        }.getOrNull() ?: return null
        val root = MiniJson.parseOrNull(decoded) as? Map<*, *> ?: return null
        val app = root["app"] as? Map<*, *> ?: return null
        val detail = app["videoDetail"] as? Map<*, *> ?: return null
        if (!matchesAwemeId(expectedAwemeId, detail["awemeId"] ?: detail["aweme_id"])) return null
        return detail
    }

    private fun extractDetailMapFromPaceScripts(html: String, expectedAwemeId: String): Map<*, *>? {
        for (match in SCRIPT_TAG_REGEX.findAll(html)) {
            val body = match.groupValues.getOrNull(1)?.trim() ?: continue
            if (!body.startsWith("self.__pace_f.push(")) continue
            var inner = body.removePrefix("self.__pace_f.push(").trim()
            inner = when {
                inner.endsWith(");") -> inner.dropLast(2)
                inner.endsWith(")") -> inner.dropLast(1)
                else -> inner
            }
            val outer = MiniJson.parseOrNull(inner) as? List<*> ?: continue
            val flight = outer.getOrNull(1) as? String ?: continue
            for (line in flight.split('\n')) {
                if (line.isBlank()) continue
                val colon = line.indexOf(':')
                if (colon < 0) continue
                val row = MiniJson.parseOrNull(line.substring(colon + 1)) ?: continue
                val detail = findDetailInNode(row, expectedAwemeId, depth = 0) ?: continue
                val hasMedia = extractImagesFromDetail(detail).isNotEmpty() ||
                    extractTopLevelVideoUrl(detail).isNotBlank() ||
                    extractMusicFromDetail(detail) != null
                if (hasMedia) return detail
            }
        }
        return null
    }

    private fun buildWorkDetail(detail: Map<*, *>, expectedAwemeId: String): DouyinSsrWorkDetail {
        val awemeId = (detail["awemeId"] ?: detail["aweme_id"])?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() } ?: expectedAwemeId
        val title = (detail["desc"] as? String).orEmpty()
        val authorMap = (detail["author"] as? Map<*, *>) ?: (detail["authorInfo"] as? Map<*, *>)
        val author = (authorMap?.get("nickname") ?: authorMap?.get("nickName") ?: authorMap?.get("unique_id"))
            ?.toString().orEmpty()
        return DouyinSsrWorkDetail(
            awemeId = awemeId,
            title = title,
            author = author,
            images = extractImagesFromDetail(detail),
            videoUrl = extractTopLevelVideoUrl(detail),
            music = extractMusicFromDetail(detail)
        )
    }

    private fun extractTopLevelVideoUrl(detail: Map<*, *>): String {
        val v = detail["video"] as? Map<*, *> ?: return ""
        val raw = firstUrl(v["play_addr"])
            .ifBlank { firstUrl(v["playAddr"]) }
            .ifBlank { firstUrl(v["play_addr_h264"]) }
            .ifBlank { firstSrcOrUrl(v["playAddr"]) }
            .ifBlank { firstSrcOrUrl(v["play_addr"]) }
            .ifBlank {
                val bitRates = (v["bit_rate"] as? List<*>) ?: (v["bitRateList"] as? List<*>)
                bitRates?.firstNotNullOfOrNull { entry ->
                    val map = entry as? Map<*, *> ?: return@firstNotNullOfOrNull null
                    firstUrl(map["play_addr"])
                        .ifBlank { firstUrl(map["playAddr"]) }
                        .takeIf { it.isNotBlank() }
                }.orEmpty()
            }
        return raw.replace("/playwm/", "/play/")
    }

    private fun extractMusicFromDetail(detail: Map<*, *>): DouyinMusicInfo? {
        val music = detail["music"] as? Map<*, *> ?: return null
        val playUrl = extractAudioUrlNode(music["playUrl"])
            .ifBlank { extractAudioUrlNode(music["play_url"]) }
            .trim()
        if (playUrl.isBlank()) return null
        val title = (music["title"] as? String)?.trim().orEmpty()
        val author = (music["author"] as? String)?.trim().orEmpty()
            .ifBlank { (music["ownerNickname"] as? String)?.trim().orEmpty() }
            .ifBlank { (music["owner_nickname"] as? String)?.trim().orEmpty() }
        val rawDur = when (val dur = music["duration"]) {
            is Number -> dur.toLong()
            is String -> dur.trim().toLongOrNull() ?: 0L
            else -> 0L
        }
        return DouyinMusicInfo(
            playUrl = playUrl,
            title = title,
            author = author,
            durationSeconds = AudioMediaGuard.normalizeDurationSeconds(rawDur)
        )
    }

    private fun extractAudioUrlNode(node: Any?): String = when (node) {
        is String -> node.trim().takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("//") }.orEmpty()
        is Map<*, *> -> {
            firstUrl(node)
                .ifBlank {
                    val uri = (node["uri"] as? String)?.trim().orEmpty()
                    if (uri.startsWith("http://") || uri.startsWith("https://") || uri.startsWith("//")) uri else ""
                }
        }
        is List<*> -> firstSrcOrUrl(node)
        else -> ""
    }

    private fun firstSrcOrUrl(node: Any?): String {
        val list = node as? List<*> ?: return ""
        for (entry in list) {
            when (entry) {
                is String -> if (entry.isNotBlank()) return entry
                is Map<*, *> -> {
                    val url = (entry["src"] ?: entry["url"])?.toString().orEmpty()
                    if (url.isNotBlank()) return url
                }
            }
        }
        return ""
    }

    private fun findDetailInNode(node: Any?, expectedAwemeId: String, depth: Int): Map<*, *>? {
        if (node == null || depth > 10) return null
        when (node) {
            is Map<*, *> -> {
                val aweme = node["aweme"] as? Map<*, *>
                val detail = aweme?.get("detail") as? Map<*, *>
                if (detail != null) {
                    val candidateId = node["awemeId"] ?: detail["awemeId"] ?: detail["aweme_id"]
                    if (matchesAwemeId(expectedAwemeId, candidateId)) {
                        return detail
                    }
                }
                for (value in node.values) {
                    findDetailInNode(value, expectedAwemeId, depth + 1)?.let { return it }
                }
            }
            is List<*> -> {
                for (item in node) {
                    findDetailInNode(item, expectedAwemeId, depth + 1)?.let { return it }
                }
            }
        }
        return null
    }

    private fun matchesAwemeId(expectedId: String, candidate: Any?): Boolean {
        if (expectedId.isBlank()) return true
        val actual = candidate?.toString()?.trim().orEmpty()
        return actual.isEmpty() || actual == expectedId
    }

    private fun extractImagesFromDetail(detail: Map<*, *>): List<DouyinImageItem> {
        val rawImages = (detail["images"] as? List<*>)?.takeIf { it.isNotEmpty() }
            ?: ((detail["image_post_info"] as? Map<*, *>)?.get("images") as? List<*>)
            ?: return emptyList()
        return rawImages.mapNotNull { entry ->
            val item = entry as? Map<*, *> ?: return@mapNotNull null
            val url = firstUrl(item)
                .ifBlank { firstUrl(item["display_image"]) }
                .ifBlank { firstUrl(item["owner_watermark_image"]) }
            if (url.isBlank()) return@mapNotNull null
            DouyinImageItem(url = url, motionUrl = extractMotionUrl(item))
        }
    }

    private fun firstUrl(node: Any?): String {
        val map = node as? Map<*, *> ?: return ""
        val list = (map["url_list"] as? List<*>) ?: (map["urlList"] as? List<*>) ?: return ""
        return list.firstOrNull()?.toString().orEmpty()
    }

    private fun extractMotionUrl(item: Map<*, *>): String {
        val v = item["video"] as? Map<*, *> ?: return ""
        val direct = firstUrl(v["playAddr"])
            .ifBlank { firstUrl(v["play_addr"]) }
            .ifBlank { firstUrl(v["playApi"]) }
            .ifBlank { firstUrl(v["play_addr_h264"]) }
            .ifBlank { firstUrl(v["downloadAddr"]) }
            .ifBlank { firstUrl(v["download_addr"]) }
        if (direct.isNotBlank()) return direct
        val list = (v["playAddr"] as? List<*>) ?: (v["play_addr"] as? List<*>) ?: return ""
        val first = list.firstOrNull() as? Map<*, *> ?: return ""
        return (first["src"] ?: first["url"])?.toString().orEmpty()
    }

    /** 轻量纯 Kotlin JSON 解析器，避免 `:yunx` JVM 单测触发 Android `org.json` stub 异常。 */
    private class MiniJson(private val src: String) {
        private var pos = 0

        companion object {
            fun parseOrNull(text: String): Any? = runCatching { MiniJson(text).parseRoot() }.getOrNull()
        }

        private fun parseRoot(): Any? {
            skipWhitespace()
            val v = parseValue()
            skipWhitespace()
            return v
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) error("EOF")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected char at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < src.length) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') error("Expected ':'")
                pos++
                map[key] = parseValue()
                skipWhitespace()
                if (pos >= src.length) break
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> error("Expected ',' or '}'")
                }
            }
            error("Unterminated object")
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < src.length) {
                list.add(parseValue())
                skipWhitespace()
                if (pos >= src.length) break
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> error("Expected ',' or ']'")
                }
            }
            error("Unterminated array")
        }

        private fun parseString(): String {
            if (src[pos] != '"') error("Expected '\"'")
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) error("EOF in escape")
                        when (val esc = src[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) error("Bad unicode escape")
                                sb.append(src.substring(pos, pos + 4).toInt(16).toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            error("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLongOrNull() ?: token.toDouble()
        }

        private fun <T> expectLiteral(lit: String, value: T): T {
            if (!src.startsWith(lit, pos)) error("Expected $lit")
            pos += lit.length
            return value
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}
