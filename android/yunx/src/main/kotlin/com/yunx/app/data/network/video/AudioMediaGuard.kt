/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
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
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.network.video

import java.util.Locale

/**
 * 音频类型防护（纯 Kotlin，不依赖 Android/OkHttp）：
 *
 * 1. 任何解析器拿到的 URL，若响应 `Content-Type` 以 `audio/` 开头，或 URL 路径扩展名是
 *    `.mp3` / `.m4a` / `.aac`，一律不得当作视频处理，不得进入视频下载路径，也不得以 `.mp4` 命名保存。
 * 2. 背景音乐 / 音频文件按 `Content-Type` 或 URL 扩展名决定保存后缀，收敛为 `mp3` 或 `m4a`。
 */
object AudioMediaGuard {

    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac")

    /** 提取 URL 路径末段的文件扩展名（小写、不含点；无扩展名返回空串）。 */
    fun extractUrlExtension(url: String): String {
        val clean = url.trim().substringBefore('#').substringBefore('?')
        if (clean.isEmpty()) return ""
        val afterScheme = clean.substringAfter("://", clean)
        val slash = afterScheme.lastIndexOf('/')
        if (slash < 0 || slash == afterScheme.lastIndex) return ""
        val segment = afterScheme.substring(slash + 1)
        val dot = segment.lastIndexOf('.')
        if (dot <= 0 || dot == segment.lastIndex) return ""
        return segment.substring(dot + 1).lowercase(Locale.ROOT)
    }

    /** URL 扩展名是否明确为音频（mp3 / m4a / aac）。 */
    fun isAudioExtension(url: String): Boolean = extractUrlExtension(url) in AUDIO_EXTENSIONS

    /** HTTP `Content-Type` 是否以 `audio/` 开头（忽略参数与大小写）。 */
    fun isAudioContentType(contentType: String?): Boolean {
        val mediaType = normalizeMediaType(contentType)
        return mediaType.startsWith("audio/")
    }

    /** 任一命中（Content-Type 以 `audio/` 开头或 URL 扩展名为 mp3/m4a/aac）即视为音频资源。 */
    fun isAudioResource(url: String, contentType: String? = null): Boolean =
        isAudioContentType(contentType) || isAudioExtension(url)

    /**
     * 判断音频保存扩展名（返回 `"mp3"` 或 `"m4a"`，绝不返回 `"mp4"`）：
     * 1. 优先依据 `Content-Type`（`audio/mpeg` / `audio/mp3` → `mp3`；`audio/mp4` / `audio/m4a` / `audio/x-m4a` / `audio/aac` → `m4a`）；
     * 2. 其次依据 URL 扩展名（`mp3` → `mp3`；`m4a` / `aac` → `m4a`）；
     * 3. 均无法判定时回退 `mp3`。
     */
    fun resolveAudioExtension(url: String, contentType: String? = null): String {
        val mediaType = normalizeMediaType(contentType)
        when (mediaType) {
            "audio/mpeg", "audio/mp3", "audio/x-mpeg", "audio/mpeg3" -> return "mp3"
            "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/aacp", "audio/x-aac" -> return "m4a"
        }
        if (mediaType.startsWith("audio/")) {
            if ("mp4" in mediaType || "m4a" in mediaType || "aac" in mediaType) return "m4a"
            if ("mpeg" in mediaType || "mp3" in mediaType) return "mp3"
        }
        return when (extractUrlExtension(url)) {
            "mp3" -> "mp3"
            "m4a", "aac" -> "m4a"
            else -> "mp3"
        }
    }

    /** 若音频文件名误带 `.mp4` 等视频后缀，强制改写为 `.mp3` 或 `.m4a`。 */
    fun ensureAudioFileName(fileName: String, url: String, contentType: String? = null): String {
        val ext = resolveAudioExtension(url, contentType)
        val trimmed = fileName.trim().ifEmpty { "audio" }
        val dot = trimmed.lastIndexOf('.')
        val stem = if (dot > 0) {
            val currentExt = trimmed.substring(dot + 1).lowercase(Locale.ROOT)
            if (currentExt in setOf("mp4", "mov", "flv", "mkv", "webm", "m4v", "ts", "mp3", "m4a", "aac")) {
                trimmed.substring(0, dot)
            } else {
                trimmed
            }
        } else {
            trimmed
        }
        return "$stem.$ext"
    }

    /**
     * 对任意解析结果执行 `audio/` 防护：
     * - 丢弃所有被识别为音频的 [VideoMediaKind.VIDEO] 项（不生成视频项、不进入视频下载路径）；
     * - 清除 [VideoMediaKind.IMAGE] 上误指向音频的 `motionUrl`。
     */
    fun sanitizeParseResult(
        result: VideoParseResult,
        contentTypeProvider: (VideoMedia) -> String? = { null }
    ): VideoParseResult {
        val cleaned = result.medias.mapNotNull { media ->
            when (media.kind) {
                VideoMediaKind.VIDEO -> {
                    val ct = contentTypeProvider(media)
                    if (isAudioResource(media.url, ct)) null else media
                }
                VideoMediaKind.IMAGE -> {
                    if (media.motionUrl.isNotBlank() && isAudioExtension(media.motionUrl)) {
                        media.copy(motionUrl = "", quality = "")
                    } else {
                        media
                    }
                }
                VideoMediaKind.AUDIO -> {
                    val ct = contentTypeProvider(media)
                    if (media.fileName.endsWith(".mp4", ignoreCase = true)) {
                        media.copy(fileName = ensureAudioFileName(media.fileName, media.url, ct))
                    } else {
                        media
                    }
                }
            }
        }
        return if (cleaned == result.medias) result else result.copy(medias = cleaned)
    }

    /** 归一化抖音等平台偶发的毫秒时长字段（> 36000 视为毫秒，转为秒）。 */
    fun normalizeDurationSeconds(rawDuration: Long): Int {
        if (rawDuration <= 0L) return 0
        val seconds = if (rawDuration > 36_000L) (rawDuration + 500L) / 1000L else rawDuration
        return seconds.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun normalizeMediaType(contentType: String?): String =
        contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
}
