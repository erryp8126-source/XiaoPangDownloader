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

package com.yunx.app.data.repository

import com.yunx.app.R
import com.yunx.app.data.network.LanzouApi
import com.yunx.app.data.network.LanzouErrorKind
import com.yunx.app.data.network.LanzouShareException
import com.yunx.app.data.network.LanzouSharePage
import com.yunx.app.data.network.model.DownloadLink
import com.yunx.app.data.network.model.ShareFile
import com.yunx.app.data.network.model.ShareSession
import com.yunx.app.util.AppStrings
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * 蓝奏云分享解析仓库（文档 §3）：**匿名**，无需登录。
 * 分享页 HTML → 文件夹分页（filemoreajax）/ 单文件 → 下载参数（ajaxm/ajaxfile）→ HEAD 探测直链。
 * 解析出的分享页缓存在内存中（按分享 URL 作 key），供后续列目录 / 取链复用。
 */
class LanzouResolveRepository(
    private val api: LanzouApi
) : ShareResolveRepository {

    private val cacheLock = Any()
    private val pageCache = object : LinkedHashMap<String, LanzouSharePage>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LanzouSharePage>?): Boolean =
            size > 64
    }

    private fun getCachedPage(shareId: String): LanzouSharePage? =
        synchronized(cacheLock) { pageCache[shareId] }

    private fun putCachedPage(shareId: String, page: LanzouSharePage) {
        synchronized(cacheLock) {
            pageCache[shareId] = page
        }
    }

    override suspend fun createSession(link: String, pwd: String?, cookie: String): Result<ShareSession> =
        runShareCall {
            // 蓝奏云分享全链路匿名解析，绝不向分享域名或备用镜像转发个人盘登录凭据（忽略 cookie）
            val page = api.resolveShare(link, pwd)
            if (page.needsPwd && pwd.isNullOrBlank()) {
                throw LanzouShareException(
                    LanzouErrorKind.PASSCODE_REQUIRED,
                    AppStrings.get(R.string.er_lanzou_pwd_required)
                )
            }
            putCachedPage(page.shareUrl, page)
            ShareSession(shareId = page.shareUrl, stoken = pwd.orEmpty(), title = page.title)
        }

    override suspend fun listFiles(session: ShareSession, dirFid: String, cookie: String): Result<List<ShareFile>> =
        runShareCall {
            val page = getCachedPage(session.shareId)
                ?: throw LanzouShareException(
                    LanzouErrorKind.EXPIRED,
                    AppStrings.get(R.string.er_lanzou_session_expired)
                )
            val pwd = session.stoken.takeIf { it.isNotBlank() }
            if (page.isFolder) {
                api.listShareFolder(page, pwd, dirFid)
            } else {
                listOfNotNull(page.singleFile)
            }
        }

    override suspend fun ensureTempDir(cookie: String): Result<String> =
        Result.failure(UnsupportedOperationException(AppStrings.get(R.string.er_lanzou_transfer_unsupported)))

    override suspend fun transferFile(
        session: ShareSession,
        file: ShareFile,
        toDirFid: String,
        cookie: String
    ): Result<String> = Result.failure(
        UnsupportedOperationException(AppStrings.get(R.string.er_lanzou_transfer_unsupported))
    )

    override suspend fun getDownloadLink(fid: String, cookie: String): Result<DownloadLink> =
        Result.failure(UnsupportedOperationException(AppStrings.get(R.string.er_lanzou_use_share_download_link)))

    override suspend fun getShareDownloadLink(
        session: ShareSession,
        file: ShareFile,
        cookie: String
    ): Result<DownloadLink> = getGuestShareDownloadLink(session, file)

    override suspend fun getShareDownloadLink(
        session: ShareSession,
        file: ShareFile,
        cookie: String,
        subItemPwd: String?
    ): Result<DownloadLink> = getGuestShareDownloadLink(session, file, subItemPwd)

    override suspend fun getGuestShareDownloadLink(
        session: ShareSession,
        file: ShareFile
    ): Result<DownloadLink> = getGuestShareDownloadLink(session, file, null)

    override suspend fun getGuestShareDownloadLink(
        session: ShareSession,
        file: ShareFile,
        subItemPwd: String?
    ): Result<DownloadLink> = runShareCall {
        val page = getCachedPage(session.shareId)
            ?: throw LanzouShareException(
                LanzouErrorKind.EXPIRED,
                AppStrings.get(R.string.er_lanzou_session_expired)
            )
        api.getShareDownloadLink(
            page = page,
            file = file,
            pwd = session.stoken.takeIf { it.isNotBlank() },
            subItemPwd = subItemPwd?.trim()?.takeIf { it.isNotBlank() }
        )
    }

    private inline fun <T> runShareCall(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (ioe: IOException) {
        Result.failure(
            LanzouShareException(
                LanzouErrorKind.NETWORK,
                AppStrings.get(R.string.e2_lanzou_network_error),
                ioe
            )
        )
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
