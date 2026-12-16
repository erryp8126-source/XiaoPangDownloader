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

package com.yunx.linkparser

import java.net.URI
import java.util.Locale

data class ParsedVideoLink(
    val platform: VideoPlatformId,
    val kind: String,
    val id: String,
    val url: String,
    val isShortLink: Boolean = false
)

/**
 * Shared domestic video platform link detector using strict URI authority host boundaries.
 * Keeps `:app` (`LinkRouter`) and `:yunx` (`VideoLinkParser`) on one single source of truth.
 */
object VideoLinkRules {

    private val urlRegex = Regex("""https?://[^\s<>“”「」『』，。；、]+""", RegexOption.IGNORE_CASE)
    private const val TRAILING = "。，,；;)]}\"'、！？…"

    private data class Rule(val platform: VideoPlatformId, val kind: String, val regex: Regex)

    private val rules = listOf(
        // ---------- 抖音 ----------
        Rule(VideoPlatformId.DOUYIN, "short", Regex("""v\.douyin\.com/[A-Za-z0-9_\-]+""", RegexOption.IGNORE_CASE)),
        Rule(VideoPlatformId.DOUYIN, "short", Regex("""jx\.douyin\.com/[A-Za-z0-9_\-]+""", RegexOption.IGNORE_CASE)),
        Rule(
            VideoPlatformId.DOUYIN, "video",
            Regex("""(?:www\.)?douyin\.com/(?:slides|video|note)/(\d{10,})""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.DOUYIN, "video",
            Regex("""douyin\.com/[^\s]*[?&]modal_id=(\d{10,})""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.DOUYIN, "video",
            Regex("""iesdouyin\.com/share/(?:slides|video|note)/(\d{10,})""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.DOUYIN, "video",
            Regex("""m\.douyin\.com/share/(?:slides|video|note)/(\d{10,})""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.DOUYIN, "video",
            Regex("""jingxuan\.douyin\.com/m/(?:slides|video|note)/(\d{10,})""", RegexOption.IGNORE_CASE)
        ),
        // ---------- 小红书 ----------
        Rule(VideoPlatformId.XHS, "short", Regex("""xhslink\.(?:com|cn)/[A-Za-z0-9._?%&+=/#@\-]+""", RegexOption.IGNORE_CASE)),
        Rule(
            VideoPlatformId.XHS, "note",
            Regex("""xiaohongshu\.com/(?:explore|discovery/item|discovery)/([0-9a-zA-Z]{10,})""", RegexOption.IGNORE_CASE)
        ),
        // ---------- 快手 ----------
        Rule(VideoPlatformId.KUAISHOU, "short", Regex("""v\.kuaishou\.com/[A-Za-z\d._?%&+\-=/#]+""", RegexOption.IGNORE_CASE)),
        Rule(
            VideoPlatformId.KUAISHOU, "photo",
            Regex("""(?:www\.)?kuaishou\.com/(?:short-video|fw/photo|fw/long-video)/([A-Za-z\d]+)""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.KUAISHOU, "photo",
            Regex("""(?:www\.)?kuaishou\.com/f/([A-Za-z\d]+)""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.KUAISHOU, "photo",
            Regex("""(?:v\.m\.)?chenzhongtech\.com/fw/(?:photo|long-video)/([A-Za-z\d]+)""", RegexOption.IGNORE_CASE)
        ),
        // ---------- 微博 ----------
        Rule(
            VideoPlatformId.WEIBO, "tv",
            Regex("""weibo\.com/tv/show/\d{4}:\d+\?mid=(\d+)""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.WEIBO, "fid",
            Regex("""video\.weibo\.com/show\?fid=(\d+:\d+)""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.WEIBO, "status",
            Regex("""weibo\.cn/(?:status|statuses|detail)/([0-9a-zA-Z]+)""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.WEIBO, "status",
            Regex("""weibo\.com/\d+/([0-9a-zA-Z]{6,})""", RegexOption.IGNORE_CASE)
        ),
        // ---------- AcFun ----------
        Rule(VideoPlatformId.ACFUN, "ac", Regex("""acfun\.cn/.*(?:ac=|/ac)(\d+)""", RegexOption.IGNORE_CASE)),
        // ---------- 哔哩哔哩 ----------
        Rule(VideoPlatformId.BILIBILI, "short", Regex("""b23\.tv/[A-Za-z\d]+""", RegexOption.IGNORE_CASE)),
        Rule(VideoPlatformId.BILIBILI, "short", Regex("""bili2233\.cn/[A-Za-z\d]+""", RegexOption.IGNORE_CASE)),
        Rule(
            VideoPlatformId.BILIBILI, "video",
            Regex("""bilibili\.com/video/(BV[0-9a-zA-Z]{10}|av\d+)""", RegexOption.IGNORE_CASE)
        ),
        // ---------- Pixiv ----------
        Rule(
            VideoPlatformId.PIXIV, "artwork",
            Regex("""pixiv\.net/(?:[a-z]{2}/)?artworks/(\d+)""", RegexOption.IGNORE_CASE)
        ),
        Rule(
            VideoPlatformId.PIXIV, "artwork",
            Regex("""pixiv\.net/member_illust\.php\?[^\s]*illust_id=(\d+)""", RegexOption.IGNORE_CASE)
        )
    )

    fun parse(text: String): ParsedVideoLink? {
        val url = urlRegex.find(text.trim())?.value?.trimEnd(*TRAILING.toCharArray()) ?: return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.trimEnd('.') ?: return null
        val scheme = uri.scheme.lowercase(Locale.ROOT)
        val hostStart = scheme.length + 3
        val hostEnd = hostStart + host.length
        // Match the host and resource separately from optional credentials and port.
        // The original address is retained below for the actual request.
        val candidate = buildString {
            append(scheme).append("://").append(host).append(uri.rawPath.orEmpty())
            uri.rawQuery?.let { append('?').append(it) }
            uri.rawFragment?.let { append('#').append(it) }
        }
        for (rule in rules) {
            val match = rule.regex.find(candidate, hostStart) ?: continue
            val start = match.range.first
            if (start >= hostEnd || (start > hostStart && candidate[start - 1] != '.')) continue
            val id = match.groupValues.drop(1).lastOrNull { it.isNotBlank() }.orEmpty()
            val isShort = rule.kind == "short"
            return ParsedVideoLink(
                platform = rule.platform,
                kind = if (isShort) "short" else rule.kind,
                id = if (isShort) "" else id,
                url = scheme + url.substring(url.indexOf(':')),
                isShortLink = isShort
            )
        }
        return null
    }
}
