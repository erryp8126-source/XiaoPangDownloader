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

package com.yunx.app.data.network.video

import java.util.Locale
import kotlin.math.abs

/** AcFun 单条 representation 候选流元数据（纯 Kotlin，便于 JVM 单测完整验证选流与回退）。 */
data class AcFunStreamCandidate(
    val url: String,
    val backupUrls: List<String> = emptyList(),
    val width: Int = 0,
    val height: Int = 0,
    val qualityType: String = "",
    val qualityLabel: String = "",
    val avgBitrate: Int = 0,
    val frameRate: Double = 0.0
)

/** 最终选出的可播放 AcFun 流及经过尺寸交叉核验的可信清晰度标签。 */
data class SelectedAcFunStream(
    val url: String,
    val width: Int,
    val height: Int,
    val qualityLabel: String
)

/**
 * AcFun 选流与清晰度校验器：
 * 1. 只在拥有非空可播放 URL（`url` 或 `backupUrl`）的流中选择最高质量，不硬编码取下标 3，绝不主动降低下载画质；
 * 2. 竖屏视频以**短边**（辅以 16:9 长边折算以兼容 21:9 宽银幕）识别真实档位，避免将 `540×960` 误标为 `720P` 或 `960P`；
 * 3. 当服务端宽高缺失时，回退使用 `qualityLabel` / `qualityType`；当标签与真实宽高冲突时丢弃失真标签，仅展示可信像素尺寸。
 */
object AcFunStreamSelector {

    private val pTierRegex = Regex("""(\d{3,4})\s*p(\+)?""", RegexOption.IGNORE_CASE)
    private val kTierRegex = Regex("""\b([248])\s*k\b""", RegexOption.IGNORE_CASE)

    fun selectBest(candidates: List<AcFunStreamCandidate>): SelectedAcFunStream? {
        data class Ranked(
            val index: Int,
            val playableUrl: String,
            val candidate: AcFunStreamCandidate,
            val pixelArea: Long,
            val effectiveTier: Int,
            val isPlusTier: Int,
            val bitrate: Int,
            val fpsMillis: Long
        )

        val playable = candidates.mapIndexedNotNull { index, c ->
            val resolvedUrl = c.url.trim().ifBlank {
                c.backupUrls.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            }
            if (resolvedUrl.isEmpty()) return@mapIndexedNotNull null

            val validDims = c.width > 0 && c.height > 0
            val area = if (validDims) c.width.toLong() * c.height.toLong() else 0L
            val rawLabel = normalizeQualityLabel(c.qualityLabel, c.qualityType)
            val nominalTier = parseClaimedShortEdgeTier(rawLabel) ?: 0
            val tier = if (validDims) effectiveShortEdge(c.width, c.height) else nominalTier
            val plus = if (rawLabel.contains('+') || rawLabel.contains("60") || c.qualityType.contains('+')) 1 else 0
            Ranked(
                index = index,
                playableUrl = resolvedUrl,
                candidate = c,
                pixelArea = area,
                effectiveTier = tier,
                isPlusTier = plus,
                bitrate = c.avgBitrate,
                fpsMillis = (c.frameRate * 1000.0).toLong()
            )
        }
        if (playable.isEmpty()) return null

        val best = playable.maxWith(
            compareBy<Ranked> { it.pixelArea }
                .thenBy { it.effectiveTier }
                .thenBy { it.bitrate }
                .thenBy { it.isPlusTier }
                .thenBy { it.fpsMillis }
                .thenBy { -it.index }
        )

        val width = best.candidate.width.coerceAtLeast(0)
        val height = best.candidate.height.coerceAtLeast(0)
        val normalizedLabel = normalizeQualityLabel(best.candidate.qualityLabel, best.candidate.qualityType)
        val verifiedLabel = if (width > 0 && height > 0) {
            if (isLabelConsistentWithDimensions(normalizedLabel, width, height)) normalizedLabel else ""
        } else {
            normalizedLabel
        }
        return SelectedAcFunStream(
            url = best.playableUrl,
            width = width,
            height = height,
            qualityLabel = verifiedLabel
        )
    }

    /**
     * 计算流的等效 16:9 短边档位：
     * - 竖屏 `540×960`：short=540, long*9/16=540 → 540（不会误算成 960 或 720）；
     * - 竖屏 `1080×1920`：short=1080, long*9/16=1080 → 1080；
     * - 宽银幕 `1920×800`：short=800, long*9/16=1080 → 1080。
     */
    fun effectiveShortEdge(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        val shortEdge = minOf(width, height)
        val longEdge = maxOf(width, height)
        val fromLong16x9 = (longEdge * 9 + 8) / 16
        return maxOf(shortEdge, fromLong16x9)
    }

    /** 校验标签声称的清晰度档位是否与真实宽高一致（容忍 ≤40px 的编码对齐差异）。 */
    fun isLabelConsistentWithDimensions(label: String, width: Int, height: Int): Boolean {
        val clean = label.trim()
        if (clean.isEmpty()) return false
        if (width <= 0 || height <= 0) return true
        val claimed = parseClaimedShortEdgeTier(clean) ?: return true
        val actual = effectiveShortEdge(width, height)
        return abs(claimed - actual) <= 40
    }

    fun parseClaimedShortEdgeTier(label: String): Int? {
        val clean = label.trim()
        if (clean.isEmpty()) return null
        pTierRegex.find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        kTierRegex.find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { k ->
            return when (k) {
                2 -> 1440
                4 -> 2160
                8 -> 4320
                else -> null
            }
        }
        return null
    }

    private fun normalizeQualityLabel(qualityLabel: String, qualityType: String): String {
        val raw = qualityLabel.trim().ifEmpty { qualityType.trim() }
        if (raw.isEmpty()) return ""
        val m = pTierRegex.matchEntire(raw)
        if (m != null) {
            val num = m.groupValues[1]
            val plus = m.groupValues[2]
            return "${num}P$plus"
        }
        val km = kTierRegex.matchEntire(raw)
        if (km != null) {
            return "${km.groupValues[1]}K"
        }
        return raw.uppercase(Locale.ROOT).takeIf { raw.equals("hd", true) } ?: raw
    }
}
