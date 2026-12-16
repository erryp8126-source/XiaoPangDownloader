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

package com.yunx.app.ui.viewmodel

import com.yunx.app.data.network.GitHubLinkParser
import com.yunx.app.data.network.GitHubLinkType
import com.yunx.app.data.network.ShareLinkParser
import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.model.ShareFile
import com.yunx.app.data.network.model.ShareSession
import com.yunx.app.data.network.video.DetectedVideoLink
import com.yunx.app.data.network.video.VideoLinkParser
import com.yunx.app.data.network.video.VideoParseException
import com.yunx.app.data.network.video.VideoParseResult
import com.yunx.app.data.repository.ShareResolveRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 单调递增的解析请求守卫：
 * 1. 每次新请求或返回输入页时递增 [activeToken] 并取消上一条在途 [Job]；
 * 2. 捕获异常时原样重抛 [CancellationException]，绝不把协程取消包装成错误态；
 * 3. `onError` 与 `onFinally` 显式携带 `isStillActive`，确保过期请求的成功、失败、取消与 `finally`
 *    均不会覆盖新请求的结果或提前结束新请求的加载态。
 */
internal class ResolveRequestGuard(
    private val scopeProvider: () -> CoroutineScope
) {
    var activeToken: Long = 0L
        private set

    private var activeJob: Job? = null

    val hasActiveJob: Boolean
        get() = activeJob?.isActive == true

    fun isActive(token: Long): Boolean = token == activeToken

    /** 作废当前在途请求（如返回输入页或切走解析上下文）。 */
    fun invalidate(): Long {
        val prev = activeJob
        activeJob = null
        val next = ++activeToken
        prev?.cancel()
        return next
    }

    /** 仅取消当前在途协程但保留 [activeToken]（用于同会话内的用户主动中断，由原请求的 `finally` 收尾）。 */
    fun cancelActiveKeepToken() {
        val prev = activeJob
        activeJob = null
        prev?.cancel()
    }

    /**
     * 启动受保护的单飞异步请求：
     * [onStart] 在协程启动前同步执行，避免出现一帧旧状态残留。
     */
    fun launchRequest(
        onStart: (token: Long) -> Unit = {},
        onError: (token: Long, Throwable) -> Unit = { _, _ -> },
        onFinally: (token: Long, isStillActive: Boolean) -> Unit = { _, _ -> },
        block: suspend (token: Long) -> Unit
    ): Long {
        val prev = activeJob
        activeJob = null
        val token = ++activeToken
        prev?.cancel()
        onStart(token)
        val job = scopeProvider().launch {
            var selfJob: Job? = null
            try {
                selfJob = coroutineContext[Job]
                block(token)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (isActive(token)) {
                    onError(token, t)
                }
            } finally {
                val stillActive = isActive(token)
                if (stillActive && (activeJob == null || activeJob === selfJob)) {
                    activeJob = null
                }
                onFinally(token, stillActive)
            }
        }
        if (isActive(token) && !job.isCompleted) {
            activeJob = job
        }
        return token
    }
}

/** 口令展开后的网盘输入（原样链接或展开后的真实分享链接 + 提取码 + 口令失败原因）。 */
internal data class ResolvedShareInput(
    val effectiveLink: String,
    val effectivePwd: String?,
    val commandError: String? = null
)

/** 网盘分享解析成功后的原子提交负载。 */
internal data class ResolvedSharePayload(
    val effectiveLink: String,
    val effectivePwd: String?,
    val platform: SharePlatform,
    val isGuest: Boolean,
    val session: ShareSession,
    val files: List<ShareFile>
)

/**
 * 统一解析调度器（供 [ResolveViewModel] 与单元测试共用同一套生产状态流转）：
 * - 先识别视频链接（若配置了 [parseVideo]），再识别 GitHub，最后走网盘/口令流程；
 * - 所有异步步骤返回后均强校验 [ResolveRequestGuard.isActive]，并剔除被 `runCatching` 吞进 `Result.failure`
 *   的 [CancellationException]，杜绝慢请求超时或晚到响应串页覆盖后续新解析。
 */
internal class ResolveExecutionDriver(
    val guard: ResolveRequestGuard,
    private val onUiState: (ResolveUiState) -> Unit,
    private val onPrepareNewRequest: () -> Unit = {},
    private val onNotice: (String) -> Unit = {},
    private val parseVideo: (suspend (DetectedVideoLink) -> VideoParseResult)? = null,
    private val parseGitHub: (String) -> GitHubLinkType? = { GitHubLinkParser.parse(it) },
    private val onStartGitHub: (GitHubLinkType) -> Unit = {},
    private val resolveShareCommand: suspend (rawLink: String, rawPwd: String?) -> ResolvedShareInput = { l, p ->
        ResolvedShareInput(l, p, null)
    },
    private val credentialFor: suspend (SharePlatform) -> String = { "" },
    private val repoFor: (SharePlatform) -> ShareResolveRepository,
    private val defaultDirFidFor: (SharePlatform) -> String = { "" },
    private val onCommitShareSuccess: (ResolvedSharePayload) -> Unit = {},
    private val formatVideoError: (Throwable) -> String,
    private val formatShareCreateError: (SharePlatform, Boolean, Throwable) -> String,
    private val formatListFilesError: (Throwable) -> String,
    private val unrecognizedLinkMessage: () -> String,
    private val onRequestFinally: (token: Long, isStillActive: Boolean) -> Unit = { _, _ -> }
) {
    /** 统一入口：先试视频，未命中或未注入视频解析器则回退到 GitHub / 网盘流程。 */
    fun startVideoOrShareResolve(text: String, pwd: String? = null) {
        val videoLink = VideoLinkParser.parse(text)
        val videoParser = parseVideo
        if (videoLink == null || videoParser == null) {
            startShareOrGitHubResolve(text, pwd)
            return
        }
        guard.launchRequest(
            onStart = {
                onPrepareNewRequest()
                onUiState(ResolveUiState.Loading)
            },
            onError = { _, err ->
                onUiState(ResolveUiState.Error(formatVideoError(err)))
            },
            onFinally = onRequestFinally
        ) { token ->
            val result = videoParser(videoLink)
            if (!guard.isActive(token)) return@launchRequest
            result.notice.takeIf { it.isNotBlank() }?.let(onNotice)
            onUiState(ResolveUiState.Video(result))
        }
    }

    /** 网盘 / GitHub / 口令入口（支持同一链接重复解析与失败重试）。 */
    fun startShareOrGitHubResolve(link: String, pwd: String? = null) {
        val github = parseGitHub(link)
        if (github != null) {
            onStartGitHub(github)
            return
        }
        guard.launchRequest(
            onStart = {
                onPrepareNewRequest()
                onUiState(ResolveUiState.Loading)
            },
            onError = { _, err ->
                onUiState(ResolveUiState.Error(err.message ?: unrecognizedLinkMessage()))
            },
            onFinally = onRequestFinally
        ) { token ->
            val resolvedInput = if (ShareLinkParser.parse(link) == null) {
                resolveShareCommand(link, pwd)
            } else {
                ResolvedShareInput(link, pwd, null)
            }
            if (!guard.isActive(token)) return@launchRequest

            val parsed = ShareLinkParser.parse(resolvedInput.effectiveLink)
            if (parsed == null) {
                onUiState(ResolveUiState.Error(resolvedInput.commandError ?: unrecognizedLinkMessage()))
                return@launchRequest
            }

            val credential = credentialFor(parsed.platform)
            if (!guard.isActive(token)) return@launchRequest
            val guest = credential.isBlank()
            val repo = repoFor(parsed.platform)

            val sessionResult = repo.createSession(
                resolvedInput.effectiveLink,
                resolvedInput.effectivePwd,
                credential
            )
            sessionResult.exceptionOrNull()?.let { err ->
                if (err is CancellationException) throw err
            }
            if (!guard.isActive(token)) return@launchRequest

            val session = sessionResult.getOrElse { err ->
                onUiState(ResolveUiState.Error(formatShareCreateError(parsed.platform, guest, err)))
                return@launchRequest
            }

            val rootDirFid = defaultDirFidFor(parsed.platform)
            val listResult = repo.listFiles(session, rootDirFid, credential)
            listResult.exceptionOrNull()?.let { err ->
                if (err is CancellationException) throw err
            }
            if (!guard.isActive(token)) return@launchRequest

            listResult
                .onSuccess { files ->
                    if (!guard.isActive(token)) return@onSuccess
                    onCommitShareSuccess(
                        ResolvedSharePayload(
                            effectiveLink = resolvedInput.effectiveLink,
                            effectivePwd = resolvedInput.effectivePwd,
                            platform = parsed.platform,
                            isGuest = guest,
                            session = session,
                            files = files
                        )
                    )
                    onUiState(ResolveUiState.Detail(session, files))
                }
                .onFailure { err ->
                    if (!guard.isActive(token)) return@onFailure
                    onUiState(ResolveUiState.Error(formatListFilesError(err)))
                }
        }
    }
}

/**
 * 外部分享 / 深链接待解析事件：附带单调递增 [version]，
 * 保证用户连续两次从系统分享送入**同一条链接**时，Compose `LaunchedEffect` 仍能每次触发重新解析。
 */
data class IncomingResolveRequest(
    val version: Long,
    val text: String
)

internal class IncomingLinkTracker {
    private var nextVersion: Long = 0L

    var pending: IncomingResolveRequest? = null
        private set

    fun submit(rawText: String?): IncomingResolveRequest? {
        val clean = rawText?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val req = IncomingResolveRequest(version = ++nextVersion, text = clean)
        pending = req
        return req
    }

    fun consume(version: Long) {
        if (pending?.version == version) {
            pending = null
        }
    }
}

/** 目录导航前状态快照（用于失败回滚）。 */
internal data class DirectoryNavSnapshot(
    val dirStack: List<String>,
    val pathNames: List<String>,
    val currentDirFid: String,
    val uiState: ResolveUiState
)

/**
 * 预览/取链守卫协调器（可供 [ResolveViewModel] 与单元测试共用）：
 * 统一用 [fetchGuard] 管理预览与下载取链，确保慢预览过期/取消/晚到 `finally` 不影响新取链加载态。
 */
internal class PreviewAndFetchCoordinator(
    private val fetchGuard: ResolveRequestGuard,
    private val onSetLoading: (Boolean) -> Unit,
    private val onSetError: (String?) -> Unit
) {
    fun <T> launchGuarded(
        sessionTokenProvider: () -> Any?,
        onSuccess: (token: Long, value: T) -> Unit,
        defaultErrorMessage: () -> String,
        action: suspend (token: Long) -> T
    ): Long {
        val expectedSession = sessionTokenProvider()
        return fetchGuard.launchRequest(
            onStart = {
                onSetError(null)
                onSetLoading(true)
            },
            onError = { _, err ->
                onSetError(err.message ?: defaultErrorMessage())
            },
            onFinally = { _, stillActive ->
                if (stillActive) onSetLoading(false)
            }
        ) { token ->
            val value = action(token)
            if (!fetchGuard.isActive(token) || sessionTokenProvider() !== expectedSession) {
                return@launchRequest
            }
            onSuccess(token, value)
        }
    }
}

/**
 * 目录导航与失败回滚协调器：
 * 在切换目录前保存快照，请求失败（且仍为当前活跃令牌）时恢复原目录栈、面包屑与页面状态，
 * 已过期或被取消的请求绝不回滚或污染新会话。
 */
internal class DirectoryNavigationCoordinator(
    private val resolveGuard: ResolveRequestGuard,
    private val captureSnapshot: () -> DirectoryNavSnapshot,
    private val applyNavigation: () -> Unit,
    private val restoreSnapshot: (DirectoryNavSnapshot) -> Unit,
    private val onUiState: (ResolveUiState) -> Unit,
    private val onNoticeError: (String) -> Unit,
    private val defaultErrorMessage: () -> String
) {
    fun navigate(
        sessionTokenProvider: () -> Any?,
        onBeforeNavigate: () -> Unit = {},
        block: suspend (token: Long, rollback: (String) -> Unit) -> Unit
    ): Long {
        onBeforeNavigate()
        val snapshot = captureSnapshot()
        val expectedSession = sessionTokenProvider()
        var rolledBack = false

        fun performRollback(token: Long, message: String) {
            if (rolledBack) return
            if (!resolveGuard.isActive(token)) return
            rolledBack = true
            restoreSnapshot(snapshot)
            if (snapshot.uiState is ResolveUiState.Detail) {
                onUiState(snapshot.uiState)
                onNoticeError(message)
            } else {
                onUiState(ResolveUiState.Error(message))
            }
        }

        return resolveGuard.launchRequest(
            onStart = {
                applyNavigation()
                onUiState(ResolveUiState.Loading)
            },
            onError = { token, err ->
                performRollback(token, err.message ?: defaultErrorMessage())
            }
        ) { token ->
            if (!resolveGuard.isActive(token) || sessionTokenProvider() !== expectedSession) {
                return@launchRequest
            }
            block(token) { errMsg ->
                performRollback(token, errMsg)
            }
        }
    }
}

/**
 * 批量下载/转存协调器：
 * - 统一管理请求令牌与取消，避免切页/新解析后旧批量任务覆盖新会话状态或意外触发跳页；
 * - 用户在当前会话主动点击「中断」([cancelKeepActiveToken]) 时，保留已在队列的有效任务并终止剩余取链；
 * - 切走或新解析时调用 [invalidateAll]，彻底隔离旧批量的结果与 `finally`。
 */
internal class BatchExecutionCoordinator(
    private val batchGuard: ResolveRequestGuard,
    private val onSetWorking: (Boolean) -> Unit,
    private val onSetProgress: (String?) -> Unit,
    private val onSetMessage: (String?) -> Unit,
    private val onInterruptedFlagChanged: (Boolean) -> Unit
) {
    private var interruptedByUser = false

    fun launchBatch(
        sessionTokenProvider: () -> Any?,
        initialProgress: String?,
        interruptedMessage: () -> String,
        defaultErrorMessage: () -> String,
        block: suspend (token: Long, isStillActiveAndSameSession: () -> Boolean) -> Unit
    ): Long {
        val expectedSession = sessionTokenProvider()
        interruptedByUser = false
        onInterruptedFlagChanged(false)
        return batchGuard.launchRequest(
            onStart = {
                onSetWorking(true)
                onSetProgress(initialProgress)
            },
            onError = { _, err ->
                onSetMessage(err.message ?: defaultErrorMessage())
            },
            onFinally = { _, stillActive ->
                if (stillActive) {
                    if (interruptedByUser) {
                        onSetMessage(interruptedMessage())
                    }
                    onSetWorking(false)
                    onSetProgress(null)
                    interruptedByUser = false
                    onInterruptedFlagChanged(false)
                }
            }
        ) { token ->
            block(token) {
                batchGuard.isActive(token) && sessionTokenProvider() === expectedSession
            }
        }
    }

    /** 同会话内中断剩余项：保留已入队有效任务，只停止未入队的在途请求。 */
    fun interruptCurrent(clearMessageIfAny: Boolean = false) {
        if (!batchGuard.hasActiveJob) {
            interruptedByUser = true
            onInterruptedFlagChanged(true)
            return
        }
        interruptedByUser = true
        onInterruptedFlagChanged(true)
        if (clearMessageIfAny) onSetMessage(null)
        batchGuard.cancelActiveKeepToken()
    }

    /** 切换会话或离开详情页时作废在途批量协程，确保不触碰新会话任何状态，也不撤回已入队任务。 */
    fun invalidateForSessionChange() {
        interruptedByUser = false
        onInterruptedFlagChanged(false)
        batchGuard.invalidate()
        onSetWorking(false)
        onSetProgress(null)
    }
}
