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

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * mp4 分轨合轨：把「只有画面」的视频轨与「只有声音」的音轨合并成一个标准 mp4。
 *
 * 用途：哔哩哔哩的高清是 **DASH 音视频分离**的两路流（视频 `.m4s` + 音频 `.m4s`），
 * 各自下载完必须合轨才是一个能播放的文件。参考实现靠 ffmpeg，这里用 Android 原生
 * [MediaExtractor] + [MediaMuxer] **逐样本重封装**：只搬 H.264/H.265 + AAC 原始码流，
 * 不经过任何编码器（无损、秒级完成、无需 native 库）。
 *
 * ★ 为什么不用 mp4parser/isoparser（2026-10-18）：isoparser 对 B 站 DASH 的 fragmented MP4
 *   （.m4s）重建出的 moov 结构不规范 —— VLC 容错强能放，但 Android 系统播放器直接拒绝，
 *   PC 端 Windows 媒体播放器也拿不到时间轴（进度条不可拖动）。原生 MediaMuxer 写出的
 *   moov 是标准结构，所有播放器都能放、进度条正常。
 * ★ 为什么不做降级（合轨失败就留下无声视频）：静默给用户一个没声音的文件，比明确失败更难排查 ——
 *   失败时任务会以可见的错误结束，用户还能改用「未登录的单文件低清」那条路。
 * ★ 前提：两路的编码/时长应当匹配。B 站同一 `qn` 下发的轨道是配套的，跨清晰度混用才可能不同步。
 */
object DashMuxer {

    private const val TAG = "YunX"

    /** 单个输入轨道的抽取句柄：MediaExtractor + 轨道格式（MediaMuxer.addTrack 需要） */
    private class Track(
        val extractor: MediaExtractor,
        val format: MediaFormat
    ) {
        fun release() = runCatching { extractor.release() }
    }

    /**
     * 合轨 [videoFile] + [audioFile] → [outFile]（标准 MP4）。
     *
     * 同步合轨是大文件 IO 密集操作（逐样本重封装可能几十秒），调用方应在 IO 线程调用。
     *
     * @param onProgress 进度回调（0~100，按已写字节 / 两轨总字节）：UI 据此显示「合并中 n%」，
     *                   避免合轨期间进度条停在 100% 像卡死（与分片合并同一口径）
     * @return 成功与否；失败原因记日志（调用方据此给出用户可见的错误）
     */
    fun mux(videoFile: File, audioFile: File, outFile: File, onProgress: (Int) -> Unit = {}): Boolean {
        val video = readTrack(videoFile, "video")
        val audio = readTrack(audioFile, "audio")
        if (video == null || audio == null) {
            Log.w(TAG, "DashMuxer: 轨道缺失（文件可能不是预期的 DASH 分轨）")
            return false
        }
        val muxer = try {
            MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Throwable) {
            Log.e(TAG, "DashMuxer: 创建 MediaMuxer 失败 ${e.message}")
            video.release()
            audio.release()
            return false
        }
        try {
            val videoTrack = muxer.addTrack(video.format)
            val audioTrack = muxer.addTrack(audio.format)
            // 竖屏视频把旋转角写进 moov（MediaMuxer 只认 start 前的 setOrientationHint）
            muxer.setOrientationHint(video.format.getInteger(MediaFormat.KEY_ROTATION, 0))
            muxer.start()
            // 进度分母 = 两轨字节之和（读盘量与耗时正相关）；样本级累计，视频轨写完报一次、音轨写完再补到 100%
            val total = videoFile.length() + audioFile.length()
            val tracker = ProgressTracker(total, onProgress)
            // 先写完整视频轨再写音轨：本地文件播放无需流式交错，MediaMuxer 会正确生成 moov
            copySamples(video, muxer, videoTrack, tracker)
            copySamples(audio, muxer, audioTrack, tracker)
            muxer.stop()
            val ok = outFile.length() > 0
            Log.d(
                TAG,
                "DashMuxer: 合轨完成 video=${videoFile.length()} audio=${audioFile.length()} " +
                    "out=${outFile.length()} ok=$ok"
            )
            return ok
        } catch (e: Throwable) {
            Log.e(TAG, "DashMuxer: 合轨失败 ${e.message}", e)
            return false
        } finally {
            runCatching { muxer.release() }
            video.release()
            audio.release()
            // 失败产物不留半成品（MediaMuxer.stop 未走到时文件可能只有 ftyp 头）
            if (!outFile.exists() || outFile.length() == 0L) {
                runCatching { outFile.delete() }
            }
        }
    }

    /**
     * 把 [input]（任意 ISO BMFF：`.mov` / `.m4s` / `.mp4`）的**全部音视频轨道**原样重封装成标准 mp4。
     *
     * 用途：微博的动图是 `.mov`（QuickTime 封装），而「动态照片」里内嵌的那段要声明成 `video/mp4`
     * （见 [MotionPhotoWriter]），所以先换成标准 mp4 容器 —— 只搬样本，不重编码。
     *
     * 实况单文件重封装保护（独立于双文件 B 站 DASH [mux]，绝不影响 [mux] / [copySamples]）：
     * - 按 `sampleTrackIndex < 0` 与 `advance()` 判定真实 EOF，避免音轨开头的负 PTS 编码器预卷样本（如 `-46440us`）
     *   被误判为整条音轨结束而产出 0 样本空轨；
     * - 音轨开头负 PTS 预卷样本按有界上限跳过，后续非负时间戳原样写入（不平移、不硬截为 0）；视频轨若遇负时间，
     *   不丢关键帧、不硬截为 0，直接返回失败由上层回退已验证原件；
     * - 任何音视频轨读轨失败、注册失败或有效写入样本数为 0 一律返回 `false` 并清理半成品，绝不静默丢轨。
     *
     * @return 成功与否；任一音视频轨无效、无视频轨或写出为空时返回 false
     */
    internal fun selectMediaTrackIndices(trackCount: Int, mimeAt: (Int) -> String?): List<Int> {
        if (trackCount <= 0) return emptyList()
        val indices = ArrayList<Int>(trackCount)
        for (i in 0 until trackCount) {
            val mime = runCatching { mimeAt(i) }.getOrNull().orEmpty()
            if (mime.startsWith("video/", ignoreCase = true) || mime.startsWith("audio/", ignoreCase = true)) {
                indices += i
            }
        }
        return indices
    }

    fun remuxToMp4(input: File, outFile: File): Boolean {
        val formatsByIndex = HashMap<Int, MediaFormat>()
        return executeSingleFileRemuxForIndices(
            probeTrackIndices = {
                MediaExtractor().let { probe ->
                    try {
                        probe.setDataSource(input.absolutePath)
                        selectMediaTrackIndices(probe.trackCount) { idx ->
                            probe.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)
                        }
                    } finally {
                        runCatching { probe.release() }
                    }
                }
            },
            openTrackAt = { index ->
                val track = selectTrackAt(input, index) ?: return@executeSingleFileRemuxForIndices null
                formatsByIndex[index] = track.format
                AndroidSingleFileRemuxTrackSource(index, track.extractor, track.format)
            },
            createMuxer = {
                val rawMuxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                AndroidSingleFileRemuxMuxerSink(rawMuxer) { trackIndex ->
                    formatsByIndex[trackIndex]
                        ?: throw IllegalStateException("Missing MediaFormat for track $trackIndex")
                }
            },
            outFile = outFile,
            onLog = { isError, message, throwable ->
                if (isError) {
                    if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
                } else {
                    Log.d(TAG, message)
                }
            }
        )
    }

    internal const val MIN_REMUX_SAMPLE_BUFFER_BYTES = 64 * 1024
    internal const val DEFAULT_REMUX_SAMPLE_BUFFER_BYTES = 2 * 1024 * 1024
    internal const val MAX_REMUX_SAMPLE_BUFFER_BYTES = 32 * 1024 * 1024
    internal const val MAX_AUDIO_PREROLL_NEGATIVE_SAMPLES = 256
    internal const val MAX_ZERO_BYTE_SAMPLES_PER_TRACK = 64

    internal fun executeSingleFileRemux(
        probeTrackCount: () -> Int,
        openTrackAt: (Int) -> SingleFileRemuxTrackSource?,
        createMuxer: () -> SingleFileRemuxMuxerSink,
        outFile: File,
        maxSampleBufferBytes: Int = MAX_REMUX_SAMPLE_BUFFER_BYTES,
        onLog: (isError: Boolean, message: String, throwable: Throwable?) -> Unit = { _, _, _ -> }
    ): Boolean = executeSingleFileRemuxForIndices(
        probeTrackIndices = {
            val count = probeTrackCount()
            if (count <= 0) emptyList() else (0 until count).toList()
        },
        openTrackAt = openTrackAt,
        createMuxer = createMuxer,
        outFile = outFile,
        maxSampleBufferBytes = maxSampleBufferBytes,
        onLog = onLog
    )

    internal fun executeSingleFileRemuxForIndices(
        probeTrackIndices: () -> List<Int>,
        openTrackAt: (Int) -> SingleFileRemuxTrackSource?,
        createMuxer: () -> SingleFileRemuxMuxerSink,
        outFile: File,
        maxSampleBufferBytes: Int = MAX_REMUX_SAMPLE_BUFFER_BYTES,
        onLog: (isError: Boolean, message: String, throwable: Throwable?) -> Unit = { _, _, _ -> }
    ): Boolean {
        val trackIndices = try {
            probeTrackIndices()
        } catch (e: Throwable) {
            onLog(true, "DashMuxer.remuxToMp4: 读取轨道失败 ${e.message}", e)
            if (outFile.exists()) runCatching { outFile.delete() }
            return false
        }
        if (trackIndices.isEmpty()) {
            if (outFile.exists()) runCatching { outFile.delete() }
            return false
        }

        var muxer: SingleFileRemuxMuxerSink? = null
        val openedTracks = mutableListOf<SingleFileRemuxTrackSource>()
        var succeeded = false
        try {
            val activeMuxer = createMuxer().also { muxer = it }
            val registeredTracks = mutableListOf<Pair<SingleFileRemuxTrackSource, Int>>()
            var hasVideoTrack = false
            var orientationApplied = false

            for (index in trackIndices) {
                val track = openTrackAt(index)
                if (track == null) {
                    onLog(true, "DashMuxer.remuxToMp4: 读取第 $index 条轨道失败", null)
                    return false
                }
                openedTracks += track

                val mime = track.mime.orEmpty()
                if (mime.isBlank()) {
                    onLog(true, "DashMuxer.remuxToMp4: 第 $index 条轨道缺少 MIME", null)
                    return false
                }
                val isVideo = mime.startsWith("video/", ignoreCase = true)
                val isAudio = mime.startsWith("audio/", ignoreCase = true)
                if (!isVideo && !isAudio) {
                    // 非音视频附属元数据轨（如 QuickTime tmcd）不写入 MP4，也不计入音视频丢轨
                    continue
                }

                val muxerIndex = activeMuxer.addTrack(index)
                registeredTracks += track to muxerIndex
                if (isVideo) {
                    hasVideoTrack = true
                    if (!orientationApplied) {
                        activeMuxer.setOrientationHint(track.rotationDegrees)
                        orientationApplied = true
                    }
                }
            }

            if (!hasVideoTrack || registeredTracks.isEmpty()) {
                onLog(true, "DashMuxer.remuxToMp4: 没有可搬运的视频轨道", null)
                return false
            }

            activeMuxer.start()
            for ((track, muxerIndex) in registeredTracks) {
                val writtenSamples = copySingleFileRemuxTrack(
                    track = track,
                    muxer = activeMuxer,
                    muxerTrackIndex = muxerIndex,
                    maxSampleBufferBytes = maxSampleBufferBytes
                )
                if (writtenSamples <= 0) {
                    onLog(
                        true,
                        "DashMuxer.remuxToMp4: 已登记轨道 ${track.trackIndex}(${track.mime}) 无有效样本($writtenSamples)",
                        null
                    )
                    return false
                }
            }
            activeMuxer.stop()
            succeeded = outFile.exists() && outFile.length() > 0L
            onLog(false, "DashMuxer.remuxToMp4: 轨道=${registeredTracks.size} out=${outFile.length()} ok=$succeeded", null)
            return succeeded
        } catch (e: Throwable) {
            onLog(true, "DashMuxer.remuxToMp4: 重封装失败 ${e.message}", e)
            return false
        } finally {
            runCatching { muxer?.close() }
            openedTracks.forEach { track -> runCatching { track.close() } }
            if (!succeeded || !outFile.exists() || outFile.length() <= 0L) {
                runCatching { if (outFile.exists()) outFile.delete() }
            }
        }
    }

    private fun copySingleFileRemuxTrack(
        track: SingleFileRemuxTrackSource,
        muxer: SingleFileRemuxMuxerSink,
        muxerTrackIndex: Int,
        maxSampleBufferBytes: Int
    ): Int {
        val safeMax = maxSampleBufferBytes.coerceAtLeast(MIN_REMUX_SAMPLE_BUFFER_BYTES)
        val defaultCap = DEFAULT_REMUX_SAMPLE_BUFFER_BYTES.coerceIn(MIN_REMUX_SAMPLE_BUFFER_BYTES, safeMax)
        var capacity = if (track.maxInputSizeHint > 0) {
            track.maxInputSizeHint.coerceIn(MIN_REMUX_SAMPLE_BUFFER_BYTES, safeMax)
        } else {
            defaultCap
        }
        var buffer = ByteBuffer.allocate(capacity)
        val isAudio = track.mime.orEmpty().startsWith("audio/", ignoreCase = true)
        var writtenSamples = 0
        var skippedNegativePreroll = 0
        var skippedZeroByteSamples = 0

        while (true) {
            val currentTrack = track.sampleTrackIndex
            if (currentTrack < 0) {
                break
            }
            if (currentTrack != track.trackIndex) {
                return -1
            }

            val timeUs = track.sampleTimeUs
            if (timeUs < 0L) {
                if (isAudio && writtenSamples == 0) {
                    skippedNegativePreroll++
                    if (skippedNegativePreroll > MAX_AUDIO_PREROLL_NEGATIVE_SAMPLES) {
                        return -1
                    }
                    if (!track.advance()) {
                        break
                    }
                    continue
                }
                return -1
            }

            var size: Int
            while (true) {
                buffer.clear()
                size = try {
                    track.readSampleData(buffer)
                } catch (_: IllegalArgumentException) {
                    if (capacity >= safeMax) {
                        return -1
                    }
                    val nextCap = minOf(safeMax, capacity * 2)
                    if (nextCap <= capacity) {
                        return -1
                    }
                    capacity = nextCap
                    buffer = ByteBuffer.allocate(capacity)
                    continue
                }
                break
            }

            if (size < 0) {
                return if (track.sampleTrackIndex < 0) writtenSamples else -1
            }
            if (size == 0) {
                skippedZeroByteSamples++
                if (skippedZeroByteSamples > MAX_ZERO_BYTE_SAMPLES_PER_TRACK) {
                    return -1
                }
                if (!track.advance()) {
                    break
                }
                continue
            }

            buffer.position(0)
            buffer.limit(size)
            muxer.writeSampleData(
                muxerTrackIndex = muxerTrackIndex,
                buffer = buffer,
                offset = 0,
                size = size,
                presentationTimeUs = timeUs,
                isSyncSample = track.isSyncSample
            )
            writtenSamples++

            if (!track.advance()) {
                break
            }
        }
        return writtenSamples
    }

    /** 抽出 [file] 的第 [index] 条轨道（已 selectTrack）；失败返回 null 并释放抽取器 */
    private fun selectTrackAt(file: File, index: Int): Track? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            if (index >= extractor.trackCount) {
                extractor.release()
                return null
            }
            val format = extractor.getTrackFormat(index)
            extractor.selectTrack(index)
            return Track(extractor, format)
        } catch (e: Throwable) {
            Log.e(TAG, "DashMuxer: 读取第 $index 条轨道失败 ${e.message}")
        }
        extractor.release()
        return null
    }

    /** 从 [file] 抽第一条 mime 前缀匹配 [want]（"video"/"audio"）的轨道；失败返回 null 并释放抽取器 */
    private fun readTrack(file: File, want: String): Track? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                val matches = when (want) {
                    "video" -> mime.startsWith("video/")
                    "audio" -> mime.startsWith("audio/")
                    else -> false
                }
                if (matches) {
                    extractor.selectTrack(i)
                    return Track(extractor, format)
                }
            }
            Log.w(TAG, "DashMuxer: $file 里没有 $want 轨")
        } catch (e: Throwable) {
            Log.e(TAG, "DashMuxer: 读取 $want 轨失败 ${e.message}")
        }
        extractor.release()
        return null
    }

    /**
     * 把 [track] 的全部样本逐帧搬进 [muxer]（写入 [trackIndex]）。
     *
     * 缓冲按轨道声明的大小起步；样本超过缓冲（罕见的大关键帧）时扩容并回到同一时间点重读。
     *
     * @param tracker 进度累计器：每写完一个样本按累计字节数回调百分比
     */
    private fun copySamples(track: Track, muxer: MediaMuxer, trackIndex: Int, tracker: ProgressTracker) {
        val extractor = track.extractor
        val info = MediaCodec.BufferInfo()
        var capacity = runCatching {
            track.format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
        }.getOrDefault(2 * 1024 * 1024)
        var buffer = ByteBuffer.allocate(capacity)
        while (true) {
            val timeUs = extractor.sampleTime
            if (timeUs < 0) break
            buffer.clear()
            val size = try {
                extractor.readSampleData(buffer, 0)
            } catch (e: IllegalArgumentException) {
                // 样本超过缓冲：翻倍扩容后回到同一时间点重读
                capacity *= 2
                buffer = ByteBuffer.allocate(capacity)
                extractor.seekTo(timeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                continue
            }
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = timeUs
            info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                MediaCodec.BUFFER_FLAG_KEY_FRAME
            } else 0
            muxer.writeSampleData(trackIndex, buffer, info)
            tracker.onWritten(size.toLong())
            extractor.advance()
        }
    }
}

/** 合轨进度累计器：分母 [total]（两轨字节之和），样本写完后按已写字节回调 0~100 百分比 */
private class ProgressTracker(
    private val total: Long,
    private val onProgress: (Int) -> Unit
) {
    private var done = 0L
    fun onWritten(bytes: Long) {
        done += bytes
        if (total > 0) {
            onProgress(((done * 100) / total).toInt().coerceIn(0, 100))
        }
    }
}

/** 单文件实况 `remuxToMp4` 的纯 Kotlin 轨道读取抽象（API 24+ 兼容，便于无设备行为测试）。 */
internal interface SingleFileRemuxTrackSource : AutoCloseable {
    val trackIndex: Int
    val mime: String?
    val rotationDegrees: Int get() = 0
    val maxInputSizeHint: Int get() = -1
    val sampleTrackIndex: Int
    val sampleTimeUs: Long
    val isSyncSample: Boolean
    fun readSampleData(buffer: ByteBuffer): Int
    fun advance(): Boolean
    override fun close()
}

/** 单文件实况 `remuxToMp4` 的纯 Kotlin 封装写出抽象（API 24+ 兼容）。 */
internal interface SingleFileRemuxMuxerSink : AutoCloseable {
    fun addTrack(sourceTrackIndex: Int): Int
    fun setOrientationHint(degrees: Int)
    fun start()
    fun writeSampleData(
        muxerTrackIndex: Int,
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        presentationTimeUs: Long,
        isSyncSample: Boolean
    )
    fun stop()
    override fun close()
}

private class AndroidSingleFileRemuxTrackSource(
    override val trackIndex: Int,
    private val extractor: MediaExtractor,
    format: MediaFormat
) : SingleFileRemuxTrackSource {

    override val mime: String? = runCatching { format.getString(MediaFormat.KEY_MIME) }.getOrNull()

    override val rotationDegrees: Int = runCatching {
        if (format.containsKey(MediaFormat.KEY_ROTATION)) {
            format.getInteger(MediaFormat.KEY_ROTATION)
        } else 0
    }.getOrDefault(0)

    override val maxInputSizeHint: Int = runCatching {
        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } else -1
    }.getOrDefault(-1)

    override val sampleTrackIndex: Int
        get() = extractor.sampleTrackIndex

    override val sampleTimeUs: Long
        get() = extractor.sampleTime

    override val isSyncSample: Boolean
        get() = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0

    override fun readSampleData(buffer: ByteBuffer): Int =
        extractor.readSampleData(buffer, 0)

    override fun advance(): Boolean = extractor.advance()

    override fun close() {
        runCatching { extractor.unselectTrack(trackIndex) }
        runCatching { extractor.release() }
    }
}

private class AndroidSingleFileRemuxMuxerSink(
    private val muxer: MediaMuxer,
    private val formatProvider: (Int) -> MediaFormat
) : SingleFileRemuxMuxerSink {
    private val bufferInfo = MediaCodec.BufferInfo()

    override fun addTrack(sourceTrackIndex: Int): Int =
        muxer.addTrack(formatProvider(sourceTrackIndex))

    override fun setOrientationHint(degrees: Int) {
        muxer.setOrientationHint(degrees)
    }

    override fun start() {
        muxer.start()
    }

    override fun writeSampleData(
        muxerTrackIndex: Int,
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        presentationTimeUs: Long,
        isSyncSample: Boolean
    ) {
        bufferInfo.offset = offset
        bufferInfo.size = size
        bufferInfo.presentationTimeUs = presentationTimeUs
        bufferInfo.flags = if (isSyncSample) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
    }

    override fun stop() {
        muxer.stop()
    }

    override fun close() {
        runCatching { muxer.release() }
    }
}
