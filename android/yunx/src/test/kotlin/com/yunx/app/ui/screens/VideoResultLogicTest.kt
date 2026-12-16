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

import com.yunx.app.data.network.video.VideoMedia
import com.yunx.app.data.network.video.VideoMediaKind
import com.yunx.app.i18n.support.StudioStringResources
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoResultLogicTest {
    @Test
    fun batchWithMiddleFailureOnlyRetriesMissingMedia() {
        val keys = listOf("first", "middle", "last")
        val started = VideoResultDownloadState().onBatchDownloadAllClick(keys)
        val done = started.state.completeBatch(keys, setOf("first", "last"), all = true)
        assertNull(done.batchAddedCount)
        assertTrue(done.inFlightKeys.isEmpty())
        assertEquals(setOf("first", "last"), done.queuedKeys)
        assertEquals(listOf("middle"), done.onBatchDownloadAllClick(keys).keysToEnqueue)
        assertEquals(listOf("middle"), done.filterUnqueuedKeys(keys))
    }

    @Test
    fun unsuccessfulSelectionCanRetryAll() {
        val keys = listOf("first", "last")
        val state = VideoResultDownloadState(inFlightKeys = keys.toSet())
        val done = state.completeBatch(keys, emptySet(), all = false)
        assertEquals(keys, done.filterUnqueuedKeys(keys))
        assertTrue(done.queuedKeys.isEmpty())
    }


    // ------------------------------------------------------------------ 1. 是否显示正文块

    @Test
    fun shouldShowBodyText_hidesWhenIdenticalAfterTrimmingWhitespace() {
        assertFalse(shouldShowBodyText("夏日海边日落", "夏日海边日落"))
        assertFalse(shouldShowBodyText("  夏日海边日落  ", "\n夏日海边日落\t "))
        assertFalse(shouldShowBodyText("标题", "   "))
    }

    @Test
    fun shouldShowBodyText_hidesWhenBodyIsTruncatedPrefixOfTitle() {
        val fullTitle = "2026川西自驾五天四晚完整机位与住宿分享"
        assertFalse(shouldShowBodyText(fullTitle, "2026川西自驾五天四晚"))
        assertFalse(shouldShowBodyText(fullTitle, "2026川西自驾五天四晚..."))
        assertFalse(shouldShowBodyText(fullTitle, "2026川西自驾五天四晚…"))
        assertFalse(shouldShowBodyText("夏日海边日落...", "夏日海边日落"))
    }

    @Test
    fun shouldShowBodyText_showsWhenBodyDiffersOrHasMoreContent() {
        assertTrue(
            shouldShowBodyText(
                title = "川西自驾攻略",
                text = "第一天成都出发走康定，第二天新都桥看日照金山，记得提前准备氧气瓶。"
            )
        )
        assertTrue(
            shouldShowBodyText(
                title = "川西自驾攻略...",
                text = "川西自驾攻略完整版：第一天成都出发走康定，第二天新都桥看日照金山。"
            )
        )
        assertTrue(
            shouldShowBodyText(
                title = "",
                text = "纯正文微博内容，没有独立标题"
            )
        )
    }

    // ------------------------------------------------------------------ 2. 单张图与多张图布局判断（含 1 与 2 边界）

    @Test
    fun resolveImageNoteLayout_distinguishesZeroOneTwoAndMixedMedia() {
        assertEquals(ImageNoteLayout.NONE, resolveImageNoteLayout(emptyList()))
        assertEquals(
            ImageNoteLayout.NONE,
            resolveImageNoteLayout(listOf(VideoMedia(url = "   ", kind = VideoMediaKind.IMAGE)))
        )

        // 边界 1：只有 1 张有效图 -> 单张大卡片
        val oneImage = listOf(
            VideoMedia(url = "https://img.example.com/1.jpg", kind = VideoMediaKind.IMAGE)
        )
        assertEquals(ImageNoteLayout.SINGLE_CARD, resolveImageNoteLayout(oneImage))

        // 边界 2：2 张有效图 -> 网格布局
        val twoImages = listOf(
            VideoMedia(url = "https://img.example.com/1.jpg", kind = VideoMediaKind.IMAGE),
            VideoMedia(url = "https://img.example.com/2.jpg", kind = VideoMediaKind.IMAGE)
        )
        assertEquals(ImageNoteLayout.GRID, resolveImageNoteLayout(twoImages))

        // 含视频的结果不走纯图片布局
        val mixed = listOf(
            VideoMedia(url = "https://vid.example.com/1.mp4", kind = VideoMediaKind.VIDEO),
            VideoMedia(url = "https://img.example.com/1.jpg", kind = VideoMediaKind.IMAGE)
        )
        assertEquals(ImageNoteLayout.NONE, resolveImageNoteLayout(mixed))
    }

    @Test
    fun isMotionPhoto_detectsNonBlankMotionUrlOnlyOnImages() {
        assertTrue(
            isMotionPhoto(
                VideoMedia(
                    url = "https://img.example.com/live.jpg",
                    kind = VideoMediaKind.IMAGE,
                    motionUrl = "https://vid.example.com/live.mp4"
                )
            )
        )
        assertFalse(
            isMotionPhoto(
                VideoMedia(
                    url = "https://img.example.com/static.jpg",
                    kind = VideoMediaKind.IMAGE,
                    motionUrl = "   "
                )
            )
        )
        assertFalse(
            isMotionPhoto(
                VideoMedia(
                    url = "https://vid.example.com/1.mp4",
                    kind = VideoMediaKind.VIDEO,
                    motionUrl = "https://vid.example.com/extra.mp4"
                )
            )
        )
    }

    // ------------------------------------------------------------------ 3. 下载状态流转（空闲、已加入、重复点击忽略）

    @Test
    fun downloadState_transitionsFromIdleToQueuedAndIgnoresDuplicateClicks() {
        val key = "https://img.example.com/1.jpg"
        val initial = VideoResultDownloadState()
        assertEquals(MediaDownloadState.IDLE, initial.statusOf(key))

        // 第一次点击：允许入队，确认后变为 QUEUED
        val firstClick = initial.onSingleClick(key)
        assertTrue(firstClick.shouldEnqueue)
        // 入队飞行中再次连点：忽略重复点击
        val rapidSecondClick = firstClick.state.onSingleClick(key)
        assertFalse(rapidSecondClick.shouldEnqueue)

        val queuedState = firstClick.state.confirmSingleQueued(key)
        assertEquals(MediaDownloadState.QUEUED, queuedState.statusOf(key))
        assertTrue(queuedState.isQueued(key))

        // 已加入后再次点击：忽略重复点击，状态保持不变
        val duplicateAfterQueued = queuedState.onSingleClick(key)
        assertFalse(duplicateAfterQueued.shouldEnqueue)
        assertEquals(queuedState, duplicateAfterQueued.state)
    }

    @Test
    fun downloadState_batchDownloadSkipsAlreadyQueuedAndRecordsBatchCount() {
        val k1 = "https://img.example.com/1.jpg"
        val k2 = "https://img.example.com/2.jpg"
        val k3 = "https://img.example.com/3.jpg"

        // 先单独下载了第 1 张
        val afterFirst = VideoResultDownloadState().clickAndMarkQueued(k1).state
        assertNull(afterFirst.batchAddedCount)

        // 再点「全部下载」：只对未下载的 k2、k3 发起入队，k1 不重复入队
        val batchStart = afterFirst.onBatchDownloadAllClick(listOf(k1, k2, k3))
        assertEquals(listOf(k2, k3), batchStart.keysToEnqueue)

        val afterBatch = batchStart.state.completeBatch(batchStart.keysToEnqueue, setOf(k2, k3), all = true)
        assertEquals(2, afterBatch.batchAddedCount)
        assertTrue(afterBatch.isQueued(k1))
        assertTrue(afterBatch.isQueued(k2))
        assertTrue(afterBatch.isQueued(k3))

        // 变成「已加入 N 项 · 查看」后，再次触发全部下载不会重复入队
        val repeatBatch = afterBatch.onBatchDownloadAllClick(listOf(k1, k2, k3))
        assertTrue(repeatBatch.keysToEnqueue.isEmpty())
    }

    // ------------------------------------------------------------------ 4. 云析五语言 strings_sheets.xml 键与占位符对齐校验

    @Test
    fun stringsSheets_matchesKeysAcrossAllFiveYunxLocales() {
        val resRoot = File("src/main/res")
        for (xmlName in listOf("strings_sheets.xml", "strings_resolve.xml", "strings_err_api2.xml")) {
            val defaults = readAllStringsInFile(File(resRoot, "values/$xmlName"))
            assertTrue(defaults.isNotEmpty())
            for (localeDir in listOf("values-en", "values-b+zh+Hant", "values-ja", "values-fr")) {
                val translations = readAllStringsInFile(File(resRoot, "$localeDir/$xmlName"))
                val problems = StudioStringResources.compare("$localeDir/$xmlName", defaults, translations)
                assertTrue(problems.joinToString("\n"), problems.isEmpty())
            }
        }
    }

    @Test
    fun formatMediaQualitySpec_validatesPortraitUltrawideAndMissingDimensions() {
        // 竖屏真实尺寸 + 一致标签
        assertEquals("540×960 · 540P", formatMediaQualitySpec(540, 960, "540P"))
        assertEquals("1080×1920 · 1080P+", formatMediaQualitySpec(1080, 1920, "1080P+"))
        // 竖屏真实尺寸 + 失真标签（写死 720P 或按高度错算 960P）-> 仅展示可信尺寸
        assertEquals("540×960", formatMediaQualitySpec(540, 960, "720P"))
        assertEquals("540×960", formatMediaQualitySpec(540, 960, "960P"))
        // 21:9 电影宽银幕横屏 1920×800 标 1080P 合法
        assertEquals("1920×800 · 1080P", formatMediaQualitySpec(1920, 800, "1080P"))
        // 缺少尺寸元数据时保持既有标签或留空
        assertEquals("720P", formatMediaQualitySpec(0, 0, "720P"))
        assertEquals("原图", formatMediaQualitySpec(0, 0, "原图"))
        assertEquals("", formatMediaQualitySpec(0, 0, "  "))
    }

    private fun readAllStringsInFile(file: File): Map<String, String> {
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder().parse(file)
        val nodes = doc.documentElement.childNodes
        return buildMap {
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? org.w3c.dom.Element ?: continue
                if (el.tagName != "string" || el.getAttribute("translatable") == "false") continue
                val key = el.getAttribute("name")
                check(put(key, el.textContent) == null) { "Duplicate $key in ${file.path}" }
            }
        }
    }
}
