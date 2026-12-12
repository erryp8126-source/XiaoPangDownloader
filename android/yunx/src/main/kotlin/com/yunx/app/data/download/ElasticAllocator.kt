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

package com.yunx.app.data.download

import java.io.File

internal data class ElasticPart(val range: LongRange, val downloaded: Long)

internal fun elasticPartRange(name: String): LongRange? {
    if (!name.startsWith("seg_") || !name.endsWith(".part")) return null
    val offsets = name.removePrefix("seg_").removeSuffix(".part")
    val start = offsets.substringBefore('_').toLongOrNull() ?: return null
    val end = offsets.substringAfter('_').toLongOrNull() ?: return null
    if (start < 0 || end < start || name != "seg_${start}_${end}.part") return null
    return start..end
}

/** Restore non-overlapping parts using the on-disk format shared with older versions. */
internal fun restoreElasticParts(directory: File, elasticStart: Long, total: Long): List<ElasticPart> {
    val files = directory.listFiles { file ->
        file.isFile && file.name.startsWith("seg_") && file.name.endsWith(".part")
    }.orEmpty()
    var nextAvailable = elasticStart
    return buildList {
        val ordered = files.map { it to elasticPartRange(it.name) }.sortedBy { it.second?.first }
        for ((file, range) in ordered) {
            val bytes = file.length()
            if (range == null || range.first < nextAvailable || range.last >= total ||
                bytes <= 0L || bytes > range.last - range.first + 1
            ) {
                check(file.delete() || !file.exists()) { "Could not remove invalid download part: ${file.name}" }
                continue
            }
            add(ElasticPart(range, bytes))
            nextAvailable = range.last + 1
        }
    }
}

/**
 * 弹性区动态分片分配器（IDM 式）。
 * 核心矛盾：块太大会让尾部只剩少数几个大块 → 空闲线程空转（"最后一点特别慢"）；
 * 块太小会产生海量 Range 请求 → 拖慢快连接。故不再用固定块，改为**实时速度自适应 + 尾部收缩**：
 * - 按字节顺序发块（物理相邻），保持连接复用（不搞"中点劈分"，避免中后段掉速）；
 * - 起步块 = 主池 chunkSize（快连接不会一上来被切成碎片）；
 * - 稳定后块 ≈ 单 worker 下载 TARGET_SECONDS 秒的量：快则大块（省 Range 开销），慢则小块（充分并行摊平拖尾）；
 * - 尾部收缩：剩余字节 <= workers*块 时，把块压到 remaining/workers，让全部连接并行冲完最后一段，
 *   彻底消除"其他分片下完、只剩最后一个线程慢慢爬"的拖尾塌缩。
 */
internal class ElasticAllocator(
    private val total: Long,
    private val elasticStart: Long,
    private val workers: Int,
    private val chunkSize: Long,
    private val savedParts: List<ElasticPart>
) {
    private val lock = Any()
    private var nextStart = elasticStart
    private var nextSaved = 0

    /** 最近实测总速度（字节/秒），由外部实时注入；<=0 表示尚未探测到 */
    @Volatile
    var recentSpeedBps: Long = 0L

    /** 领取下一个弹性块（按字节顺序；块大小随速度与剩余量动态收缩） */
    fun take(): LongRange? = synchronized(lock) {
        while (nextStart < total) {
            val saved = savedParts.getOrNull(nextSaved)
            if (saved == null || saved.range.first > nextStart) break

            nextSaved++
            nextStart = saved.range.last + 1
            if (saved.downloaded < saved.range.last - saved.range.first + 1) return saved.range
        }
        if (nextStart >= total) return null
        // Fill gaps without changing the boundaries of the parts already on disk.
        val limit = savedParts.getOrNull(nextSaved)?.range?.first ?: total
        val remaining = limit - nextStart
        val base = baseBlockSize()
        // ★ 尾部收缩：剩余不足 workers 个整块时，均分到约 workers 份，让全部连接忙到最后；
        //   下限 MIN_TAIL_BLOCK（不碎成海量请求），上限 base（块不会越滚越大）。
        val w = workers.coerceAtLeast(1)
        val block = if (remaining <= w * base) {
            (remaining / w).coerceIn(MIN_TAIL_BLOCK, base)
        } else {
            base
        }
        val s = nextStart
        val e = s + minOf(block, remaining) - 1
        nextStart = e + 1
        s..e
    }

    /** 速度自适应块大小：块 ≈ 单 worker 下载 TARGET_SECONDS 秒的量，夹在 [MIN, MAX]；未探测到速度时沿用主池 chunkSize */
    private fun baseBlockSize(): Long {
        val w = workers.coerceAtLeast(1)
        val perWorker = (recentSpeedBps / w).coerceAtLeast(0L)
        if (perWorker <= 0L) return chunkSize.coerceIn(MIN_ELASTIC_BLOCK, MAX_ELASTIC_BLOCK)
        return (perWorker * TARGET_SECONDS).coerceIn(MIN_ELASTIC_BLOCK, MAX_ELASTIC_BLOCK)
    }

    companion object {
        /** 常态块下限：慢连接稳定态每块至少 256KB（避免过多请求）；快连接起步也不低于此 */
        const val MIN_ELASTIC_BLOCK = 256 * 1024L
        /** 常态块上限：快连接单块封顶 4MB（过大块会降低动态性/连接复用友好度） */
        const val MAX_ELASTIC_BLOCK = 4 * 1024 * 1024L
        /** 尾部收缩下限：最后一段可细到 64KB，尽量榨干全部连接；再小则 Range 开销不划算 */
        const val MIN_TAIL_BLOCK = 64 * 1024L
        /** 自适应支点：每块 ≈ 单 worker 下载此秒数（快则大块、慢则小块） */
        const val TARGET_SECONDS = 5L
    }
}
