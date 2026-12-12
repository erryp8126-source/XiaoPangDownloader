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

import java.net.URLDecoder

/**
 * Pure-Kotlin helpers for `yunx://resolve` deep-link unwrapping and `magnet:` detection.
 */
object DeepLinkRules {

    private const val SCHEME_PREFIX = "yunx://"
    private const val RESOLVE_PREFIX = "yunx://resolve?"
    private const val MAGNET_SCHEME = "magnet:"
    private const val PARAM_URL = "url"
    private const val PARAM_PWD = "pwd"

    fun isYunxUri(data: String?): Boolean =
        data?.trim()?.startsWith(SCHEME_PREFIX, ignoreCase = true) == true

    fun isYunxResolveUri(data: String?): Boolean =
        data?.trim()?.startsWith(RESOLVE_PREFIX, ignoreCase = true) == true

    /** Checks whether [url] is an empty `magnet:?` URI with no parameters. */
    fun isEmptyMagnet(url: String): Boolean =
        url.trim().equals("$MAGNET_SCHEME?", ignoreCase = true)

    /** Checks whether [url] is a non-empty `magnet:` URI (case-insensitive, excluding bare `magnet:?`). */
    fun isMagnet(url: String): Boolean {
        val text = url.trim()
        return text.length > MAGNET_SCHEME.length &&
            text.regionMatches(0, MAGNET_SCHEME, 0, MAGNET_SCHEME.length, ignoreCase = true) &&
            !isEmptyMagnet(text)
    }

    /**
     * Unwraps `yunx://resolve?url=...&pwd=...` into the underlying share URL (with `?pwd=` or `&pwd=`
     * appended when needed). Non-`yunx://` inputs are returned trimmed as-is; blank inputs yield null.
     */
    fun unwrapYunxViewData(data: String?): String? {
        val raw = data?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (!raw.startsWith(SCHEME_PREFIX, ignoreCase = true)) return raw
        val url = queryParam(raw, PARAM_URL)?.let(::urlDecode)?.trim().orEmpty()
        if (url.isEmpty()) return null
        val pwd = queryParam(raw, PARAM_PWD)?.let(::urlDecode)?.trim().orEmpty()
        if (pwd.isEmpty() || url.contains("pwd=", ignoreCase = true)) return url
        return url + if (url.contains('?')) "&pwd=$pwd" else "?pwd=$pwd"
    }

    private fun queryParam(data: String, name: String): String? {
        val query = data.substringAfter('?', "")
        if (query.isEmpty()) return null
        return query.split('&')
            .firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=', "")
            ?.takeIf { it.isNotEmpty() }
    }

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
