/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.ui.resolve

import com.yunx.app.data.network.QuarkApiException
import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.model.DownloadLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class GuestPermissionLogicTest {

    @Test
    fun ucAndQuarkStartAsUnknownInGuestModeWithoutPromisingDownloadability() {
        assertEquals(
            GuestDownloadPermission.UNKNOWN,
            GuestPermissionLogic.initialPermission(SharePlatform.UC, isGuest = true)
        )
        assertEquals(
            GuestDownloadPermission.UNKNOWN,
            GuestPermissionLogic.initialPermission(SharePlatform.QUARK, isGuest = true)
        )
        assertTrue(GuestPermissionLogic.shouldShowGuestNotice(SharePlatform.UC, isGuest = true))
        assertTrue(GuestPermissionLogic.shouldOfferLoginEntry(SharePlatform.UC, isGuest = true))
        assertTrue(GuestPermissionLogic.shouldOfferLoginEntry(SharePlatform.QUARK, isGuest = true))
    }

    @Test
    fun transitionsToDownloadableWhenServerAllowsGuestDownload() {
        val initialUc = GuestPermissionLogic.initialPermission(SharePlatform.UC, isGuest = true)
        val link = DownloadLink(
            fid = "f1",
            filename = "sample.doc",
            downloadUrl = "https://cdn.uc.cn/sample.doc",
            size = 25_600L,
            guestCookie = "__pugs=guest_ok"
        )
        val afterSuccess = GuestPermissionLogic.updateAfterGuestAttempt(
            current = initialUc,
            platform = SharePlatform.UC,
            attemptResult = Result.success(link)
        )
        assertEquals(GuestDownloadPermission.DOWNLOADABLE, afterSuccess)

        val initialQuark = GuestPermissionLogic.initialPermission(SharePlatform.QUARK, isGuest = true)
        val afterQuarkSuccess = GuestPermissionLogic.updateAfterGuestAttempt(
            current = initialQuark,
            platform = SharePlatform.QUARK,
            attemptResult = Result.success(link)
        )
        assertEquals(GuestDownloadPermission.DOWNLOADABLE, afterQuarkSuccess)
    }

    @Test
    fun transitionsToLoginRequiredWhenUcOrQuarkServerRejectsGuestDownload() {
        val ucInitial = GuestPermissionLogic.initialPermission(SharePlatform.UC, isGuest = true)
        val ucRejected = GuestPermissionLogic.updateAfterGuestAttempt(
            current = ucInitial,
            platform = SharePlatform.UC,
            attemptResult = Result.failure<DownloadLink>(
                QuarkApiException("该分享需要登录 UC 网盘后才能下载", code = 31001)
            )
        )
        assertEquals(GuestDownloadPermission.LOGIN_REQUIRED, ucRejected)

        val quarkInitial = GuestPermissionLogic.initialPermission(SharePlatform.QUARK, isGuest = true)
        val quarkLoginRejected = GuestPermissionLogic.updateAfterGuestAttempt(
            current = quarkInitial,
            platform = SharePlatform.QUARK,
            attemptResult = Result.failure<DownloadLink>(
                QuarkApiException("该分享需要登录夸克网盘后才能下载", code = 31001)
            )
        )
        assertEquals(GuestDownloadPermission.LOGIN_REQUIRED, quarkLoginRejected)

        // 超出夸克游客大小上限（23018）同样需要登录后下载
        val quarkSizeRejected = GuestPermissionLogic.updateAfterGuestAttempt(
            current = quarkInitial,
            platform = SharePlatform.QUARK,
            attemptResult = Result.failure<DownloadLink>(
                QuarkApiException("该文件超出游客可获取的大小上限，请先登录夸克网盘再下载", code = 23018)
            )
        )
        assertEquals(GuestDownloadPermission.LOGIN_REQUIRED, quarkSizeRejected)

        // 批量下载把原始原因包进 IllegalStateException 时也能准确识别需登录
        val wrappedBatchRejected = GuestPermissionLogic.updateAfterGuestAttempt(
            current = ucInitial,
            platform = SharePlatform.UC,
            attemptResult = Result.failure<DownloadLink>(
                IllegalStateException("该分享需要登录 UC 网盘后才能下载")
            )
        )
        assertEquals(GuestDownloadPermission.LOGIN_REQUIRED, wrappedBatchRejected)
    }

    @Test
    fun transientNetworkTimeoutKeepsUnknownInsteadOfFalseLoginRequired() {
        val initial = GuestPermissionLogic.initialPermission(SharePlatform.QUARK, isGuest = true)
        val afterTimeout = GuestPermissionLogic.updateAfterGuestAttempt(
            current = initial,
            platform = SharePlatform.QUARK,
            attemptResult = Result.failure<DownloadLink>(SocketTimeoutException("Read timed out"))
        )
        assertEquals(GuestDownloadPermission.UNKNOWN, afterTimeout)
    }

    @Test
    fun loggedInAndAnonymousLanzouAndStrictLoginPlatformsBehaveDeterministically() {
        // 已登录态：不显示游客提示条，状态视为可下载
        assertEquals(
            GuestDownloadPermission.DOWNLOADABLE,
            GuestPermissionLogic.initialPermission(SharePlatform.QUARK, isGuest = false)
        )
        assertFalse(GuestPermissionLogic.shouldShowGuestNotice(SharePlatform.QUARK, isGuest = false))

        // 蓝奏云匿名分享无需登录且不支持转存，不弹需登录误导提示
        assertEquals(
            GuestDownloadPermission.DOWNLOADABLE,
            GuestPermissionLogic.initialPermission(SharePlatform.LANZOU, isGuest = true)
        )
        assertFalse(GuestPermissionLogic.shouldShowGuestNotice(SharePlatform.LANZOU, isGuest = true))

        // 百度 / 123 等严格需登录下载的平台直接进入 LOGIN_REQUIRED 并提供登录入口
        assertEquals(
            GuestDownloadPermission.LOGIN_REQUIRED,
            GuestPermissionLogic.initialPermission(SharePlatform.BAIDU, isGuest = true)
        )
        assertTrue(GuestPermissionLogic.shouldOfferLoginEntry(SharePlatform.BAIDU, isGuest = true))
    }

    @Test
    fun strictStructuredAndWordBoundaryLoginDetectionAvoidsFalsePositives() {
        val initial = GuestPermissionLogic.initialPermission(SharePlatform.QUARK, isGuest = true)

        // 1. 包装了两层的 QuarkApiException(31001)：即便文案为法语/英文未知文本，沿 cause 链仍优先准确识别
        val deepWrapped = IllegalStateException(
            "Échec du téléchargement",
            RuntimeException(QuarkApiException("Connexion requise", code = 31001))
        )
        assertEquals(
            GuestDownloadPermission.LOGIN_REQUIRED,
            GuestPermissionLogic.updateAfterGuestAttempt(initial, SharePlatform.QUARK, Result.failure<DownloadLink>(deepWrapped))
        )

        // 2. 多语言词边界准确识别
        val truePositiveMessages = listOf(
            "Login required for this share",
            "Sign in required before downloading",
            "Please sign in to download",
            "ログインが必要です",
            "Veuillez vous connecter pour télécharger"
        )
        for (msg in truePositiveMessages) {
            assertTrue(
                "Expected login required for: $msg",
                GuestPermissionLogic.isLoginRequiredFailure(SharePlatform.UC, IllegalStateException(msg))
            )
        }

        // 3. 防误判："design info" / "assign input" / "unsigned int" / 网络 IOException 绝不误判成需登录
        val falsePositiveErrors = listOf<Throwable>(
            IllegalStateException("Failed to read design info from server"),
            IllegalStateException("Cannot assign input parameter"),
            IllegalStateException("unsigned integer overflow"),
            java.io.IOException("Sign in to download timed out")
        )
        for (err in falsePositiveErrors) {
            assertEquals(
                "Must remain UNKNOWN for: ${err.message}",
                GuestDownloadPermission.UNKNOWN,
                GuestPermissionLogic.updateAfterGuestAttempt(initial, SharePlatform.UC, Result.failure<DownloadLink>(err))
            )
        }
    }
}
