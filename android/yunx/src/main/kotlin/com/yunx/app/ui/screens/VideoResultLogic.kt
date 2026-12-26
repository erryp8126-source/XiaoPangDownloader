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

package com.yunx.app.ui.screens

import com.yunx.app.data.network.video.AcFunStreamSelector
import com.yunx.app.data.network.video.AudioMediaGuard
import com.yunx.app.data.network.video.VideoMedia
import com.yunx.app.data.network.video.VideoMediaKind
import java.util.Locale

/** 图集或混合内容结果页的三选一保存方式（静图 | 实况 | 视频）。 */
enum class MediaSaveMode {
    STATIC,
    LIVE_PHOTO,
    VIDEO
}

/** 三种保存方式的可用性；不可用项在 UI 中必须置灰而非隐藏。 */
data class SaveModeAvailability(
    val canSaveStatic: Boolean,
    val canSaveLivePhoto: Boolean,
    val canSaveVideo: Boolean
) {
    fun isEnabled(mode: MediaSaveMode): Boolean = when (mode) {
        MediaSaveMode.STATIC -> canSaveStatic
        MediaSaveMode.LIVE_PHOTO -> canSaveLivePhoto
        MediaSaveMode.VIDEO -> canSaveVideo
    }
}

/**
 * 图片类解析结果的展示布局模式：
 * - [SINGLE_CARD]：仅 1 张有效图片，用单张大卡片 + 主下载按钮展示（不用网格、不显示 1/1 角标、不显示底部全部下载）。
 * - [GRID]：≥ 2 张有效图片，用两列网格 + 分页 + 多选 + 底部全部下载展示。
 * - [NONE]：含视频/音频，或没有有效图片，走媒体列表布局。
 */
enum class ImageNoteLayout {
    NONE,
    SINGLE_CARD,
    GRID
}

/** 单项媒体的页面内下载按钮状态 */
enum class MediaDownloadState {
    IDLE,
    QUEUED
}

/** 单次点击下载的状态流转结果 */
data class SingleDownloadTransition(
    val state: VideoResultDownloadState,
    val shouldEnqueue: Boolean
)

/** 底部「全部下载」点击的状态流转结果 */
data class BatchDownloadTransition(
    val state: VideoResultDownloadState,
    val keysToEnqueue: List<String>
)

/**
 * 解析结果页内的下载状态机（纯不可变数据，方便单测与重组）：
 * - [queuedKeys]：已成功加入下载队列的条目键集合（对应界面上的 ✓，重复点击不再入队）。
 * - [inFlightKeys]：正在异步入队中的条目键集合（防止极快连点重复入队；入队失败时回滚回空闲）。
 * - [batchAddedCount]：底部「全部下载」入队完成后的项数；非 null 时底部按钮切换为「已加入 N 项 · 查看」。
 * - [batchInFlight]：「全部下载」正在入队中。
 */
data class VideoResultDownloadState(
    val queuedKeys: Set<String> = emptySet(),
    val inFlightKeys: Set<String> = emptySet(),
    val batchAddedCount: Int? = null,
    val batchInFlight: Boolean = false,
    val batchGeneration: Long = 0L
) {
    fun statusOf(key: String): MediaDownloadState =
        if (key in queuedKeys) MediaDownloadState.QUEUED else MediaDownloadState.IDLE

    fun isQueued(key: String): Boolean = key in queuedKeys

    /**
     * 处理单项下载点击（空闲 → 入队中 / 已加入；已加入或入队中 → 忽略重复点击）。
     * 若调用方是同步标记（如纯函数流转），可直接配合 [confirmSingleQueued] 完成入队确认。
     */
    fun onSingleClick(key: String): SingleDownloadTransition {
        if (key.isBlank() || key in queuedKeys || key in inFlightKeys) {
            return SingleDownloadTransition(state = this, shouldEnqueue = false)
        }
        return SingleDownloadTransition(
            state = copy(inFlightKeys = inFlightKeys + key),
            shouldEnqueue = true
        )
    }

    /** 单项入队成功：进入 [MediaDownloadState.QUEUED]，后续重复点击会被忽略 */
    fun confirmSingleQueued(key: String): VideoResultDownloadState {
        if (key.isBlank()) return this
        return copy(
            queuedKeys = queuedKeys + key,
            inFlightKeys = inFlightKeys - key
        )
    }

    /** 单项入队失败：释放 in-flight 标记，恢复为 [MediaDownloadState.IDLE] 以便重试 */
    fun rollbackSingleFailed(key: String): VideoResultDownloadState =
        copy(inFlightKeys = inFlightKeys - key)

    /**
     * 同步一步式状态流转辅助（空闲 → 已加入；已加入再点 → 忽略且保持原状态）。
     */
    fun clickAndMarkQueued(key: String): SingleDownloadTransition {
        val started = onSingleClick(key)
        if (!started.shouldEnqueue) return started
        return SingleDownloadTransition(
            state = started.state.confirmSingleQueued(key),
            shouldEnqueue = true
        )
    }

    /**
     * 处理底部「全部下载」点击：
     * - 过滤掉已在 [queuedKeys] 或 [inFlightKeys] 中的条目，避免已单独点过下载的格子被重复入队。
     * - 若所有条目此前都已逐个入队，则无需再次入队，直接把底部栏切换为「已加入 N 项 · 查看」。
     */
    fun onBatchDownloadAllClick(allKeys: List<String>): BatchDownloadTransition {
        val distinctKeys = allKeys.filter { it.isNotBlank() }.distinct()
        if (distinctKeys.isEmpty() || distinctKeys.any { it in inFlightKeys } || batchInFlight || batchAddedCount != null) {
            return BatchDownloadTransition(state = this, keysToEnqueue = emptyList())
        }
        val pending = distinctKeys.filter { it !in queuedKeys && it !in inFlightKeys }
        if (pending.isEmpty()) {
            val alreadyQueuedCount = distinctKeys.count { it in queuedKeys }
            return BatchDownloadTransition(
                state = if (alreadyQueuedCount > 0) copy(batchAddedCount = alreadyQueuedCount) else this,
                keysToEnqueue = emptyList()
            )
        }
        return BatchDownloadTransition(
            state = copy(
                inFlightKeys = inFlightKeys + pending,
                batchInFlight = true
            ),
            keysToEnqueue = pending
        )
    }

    /** 切换保存方式时递增代际并清空旧模式的批量完成态，避免旧批次完成回写污染新模式 */
    fun onSaveModeChanged(): VideoResultDownloadState = copy(
        batchAddedCount = null,
        batchInFlight = false,
        batchGeneration = batchGeneration + 1L
    )

    /** 按实际入队的媒体更新标记。部分失败时保留补下入口；代际过期时不回写新模式的 batchAddedCount。 */
    fun completeBatch(
        attemptedKeys: List<String>,
        succeededKeys: Set<String>,
        all: Boolean,
        expectedGeneration: Long? = null
    ): VideoResultDownloadState {
        val attempted = attemptedKeys.toSet()
        val accepted = succeededKeys.intersect(attempted)
        val sameGeneration = expectedGeneration == null || expectedGeneration == batchGeneration
        val complete = sameGeneration && all && accepted.isNotEmpty() && accepted == attempted
        return copy(
            queuedKeys = queuedKeys + accepted,
            inFlightKeys = inFlightKeys - attempted,
            batchInFlight = if (all && sameGeneration) false else batchInFlight,
            batchAddedCount = if (complete) accepted.size else batchAddedCount
        )
    }

    /** 多选「下载所选」：过滤掉已加入队列的条目，只入队未下载项 */
    fun filterUnqueuedKeys(selectedKeys: List<String>): List<String> =
        selectedKeys.filter { it.isNotBlank() && it !in queuedKeys && it !in inFlightKeys }.distinct()


}

/**
 * 判断是否需要展示正文文案块：
 * - 正文去掉首尾空白后为空 → 不显示；
 * - 正文与标题去掉首尾空白后相同 → 不显示；
 * - 正文只是标题被截断的前缀（含末尾带 `...` 或 `…` 的截断形式） → 不显示；
 * - 其余与标题不同的正文 → 显示（折叠为 3 行，可展开）。
 */
fun shouldShowBodyText(title: String, text: String): Boolean {
    val cleanText = text.trim()
    if (cleanText.isEmpty()) return false

    val cleanTitle = title.trim()
    if (cleanTitle.isEmpty()) return true
    if (cleanText == cleanTitle) return false

    val strippedText = stripTrailingEllipsis(cleanText)
    if (strippedText.isEmpty()) return false

    val strippedTitle = stripTrailingEllipsis(cleanTitle)
    if (strippedText == strippedTitle) return false

    if (cleanTitle.startsWith(strippedText) || strippedTitle.startsWith(strippedText)) {
        return false
    }

    return true
}

/**
 * 判断图片笔记应采用单张大卡片（1 张）还是网格（≥ 2 张）；若含非图片媒体或无有效图片则返回 [ImageNoteLayout.NONE]。
 */
fun resolveImageNoteLayout(medias: List<VideoMedia>): ImageNoteLayout {
    if (medias.any { it.kind != VideoMediaKind.IMAGE }) return ImageNoteLayout.NONE
    val validImageCount = medias.count { it.kind == VideoMediaKind.IMAGE && it.url.isNotBlank() }
    return when {
        validImageCount <= 0 -> ImageNoteLayout.NONE
        validImageCount == 1 -> ImageNoteLayout.SINGLE_CARD
        else -> ImageNoteLayout.GRID
    }
}

/** 是否为动态照片（Live Photo / Motion Photo，`motionUrl` 非空白且非音频链接） */
fun isMotionPhoto(media: VideoMedia): Boolean =
    media.kind == VideoMediaKind.IMAGE &&
        media.url.isNotBlank() &&
        media.motionUrl.isNotBlank() &&
        !AudioMediaGuard.isAudioExtension(media.motionUrl)

/** 图集或混合内容结果页是否展示「静图 | 实况 | 视频」三选一保存方式 */
fun shouldShowSaveModeSelector(medias: List<VideoMedia>): Boolean =
    medias.any { it.kind == VideoMediaKind.IMAGE && it.url.isNotBlank() }

/** 计算三种保存方式的可用性（音频 URL 绝不算视频素材） */
fun computeSaveModeAvailability(medias: List<VideoMedia>): SaveModeAvailability = SaveModeAvailability(
    canSaveStatic = medias.any { it.kind == VideoMediaKind.IMAGE && it.url.isNotBlank() },
    canSaveLivePhoto = medias.any { isMotionPhoto(it) },
    canSaveVideo = medias.any {
        it.kind == VideoMediaKind.VIDEO &&
            it.url.isNotBlank() &&
            !AudioMediaGuard.isAudioExtension(it.url)
    }
)

/**
 * 默认保存方式：
 * - 存在实况（动态照片）素材 → 默认「实况」；
 * - 否则存在静图素材 → 默认「静图」；
 * - 否则回退「视频」。
 */
fun defaultSaveMode(availability: SaveModeAvailability): MediaSaveMode = when {
    availability.canSaveLivePhoto -> MediaSaveMode.LIVE_PHOTO
    availability.canSaveStatic -> MediaSaveMode.STATIC
    else -> MediaSaveMode.VIDEO
}

/**
 * 按当前选中的保存方式把单条媒体转换为实际入队目标：
 * - [MediaSaveMode.STATIC]：若是动态照片，剥离 `motionUrl` 并按原图 URL 恢复静态扩展名（仅保存静图）；
 * - [MediaSaveMode.LIVE_PHOTO]：保留 `motionUrl` 走动态照片合成，普通静图保持静图；
 * - [MediaSaveMode.VIDEO]：视频条目原样保留。
 */
fun applySaveModeToMedia(media: VideoMedia, mode: MediaSaveMode): VideoMedia = when (mode) {
    MediaSaveMode.STATIC -> {
        if (media.kind == VideoMediaKind.IMAGE && media.motionUrl.isNotBlank()) {
            media.copy(
                motionUrl = "",
                quality = "",
                fileName = restoreStaticImageFileName(media.fileName, media.url)
            )
        } else {
            media
        }
    }
    MediaSaveMode.LIVE_PHOTO, MediaSaveMode.VIDEO -> media
}

/**
 * 当前保存方式是否允许下载该媒体项：
 * - 未展示三选一选择器（如纯视频结果）时全部放行；
 * - 独立音频项（[VideoMediaKind.AUDIO]）不受静图/实况/视频模式限制；
 * - [MediaSaveMode.STATIC] / [MediaSaveMode.LIVE_PHOTO] 仅允许图片项（不允许单下视频项）；
 * - [MediaSaveMode.VIDEO] 仅允许非音频视频项（不允许单下图片项）。
 */
fun isMediaAllowedInSaveMode(
    media: VideoMedia,
    mode: MediaSaveMode,
    showSaveModeSelector: Boolean = true
): Boolean {
    if (!showSaveModeSelector) return true
    return when (media.kind) {
        VideoMediaKind.AUDIO -> media.url.isNotBlank()
        VideoMediaKind.IMAGE -> (mode == MediaSaveMode.STATIC || mode == MediaSaveMode.LIVE_PHOTO) &&
            media.url.isNotBlank()
        VideoMediaKind.VIDEO -> mode == MediaSaveMode.VIDEO &&
            media.url.isNotBlank() &&
            !AudioMediaGuard.isAudioExtension(media.url)
    }
}

/** 预览页内下载按钮是否可用（与卡片主下载遵循同一保存方式约束，但预览查看本身始终放行） */
fun canDownloadInPreview(
    media: VideoMedia,
    mode: MediaSaveMode,
    showSaveModeSelector: Boolean = true
): Boolean = isMediaAllowedInSaveMode(media, mode, showSaveModeSelector)

/** 按当前保存方式过滤多选或批量待下载媒体列表 */
fun filterAllowedMediasForSaveMode(
    medias: List<VideoMedia>,
    mode: MediaSaveMode,
    showSaveModeSelector: Boolean = true
): List<VideoMedia> = medias.filter { isMediaAllowedInSaveMode(it, mode, showSaveModeSelector) }

/** 按当前选中的保存方式筛选「全部下载」对应的原始媒体条目（保留原始 `motionUrl` 以便计算模式区分的状态键） */
fun selectRawBatchMediasForSaveMode(medias: List<VideoMedia>, mode: MediaSaveMode): List<VideoMedia> = when (mode) {
    MediaSaveMode.STATIC, MediaSaveMode.LIVE_PHOTO -> medias
        .filter { it.kind == VideoMediaKind.IMAGE && it.url.isNotBlank() }
    MediaSaveMode.VIDEO -> medias
        .filter {
            it.kind == VideoMediaKind.VIDEO &&
                it.url.isNotBlank() &&
                !AudioMediaGuard.isAudioExtension(it.url)
        }
}

/** 按当前选中的保存方式计算「全部下载」的实际目标列表 */
fun resolveBatchMediasForSaveMode(medias: List<VideoMedia>, mode: MediaSaveMode): List<VideoMedia> =
    selectRawBatchMediasForSaveMode(medias, mode).map { applySaveModeToMedia(it, mode) }

/** 视频或图片媒体自身下载状态的唯一键（保持单参重载兼容既有调用与单测） */
fun mediaDownloadKey(media: VideoMedia): String = media.url

/** 按保存方式区分动态照片「静图 vs 实况」的下载状态键，避免下载实况后切换静图被误判已下载 */
fun mediaDownloadKey(media: VideoMedia, mode: MediaSaveMode): String =
    if (mode == MediaSaveMode.STATIC && isMotionPhoto(media)) "static:${media.url}" else media.url

/** 背景音乐卡片的独立下载状态键 */
fun backgroundMusicDownloadKey(url: String): String = "bgm:$url"

/** 格式化背景音乐时长（秒 → `mm:ss`；<=0 返回空串） */
fun formatMusicDuration(durationSeconds: Int): String {
    if (durationSeconds <= 0) return ""
    val mins = durationSeconds / 60
    val secs = durationSeconds % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun restoreStaticImageFileName(fileName: String, url: String): String {
    if (fileName.isBlank()) return ""
    val targetExt = when {
        url.contains(".webp", ignoreCase = true) -> ".webp"
        url.contains(".png", ignoreCase = true) -> ".png"
        url.contains(".jpeg", ignoreCase = true) || url.contains(".jpg", ignoreCase = true) -> ".jpg"
        else -> return fileName
    }
    val dot = fileName.lastIndexOf('.')
    val stem = if (dot > 0) fileName.substring(0, dot) else fileName
    return "$stem$targetExt"
}

/** 视频「仅音频」次要按钮的独立下载状态键（与视频本体互不阻塞，但自身防重复入队） */
fun audioDownloadKey(media: VideoMedia): String =
    "audio:${media.audioUrl.ifBlank { media.url }}"

/**
 * 生成可信的媒体清晰度/尺寸规格文案：
 * - 当所选流具备有效像素尺寸（`width > 0 && height > 0`）时，始终展示真实尺寸 `width×height`；
 *   若同时带有与真实短边/长边一致的清晰度标签（如竖屏 `1080×1920` 配 `1080P+`），则并列展示；
 *   若标签与真实宽高矛盾（如竖屏 `540×960` 被错标 `720P` 或 `960P`），则丢弃失真标签，仅保留可信尺寸。
 * - 当解析源未提供像素尺寸时，原样回退到非空标签；两者均缺时返回空串，绝不写死。
 */
fun formatMediaQualitySpec(width: Int, height: Int, quality: String): String {
    val cleanQuality = quality.trim()
    if (width > 0 && height > 0) {
        val dimText = "${width}×${height}"
        if (cleanQuality.isEmpty() || cleanQuality == dimText) return dimText
        return if (AcFunStreamSelector.isLabelConsistentWithDimensions(cleanQuality, width, height)) {
            "$dimText · $cleanQuality"
        } else {
            dimText
        }
    }
    return cleanQuality
}

private fun stripTrailingEllipsis(value: String): String {
    var current = value.trimEnd()
    while (current.endsWith("...") || current.endsWith("…")) {
        current = when {
            current.endsWith("...") -> current.removeSuffix("...").trimEnd()
            current.endsWith("…") -> current.removeSuffix("…").trimEnd()
            else -> current
        }
    }
    return current
}
