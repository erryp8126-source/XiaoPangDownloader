/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.network.video

import com.yunx.app.ui.screens.formatMediaQualitySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AcFunStreamSelectorTest {

    @Test
    fun selectsHighestPlayablePortraitStreamOnAc48981831SampleWithoutLoweringQuality() {
        // 真实样本 ac48981831 的 5 档竖屏流结构：旧实现固定取 index=3 误落到 540×960 且写死 720P
        val candidates = listOf(
            AcFunStreamCandidate(
                url = "https://tx-safety-video.acfun.cn/mediacloud/acfun/1080p_plus.m3u8",
                width = 1080,
                height = 1920,
                qualityType = "1080p+",
                qualityLabel = "1080P+",
                avgBitrate = 3876,
                frameRate = 28.0
            ),
            AcFunStreamCandidate(
                url = "https://tx-safety-video.acfun.cn/mediacloud/acfun/1080p.m3u8",
                width = 1080,
                height = 1920,
                qualityType = "1080p",
                qualityLabel = "1080P",
                avgBitrate = 2358,
                frameRate = 28.0
            ),
            AcFunStreamCandidate(
                url = "https://tx-safety-video.acfun.cn/mediacloud/acfun/720p.m3u8",
                width = 720,
                height = 1280,
                qualityType = "720p",
                qualityLabel = "720P",
                avgBitrate = 1263,
                frameRate = 28.0
            ),
            AcFunStreamCandidate(
                url = "https://tx-safety-video.acfun.cn/mediacloud/acfun/540p.m3u8",
                width = 540,
                height = 960,
                qualityType = "540p",
                qualityLabel = "540P",
                avgBitrate = 716,
                frameRate = 28.0
            ),
            AcFunStreamCandidate(
                url = "https://tx-safety-video.acfun.cn/mediacloud/acfun/360p.m3u8",
                width = 360,
                height = 640,
                qualityType = "360p",
                qualityLabel = "360P",
                avgBitrate = 399,
                frameRate = 28.0
            )
        )

        val picked = requireNotNull(AcFunStreamSelector.selectBest(candidates))
        assertEquals("https://tx-safety-video.acfun.cn/mediacloud/acfun/1080p_plus.m3u8", picked.url)
        assertEquals(1080, picked.width)
        assertEquals(1920, picked.height)
        assertEquals("1080P+", picked.qualityLabel)
        assertEquals("1080×1920 · 1080P+", formatMediaQualitySpec(picked.width, picked.height, picked.qualityLabel))
    }

    @Test
    fun fallsBackToNextHighestAvailableStreamAndBackupUrlWhenHigherTiersLackPlayableUrl() {
        val candidates = listOf(
            // 高清档无可用直链（未授权或空串）
            AcFunStreamCandidate(
                url = "",
                backupUrls = emptyList(),
                width = 1080,
                height = 1920,
                qualityType = "1080p",
                qualityLabel = "1080P"
            ),
            AcFunStreamCandidate(
                url = "   ",
                backupUrls = listOf(""),
                width = 720,
                height = 1280,
                qualityType = "720p",
                qualityLabel = "720P"
            ),
            // 仅 540×960 在 backupUrl 给出可用地址（且乱序排在 360P 后面也能选出更高清的 540×960）
            AcFunStreamCandidate(
                url = "https://cdn.acfun.cn/360p.m3u8",
                width = 360,
                height = 640,
                qualityType = "360p",
                qualityLabel = "360P",
                avgBitrate = 399
            ),
            AcFunStreamCandidate(
                url = "",
                backupUrls = listOf("https://backup.acfun.cn/540p.m3u8"),
                width = 540,
                height = 960,
                qualityType = "540p",
                qualityLabel = "540P",
                avgBitrate = 716
            )
        )

        val picked = requireNotNull(AcFunStreamSelector.selectBest(candidates))
        assertEquals("https://backup.acfun.cn/540p.m3u8", picked.url)
        assertEquals(540, picked.width)
        assertEquals(960, picked.height)
        assertEquals("540P", picked.qualityLabel)
        assertEquals("540×960 · 540P", formatMediaQualitySpec(picked.width, picked.height, picked.qualityLabel))
    }

    @Test
    fun handlesMissingDimensionMetadataAndRejectsUntrustworthyPortraitLabels() {
        // 缺少宽高元数据时按 qualityLabel / qualityType 选最高档并规范展示，不出现 0×0，也不写死 720P
        val missingDimensions = listOf(
            AcFunStreamCandidate(url = "https://cdn.acfun.cn/low.m3u8", qualityType = "360p"),
            AcFunStreamCandidate(url = "https://cdn.acfun.cn/mid.m3u8", qualityType = "540p")
        )
        val pickedNoDim = requireNotNull(AcFunStreamSelector.selectBest(missingDimensions))
        assertEquals("https://cdn.acfun.cn/mid.m3u8", pickedNoDim.url)
        assertEquals(0, pickedNoDim.width)
        assertEquals(0, pickedNoDim.height)
        assertEquals("540P", pickedNoDim.qualityLabel)
        assertEquals("540P", formatMediaQualitySpec(pickedNoDim.width, pickedNoDim.height, pickedNoDim.qualityLabel))

        // 元数据全缺（既无宽高也无标签）：选首条可用流，展示留空而不伪造 720P
        val bare = requireNotNull(
            AcFunStreamSelector.selectBest(listOf(AcFunStreamCandidate(url = "https://cdn.acfun.cn/raw.m3u8")))
        )
        assertEquals("", bare.qualityLabel)
        assertEquals("", formatMediaQualitySpec(bare.width, bare.height, bare.qualityLabel))

        // 竖屏 540×960 若携带失真的 "720P" 或把高度误标成 "960P"，以真实短边校验后只展示可信尺寸 540×960
        val mismatchedLabel = requireNotNull(
            AcFunStreamSelector.selectBest(
                listOf(
                    AcFunStreamCandidate(
                        url = "https://cdn.acfun.cn/540x960.m3u8",
                        width = 540,
                        height = 960,
                        qualityLabel = "720P"
                    )
                )
            )
        )
        assertEquals("", mismatchedLabel.qualityLabel)
        assertEquals("540×960", formatMediaQualitySpec(540, 960, "720P"))
        assertEquals("540×960", formatMediaQualitySpec(540, 960, "960P"))

        assertNull(AcFunStreamSelector.selectBest(emptyList()))
    }
}
