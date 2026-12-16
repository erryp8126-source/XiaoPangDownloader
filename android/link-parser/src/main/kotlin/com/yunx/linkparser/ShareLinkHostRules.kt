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

/**
 * Authority host whitelist for supported cloud drive share providers.
 * Prevents share URLs embedded in unrelated paths/queries from routing as netdisk links.
 */
object ShareLinkHostRules {

    /**
     * Confirmed official share mirror domains belonging to the standard Lanzou service (NOT `ilanzou` 蓝奏优享).
     * Used exclusively for bounded transport/TLS fallback on standard Lanzou share links, with full independent
     * system TLS verification and zero credential forwarding.
     */
    val TRUSTED_STANDARD_LANZOU_MIRROR_HOSTS: List<String> = listOf(
        "pan.lanzoui.com",
        "www.lanzoui.com",
        "www.lanzouv.com",
        "www.lanzoux.com"
    )

    const val MAX_STANDARD_LANZOU_FALLBACKS: Int = 3

    private val providers = setOf(
        "pan.quark.cn",
        "drive.uc.cn",
        "pan.xunlei.com",
        "pan.baidu.com",
        "yun.139.com",
        "123pan.com",
        "123pan.cn",
        "123865.com",
        "123865.cn",
        "115.com",
        "115cdn.com",
        "115rc.com",
        "guangyapan.com"
    )

    private val ilanzouHost = Regex(
        """(?:[a-z0-9-]+\.)*ilanzou\.(?:com|net|org|cn)"""
    )

    private val standardLanzouHost = Regex(
        """(?:[a-z0-9-]+\.)*(?:lanzou[a-z0-9-]*|lan[zs]o[uxv]|lanzn)\.(?:com|net|org|cn)"""
    )

    private val asciiHttpUrlRegex = Regex(
        """https?://[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]+""",
        RegexOption.IGNORE_CASE
    )

    fun isPremiumILanzouHost(host: String): Boolean {
        val normalized = normalizeHost(host)
        return normalized.isNotEmpty() && ilanzouHost.matches(normalized)
    }

    fun isStandardLanzouHost(host: String): Boolean {
        val normalized = normalizeHost(host)
        return normalized.isNotEmpty() &&
            !ilanzouHost.matches(normalized) &&
            standardLanzouHost.matches(normalized)
    }

    fun isSupportedCloudShareHost(host: String): Boolean {
        val normalized = normalizeHost(host)
        if (normalized.isEmpty()) return false
        return providers.any { normalized == it || normalized.endsWith(".$it") } ||
            isPremiumILanzouHost(normalized) ||
            isStandardLanzouHost(normalized)
    }

    /**
     * Builds a bounded HTTPS candidate list (`[primary] + up to [maxFallbacks] trusted standard Lanzou mirrors`)
     * for a standard Lanzou share URL:
     * - Premium `ilanzou` (蓝奏优享) and non-Lanzou hosts never receive standard Lanzou mirrors;
     * - Userinfo (`user:pass@`) and query credentials are stripped so fallback domains never receive credentials;
     * - Every candidate uses `https://` so TLS certificates are verified independently per host.
     */
    fun extractCleanHttpsUrl(rawInput: String): String {
        val extracted = asciiHttpUrlRegex.find(rawInput)?.value
            ?.trimEnd('.', ',', ';', ')', ']', '}', '\'', '"')
            ?: rawInput.trim()
        return extracted
            .replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
            .substringBefore('#')
            .trimEnd('/')
    }

    fun buildStandardLanzouCandidateUrls(
        rawShareUrl: String,
        maxFallbacks: Int = MAX_STANDARD_LANZOU_FALLBACKS
    ): List<String> {
        val trimmed = extractCleanHttpsUrl(rawShareUrl)
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return listOf(trimmed)
        val primaryHost = normalizeHost(uri.host.orEmpty())
        if (!isStandardLanzouHost(primaryHost)) {
            return listOf(trimmed)
        }
        val cleanPath = uri.rawPath.orEmpty().trimEnd('/')
        if (cleanPath.isEmpty() || cleanPath == "/") {
            return listOf("https://$primaryHost")
        }
        val safeQuery = extractSafePublicLanzouQuery(uri.rawQuery)
        val pathAndSafeQuery = if (safeQuery.isEmpty()) cleanPath else "$cleanPath?$safeQuery"
        val portPart = if (uri.port > 0 && uri.port != 443) ":${uri.port}" else ""
        val primaryClean = "https://$primaryHost$portPart$pathAndSafeQuery"

        val seenHosts = linkedSetOf(primaryHost)
        val result = mutableListOf(primaryClean)
        val cap = 1 + maxFallbacks.coerceAtLeast(0)
        for (mirror in TRUSTED_STANDARD_LANZOU_MIRROR_HOSTS) {
            if (result.size >= cap) break
            val normalizedMirror = normalizeHost(mirror)
            if (isStandardLanzouHost(normalizedMirror) && seenHosts.add(normalizedMirror)) {
                result += "https://$normalizedMirror$pathAndSafeQuery"
            }
        }
        return result
    }

    private fun extractSafePublicLanzouQuery(rawQuery: String?): String {
        if (rawQuery.isNullOrBlank()) return ""
        return rawQuery.split('&')
            .mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) return@mapNotNull null
                val key = part.substring(0, eq)
                val value = part.substring(eq + 1)
                if (key.equals("webpage", ignoreCase = true) && value.matches(Regex("[A-Za-z0-9_%=-]+"))) {
                    "webpage=$value"
                } else {
                    null
                }
            }
            .joinToString("&")
    }

    private fun normalizeHost(host: String): String =
        host.lowercase(Locale.ROOT).trim().trimEnd('.')
}
