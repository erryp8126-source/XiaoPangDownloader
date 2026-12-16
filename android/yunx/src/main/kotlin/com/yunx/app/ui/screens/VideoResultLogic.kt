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
import com.yunx.app.data.network.video.VideoMedia
import com.yunx.app.data.network.video.VideoMediaKind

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
    val batchInFlight: Boolean = false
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

    /** 按实际入队的媒体更新标记。部分失败时保留补下入口。 */
    fun completeBatch(attemptedKeys: List<String>, succeededKeys: Set<String>, all: Boolean): VideoResultDownloadState {
        val attempted = attemptedKeys.toSet()
        val accepted = succeededKeys.intersect(attempted)
        val complete = all && accepted.isNotEmpty() && accepted == attempted
        return copy(
            queuedKeys = queuedKeys + accepted,
            inFlightKeys = inFlightKeys - attempted,
            batchInFlight = if (all) false else batchInFlight,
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

/** 是否为动态照片（Live Photo / Motion Photo，`motionUrl` 非空白） */
fun isMotionPhoto(media: VideoMedia): Boolean =
    media.kind == VideoMediaKind.IMAGE && media.motionUrl.isNotBlank()

/** 视频或图片媒体自身下载状态的唯一键 */
fun mediaDownloadKey(media: VideoMedia): String = media.url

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
