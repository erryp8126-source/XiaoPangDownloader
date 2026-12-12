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

import java.util.Locale

/**
 * Authority host whitelist for supported cloud drive share providers.
 * Prevents share URLs embedded in unrelated paths/queries from routing as netdisk links.
 */
object ShareLinkHostRules {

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

    private val lanzouHost = Regex(
        """(?:[a-z0-9-]+\.)*(?:ilanzou|lanzou[a-z0-9-]*|lan[zs]o[ux]|lanzn)\.(?:com|net|org|cn)"""
    )

    fun isSupportedCloudShareHost(host: String): Boolean {
        val normalized = host.lowercase(Locale.ROOT).trim().trimEnd('.')
        if (normalized.isEmpty()) return false
        return providers.any { normalized == it || normalized.endsWith(".$it") } ||
            lanzouHost.matches(normalized)
    }
}
