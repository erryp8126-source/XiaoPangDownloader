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

import com.yunx.app.R
import com.yunx.app.data.download.DownloadPathPolicy
import com.yunx.app.util.AppStrings
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * AcFun 解析器（移植自参考实现 `maibot-platform-parser/core/parsers/acfun.py`）。
 *
 * 作品页带 `ajaxpipe=1` 时会直接把 `window.videoInfo` 内嵌在返回的 HTML 里，从中取到
 * `currentVideoInfo.ksPlayJson`（一段**再嵌一层的 JSON 字符串**），其 `adaptationSet[0].representation`
 * 是各清晰度的 m3u8 直链数组。
 *
 * 产出 `isHls = true` 的 [VideoMedia]：m3u8 分片合并不在这里做，交给现有的 HLS 下载路径。
 */
object AcFunParser : VideoParser {

    override val platform: VideoPlatform = VideoPlatform.ACFUN

    private const val REFERER = "https://www.acfun.cn/"

    override suspend fun parse(link: DetectedVideoLink, cookie: String): VideoParseResult {
        val url = "https://www.acfun.cn/v/ac${link.id}?quickViewId=videoInfo_new&ajaxpipe=1"
        val headers = buildMap {
            put("User-Agent", VideoHttp.UA_CHROME)
            put("Referer", REFERER)
            if (cookie.isNotBlank()) put("Cookie", cookie)
        }
        val html = VideoHttp.getText(url, headers, AppStrings.get(R.string.em_what_acfun_video))

        val raw = VideoHttp.extractInlineJson(html, "window.videoInfo")
            ?: throw VideoParseException(
                VideoParseErrorKind.NOT_FOUND,
                AppStrings.get(R.string.em_acfun_no_video_info)
            )
        // 这段内嵌 JSON 被转义了两层：参考实现先还原 `\\"` → `\"`，再把 `\"` → `"`，否则 JSONObject 解析不了
        val jsonText = VideoHttp.unescapeQuotes(raw.replace("\\\\\"", "\\\""))
        val info = runCatching { JSONObject(jsonText) }.getOrElse {
            throw VideoParseException(
                VideoParseErrorKind.UNKNOWN,
                AppStrings.get(R.string.em_acfun_parse_failed),
                it
            )
        }

        val title = info.str("title")
        val description = info.str("description")
        val stream = pickBestStream(info)
            ?: throw VideoParseException(
                VideoParseErrorKind.UNKNOWN,
                AppStrings.get(R.string.em_acfun_no_stream)
            )

        return VideoParseResult(
            platform = platform,
            title = title,
            author = info.optJSONObject("user")?.str("name").orEmpty(),
            // 参考实现没取封面，这里顺带带上 videoInfo 里的 coverUrl（取不到则为空）
            cover = info.str("coverUrl"),
            text = description,
            timestampSeconds = parseCreateTime(info.str("createTime")),
            url = link.url,
            medias = listOf(
                VideoMedia(
                    url = stream.url,
                    kind = VideoMediaKind.VIDEO,
                    fileName = "${fileBase(title, link)}.mp4",
                    isHls = true,
                    headers = mediaHeaders(cookie),
                    quality = stream.qualityLabel,
                    width = stream.width,
                    height = stream.height
                )
            )
        )
    }

    /**
     * 从 `currentVideoInfo.ksPlayJson.adaptationSet[*].representation` 中选取画质最高的可播放流，
     * 并提取其真实宽高与经尺寸核验的清晰度标签（避免固定取下标 3 降低下载质量或将 540×960 错标为 720P）。
     */
    private fun pickBestStream(info: JSONObject): SelectedAcFunStream? {
        val current = info.optJSONObject("currentVideoInfo") ?: return null
        // ksPlayJson 正常是字符串（要再解析一次），个别版本直接给对象，两种都兜住
        val ksPlay = current.optJSONObject("ksPlayJson")
            ?: runCatching { JSONObject(current.str("ksPlayJson")) }.getOrNull()
            ?: return null
        val adaptationSets = ksPlay.optJSONArray("adaptationSet") ?: return null
        val candidates = buildList {
            for (setIndex in 0 until adaptationSets.length()) {
                val representations = adaptationSets.optJSONObject(setIndex)
                    ?.optJSONArray("representation") ?: continue
                for (i in 0 until representations.length()) {
                    val rep = representations.optJSONObject(i) ?: continue
                    val backupArray = rep.optJSONArray("backupUrl")
                    val backups = buildList {
                        if (backupArray != null) {
                            for (b in 0 until backupArray.length()) {
                                backupArray.optString(b)
                                    .takeIf { it.isNotBlank() && it != "null" }
                                    ?.let(::add)
                            }
                        }
                    }
                    add(
                        AcFunStreamCandidate(
                            url = rep.str("url"),
                            backupUrls = backups,
                            width = rep.optInt("width", 0),
                            height = rep.optInt("height", 0),
                            qualityType = rep.str("qualityType"),
                            qualityLabel = rep.str("qualityLabel"),
                            avgBitrate = rep.optInt("avgBitrate", 0),
                            frameRate = rep.optDouble("frameRate", 0.0).takeIf { !it.isNaN() } ?: 0.0
                        )
                    )
                }
            }
        }
        return AcFunStreamSelector.selectBest(candidates)
    }

    /** `createTime` 一般是 `2024-12-1`；万一某天变成毫秒/秒时间戳也能兜住 */
    private fun parseCreateTime(value: String): Long {
        if (value.isBlank()) return 0L
        if (value.all { it.isDigit() }) {
            val number = value.toLongOrNull() ?: return 0L
            return if (number > 1_000_000_000_000L) number / 1000 else number
        }
        // SimpleDateFormat 默认宽松解析，`2024-12-1` 用 `yyyy-MM-dd` 也能过
        return runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(value)?.time }
            .getOrNull()?.div(1000) ?: 0L
    }

    private fun mediaHeaders(cookie: String): Map<String, String> = buildMap {
        put("User-Agent", VideoHttp.UA_CHROME)
        put("Referer", REFERER)
        if (cookie.isNotBlank()) put("Cookie", cookie)
    }

    /** 文件名主干：清洗非法字符并截断；标题为空时兜底为「平台_id」 */
    private fun fileBase(title: String, link: DetectedVideoLink): String {
        val cleaned = DownloadPathPolicy.sanitizeName(title).take(80)
        return cleaned.ifBlank { "${platform.displayName}_${link.id}" }
    }
}

/**
 * `JSONObject.optString` 遇到 JSON 里的显式 `null` 会返回字符串 "null"（Android org.json 的实现
 * 是 `String.valueOf(JSONObject.NULL)`），直接当字段值用会把 "null" 当成有效内容，这里统一过滤。
 */
private fun JSONObject.str(key: String): String =
    optString(key).takeIf { it.isNotBlank() && it != "null" }.orEmpty()
