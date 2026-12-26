/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.network.video

import java.io.File
import java.io.RandomAccessFile

data class IsoBmffTrackSummary(
    val isIsoBmff: Boolean = false,
    val hasMoov: Boolean = false,
    val hasVideoTrack: Boolean = false,
    val hasAudioTrack: Boolean = false,
    val majorBrand: String = "",
    val hasAudioOnlyBrand: Boolean = false,
    val hasFtyp: Boolean = false,
    val hasQuickTimeBrand: Boolean = false,
    val hasNonEmptyMdat: Boolean = false,
    val isFragmented: Boolean = false,
    val allMediaTracksHaveNonEmptySamples: Boolean = false,
    val hasExplicitlyEmptyMediaTrack: Boolean = false,
    val allVideoTracksExplicitlyEmpty: Boolean = false
) {
    /**
     * 结构确认的普通非分片标准 MP4 视频（不按文件后缀、不可只看品牌）：
     * - 具备 `ftyp`（标准 MP4 主品牌，排除 QuickTime `qt  ` 与纯音频品牌）、`moov` 与非空 `mdat`；
     * - 不含任何 `moof` / `mvex` / `styp` 分片结构；
     * - 含真实 `vide` 轨，且 `moov` 内每一条 `vide` / `soun` 轨均具备完整非空样本表
     *   （有效 `stsd` 描述项且 `stsz` 或 `stz2` 的 `sample_count > 0`），无任何空 `stbl` 异常轨。
     */
    val isStandardUnfragmentedMp4Video: Boolean
        get() = isIsoBmff &&
            hasFtyp &&
            hasMoov &&
            hasNonEmptyMdat &&
            !isFragmented &&
            !hasQuickTimeBrand &&
            !hasAudioOnlyBrand &&
            majorBrand in IsoBmffTrackInspector.STANDARD_MP4_MAJOR_BRANDS &&
            hasVideoTrack &&
            allMediaTracksHaveNonEmptySamples &&
            !hasExplicitlyEmptyMediaTrack
}

/**
 * 有界 ISO-BMFF / QuickTime 容器结构解析小工具（纯 Kotlin，支持单文件、多分片跨片随机读取与内存头尾缓冲）：
 * - 仅按真实嵌套 box 尺寸遍历顶层与 `moov -> trak -> mdia -> (hdlr, minf -> stbl -> stsd/stsz/stz2)`，
 *   绝不整文件读入内存或无界扫描；
 * - 支持 `mdat` 在前、`moov` 置尾（含 64 位扩展尺寸 `size == 1`）以及 `moov`/`hdlr` 横跨多个分片文件；
 * - 严格按 `hdlr` 的 `handler_type`（偏移 +8 处的 `vide` / `soun`）判定真实轨道，避免元数据中含 `"video"`
 *   文本误杀合法 M4A，也避免无真实轨道的占位字符串冒充音频或视频。
 */
internal object IsoBmffTrackInspector {

    internal val VIDEO_MAJOR_BRANDS = setOf("qt  ", "M4V ", "avc1", "hev1", "hvc1")
    internal val STANDARD_MP4_MAJOR_BRANDS = setOf(
        "isom", "iso2", "iso4", "mp41", "mp42", "avc1", "hev1", "hvc1"
    )
    private const val QUICKTIME_BRAND = "qt  "
    private val AUDIO_ONLY_BRANDS = setOf("M4A ", "M4B ", "F4A ")
    private val MEDIA_HANDLER_TYPES = setOf("vide", "soun")
    private val VALID_TOP_LEVEL_TYPES = setOf(
        "ftyp", "moov", "mdat", "free", "skip", "wide", "pnot", "uuid",
        "meta", "styp", "moof", "mfra", "pdin", "emsg", "sidx", "prft"
    )
    private val HEADERLESS_MOV_TOP_TYPES = setOf("moov", "wide", "mdat", "free", "pnot")

    private const val MAX_BOXES_VISITED = 1024
    private const val MAX_DEPTH = 6
    private const val MAX_FTYP_SCAN_BYTES = 128L

    fun looksLikeIsoBmffHeader(header: ByteArray): Boolean {
        if (header.size < 12) return false
        if (matchesFourCc(header, 4, "ftyp") || matchesFourCc(header, 4, "styp")) return true
        val size32 = readUInt32BE(header, 0)
        if (size32 >= 8L || size32 == 1L || size32 == 0L) {
            if (!isPrintableFourCc(header, 4)) return false
            val type = asciiFourCc(header, 4)
            if (type in HEADERLESS_MOV_TOP_TYPES) return true
        }
        return false
    }

    fun inspectFile(file: File): IsoBmffTrackSummary =
        if (file.isFile && file.length() >= 12L) inspectChunks(listOf(file)) else IsoBmffTrackSummary()

    fun inspectChunks(chunkFiles: List<File>): IsoBmffTrackSummary {
        val validFiles = chunkFiles.filter { it.isFile && it.length() > 0L }
        if (validFiles.isEmpty()) return IsoBmffTrackSummary()
        val totalLen = validFiles.sumOf { it.length() }
        if (totalLen < 12L) return IsoBmffTrackSummary()
        return try {
            MultiChunkRandomReader(validFiles).use { reader ->
                inspectReader(reader)
            }
        } catch (_: Exception) {
            IsoBmffTrackSummary()
        }
    }

    fun inspectBytes(headerBytes: ByteArray, tailBytes: ByteArray = ByteArray(0)): IsoBmffTrackSummary {
        if (headerBytes.size < 12) return IsoBmffTrackSummary()
        var summary = ByteArrayRandomReader(headerBytes).use { inspectReader(it) }
        if (!summary.hasMoov && tailBytes.size >= 8) {
            val tailState = tryFindAndScanMoovInBuffer(tailBytes)
            if (tailState != null) {
                val major = if (summary.majorBrand.isNotEmpty()) {
                    summary.majorBrand
                } else {
                    extractFtypMajorBrandFromPrefix(headerBytes)
                }
                val audioBrand = summary.hasAudioOnlyBrand || hasFtypAudioBrandInPrefix(headerBytes)
                summary = summary.copy(
                    isIsoBmff = summary.isIsoBmff || looksLikeIsoBmffHeader(headerBytes),
                    hasMoov = true,
                    hasVideoTrack = summary.hasVideoTrack || tailState.hasVideoTrack,
                    hasAudioTrack = summary.hasAudioTrack || tailState.hasAudioTrack,
                    majorBrand = major,
                    hasAudioOnlyBrand = audioBrand
                )
            }
        }
        return summary
    }

    private class TrackScanState {
        var handlerType: String = ""
        var sawMinf: Boolean = false
        var sawStbl: Boolean = false
        var hasValidStsd: Boolean = false
        var sawSampleCountBox: Boolean = false
        var hasPositiveSampleCount: Boolean = false

        val hasConfirmedNonEmptySamples: Boolean
            get() = sawStbl && hasValidStsd && sawSampleCountBox && hasPositiveSampleCount

        fun isExplicitlyEmptyOrBroken(isFragmentedContainer: Boolean): Boolean {
            if (sawMinf && !sawStbl) return true
            if (!sawStbl) return false
            if (!hasValidStsd) return true
            if (!isFragmentedContainer && (!sawSampleCountBox || !hasPositiveSampleCount)) return true
            return false
        }
    }

    private class ScanState {
        var boxesVisited: Int = 0
        var hasMoov: Boolean = false
        var hasVideoTrack: Boolean = false
        var hasAudioTrack: Boolean = false
        var majorBrand: String = ""
        var hasAudioOnlyBrand: Boolean = false
        var hasQuickTimeBrand: Boolean = false
        var hasNonEmptyMdat: Boolean = false
        var hasMoof: Boolean = false
        var hasMvex: Boolean = false
        var hasStyp: Boolean = false
        var sawBrokenUntypedTrack: Boolean = false
        val mediaTracks: MutableList<TrackScanState> = mutableListOf()
    }

    private data class BoxHeader(
        val type: String,
        val headerSize: Long,
        val boxEnd: Long
    )

    private fun inspectReader(reader: BoundedRandomReader): IsoBmffTrackSummary {
        val fileLen = reader.length
        if (fileLen < 12L) return IsoBmffTrackSummary()

        val state = ScanState()
        var pos = 0L
        var sawFtyp = false
        var sawValidFirstBox = false
        var topIndex = 0
        val scratch = ByteArray(16)

        while (pos + 8L <= fileLen && state.boxesVisited < MAX_BOXES_VISITED) {
            val box = tryReadBoxHeader(reader, pos, fileLen, scratch) ?: break
            state.boxesVisited++

            if (topIndex == 0) {
                sawValidFirstBox = box.type in VALID_TOP_LEVEL_TYPES
                if (!sawValidFirstBox) return IsoBmffTrackSummary()
            }
            topIndex++

            when (box.type) {
                "ftyp" -> {
                    sawFtyp = true
                    readFtypBrands(reader, pos + box.headerSize, box.boxEnd, state, scratch)
                }
                "styp" -> {
                    state.hasStyp = true
                }
                "moof" -> {
                    state.hasMoof = true
                }
                "mdat" -> {
                    if (box.boxEnd - (pos + box.headerSize) > 0L) {
                        state.hasNonEmptyMdat = true
                    }
                }
                "moov" -> {
                    state.hasMoov = true
                    scanMoovChildren(reader, pos + box.headerSize, box.boxEnd, depth = 1, state, scratch)
                }
            }

            if (box.boxEnd <= pos) break
            pos = box.boxEnd
        }

        // 若头部含 ftyp 且紧随超出单缓冲边界的 mdat（如仅传入截断的 headerBytes），保留 ftyp 元信息供 tail 合并
        if (!sawFtyp && topIndex == 0 && fileLen >= 16L) {
            if (reader.readAt(0L, scratch, 0, 12) == 12 && matchesFourCc(scratch, 4, "ftyp")) {
                val ftypSize = readUInt32BE(scratch, 0)
                if (ftypSize >= 16L) {
                    sawFtyp = true
                    readFtypBrands(reader, 8L, minOf(fileLen, ftypSize), state, scratch)
                }
            }
        }

        val isIsoBmff = sawFtyp || (sawValidFirstBox && state.hasMoov)
        val isFragmented = state.hasMoof || state.hasMvex || state.hasStyp
        val videoTracks = state.mediaTracks.filter { it.handlerType == "vide" }
        val allMediaHaveSamples = state.mediaTracks.isNotEmpty() &&
            videoTracks.isNotEmpty() &&
            state.mediaTracks.all { it.hasConfirmedNonEmptySamples }
        val hasExplicitEmptyMedia = state.sawBrokenUntypedTrack ||
            state.mediaTracks.any { it.isExplicitlyEmptyOrBroken(isFragmented) }
        val allVideoExplicitlyEmpty = videoTracks.isNotEmpty() &&
            videoTracks.all { it.isExplicitlyEmptyOrBroken(isFragmented) }

        return IsoBmffTrackSummary(
            isIsoBmff = isIsoBmff,
            hasMoov = state.hasMoov,
            hasVideoTrack = state.hasVideoTrack,
            hasAudioTrack = state.hasAudioTrack,
            majorBrand = state.majorBrand,
            hasAudioOnlyBrand = state.hasAudioOnlyBrand,
            hasFtyp = sawFtyp,
            hasQuickTimeBrand = state.hasQuickTimeBrand,
            hasNonEmptyMdat = state.hasNonEmptyMdat,
            isFragmented = isFragmented,
            allMediaTracksHaveNonEmptySamples = allMediaHaveSamples,
            hasExplicitlyEmptyMediaTrack = hasExplicitEmptyMedia,
            allVideoTracksExplicitlyEmpty = allVideoExplicitlyEmpty
        )
    }

    private fun readFtypBrands(
        reader: BoundedRandomReader,
        payloadStart: Long,
        boxEnd: Long,
        state: ScanState,
        scratch: ByteArray
    ) {
        if (boxEnd - payloadStart < 4L) return
        if (reader.readAt(payloadStart, scratch, 0, 4) != 4) return
        if (!isPrintableFourCc(scratch, 0)) return
        val major = asciiFourCc(scratch, 0)
        state.majorBrand = major
        if (major in AUDIO_ONLY_BRANDS) state.hasAudioOnlyBrand = true
        if (major == QUICKTIME_BRAND) state.hasQuickTimeBrand = true

        val compatEnd = minOf(boxEnd, payloadStart + MAX_FTYP_SCAN_BYTES)
        var off = payloadStart + 8L
        while (off + 4L <= compatEnd) {
            if (reader.readAt(off, scratch, 0, 4) != 4) break
            if (isPrintableFourCc(scratch, 0)) {
                val compat = asciiFourCc(scratch, 0)
                if (compat in AUDIO_ONLY_BRANDS) state.hasAudioOnlyBrand = true
                if (compat == QUICKTIME_BRAND) state.hasQuickTimeBrand = true
            }
            off += 4L
        }
    }

    private fun scanMoovChildren(
        reader: BoundedRandomReader,
        start: Long,
        end: Long,
        depth: Int,
        state: ScanState,
        scratch: ByteArray
    ) {
        if (depth > MAX_DEPTH) return
        var pos = start
        while (pos + 8L <= end && state.boxesVisited < MAX_BOXES_VISITED) {
            val box = tryReadBoxHeader(reader, pos, end, scratch) ?: break
            state.boxesVisited++
            when (box.type) {
                "mvex" -> {
                    state.hasMvex = true
                }
                "trak" -> {
                    val trackState = TrackScanState()
                    scanTrakChildren(reader, pos + box.headerSize, box.boxEnd, depth + 1, state, trackState, scratch)
                    if (trackState.handlerType in MEDIA_HANDLER_TYPES) {
                        state.mediaTracks += trackState
                    } else if (trackState.handlerType.isEmpty() && trackState.sawStbl && !trackState.hasValidStsd) {
                        state.sawBrokenUntypedTrack = true
                    }
                }
            }
            if (box.boxEnd <= pos) break
            pos = box.boxEnd
        }
    }

    private fun scanTrakChildren(
        reader: BoundedRandomReader,
        start: Long,
        end: Long,
        depth: Int,
        state: ScanState,
        trackState: TrackScanState,
        scratch: ByteArray
    ) {
        if (depth > MAX_DEPTH) return
        var pos = start
        while (pos + 8L <= end && state.boxesVisited < MAX_BOXES_VISITED) {
            val box = tryReadBoxHeader(reader, pos, end, scratch) ?: break
            state.boxesVisited++
            if (box.type == "mdia") {
                scanMdiaChildren(reader, pos + box.headerSize, box.boxEnd, depth + 1, state, trackState, scratch)
            }
            if (box.boxEnd <= pos) break
            pos = box.boxEnd
        }
    }

    private fun scanMdiaChildren(
        reader: BoundedRandomReader,
        start: Long,
        end: Long,
        depth: Int,
        state: ScanState,
        trackState: TrackScanState,
        scratch: ByteArray
    ) {
        if (depth > MAX_DEPTH) return
        var pos = start
        while (pos + 8L <= end && state.boxesVisited < MAX_BOXES_VISITED) {
            val box = tryReadBoxHeader(reader, pos, end, scratch) ?: break
            state.boxesVisited++
            when (box.type) {
                "hdlr" -> {
                    val payloadStart = pos + box.headerSize
                    // ISO 14496-12 & QuickTime hdlr: version(1) + flags(3) + pre_defined/component_type(4) + handler_type(4)
                    if (box.boxEnd - payloadStart >= 12L && reader.readAt(payloadStart + 8L, scratch, 0, 4) == 4) {
                        if (matchesFourCc(scratch, 0, "vide")) {
                            state.hasVideoTrack = true
                            trackState.handlerType = "vide"
                        } else if (matchesFourCc(scratch, 0, "soun")) {
                            state.hasAudioTrack = true
                            trackState.handlerType = "soun"
                        } else if (isPrintableFourCc(scratch, 0)) {
                            trackState.handlerType = asciiFourCc(scratch, 0)
                        }
                    }
                }
                "minf" -> {
                    trackState.sawMinf = true
                    scanMinfChildren(reader, pos + box.headerSize, box.boxEnd, depth + 1, state, trackState, scratch)
                }
            }
            if (box.boxEnd <= pos) break
            pos = box.boxEnd
        }
    }

    private fun scanMinfChildren(
        reader: BoundedRandomReader,
        start: Long,
        end: Long,
        depth: Int,
        state: ScanState,
        trackState: TrackScanState,
        scratch: ByteArray
    ) {
        if (depth > MAX_DEPTH) return
        var pos = start
        while (pos + 8L <= end && state.boxesVisited < MAX_BOXES_VISITED) {
            val box = tryReadBoxHeader(reader, pos, end, scratch) ?: break
            state.boxesVisited++
            if (box.type == "stbl") {
                trackState.sawStbl = true
                scanStblChildren(reader, pos + box.headerSize, box.boxEnd, depth + 1, state, trackState, scratch)
            }
            if (box.boxEnd <= pos) break
            pos = box.boxEnd
        }
    }

    private fun scanStblChildren(
        reader: BoundedRandomReader,
        start: Long,
        end: Long,
        depth: Int,
        state: ScanState,
        trackState: TrackScanState,
        scratch: ByteArray
    ) {
        if (depth > MAX_DEPTH) return
        var pos = start
        while (pos + 8L <= end && state.boxesVisited < MAX_BOXES_VISITED) {
            val box = tryReadBoxHeader(reader, pos, end, scratch) ?: break
            state.boxesVisited++
            val payloadStart = pos + box.headerSize
            val payloadLen = box.boxEnd - payloadStart
            when (box.type) {
                "stsd" -> {
                    // FullBox(4) + entry_count(4) + first SampleEntry header(size:4 + format:4) = 16 bytes
                    if (payloadLen >= 16L && reader.readAt(payloadStart, scratch, 0, 16) == 16) {
                        val entryCount = readUInt32BE(scratch, 4)
                        val firstEntrySize = readUInt32BE(scratch, 8)
                        if (entryCount >= 1L &&
                            firstEntrySize in 8L..(payloadLen - 8L) &&
                            isPrintableFourCc(scratch, 12)
                        ) {
                            trackState.hasValidStsd = true
                        }
                    }
                }
                "stsz" -> {
                    // FullBox(4) + sample_size(4) + sample_count(4) = 12 bytes
                    trackState.sawSampleCountBox = true
                    if (payloadLen >= 12L && reader.readAt(payloadStart, scratch, 0, 12) == 12) {
                        val fixedSampleSize = readUInt32BE(scratch, 4)
                        val sampleCount = readUInt32BE(scratch, 8)
                        val tableFits = fixedSampleSize > 0L || sampleCount <= (payloadLen - 12L) / 4L
                        if (sampleCount > 0L && tableFits) {
                            trackState.hasPositiveSampleCount = true
                        }
                    }
                }
                "stz2" -> {
                    // FullBox(4) + reserved(3) + field_size(1) + sample_count(4) = 12 bytes
                    trackState.sawSampleCountBox = true
                    if (payloadLen >= 12L && reader.readAt(payloadStart, scratch, 0, 12) == 12) {
                        val fieldSize = scratch[7].toInt() and 0xFF
                        val sampleCount = readUInt32BE(scratch, 8)
                        val dataBytes = payloadLen - 12L
                        val tableFits = when (fieldSize) {
                            4 -> sampleCount <= dataBytes * 2L
                            8 -> sampleCount <= dataBytes
                            16 -> sampleCount <= dataBytes / 2L
                            else -> false
                        }
                        if (sampleCount > 0L && tableFits) {
                            trackState.hasPositiveSampleCount = true
                        }
                    }
                }
            }
            if (box.boxEnd <= pos) break
            pos = box.boxEnd
        }
    }

    private fun tryReadBoxHeader(
        reader: BoundedRandomReader,
        pos: Long,
        parentEnd: Long,
        scratch: ByteArray
    ): BoxHeader? {
        if (pos < 0L || parentEnd - pos < 8L) return null
        if (reader.readAt(pos, scratch, 0, 8) != 8) return null
        if (!isPrintableFourCc(scratch, 4)) return null

        val size32 = readUInt32BE(scratch, 0)
        val type = asciiFourCc(scratch, 4)

        val headerSize: Long
        val boxSize: Long
        when {
            size32 == 1L -> {
                if (parentEnd - pos < 16L) return null
                if (reader.readAt(pos + 8L, scratch, 8, 8) != 8) return null
                val size64 = readInt64BE(scratch, 8)
                if (size64 < 16L || size64 > parentEnd - pos) return null
                headerSize = 16L
                boxSize = size64
            }
            size32 == 0L -> {
                headerSize = 8L
                boxSize = parentEnd - pos
            }
            else -> {
                if (size32 < 8L || size32 > parentEnd - pos) return null
                headerSize = 8L
                boxSize = size32
            }
        }
        return BoxHeader(type = type, headerSize = headerSize, boxEnd = pos + boxSize)
    }

    private fun tryFindAndScanMoovInBuffer(tailBytes: ByteArray): ScanState? {
        val reader = ByteArrayRandomReader(tailBytes)
        val scratch = ByteArray(16)
        var searchFrom = 4
        while (searchFrom + 4 <= tailBytes.size) {
            val idx = indexOfFourCc(tailBytes, searchFrom, "moov")
            if (idx < 0) break
            val boxStart = idx - 4
            val size32 = readUInt32BE(tailBytes, boxStart)
            val headerSize: Long
            val boxEnd: Long
            if (size32 == 1L && boxStart + 16 <= tailBytes.size) {
                val size64 = readInt64BE(tailBytes, boxStart + 8)
                headerSize = 16L
                boxEnd = if (size64 >= 16L) boxStart.toLong() + size64 else -1L
            } else if (size32 == 0L) {
                headerSize = 8L
                boxEnd = tailBytes.size.toLong()
            } else {
                headerSize = 8L
                boxEnd = if (size32 >= 8L) boxStart.toLong() + size32 else -1L
            }
            if (boxEnd in (boxStart + headerSize)..tailBytes.size.toLong()) {
                val state = ScanState().apply { hasMoov = true }
                scanMoovChildren(reader, boxStart + headerSize, boxEnd, depth = 1, state, scratch)
                if (state.hasVideoTrack || state.hasAudioTrack) {
                    return state
                }
            }
            searchFrom = idx + 1
        }
        return null
    }

    private fun extractFtypMajorBrandFromPrefix(header: ByteArray): String =
        if (header.size >= 12 && matchesFourCc(header, 4, "ftyp") && isPrintableFourCc(header, 8)) {
            asciiFourCc(header, 8)
        } else {
            ""
        }

    private fun hasFtypAudioBrandInPrefix(header: ByteArray): Boolean {
        if (header.size < 12 || !matchesFourCc(header, 4, "ftyp")) return false
        if (isPrintableFourCc(header, 8) && asciiFourCc(header, 8) in AUDIO_ONLY_BRANDS) return true
        val ftypSize = readUInt32BE(header, 0)
        val limit = minOf(header.size.toLong(), if (ftypSize in 16L..256L) ftypSize else 64L).toInt()
        var off = 16
        while (off + 4 <= limit) {
            if (isPrintableFourCc(header, off) && asciiFourCc(header, off) in AUDIO_ONLY_BRANDS) return true
            off += 4
        }
        return false
    }

    private interface BoundedRandomReader : AutoCloseable {
        val length: Long
        fun readAt(pos: Long, dest: ByteArray, destOffset: Int, count: Int): Int
        override fun close()
    }

    private class ByteArrayRandomReader(private val data: ByteArray) : BoundedRandomReader {
        override val length: Long get() = data.size.toLong()

        override fun readAt(pos: Long, dest: ByteArray, destOffset: Int, count: Int): Int {
            if (count <= 0 || pos < 0L || pos >= data.size.toLong()) return 0
            val start = pos.toInt()
            val n = minOf(count, data.size - start)
            System.arraycopy(data, start, dest, destOffset, n)
            return n
        }

        override fun close() = Unit
    }

    private class MultiChunkRandomReader(files: List<File>) : BoundedRandomReader {
        private val chunks: Array<File> = files.toTypedArray()
        private val starts: LongArray = LongArray(chunks.size)
        private val lengths: LongArray = LongArray(chunks.size)
        override val length: Long

        private var activeIndex: Int = -1
        private var activeRaf: RandomAccessFile? = null

        init {
            var acc = 0L
            for (i in chunks.indices) {
                val len = chunks[i].length().coerceAtLeast(0L)
                starts[i] = acc
                lengths[i] = len
                acc += len
            }
            length = acc
        }

        override fun readAt(pos: Long, dest: ByteArray, destOffset: Int, count: Int): Int {
            if (count <= 0 || pos < 0L || pos >= length) return 0
            val target = minOf(count.toLong(), length - pos).toInt()
            var idx = findChunkIndex(pos)
            var curPos = pos
            var totalRead = 0

            while (totalRead < target && idx < chunks.size) {
                val chunkLen = lengths[idx]
                if (chunkLen <= 0L) {
                    idx++
                    continue
                }
                val raf = openChunk(idx)
                val localPos = curPos - starts[idx]
                val toRead = minOf((target - totalRead).toLong(), chunkLen - localPos).toInt()
                raf.seek(localPos)
                var chunkRead = 0
                while (chunkRead < toRead) {
                    val n = raf.read(dest, destOffset + totalRead + chunkRead, toRead - chunkRead)
                    if (n <= 0) return totalRead + chunkRead
                    chunkRead += n
                }
                totalRead += chunkRead
                curPos += chunkRead
                if (localPos + chunkRead >= chunkLen) {
                    idx++
                }
            }
            return totalRead
        }

        private fun findChunkIndex(pos: Long): Int {
            var lo = 0
            var hi = starts.lastIndex
            var ans = 0
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (starts[mid] <= pos) {
                    ans = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            return ans
        }

        private fun openChunk(index: Int): RandomAccessFile {
            if (activeIndex == index && activeRaf != null) {
                return activeRaf!!
            }
            closeActive()
            val raf = RandomAccessFile(chunks[index], "r")
            activeIndex = index
            activeRaf = raf
            return raf
        }

        private fun closeActive() {
            val raf = activeRaf
            activeRaf = null
            activeIndex = -1
            if (raf != null) {
                runCatching { raf.close() }
            }
        }

        override fun close() {
            closeActive()
        }
    }

    private fun readUInt32BE(buf: ByteArray, off: Int): Long =
        ((buf[off].toLong() and 0xFFL) shl 24) or
            ((buf[off + 1].toLong() and 0xFFL) shl 16) or
            ((buf[off + 2].toLong() and 0xFFL) shl 8) or
            (buf[off + 3].toLong() and 0xFFL)

    private fun readInt64BE(buf: ByteArray, off: Int): Long =
        (readUInt32BE(buf, off) shl 32) or readUInt32BE(buf, off + 4)

    private fun isPrintableFourCc(buf: ByteArray, off: Int): Boolean =
        off + 4 <= buf.size &&
            (buf[off].toInt() and 0xFF) in 0x20..0x7E &&
            (buf[off + 1].toInt() and 0xFF) in 0x20..0x7E &&
            (buf[off + 2].toInt() and 0xFF) in 0x20..0x7E &&
            (buf[off + 3].toInt() and 0xFF) in 0x20..0x7E

    private fun asciiFourCc(buf: ByteArray, off: Int): String =
        String(buf, off, 4, Charsets.US_ASCII)

    private fun matchesFourCc(buf: ByteArray, off: Int, fourCc: String): Boolean =
        off + 4 <= buf.size &&
            buf[off] == fourCc[0].code.toByte() &&
            buf[off + 1] == fourCc[1].code.toByte() &&
            buf[off + 2] == fourCc[2].code.toByte() &&
            buf[off + 3] == fourCc[3].code.toByte()

    private fun indexOfFourCc(buf: ByteArray, startOffset: Int, fourCc: String): Int {
        val b0 = fourCc[0].code.toByte()
        val b1 = fourCc[1].code.toByte()
        val b2 = fourCc[2].code.toByte()
        val b3 = fourCc[3].code.toByte()
        val max = buf.size - 4
        for (i in startOffset..max) {
            if (buf[i] == b0 && buf[i + 1] == b1 && buf[i + 2] == b2 && buf[i + 3] == b3) {
                return i
            }
        }
        return -1
    }
}
