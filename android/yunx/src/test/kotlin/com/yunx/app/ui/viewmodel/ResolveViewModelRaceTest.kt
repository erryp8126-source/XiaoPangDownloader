/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.ui.viewmodel

import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.model.DownloadLink
import com.yunx.app.data.network.model.ShareFile
import com.yunx.app.data.network.model.ShareSession
import com.yunx.app.data.network.video.VideoMedia
import com.yunx.app.data.network.video.VideoMediaKind
import com.yunx.app.data.network.video.VideoParseErrorKind
import com.yunx.app.data.network.video.VideoParseException
import com.yunx.app.data.network.video.VideoParseResult
import com.yunx.app.data.network.video.VideoPlatform
import com.yunx.app.data.repository.ShareResolveRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class ResolveViewModelRaceTest {

    private open class ControllableShareRepo : ShareResolveRepository {
        var nextSession = CompletableDeferred<Result<ShareSession>>()
        var nextFiles = CompletableDeferred<Result<List<ShareFile>>>()
        var sessionCalls = 0

        override suspend fun createSession(link: String, pwd: String?, cookie: String): Result<ShareSession> {
            sessionCalls++
            // 模拟真实 Repository 内部的 runCatching 行为（即使不响应协程取消返回晚到 Result，也不得串页）
            return nextSession.await()
        }

        override suspend fun listFiles(session: ShareSession, dirFid: String, cookie: String): Result<List<ShareFile>> =
            nextFiles.await()

        override suspend fun ensureTempDir(cookie: String): Result<String> =
            Result.failure(UnsupportedOperationException())

        override suspend fun transferFile(session: ShareSession, file: ShareFile, toDirFid: String, cookie: String): Result<String> =
            Result.failure(UnsupportedOperationException())

        override suspend fun getDownloadLink(fid: String, cookie: String): Result<DownloadLink> =
            Result.failure(UnsupportedOperationException())

        override suspend fun getShareDownloadLink(session: ShareSession, file: ShareFile, cookie: String): Result<DownloadLink> =
            Result.failure(UnsupportedOperationException())
    }

    @Test
    fun slowLanzouTimeoutNeverOverwritesAlreadyDisplayedBilibiliResult() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var uiState: ResolveUiState = ResolveUiState.Idle
            var committedPlatform: SharePlatform? = null
            val lanzouSessionGate = CompletableDeferred<Result<ShareSession>>()
            val biliGate = CompletableDeferred<VideoParseResult>()
            val finallyRecords = mutableListOf<Pair<Long, Boolean>>()

            val repo = object : ShareResolveRepository by ControllableShareRepo() {
                // 故意模拟底层阻塞 IO / runCatching 在 15 秒后才返回超时失败（无视协程取消的最坏竞态）
                override suspend fun createSession(link: String, pwd: String?, cookie: String): Result<ShareSession> {
                    return try {
                        lanzouSessionGate.await()
                    } catch (_: CancellationException) {
                        lanzouSessionGate.await()
                    }
                }
            }

            val guard = ResolveRequestGuard { scope }
            val driver = ResolveExecutionDriver(
                guard = guard,
                onUiState = { uiState = it },
                parseVideo = { link ->
                    assertEquals(VideoPlatform.BILIBILI, link.platform)
                    biliGate.await()
                },
                repoFor = { repo },
                onCommitShareSuccess = { committedPlatform = it.platform },
                formatVideoError = { it.message ?: "video_error" },
                formatShareCreateError = { _, _, e -> "${e.message}（旧蓝奏错误）" },
                formatListFilesError = { it.message ?: "list_error" },
                unrecognizedLinkMessage = { "无法识别分享链接" },
                onRequestFinally = { token, stillActive -> finallyRecords += token to stillActive }
            )

            // 1. 先向云析分享蓝奏云慢链接
            driver.startVideoOrShareResolve("https://www.lanzou.com/inD1m2kc7oab")
            assertEquals(ResolveUiState.Loading, uiState)
            val lanzouToken = guard.activeToken

            // 2. 蓝奏云尚未结束时，迅速分享 B 站 BV1Cc411i7yS
            driver.startVideoOrShareResolve("https://www.bilibili.com/video/BV1Cc411i7yS/")
            val biliToken = guard.activeToken
            assertNotEquals(lanzouToken, biliToken)
            assertEquals(ResolveUiState.Loading, uiState)

            // 3. B 站率先解析完成并渲染结果页
            val biliResult = VideoParseResult(
                platform = VideoPlatform.BILIBILI,
                title = "猫咪对话素材",
                author = "绿幕素材库",
                url = "https://www.bilibili.com/video/BV1Cc411i7yS/",
                medias = listOf(
                    VideoMedia(
                        url = "https://upos-sz-mirrorcos.bilivideo.com/sample.mp4",
                        kind = VideoMediaKind.VIDEO,
                        quality = "720P"
                    )
                )
            )
            biliGate.complete(biliResult)
            assertEquals(ResolveUiState.Video(biliResult), uiState)

            // 4. 15 秒后蓝奏云超时失败返回：绝不能覆盖已展示的 B 站结果，finally 也标记为非活跃
            lanzouSessionGate.complete(
                Result.failure(
                    SocketTimeoutException("failed to connect to www.lanzou.com/59.47.5.24 (port 443) after 15000ms")
                )
            )

            assertEquals(ResolveUiState.Video(biliResult), uiState)
            assertNull(committedPlatform)
            assertTrue(finallyRecords.contains(lanzouToken to false))
            assertTrue(finallyRecords.contains(biliToken to true))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleSuccessCancellationAndFinallyNeverEndNewerLoadingState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var uiState: ResolveUiState = ResolveUiState.Idle
            var activeLoadingIndicator = false
            val firstVideoGate = CompletableDeferred<VideoParseResult>()
            val secondShareRepo = ControllableShareRepo()
            val notices = mutableListOf<String>()

            var callIndex = 0
            val guard = ResolveRequestGuard { scope }
            val driver = ResolveExecutionDriver(
                guard = guard,
                onUiState = { state ->
                    uiState = state
                    activeLoadingIndicator = state is ResolveUiState.Loading
                },
                onNotice = { notices += it },
                parseVideo = {
                    callIndex++
                    // 模拟旧请求既可能因取消抛出 CancellationException，也可能在取消竞态瞬间返回成功结果
                    try {
                        firstVideoGate.await()
                    } catch (ce: CancellationException) {
                        if (callIndex == 1) {
                            // 第 1 次测旧请求取消：原样重抛 CancellationException
                            throw ce
                        }
                        firstVideoGate.await()
                    }
                },
                repoFor = { secondShareRepo },
                formatVideoError = { "video_err:${it.message}" },
                formatShareCreateError = { _, _, e -> "share_err:${e.message}" },
                formatListFilesError = { "list_err:${it.message}" },
                unrecognizedLinkMessage = { "无法识别" },
                onRequestFinally = { _, stillActive ->
                    // 只有当前活跃请求的 finally 才允许清理关联加载标志
                    if (stillActive && uiState !is ResolveUiState.Loading) {
                        activeLoadingIndicator = false
                    }
                }
            )

            // 场景 A：旧请求被取消 + finally 执行时，新请求仍处于 Loading，不能打断新请求的加载态
            driver.startVideoOrShareResolve("https://www.bilibili.com/video/BV1GJ411x7h7")
            assertTrue(activeLoadingIndicator)
            assertEquals(ResolveUiState.Loading, uiState)

            driver.startVideoOrShareResolve("https://pan.lanzoui.com/inD1m2kc7oab")
            assertEquals(ResolveUiState.Loading, uiState)
            assertTrue(activeLoadingIndicator)

            // 场景 B：再发起一个慢视频请求（不响应取消而晚到成功），随后切回第二个慢网盘请求
            val nonCooperativeGate = CompletableDeferred<VideoParseResult>()
            val lateSuccessDriver = ResolveExecutionDriver(
                guard = guard,
                onUiState = { state ->
                    uiState = state
                    activeLoadingIndicator = state is ResolveUiState.Loading
                },
                onNotice = { notices += it },
                parseVideo = {
                    try {
                        nonCooperativeGate.await()
                    } catch (_: CancellationException) {
                        nonCooperativeGate.await()
                    }
                },
                repoFor = { secondShareRepo },
                formatVideoError = { "video_err:${it.message}" },
                formatShareCreateError = { _, _, e -> "share_err:${e.message}" },
                formatListFilesError = { "list_err:${it.message}" },
                unrecognizedLinkMessage = { "无法识别" },
                onRequestFinally = { _, stillActive ->
                    if (stillActive && uiState !is ResolveUiState.Loading) {
                        activeLoadingIndicator = false
                    }
                }
            )

            lateSuccessDriver.startVideoOrShareResolve("https://www.bilibili.com/video/BV1Cc411i7yS/")
            val newestShareRepo = ControllableShareRepo()
            val newestDriver = ResolveExecutionDriver(
                guard = guard,
                onUiState = { state ->
                    uiState = state
                    activeLoadingIndicator = state is ResolveUiState.Loading
                },
                onNotice = { notices += it },
                parseVideo = { nonCooperativeGate.await() },
                repoFor = { newestShareRepo },
                formatVideoError = { "video_err" },
                formatShareCreateError = { _, _, e -> "share_err:${e.message}" },
                formatListFilesError = { "list_err" },
                unrecognizedLinkMessage = { "无法识别" }
            )
            newestDriver.startVideoOrShareResolve("https://pan.quark.cn/s/abc12345")
            assertEquals(ResolveUiState.Loading, uiState)
            assertTrue(activeLoadingIndicator)

            // 旧视频请求晚到成功（且带 notice）：不得覆盖新请求的 Loading，也不得弹出旧请求提示
            nonCooperativeGate.complete(
                VideoParseResult(
                    platform = VideoPlatform.BILIBILI,
                    title = "过期结果",
                    notice = "过期降级提示",
                    medias = emptyList()
                )
            )
            assertEquals(ResolveUiState.Loading, uiState)
            assertTrue(activeLoadingIndicator)
            assertTrue(notices.isEmpty())

            // 新请求真正完成后才进入 Detail
            val quarkSession = ShareSession("abc12345", "stoken-1", "同济报名表")
            val quarkFiles = listOf(ShareFile("f1", "报名表.docx", 14_438L, false, "0", "tok"))
            newestShareRepo.nextSession.complete(Result.success(quarkSession))
            newestShareRepo.nextFiles.complete(Result.success(quarkFiles))

            assertEquals(ResolveUiState.Detail(quarkSession, quarkFiles), uiState)
            assertFalse(activeLoadingIndicator)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retryAfterFailureAndReparsingIdenticalUrlBothSucceed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var uiState: ResolveUiState = ResolveUiState.Idle
            var attempts = 0
            val gates = mutableListOf<CompletableDeferred<VideoParseResult>>()

            val guard = ResolveRequestGuard { scope }
            val driver = ResolveExecutionDriver(
                guard = guard,
                onUiState = { uiState = it },
                parseVideo = {
                    val gate = CompletableDeferred<VideoParseResult>()
                    gates += gate
                    attempts++
                    gate.await()
                },
                repoFor = { ControllableShareRepo() },
                formatVideoError = { (it as? VideoParseException)?.message ?: (it.message ?: "解析失败") },
                formatShareCreateError = { _, _, e -> e.message ?: "解析失败" },
                formatListFilesError = { it.message ?: "列表失败" },
                unrecognizedLinkMessage = { "无法识别" }
            )

            val sameUrl = "https://www.bilibili.com/video/BV1Cc411i7yS/"

            // 第一次解析失败
            driver.startVideoOrShareResolve(sameUrl)
            assertEquals(ResolveUiState.Loading, uiState)
            gates[0].completeExceptionally(
                VideoParseException(VideoParseErrorKind.NETWORK, "网络超时，请重试")
            )
            assertEquals(ResolveUiState.Error("网络超时，请重试"), uiState)

            // 点击重试（同一链接第 2 次解析）成功
            driver.startVideoOrShareResolve(sameUrl)
            assertEquals(ResolveUiState.Loading, uiState)
            val firstSuccess = VideoParseResult(platform = VideoPlatform.BILIBILI, title = "第一次成功", url = sameUrl)
            gates[1].complete(firstSuccess)
            assertEquals(ResolveUiState.Video(firstSuccess), uiState)

            // 已在结果页或返回输入页后，用完全相同的链接第 3 次重新解析，同样正常刷新结果
            driver.startVideoOrShareResolve(sameUrl)
            assertEquals(ResolveUiState.Loading, uiState)
            val refreshed = VideoParseResult(platform = VideoPlatform.BILIBILI, title = "重新解析刷新", url = sameUrl)
            gates[2].complete(refreshed)
            assertEquals(ResolveUiState.Video(refreshed), uiState)
            assertEquals(3, attempts)

            // 外部分享连续两次送入完全相同的 URL，IncomingLinkTracker 版本递增不丢事件
            val tracker = IncomingLinkTracker()
            val req1 = requireNotNull(tracker.submit(sameUrl))
            val req2 = requireNotNull(tracker.submit(sameUrl))
            assertNotEquals(req1.version, req2.version)
            assertEquals(sameUrl, req2.text)
            tracker.consume(req1.version) // 旧版本消费不会误清最新挂起请求
            assertEquals(req2, tracker.pending)
            tracker.consume(req2.version)
            assertNull(tracker.pending)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun previewAndFetchGuardIgnoresStalePreviewFailureAndLateFinally() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var sessionToken = "session-1"
            var isLoading = false
            var error: String? = null
            var previewOpened: String? = null
            val guard = ResolveRequestGuard { scope }
            val coordinator = PreviewAndFetchCoordinator(
                fetchGuard = guard,
                onSetLoading = { isLoading = it },
                onSetError = { error = it }
            )

            val slowPreviewGate = CompletableDeferred<String>()
            coordinator.launchGuarded(
                sessionTokenProvider = { sessionToken },
                onSuccess = { _, link -> previewOpened = link },
                defaultErrorMessage = { "预览失败" }
            ) {
                slowPreviewGate.await()
            }
            assertTrue(isLoading)

            // 用户立刻切换了当前下载取链 / 切走新会话，旧慢预览在稍后异常或结束
            val activeFetchGate = CompletableDeferred<String>()
            var fetchedUrl: String? = null
            coordinator.launchGuarded(
                sessionTokenProvider = { sessionToken },
                onSuccess = { _, link -> fetchedUrl = link },
                defaultErrorMessage = { "取链失败" }
            ) {
                activeFetchGate.await()
            }
            assertTrue(isLoading)

            // 旧预览晚到失败，绝不能清掉新请求的 loading 或写错 error
            slowPreviewGate.completeExceptionally(SocketTimeoutException("old preview timeout"))
            assertTrue(isLoading)
            assertNull(error)
            assertNull(previewOpened)

            // 再启动一个跨会话请求后旧会话结果返回，也不得提交
            val crossSessionGate = CompletableDeferred<String>()
            coordinator.launchGuarded(
                sessionTokenProvider = { sessionToken },
                onSuccess = { _, link -> fetchedUrl = "stale-$link" },
                defaultErrorMessage = { "取链失败" }
            ) {
                val res = crossSessionGate.await()
                res
            }
            sessionToken = "session-2"
            activeFetchGate.complete("https://old.example/a")
            assertNull(fetchedUrl)

            crossSessionGate.complete("https://stale.example/b")
            assertNull(fetchedUrl)
            assertFalse(isLoading)
            assertNull(error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun directoryNavigationRollbackRestoresStackAndRejectsStaleFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ShareSession("s1", "tok1", "根目录")
            val rootFiles = listOf(ShareFile("f-root", "readme.txt", 128L, false, "0", "t0"))
            val initialDetail = ResolveUiState.Detail(session, rootFiles)
            var currentSession: Any? = session
            var dirStack = listOf("0")
            var pathNames = listOf("根目录")
            var currentDirFid = "0"
            var uiState: ResolveUiState = initialDetail
            val notices = mutableListOf<String>()

            val guard = ResolveRequestGuard { scope }
            val nav = DirectoryNavigationCoordinator(
                resolveGuard = guard,
                captureSnapshot = {
                    DirectoryNavSnapshot(
                        dirStack = dirStack,
                        pathNames = pathNames,
                        currentDirFid = currentDirFid,
                        uiState = uiState
                    )
                },
                applyNavigation = {},
                restoreSnapshot = { snap ->
                    dirStack = snap.dirStack
                    pathNames = snap.pathNames
                    currentDirFid = snap.currentDirFid
                },
                onUiState = { uiState = it },
                onNoticeError = { notices += it },
                defaultErrorMessage = { "打开目录失败" }
            )

            // 1. 活跃导航失败时：目录栈、面包屑与 Detail 列表全部完整回滚，只发一条失败提示
            val failingGate = CompletableDeferred<List<ShareFile>>()
            nav.navigate(
                sessionTokenProvider = { currentSession },
                onBeforeNavigate = {
                    // 验证 applyNavigation 应在 captureSnapshot 之后修改状态
                }
            ) { _, rollback ->
                dirStack = listOf("0", "sub1")
                pathNames = listOf("根目录", "坏目录")
                currentDirFid = "sub1"
                runCatching { failingGate.await() }.onFailure { err ->
                    rollback(err.message ?: "读取失败")
                }
            }
            // Wait: mimic actual production order where applyNavigation mutates stack after snapshot
            dirStack = listOf("0")
            pathNames = listOf("根目录")
            currentDirFid = "0"
            uiState = initialDetail
            var targetFid = "sub1"
            var targetName = "坏目录"
            val nav2 = DirectoryNavigationCoordinator(
                resolveGuard = guard,
                captureSnapshot = {
                    DirectoryNavSnapshot(dirStack, pathNames, currentDirFid, uiState)
                },
                applyNavigation = {
                    dirStack = dirStack + targetFid
                    pathNames = pathNames + targetName
                    currentDirFid = targetFid
                },
                restoreSnapshot = { snap ->
                    dirStack = snap.dirStack
                    pathNames = snap.pathNames
                    currentDirFid = snap.currentDirFid
                },
                onUiState = { uiState = it },
                onNoticeError = { notices += it },
                defaultErrorMessage = { "打开目录失败" }
            )

            val activeFailGate = CompletableDeferred<Result<List<ShareFile>>>()
            nav2.navigate(sessionTokenProvider = { currentSession }) { _, rollback ->
                activeFailGate.await().onFailure { err ->
                    rollback(err.message ?: "目录不存在")
                }
            }
            assertEquals(listOf("0", "sub1"), dirStack)
            assertEquals(ResolveUiState.Loading, uiState)

            activeFailGate.complete(Result.failure(IllegalStateException("目录权限受限")))
            assertEquals(listOf("0"), dirStack)
            assertEquals(listOf("根目录"), pathNames)
            assertEquals("0", currentDirFid)
            assertEquals(initialDetail, uiState)
            assertEquals(listOf("目录权限受限"), notices)

            // 2. 过期目录请求的晚到失败不得回滚已经成功切到的新目录
            val slowDirGate = CompletableDeferred<Result<List<ShareFile>>>()
            nav2.navigate(sessionTokenProvider = { currentSession }) { _, rollback ->
                slowDirGate.await().onFailure { err ->
                    rollback(err.message ?: "慢目录超时")
                }
            }
            targetFid = "sub2"
            targetName = "正常目录"
            val goodFiles = listOf(ShareFile("f2", "ok.pdf", 2048L, false, "sub2", "t2"))
            nav2.navigate(sessionTokenProvider = { currentSession }) { token, _ ->
                if (guard.isActive(token)) {
                    uiState = ResolveUiState.Detail(session, goodFiles)
                }
            }
            assertEquals(listOf("0", "sub1", "sub2"), dirStack)
            assertEquals("sub2", currentDirFid)

            // 旧的慢请求此刻失败，不应回滚当前所在目录 sub2 或弹错
            slowDirGate.complete(Result.failure(SocketTimeoutException("late error")))
            assertEquals(listOf("0", "sub1", "sub2"), dirStack)
            assertEquals("sub2", currentDirFid)
            assertEquals(ResolveUiState.Detail(session, goodFiles), uiState)
            assertEquals(1, notices.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun batchCoordinatorInterruptAndSessionSwitchPreserveEnqueuedTasks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var currentSession = "session-A"
            var isWorking = false
            var progress: String? = null
            var message: String? = null
            var interruptedFlag = false
            val enqueuedIds = mutableListOf<String>()
            val batchGuard = ResolveRequestGuard { scope }
            val batch = BatchExecutionCoordinator(
                batchGuard = batchGuard,
                onSetWorking = { isWorking = it },
                onSetProgress = { progress = it },
                onSetMessage = { message = it },
                onInterruptedFlagChanged = { interruptedFlag = it }
            )

            val item2Gate = CompletableDeferred<String>()
            val processedItems = mutableListOf<String>()
            batch.launchBatch(
                sessionTokenProvider = { currentSession },
                initialProgress = "1/3",
                interruptedMessage = { "已中断，保留 ${enqueuedIds.size} 个任务" },
                defaultErrorMessage = { "批量失败" }
            ) { _, isStillActive ->
                // 第 1 项已完成取链并入队
                processedItems += "item1"
                enqueuedIds += "dl-1"
                // 第 2 项在等待取链时被用户点击中断
                val link2 = item2Gate.await()
                if (!isStillActive()) return@launchBatch
                processedItems += "item2:$link2"
                enqueuedIds += "dl-2"
            }
            assertTrue(isWorking)
            assertEquals("1/3", progress)
            assertEquals(listOf("dl-1"), enqueuedIds)

            // 用户同会话内主动中断：已入队的 dl-1 保留，剩余取链中止，状态收尾
            batch.interruptCurrent()
            item2Gate.complete("https://cdn.example/2")
            assertEquals(listOf("dl-1"), enqueuedIds)
            assertEquals(listOf("item1"), processedItems)
            assertFalse(isWorking)
            assertNull(progress)
            assertFalse(interruptedFlag)
            assertEquals("已中断，保留 1 个任务", message)

            // 切换到新会话：作废旧批量请求但绝不撤回 dl-1，且旧批量后续不再写消息
            val sessionAItem2Gate = CompletableDeferred<String>()
            message = null
            batch.launchBatch(
                sessionTokenProvider = { currentSession },
                initialProgress = "0/2",
                interruptedMessage = { "不应覆盖新会话" },
                defaultErrorMessage = { "失败" }
            ) { _, isStillActive ->
                val url = sessionAItem2Gate.await()
                if (!isStillActive()) return@launchBatch
                enqueuedIds += "stale-$url"
            }
            currentSession = "session-B"
            batch.invalidateForSessionChange()
            sessionAItem2Gate.complete("late")

            assertEquals(listOf("dl-1"), enqueuedIds)
            assertFalse(isWorking)
            assertNull(progress)
            assertNull(message)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun shareResolveRepositorySubItemPwdOverloadsRouteCleanly() = runBlocking {
        val calls = mutableListOf<String>()
        val repo = object : ControllableShareRepo() {
            override suspend fun getShareDownloadLink(
                session: ShareSession,
                file: ShareFile,
                cookie: String
            ): Result<DownloadLink> {
                calls += "share:$cookie"
                return Result.success(DownloadLink(file.fid, file.fname, "https://example.test/share", file.fsize))
            }

            override suspend fun getGuestShareDownloadLink(
                session: ShareSession,
                file: ShareFile,
                subItemPwd: String?
            ): Result<DownloadLink> {
                calls += "guest:${subItemPwd.orEmpty()}"
                return Result.success(DownloadLink(file.fid, file.fname, "https://example.test/guest", file.fsize))
            }
        }
        val session = ShareSession("s1", "tok", "demo")
        val file = ShareFile("f1", "a.zip", 10L, false, "0", "")

        assertEquals("https://example.test/share", repo.getShareDownloadLink(session, file, "ck", subItemPwd = null).getOrThrow().downloadUrl)
        assertEquals("https://example.test/guest", repo.getShareDownloadLink(session, file, "ck", subItemPwd = "own9").getOrThrow().downloadUrl)
        assertEquals(listOf("share:ck", "guest:own9"), calls)
    }
}
