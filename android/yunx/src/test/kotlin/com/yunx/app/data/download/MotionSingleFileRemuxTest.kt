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

package com.yunx.app.data.download

import com.yunx.app.data.network.video.AudioMediaGuard
import com.yunx.app.data.network.video.DownloadedMediaGuardDecision
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

class MotionSingleFileRemuxTest {

    private data class FakeSample(
        val timeUs: Long,
        val payload: ByteArray,
        val isSync: Boolean = false,
        val reportedTrackIndex: Int? = null,
        val alwaysThrowBufferTooSmall: Boolean = false
    )

    private data class WrittenPacket(
        val muxerTrackIndex: Int,
        val timeUs: Long,
        val payload: ByteArray,
        val isSync: Boolean
    )

    private class FakeRemuxTrackSource(
        override val trackIndex: Int,
        override val mime: String?,
        private val samples: List<FakeSample>,
        override val rotationDegrees: Int = 0,
        override val maxInputSizeHint: Int = 64 * 1024,
        private val advanceReturnsTrueOnEofOnce: Boolean = false,
        private val failReadAtSampleIndex: Int = -1
    ) : SingleFileRemuxTrackSource {
        var closedCount = 0
            private set
        var maxBufferCapacitySeen = 0
            private set
        private var cursor = 0

        override val sampleTrackIndex: Int
            get() {
                if (cursor !in samples.indices) return -1
                return samples[cursor].reportedTrackIndex ?: trackIndex
            }

        override val sampleTimeUs: Long
            get() = if (cursor in samples.indices) samples[cursor].timeUs else -1L

        override val isSyncSample: Boolean
            get() = cursor in samples.indices && samples[cursor].isSync

        override fun readSampleData(buffer: ByteBuffer): Int {
            maxBufferCapacitySeen = maxOf(maxBufferCapacitySeen, buffer.capacity())
            if (cursor !in samples.indices) return -1
            if (cursor == failReadAtSampleIndex) {
                // Simulate unexpected read failure while sampleTrackIndex is still >= 0
                return -1
            }
            val sample = samples[cursor]
            if (sample.alwaysThrowBufferTooSmall || sample.payload.size > buffer.capacity()) {
                throw IllegalArgumentException("buffer capacity ${buffer.capacity()} < sample ${sample.payload.size}")
            }
            buffer.put(sample.payload)
            return sample.payload.size
        }

        override fun advance(): Boolean {
            cursor++
            if (cursor < samples.size) return true
            return advanceReturnsTrueOnEofOnce && cursor == samples.size
        }

        override fun close() {
            closedCount++
        }
    }

    private class FakeRemuxMuxerSink(
        private val outFile: File,
        private val failAddTrackIndex: Int = -1,
        private val failStop: Boolean = false,
        private val writePreStopPartialBytes: Boolean = true
    ) : SingleFileRemuxMuxerSink {
        val addedSourceTrackIndices = mutableListOf<Int>()
        val writtenPackets = mutableListOf<WrittenPacket>()
        var orientationDegrees: Int = 0
            private set
        var startCount = 0
            private set
        var stopCount = 0
            private set
        var closeCount = 0
            private set

        override fun addTrack(sourceTrackIndex: Int): Int {
            if (sourceTrackIndex == failAddTrackIndex) {
                throw IllegalArgumentException("Unsupported codec on track $sourceTrackIndex")
            }
            addedSourceTrackIndices += sourceTrackIndex
            return addedSourceTrackIndices.lastIndex
        }

        override fun setOrientationHint(degrees: Int) {
            orientationDegrees = degrees
        }

        override fun start() {
            startCount++
            if (writePreStopPartialBytes) {
                outFile.writeBytes("ftyp_partial_header".toByteArray())
            }
        }

        override fun writeSampleData(
            muxerTrackIndex: Int,
            buffer: ByteBuffer,
            offset: Int,
            size: Int,
            presentationTimeUs: Long,
            isSyncSample: Boolean
        ) {
            val copy = ByteArray(size)
            val dup = buffer.duplicate()
            dup.position(offset)
            dup.limit(offset + size)
            dup.get(copy)
            writtenPackets += WrittenPacket(muxerTrackIndex, presentationTimeUs, copy, isSyncSample)
        }

        override fun stop() {
            stopCount++
            if (failStop) {
                throw IllegalStateException("MediaMuxer.stop failed")
            }
            outFile.writeBytes("valid_mp4_packets=${writtenPackets.size}".toByteArray())
        }

        override fun close() {
            closeCount++
        }
    }

    @Test
    fun remuxSingleFile_skipsNegativeAudioPrerollKeepsNonNegativeTimestampsUntouchedAndPreservesVideoKeyframes() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r33n_preroll").toFile()
        try {
            val outFile = File(dir, "remuxed.mp4")
            // R33A real-world negative audio priming sequence: -46440us, -23220us, also -1us (must NOT be mistaken for EOF!),
            // followed by non-negative 0us, 23220us, 46440us, 69660us
            val audioSamples = listOf(
                FakeSample(-46_440L, byteArrayOf(0xA1.toByte(), 0x01), isSync = true),
                FakeSample(-23_220L, byteArrayOf(0xA2.toByte(), 0x02), isSync = true),
                FakeSample(-1L, byteArrayOf(0xA3.toByte(), 0x03), isSync = true),
                FakeSample(0L, byteArrayOf(0x10, 0x20, 0x30), isSync = true),
                FakeSample(23_220L, byteArrayOf(0x11, 0x21, 0x31), isSync = true),
                FakeSample(46_440L, byteArrayOf(0x12, 0x22, 0x32), isSync = true),
                FakeSample(69_660L, byteArrayOf(0x13, 0x23, 0x33), isSync = true)
            )
            // Video track with large 300 KiB IDR keyframe (> 64 KiB hint -> bounded growth) + B-frame out-of-order non-negative PTS
            val idrPayload = ByteArray(300 * 1024) { (it and 0x7F).toByte() }
            val videoSamples = listOf(
                FakeSample(0L, idrPayload, isSync = true),
                FakeSample(166_667L, byteArrayOf(1, 2, 3, 4), isSync = false),
                FakeSample(83_333L, byteArrayOf(5, 6, 7), isSync = false),
                FakeSample(41_667L, byteArrayOf(8, 9), isSync = false)
            )
            val audioTrack = FakeRemuxTrackSource(trackIndex = 0, mime = "audio/mp4a-latm", samples = audioSamples)
            val videoTrack = FakeRemuxTrackSource(
                trackIndex = 1,
                mime = "video/avc",
                samples = videoSamples,
                rotationDegrees = 90,
                maxInputSizeHint = 64 * 1024
            )
            val sink = FakeRemuxMuxerSink(outFile)

            val ok = DashMuxer.executeSingleFileRemux(
                probeTrackCount = { 2 },
                openTrackAt = { idx -> if (idx == 0) audioTrack else videoTrack },
                createMuxer = { sink },
                outFile = outFile
            )

            assertTrue(ok)
            assertTrue(outFile.isFile && outFile.length() > 0L)
            assertEquals(90, sink.orientationDegrees)
            assertEquals(1, sink.startCount)
            assertEquals(1, sink.stopCount)
            assertEquals(1, sink.closeCount)
            assertEquals(1, audioTrack.closedCount)
            assertEquals(1, videoTrack.closedCount)

            val writtenAudio = sink.writtenPackets.filter { it.muxerTrackIndex == 0 }
            val writtenVideo = sink.writtenPackets.filter { it.muxerTrackIndex == 1 }

            // Negative pre-roll dropped; non-negative timestamps preserved verbatim (neither clamped to 0 nor shifted!)
            assertEquals(listOf(0L, 23_220L, 46_440L, 69_660L), writtenAudio.map { it.timeUs })
            assertArrayEquals(byteArrayOf(0x10, 0x20, 0x30), writtenAudio[0].payload)
            assertArrayEquals(byteArrayOf(0x13, 0x23, 0x33), writtenAudio[3].payload)

            // Video keyframe & B-frame order completely intact
            assertEquals(listOf(0L, 166_667L, 83_333L, 41_667L), writtenVideo.map { it.timeUs })
            assertEquals(listOf(true, false, false, false), writtenVideo.map { it.isSync })
            assertArrayEquals(idrPayload, writtenVideo[0].payload)
            assertTrue(videoTrack.maxBufferCapacitySeen >= 300 * 1024)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remuxSingleFile_handlesNormalEofWhenAdvanceReturnsFalseOrSampleTrackIndexBecomesNegative() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r33n_eof").toFile()
        try {
            val outA = File(dir, "eof_advance_false.mp4")
            val vA = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "video/avc",
                samples = listOf(FakeSample(0L, byteArrayOf(1, 2), isSync = true), FakeSample(41_667L, byteArrayOf(3, 4))),
                advanceReturnsTrueOnEofOnce = false
            )
            val sinkA = FakeRemuxMuxerSink(outA)
            assertTrue(DashMuxer.executeSingleFileRemux({ 1 }, { vA }, { sinkA }, outA))
            assertEquals(2, sinkA.writtenPackets.size)
            assertEquals(1, vA.closedCount)
            assertEquals(1, sinkA.closeCount)

            // Variant where advance() returns true once past final sample and next loop sees sampleTrackIndex == -1
            val outB = File(dir, "eof_sample_track_neg1.mp4")
            val vB = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "video/avc",
                samples = listOf(FakeSample(0L, byteArrayOf(9, 8), isSync = true), FakeSample(33_333L, byteArrayOf(7, 6))),
                advanceReturnsTrueOnEofOnce = true
            )
            val aB = FakeRemuxTrackSource(
                trackIndex = 1,
                mime = "audio/mp4a-latm",
                samples = listOf(FakeSample(-23_220L, byteArrayOf(1)), FakeSample(0L, byteArrayOf(2, 3), isSync = true)),
                advanceReturnsTrueOnEofOnce = true
            )
            val sinkB = FakeRemuxMuxerSink(outB)
            assertTrue(DashMuxer.executeSingleFileRemux({ 2 }, { if (it == 0) vB else aB }, { sinkB }, outB))
            assertEquals(3, sinkB.writtenPackets.size)
            assertEquals(1, vB.closedCount)
            assertEquals(1, aB.closedCount)
            assertEquals(1, sinkB.closeCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remuxSingleFile_rejectsZeroValidSamplesOnAnyRegisteredTrackAndCleansUpPartialFile() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r33n_zero").toFile()
        try {
            // 1) Audio track has ONLY negative pre-roll samples -> 0 valid samples -> MUST fail & delete partial outFile
            val outOnlyNegAudio = File(dir, "only_neg_audio.mp4")
            val negOnlyAudio = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "audio/mp4a-latm",
                samples = listOf(FakeSample(-46_440L, byteArrayOf(1, 2)), FakeSample(-23_220L, byteArrayOf(3, 4)))
            )
            val goodVideo1 = FakeRemuxTrackSource(
                trackIndex = 1,
                mime = "video/avc",
                samples = listOf(FakeSample(0L, byteArrayOf(10, 20), isSync = true))
            )
            val sink1 = FakeRemuxMuxerSink(outOnlyNegAudio)
            assertFalse(DashMuxer.executeSingleFileRemux({ 2 }, { if (it == 0) negOnlyAudio else goodVideo1 }, { sink1 }, outOnlyNegAudio))
            assertFalse("Partial output file must be deleted on 0-sample audio track failure", outOnlyNegAudio.exists())
            assertEquals(0, sink1.stopCount)
            assertEquals(1, sink1.closeCount)
            assertEquals(1, negOnlyAudio.closedCount)
            assertEquals(1, goodVideo1.closedCount)

            // 2) Registered audio track starts empty (0 samples) while video track already wrote packets
            val outEmptyAudio = File(dir, "empty_audio_after_video.mp4")
            val goodVideo2 = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "video/avc",
                samples = listOf(FakeSample(0L, byteArrayOf(10, 20), isSync = true))
            )
            val emptyAudio = FakeRemuxTrackSource(trackIndex = 1, mime = "audio/mp4a-latm", samples = emptyList())
            val sink2 = FakeRemuxMuxerSink(outEmptyAudio)
            assertFalse(DashMuxer.executeSingleFileRemux({ 2 }, { if (it == 0) goodVideo2 else emptyAudio }, { sink2 }, outEmptyAudio))
            assertFalse(outEmptyAudio.exists())
            assertEquals(1, goodVideo2.closedCount)
            assertEquals(1, emptyAudio.closedCount)
            assertEquals(1, sink2.closeCount)

            // 3) Track with only 0-byte samples -> 0 valid samples -> rejected
            val outZeroBytes = File(dir, "zero_byte_samples.mp4")
            val zeroByteVideo = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "video/avc",
                samples = listOf(FakeSample(0L, ByteArray(0), isSync = true))
            )
            val sink3 = FakeRemuxMuxerSink(outZeroBytes)
            assertFalse(DashMuxer.executeSingleFileRemux({ 1 }, { zeroByteVideo }, { sink3 }, outZeroBytes))
            assertFalse(outZeroBytes.exists())
            assertEquals(1, zeroByteVideo.closedCount)
            assertEquals(1, sink3.closeCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remuxSingleFile_failsSafelyOnNegativeVideoPtsTrackErrorsAndBoundsRetriesReleasingAllResources() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r33n_failures").toFile()
        try {
            // 1) Negative video PTS: MUST NOT drop keyframe and MUST NOT clamp to 0; fail cleanly so caller falls back
            val outNegVideo = File(dir, "neg_video.mp4")
            val negVideo = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "video/avc",
                samples = listOf(
                    FakeSample(-41_667L, byteArrayOf(1, 2, 3), isSync = true),
                    FakeSample(0L, byteArrayOf(4, 5, 6), isSync = false)
                )
            )
            val sinkNegVideo = FakeRemuxMuxerSink(outNegVideo)
            assertFalse(DashMuxer.executeSingleFileRemux({ 1 }, { negVideo }, { sinkNegVideo }, outNegVideo))
            assertEquals("Must not write clamped or keyframe-dropped video packets", 0, sinkNegVideo.writtenPackets.size)
            assertFalse(outNegVideo.exists())
            assertEquals(1, negVideo.closedCount)
            assertEquals(1, sinkNegVideo.closeCount)

            // 2) Mid-stream negative audio PTS after non-negative packets -> fail cleanly
            val outMidNegAudio = File(dir, "mid_neg_audio.mp4")
            val midNegAudio = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "audio/mp4a-latm",
                samples = listOf(FakeSample(0L, byteArrayOf(1)), FakeSample(-1_000L, byteArrayOf(2)))
            )
            val okVid = FakeRemuxTrackSource(trackIndex = 1, mime = "video/avc", samples = listOf(FakeSample(0L, byteArrayOf(9), true)))
            val sinkMidNeg = FakeRemuxMuxerSink(outMidNegAudio)
            assertFalse(DashMuxer.executeSingleFileRemux({ 2 }, { if (it == 0) midNegAudio else okVid }, { sinkMidNeg }, outMidNegAudio))
            assertFalse(outMidNegAudio.exists())
            assertEquals(1, midNegAudio.closedCount)
            assertEquals(1, okVid.closedCount)

            // 3) openTrackAt failure on track 1 MUST NOT silently drop audio track, and MUST close track 0 & muxer
            val outOpenFail = File(dir, "open_fail.mp4").apply { writeBytes("stale".toByteArray()) }
            val openedTrack0 = FakeRemuxTrackSource(trackIndex = 0, mime = "video/avc", samples = listOf(FakeSample(0L, byteArrayOf(1), true)))
            val sinkOpenFail = FakeRemuxMuxerSink(outOpenFail)
            assertFalse(
                DashMuxer.executeSingleFileRemux(
                    probeTrackCount = { 2 },
                    openTrackAt = { idx -> if (idx == 0) openedTrack0 else null },
                    createMuxer = { sinkOpenFail },
                    outFile = outOpenFail
                )
            )
            assertFalse(outOpenFail.exists())
            assertEquals(1, openedTrack0.closedCount)
            assertEquals(1, sinkOpenFail.closeCount)

            // 4) addTrack throws on track 1 (e.g. unsupported PCM audio in MOV) -> closes BOTH track 0 and track 1!
            val outAddFail = File(dir, "add_fail.mp4")
            val t0 = FakeRemuxTrackSource(trackIndex = 0, mime = "video/avc", samples = listOf(FakeSample(0L, byteArrayOf(1), true)))
            val t1 = FakeRemuxTrackSource(trackIndex = 1, mime = "audio/raw", samples = listOf(FakeSample(0L, byteArrayOf(2), true)))
            val sinkAddFail = FakeRemuxMuxerSink(outAddFail, failAddTrackIndex = 1)
            assertFalse(DashMuxer.executeSingleFileRemux({ 2 }, { if (it == 0) t0 else t1 }, { sinkAddFail }, outAddFail))
            assertFalse(outAddFail.exists())
            assertEquals("Track 0 must be released", 1, t0.closedCount)
            assertEquals("Track 1 whose addTrack threw must ALSO be released (no leak)", 1, t1.closedCount)
            assertEquals(1, sinkAddFail.closeCount)

            // 5) Oversized/corrupt sample permanently exceeding maxSampleBufferBytes -> bounded resize stops (no infinite retry)
            val outBounded = File(dir, "bounded_overflow.mp4")
            val overflowTrack = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "video/avc",
                samples = listOf(FakeSample(0L, ByteArray(1024), isSync = true, alwaysThrowBufferTooSmall = true)),
                maxInputSizeHint = 64 * 1024
            )
            val sinkBounded = FakeRemuxMuxerSink(outBounded)
            assertFalse(
                DashMuxer.executeSingleFileRemux(
                    probeTrackCount = { 1 },
                    openTrackAt = { overflowTrack },
                    createMuxer = { sinkBounded },
                    outFile = outBounded,
                    maxSampleBufferBytes = 256 * 1024
                )
            )
            assertEquals(256 * 1024, overflowTrack.maxBufferCapacitySeen)
            assertFalse(outBounded.exists())
            assertEquals(1, overflowTrack.closedCount)
            assertEquals(1, sinkBounded.closeCount)

            // 6) Mid-track readSampleData returning -1 while sampleTrackIndex >= 0 -> read failure, rejected cleanly
            val outReadErr = File(dir, "read_err.mp4")
            val readErrTrack = FakeRemuxTrackSource(
                trackIndex = 0,
                mime = "video/avc",
                samples = listOf(FakeSample(0L, byteArrayOf(1), true), FakeSample(33_333L, byteArrayOf(2))),
                failReadAtSampleIndex = 1
            )
            val sinkReadErr = FakeRemuxMuxerSink(outReadErr)
            assertFalse(DashMuxer.executeSingleFileRemux({ 1 }, { readErrTrack }, { sinkReadErr }, outReadErr))
            assertFalse(outReadErr.exists())
            assertEquals(1, readErrTrack.closedCount)
            assertEquals(1, sinkReadErr.closeCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun selectValidatedMotionVideoFile_fallsBackWhenAudioMovRemuxDropsAudioTrackAndPreservesLegitimateSilentMov() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r33n_audio_loss_fallback").toFile()
        try {
            val videTrak = buildFullMediaTrak("vide", "avc1", listOf(40_000, 12_000))
            val sounTrak = buildFullMediaTrak("soun", "mp4a", listOf(371, 372, 330))

            val movWithAudio = File(dir, "live_with_audio.mov").apply {
                writeBytes(
                    buildFtypBox("qt  ", "qt  ") +
                        buildIsoBox("moov", sounTrak, videTrak) +
                        buildIsoBox("mdat", ByteArray(128) { 7 })
                )
            }
            val silentMp4Bytes = buildFtypBox("mp42", "isom", "mp42") +
                buildIsoBox("moov", videTrak) +
                buildIsoBox("mdat", ByteArray(96) { 8 })
            val dualMp4Bytes = buildFtypBox("mp42", "isom", "mp42") +
                buildIsoBox("moov", sounTrak, videTrak) +
                buildIsoBox("mdat", ByteArray(128) { 9 })

            // 1) Audio MOV remuxed into a valid silent MP4 (entire audio track missing, NOT just empty stbl):
            //    MUST reject the silent remux output and fall back to the validated audio MOV source!
            val remuxOutSilent = File(dir, "dropped_audio_remux.mp4")
            val remuxCalls1 = AtomicInteger(0)
            val chosenWhenAudioDropped = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = movWithAudio,
                remuxedFile = remuxOutSilent,
                remuxToMp4 = { _, dst ->
                    remuxCalls1.incrementAndGet()
                    dst.writeBytes(silentMp4Bytes)
                    true
                },
                hasVideoTrack = { true }
            )
            assertEquals(1, remuxCalls1.get())
            assertEquals(
                "When validated MOV has audio but remuxed MP4 lost the entire audio track, must fall back to source",
                movWithAudio,
                chosenWhenAudioDropped
            )

            // 2) Audio MOV remuxed via executeSingleFileRemux with negative audio pre-roll preserved -> adopts dual-track MP4
            val remuxOutDual = File(dir, "preserved_audio_remux.mp4")
            val chosenWhenAudioPreserved = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = movWithAudio,
                remuxedFile = remuxOutDual,
                remuxToMp4 = { _, dst ->
                    val ok = DashMuxer.executeSingleFileRemux(
                        probeTrackCount = { 2 },
                        openTrackAt = { idx ->
                            if (idx == 0) {
                                FakeRemuxTrackSource(
                                    0,
                                    "audio/mp4a-latm",
                                    listOf(FakeSample(-46_440L, byteArrayOf(1)), FakeSample(0L, byteArrayOf(2, 3), true))
                                )
                            } else {
                                FakeRemuxTrackSource(1, "video/avc", listOf(FakeSample(0L, byteArrayOf(9, 9), true)))
                            }
                        },
                        createMuxer = { FakeRemuxMuxerSink(dst) },
                        outFile = dst
                    )
                    if (ok) dst.writeBytes(dualMp4Bytes)
                    ok
                },
                hasVideoTrack = { true }
            )
            assertEquals(remuxOutDual, chosenWhenAudioPreserved)

            // 3) Legitimate silent MOV (no audio track originally) remuxed into silent MP4 -> adopts silent remuxed MP4!
            val silentMov = File(dir, "silent_live.mov").apply {
                writeBytes(
                    buildFtypBox("qt  ", "qt  ") +
                        buildIsoBox("moov", videTrak) +
                        buildIsoBox("mdat", ByteArray(96) { 5 })
                )
            }
            val remuxOutForSilentMov = File(dir, "legit_silent_remux.mp4")
            val chosenForSilentMov = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = silentMov,
                remuxedFile = remuxOutForSilentMov,
                remuxToMp4 = { _, dst ->
                    val ok = DashMuxer.executeSingleFileRemux(
                        probeTrackCount = { 1 },
                        openTrackAt = { FakeRemuxTrackSource(0, "video/hevc", listOf(FakeSample(0L, byteArrayOf(4, 5), true))) },
                        createMuxer = { FakeRemuxMuxerSink(dst) },
                        outFile = dst
                    )
                    if (ok) dst.writeBytes(silentMp4Bytes)
                    ok
                },
                hasVideoTrack = { true }
            )
            assertEquals(remuxOutForSilentMov, chosenForSilentMov)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dualFileDashMuxPath_remainsUntouchedIsolatedAndApi24Compatible() {
        // 1) Dual-file DASH mux public contract & special post-process guard behavior remain untouched
        val muxMethod = DashMuxer::class.java.getMethod(
            "mux",
            File::class.java,
            File::class.java,
            File::class.java,
            kotlin.jvm.functions.Function1::class.java
        )
        assertEquals(Boolean::class.javaPrimitiveType, muxMethod.returnType)

        val dir = java.nio.file.Files.createTempDirectory("yunx_r33n_dash_iso").toFile()
        try {
            val dashAudioSegment = File(dir, "audio.m4s").apply {
                writeBytes(buildFtypBox("isom", "iso2") + buildIsoBox("moov", buildFullMediaTrak("soun", "mp4a", listOf(512))))
            }
            assertFalse(
                AudioMediaGuard.requiresBuiltInAudioValidation(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "bilibili_dash.mp4",
                    url = "https://upos.example.com/video.m4s",
                    isSpecialPostProcess = true
                )
            )
            assertEquals(
                DownloadedMediaGuardDecision.Allow("bilibili_dash.mp4"),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "bilibili_dash.mp4",
                    url = "https://upos.example.com/video.m4s",
                    isSpecialPostProcess = true,
                    chunkFiles = listOf(dashAudioSegment)
                )
            )
        } finally {
            dir.deleteRecursively()
        }

        // 2) Bytecode API 24+ compatibility check across compiled DashMuxer & single-file remux adapter classes
        val binaryPrefix = DashMuxer::class.java.name.replace('.', '/')
        val pkgPrefix = binaryPrefix.substringBeforeLast('/')
        val codeSourceFile = File(checkNotNull(DashMuxer::class.java.protectionDomain?.codeSource?.location).toURI())
        val classPayloads = mutableListOf<Pair<String, ByteArray>>()
        if (codeSourceFile.isFile) {
            java.util.jar.JarFile(codeSourceFile).use { jar ->
                val entries = jar.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    if (!entry.isDirectory && name.startsWith("$pkgPrefix/") &&
                        (name.contains("DashMuxer") || name.contains("SingleFileRemux")) &&
                        name.endsWith(".class")
                    ) {
                        classPayloads += name to jar.getInputStream(entry).use { it.readBytes() }
                    }
                }
            }
        } else if (codeSourceFile.isDirectory) {
            File(codeSourceFile, pkgPrefix).listFiles()?.forEach { f ->
                if (f.isFile && (f.name.contains("DashMuxer") || f.name.contains("SingleFileRemux")) && f.name.endsWith(".class")) {
                    classPayloads += f.name to f.readBytes()
                }
            }
        }
        assertTrue("Expected compiled DashMuxer & SingleFileRemux class files", classPayloads.size >= 3)
        for (forbiddenApi28Plus in listOf("getSampleSize", "getAudioPresentations")) {
            val needle = forbiddenApi28Plus.toByteArray(Charsets.UTF_8)
            for ((entryName, bytes) in classPayloads) {
                assertFalse("Compiled $entryName must stay API 24+ compatible ($forbiddenApi28Plus)", containsBytes(bytes, needle))
            }
        }
        val adapterClasses = classPayloads.filter { it.first.contains("AndroidSingleFileRemux") }
        assertTrue(adapterClasses.isNotEmpty())
    }

    @Test
    fun remuxSingleFile_skipsQuickTimeAuxiliaryAndBlankMimeTracksDuringProbeWhileStillFailingBrokenMediaTrack() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r36_aux_tracks").toFile()
        try {
            val mimes = listOf("video/avc", "audio/mp4a-latm", "application/octet-stream", "", null)
            val selected = DashMuxer.selectMediaTrackIndices(mimes.size + 1) { idx ->
                if (idx == mimes.size) throw IllegalStateException("corrupt vendor metadata track")
                mimes[idx]
            }
            assertEquals(listOf(0, 1), selected)

            val outOk = File(dir, "mov_with_tmcd_mebx.mp4")
            val vTrack = FakeRemuxTrackSource(0, "video/avc", listOf(FakeSample(0L, byteArrayOf(1, 2, 3), isSync = true)))
            val aTrack = FakeRemuxTrackSource(1, "audio/mp4a-latm", listOf(FakeSample(0L, byteArrayOf(4, 5), isSync = true)))
            val sinkOk = FakeRemuxMuxerSink(outOk)
            val openedIndices = mutableListOf<Int>()

            val ok = DashMuxer.executeSingleFileRemuxForIndices(
                probeTrackIndices = { selected },
                openTrackAt = { idx ->
                    openedIndices += idx
                    when (idx) {
                        0 -> vTrack
                        1 -> aTrack
                        else -> throw AssertionError("Must not open non-media auxiliary track $idx")
                    }
                },
                createMuxer = { sinkOk },
                outFile = outOk
            )
            assertTrue(ok)
            assertEquals(listOf(0, 1), openedIndices)
            assertEquals(2, sinkOk.writtenPackets.size)
            assertEquals(1, vTrack.closedCount)
            assertEquals(1, aTrack.closedCount)

            // If a genuinely selected audio track fails to open, remux must STILL fail & release video track
            val outBrokenAudio = File(dir, "broken_audio.mp4")
            val vTrack2 = FakeRemuxTrackSource(0, "video/avc", listOf(FakeSample(0L, byteArrayOf(1, 2), isSync = true)))
            val sinkBroken = FakeRemuxMuxerSink(outBrokenAudio)
            val brokenOk = DashMuxer.executeSingleFileRemuxForIndices(
                probeTrackIndices = { selected },
                openTrackAt = { idx -> if (idx == 0) vTrack2 else null },
                createMuxer = { sinkBroken },
                outFile = outBrokenAudio
            )
            assertFalse(brokenOk)
            assertFalse(outBrokenAudio.exists())
            assertEquals(1, vTrack2.closedCount)
            assertEquals(1, sinkBroken.closeCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun buildFtypBox(majorBrand: String, vararg compatBrands: String): ByteArray {
        val size = 16 + compatBrands.size * 4
        val buf = ByteArray(size)
        writeInt32BE(buf, 0, size)
        "ftyp".toByteArray().copyInto(buf, 4)
        majorBrand.toByteArray().copyInto(buf, 8)
        compatBrands.forEachIndexed { idx, brand ->
            brand.toByteArray().copyInto(buf, 16 + idx * 4)
        }
        return buf
    }

    private fun buildIsoBox(type: String, vararg payloads: ByteArray): ByteArray {
        val total = 8 + payloads.sumOf { it.size }
        val buf = ByteArray(total)
        writeInt32BE(buf, 0, total)
        type.toByteArray(Charsets.US_ASCII).copyInto(buf, 4, 0, 4)
        var off = 8
        for (p in payloads) {
            p.copyInto(buf, off)
            off += p.size
        }
        return buf
    }

    private fun buildHdlrBox(handlerType: String): ByteArray {
        val payload = ByteArray(25)
        handlerType.toByteArray(Charsets.US_ASCII).copyInto(payload, 8, 0, 4)
        return buildIsoBox("hdlr", payload)
    }

    private fun buildFullMediaTrak(handlerType: String, sampleEntryFourCc: String, sampleSizes: List<Int>): ByteArray {
        val stsdHeader = ByteArray(8).also { writeInt32BE(it, 4, 1) }
        val stsd = buildIsoBox("stsd", stsdHeader, buildIsoBox(sampleEntryFourCc, ByteArray(28)))
        val stszPayload = ByteArray(12 + sampleSizes.size * 4).also { p ->
            writeInt32BE(p, 8, sampleSizes.size)
            sampleSizes.forEachIndexed { i, sz -> writeInt32BE(p, 12 + i * 4, sz) }
        }
        val stbl = buildIsoBox("stbl", stsd, buildIsoBox("stsz", stszPayload))
        return buildIsoBox("trak", buildIsoBox("mdia", buildHdlrBox(handlerType), buildIsoBox("minf", stbl)))
    }

    private fun writeInt32BE(buf: ByteArray, off: Int, value: Int) {
        buf[off] = ((value ushr 24) and 0xFF).toByte()
        buf[off + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[off + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[off + 3] = (value and 0xFF).toByte()
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
