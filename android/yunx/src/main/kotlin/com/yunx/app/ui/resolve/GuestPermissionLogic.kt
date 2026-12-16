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

package com.yunx.app.ui.resolve

import com.yunx.app.data.network.QuarkApiException
import com.yunx.app.data.network.SharePlatform

/**
 * 游客模式下的分享下载权限三态：
 * - [DOWNLOADABLE]：服务端已实际放行当前分享的游客取链（或平台本身纯匿名下载）；
 * - [UNKNOWN]：尚未向服务端确认当前分享是否允许游客取链（如 UC、夸克刚列出目录时，不提前承诺可下载）；
 * - [LOGIN_REQUIRED]：服务端明确返回该分享/文件需要登录后下载，或平台本身不支持未登录取链。
 */
enum class GuestDownloadPermission {
    DOWNLOADABLE,
    UNKNOWN,
    LOGIN_REQUIRED
}

internal object GuestPermissionLogic {

    private val loginRequiredCodes = setOf(31001, 23018, 401)

    private val loginRequiredTextRegex = Regex(
        pattern = listOf(
            """需要登录""",
            """请先登录""",
            """需登录""",
            """登录后才能(?:下载|转存|查看)""",
            """需要登入""",
            """請先登入""",
            """需登入""",
            """登入後才能(?:下載|轉存|查看)""",
            """\blogin\s+required\b""",
            """\bsign[\s-]+in\s+(?:required|to\s+(?:download|continue|access)|first)\b""",
            """\b(?:please|must)\s+(?:log\s*in|sign\s+in)\b""",
            """\bauthentication\s+required\b""",
            """ログイン(?:が必要|してください|後)""",
            """\bconnexion\s+requise\b""",
            """\bveuillez\s+vous\s+connecter\b""",
            """\bconnectez-vous\s+pour\b"""
        ).joinToString("|"),
        option = RegexOption.IGNORE_CASE
    )

    /** 分享会话刚建立时的初始游客权限状态（权限未知时不提前承诺可下载）。 */
    fun initialPermission(platform: SharePlatform, isGuest: Boolean): GuestDownloadPermission {
        if (!isGuest || platform == SharePlatform.GITHUB) {
            return GuestDownloadPermission.DOWNLOADABLE
        }
        return when (platform) {
            SharePlatform.QUARK,
            SharePlatform.UC,
            SharePlatform.GUANGYA,
            SharePlatform.ILANZOU -> GuestDownloadPermission.UNKNOWN

            SharePlatform.LANZOU -> GuestDownloadPermission.DOWNLOADABLE

            SharePlatform.BAIDU,
            SharePlatform.XUNLEI,
            SharePlatform.C139,
            SharePlatform.PAN123,
            SharePlatform.PAN115 -> GuestDownloadPermission.LOGIN_REQUIRED

            SharePlatform.GITHUB -> GuestDownloadPermission.DOWNLOADABLE
        }
    }

    /** 判断游客取链失败是否属于服务端明确要求登录（优先结构化异常链，其次多语言词边界，排除网络/超时异常）。 */
    fun isLoginRequiredFailure(platform: SharePlatform, error: Throwable?): Boolean {
        if (error == null) return false
        if (platform == SharePlatform.LANZOU || platform == SharePlatform.GITHUB) return false

        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is QuarkApiException && cur.code in loginRequiredCodes) {
                return true
            }
            if (cur is java.io.IOException || cur is kotlinx.coroutines.CancellationException) {
                return false
            }
            cur = cur.cause?.takeIf { it !== cur }
            depth++
        }

        val messages = buildList {
            var c: Throwable? = error
            var d = 0
            while (c != null && d < 4) {
                c.message?.takeIf { it.isNotBlank() }?.let(::add)
                c = c.cause?.takeIf { it !== c }
                d++
            }
        }
        return messages.any { msg -> loginRequiredTextRegex.containsMatchIn(msg) }
    }

    /** 根据一次真实游客取链的服务端结果更新当前分享的游客权限展示状态。 */
    fun updateAfterGuestAttempt(
        current: GuestDownloadPermission,
        platform: SharePlatform,
        attemptResult: Result<*>
    ): GuestDownloadPermission {
        if (attemptResult.isSuccess) {
            return GuestDownloadPermission.DOWNLOADABLE
        }
        val err = attemptResult.exceptionOrNull()
        return if (isLoginRequiredFailure(platform, err)) {
            GuestDownloadPermission.LOGIN_REQUIRED
        } else {
            current
        }
    }

    /** 是否在解析详情页展示游客提示条（蓝奏云匿名直下且无转存，不展示需登录提示）。 */
    fun shouldShowGuestNotice(platform: SharePlatform, isGuest: Boolean): Boolean =
        isGuest && platform != SharePlatform.GITHUB && platform != SharePlatform.LANZOU

    /** 是否在游客提示条上提供对应网盘原有的账号登录入口。 */
    fun shouldOfferLoginEntry(platform: SharePlatform, isGuest: Boolean): Boolean =
        shouldShowGuestNotice(platform, isGuest)
}
