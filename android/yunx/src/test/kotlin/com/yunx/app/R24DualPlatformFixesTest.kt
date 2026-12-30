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

package com.yunx.app

import com.yunx.app.data.download.DownloadManager
import com.yunx.app.data.download.DownloadPlatform
import com.yunx.app.data.network.video.AudioMediaGuard
import com.yunx.app.data.network.video.AudioPayloadRejectReason
import com.yunx.app.data.network.video.DownloadedMediaGuardDecision
import com.yunx.app.data.network.video.VideoBackgroundMusic
import com.yunx.app.data.network.video.VideoHttp
import com.yunx.app.data.network.video.VideoMedia
import com.yunx.app.data.network.video.VideoMediaKind
import com.yunx.app.data.network.video.VideoParseResult
import com.yunx.app.data.network.video.VideoPlatform
import com.yunx.app.data.network.video.VideoTrackSampleSource
import com.yunx.app.data.repository.VideoParseRepository
import com.yunx.app.ui.screens.MediaSaveMode
import com.yunx.app.ui.screens.VideoResultDownloadState
import com.yunx.app.ui.screens.canDownloadInPreview
import com.yunx.app.ui.screens.filterAllowedMediasForSaveMode
import com.yunx.app.ui.screens.isMediaAllowedInSaveMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class R24DualPlatformFixesTest {

    // ---- Item 1: Kotlin source compatibility & independent video vs motion MIME sanitization ----

    @Test
    fun sanitizeParseResult_trailingLambdaBindsToContentTypeProviderAndMotionProviderWorksIndependently() {
        val noExtVideo = VideoMedia(
            kind = VideoMediaKind.VIDEO,
            url = "https://cdn.example.com/stream/no_ext_audio",
            fileName = "v.mp4"
        )
        val audioMotionImg = VideoMedia(
            kind = VideoMediaKind.IMAGE,
            url = "https://cdn.example.com/p1.jpg",
            motionUrl = "https://cdn.example.com/stream/no_ext_motion_audio",
            quality = "Live"
        )
        val realMotionImg = VideoMedia(
            kind = VideoMediaKind.IMAGE,
            url = "https://cdn.example.com/p2.jpg",
            motionUrl = "https://cdn.example.com/stream/real_motion",
            quality = "Live"
        )
        val parsed = VideoParseResult(
            platform = VideoPlatform.DOUYIN,
            url = "https://www.douyin.com/note/1",
            title = "test",
            medias = listOf(noExtVideo, audioMotionImg, realMotionImg)
        )

        // 1) Legacy single trailing lambda MUST bind to contentTypeProvider (drops audio VIDEO, preserves IMAGE.motionUrl)
        val trailingCalledKinds = mutableListOf<VideoMediaKind>()
        val legacyCleaned = AudioMediaGuard.sanitizeParseResult(parsed) { media ->
            trailingCalledKinds += media.kind
            if (media.url.endsWith("no_ext_audio")) "audio/mpeg" else "video/mp4"
        }
        assertEquals(listOf(VideoMediaKind.VIDEO), trailingCalledKinds)
        assertEquals(0, legacyCleaned.medias.count { it.kind == VideoMediaKind.VIDEO })
        assertEquals(2, legacyCleaned.medias.size)
        assertEquals(audioMotionImg.motionUrl, legacyCleaned.medias[0].motionUrl)

        // 2) Legacy two-arg in-parens lambda sanitizeParseResult(raw, { ... }) MUST ALSO bind to contentTypeProvider
        val inParensCalledKinds = mutableListOf<VideoMediaKind>()
        val inParensCleaned = AudioMediaGuard.sanitizeParseResult(parsed, { media ->
            inParensCalledKinds += media.kind
            if (media.url.endsWith("no_ext_audio")) "audio/mpeg" else "video/mp4"
        })
        assertEquals(listOf(VideoMediaKind.VIDEO), inParensCalledKinds)
        assertEquals(0, inParensCleaned.medias.count { it.kind == VideoMediaKind.VIDEO })
        assertEquals(audioMotionImg.motionUrl, inParensCleaned.medias[0].motionUrl)

        // 3) Three-arg overload keeps contentTypeProvider and motionContentTypeProvider strictly independent
        val primarySeenUrls = mutableListOf<String>()
        val motionSeenUrls = mutableListOf<String>()
        val motionCleaned = AudioMediaGuard.sanitizeParseResult(
            parsed,
            { media ->
                primarySeenUrls += media.url
                if (media.url.endsWith("no_ext_audio")) "audio/mpeg" else "video/mp4"
            },
            { media ->
                motionSeenUrls += media.motionUrl
                when (media.motionUrl) {
                    audioMotionImg.motionUrl -> "audio/mpeg"
                    realMotionImg.motionUrl -> "video/mp4"
                    else -> null
                }
            }
        )
        assertEquals(listOf(noExtVideo.url), primarySeenUrls)
        assertEquals(listOf(audioMotionImg.motionUrl, realMotionImg.motionUrl), motionSeenUrls)
        assertEquals(2, motionCleaned.medias.size)
        assertEquals("", motionCleaned.medias[0].motionUrl)
        assertEquals("", motionCleaned.medias[0].quality)
        assertEquals(realMotionImg.motionUrl, motionCleaned.medias[1].motionUrl)

        // Also verify motion-only audio stripping does NOT drop extensionless VIDEO when contentTypeProvider returns video/mp4
        val keepVideoDropAudioMotion = AudioMediaGuard.sanitizeParseResult(
            result = parsed,
            contentTypeProvider = { "video/mp4" },
            motionContentTypeProvider = { media ->
                if (media.motionUrl == audioMotionImg.motionUrl) "audio/mp4" else "video/quicktime"
            }
        )
        assertEquals(1, keepVideoDropAudioMotion.medias.count { it.kind == VideoMediaKind.VIDEO })
        val keptImages = keepVideoDropAudioMotion.medias.filter { it.kind == VideoMediaKind.IMAGE }
        assertEquals("", keptImages[0].motionUrl)
        assertEquals(realMotionImg.motionUrl, keptImages[1].motionUrl)
    }

    @Test
    fun hasReadableVideoSample_isApi24CompatibleRequiresPositiveVideoSampleBoundsMemoryAndAlwaysReleases() {
        data class FakeTrack(
            val mime: String?,
            val sampleSizes: List<Int>,
            val maxInputSizeHint: Int = -1
        )

        class FakeSampleSource(private val tracks: List<FakeTrack>) : VideoTrackSampleSource {
            var closedCount = 0
            val unselectedTracks = mutableListOf<Int>()
            var maxAllocatedCapacitySeen = 0
            private var selectedTrack = -1
            private var sampleCursor = 0

            override val trackCount: Int get() = tracks.size
            override fun getTrackMime(trackIndex: Int): String? = tracks[trackIndex].mime
            override fun getTrackMaxInputSize(trackIndex: Int): Int = tracks[trackIndex].maxInputSizeHint

            override fun selectTrack(trackIndex: Int) {
                selectedTrack = trackIndex
                sampleCursor = 0
            }

            override fun unselectTrack(trackIndex: Int) {
                unselectedTracks += trackIndex
                if (selectedTrack == trackIndex) selectedTrack = -1
            }

            override val sampleTrackIndex: Int
                get() {
                    if (selectedTrack !in tracks.indices) return -1
                    return if (sampleCursor < tracks[selectedTrack].sampleSizes.size) selectedTrack else -1
                }

            override fun readSampleData(buffer: java.nio.ByteBuffer): Int {
                maxAllocatedCapacitySeen = maxOf(maxAllocatedCapacitySeen, buffer.capacity())
                if (selectedTrack !in tracks.indices) return -1
                val samples = tracks[selectedTrack].sampleSizes
                if (sampleCursor >= samples.size) return -1
                val size = samples[sampleCursor]
                if (size < 0) return -1
                // Android MediaExtractor (API 24+) throws IllegalArgumentException when buffer capacity < sample size
                if (size > buffer.capacity()) {
                    throw IllegalArgumentException("buffer capacity ${buffer.capacity()} < sample size $size")
                }
                if (size > 0) {
                    buffer.put(ByteArray(size) { 0x2A })
                }
                return size
            }

            override fun advance(): Boolean {
                if (selectedTrack !in tracks.indices) return false
                sampleCursor++
                return sampleCursor < tracks[selectedTrack].sampleSizes.size
            }

            override fun close() {
                closedCount++
            }
        }

        // 1) Audio-only M4A -> rejected, extractor closed
        val audioOnly = FakeSampleSource(listOf(FakeTrack("audio/mp4a-latm", listOf(1024, 1024))))
        assertFalse(AudioMediaGuard.hasReadableVideoSample({ audioOnly }))
        assertEquals(1, audioOnly.closedCount)

        // 2) Video track with 0 samples or only 0-byte samples -> rejected, unselected & closed
        val emptyVideo = FakeSampleSource(
            listOf(
                FakeTrack("video/avc", emptyList()),
                FakeTrack("video/hevc", listOf(0, 0))
            )
        )
        assertFalse(AudioMediaGuard.hasReadableVideoSample({ emptyVideo }))
        assertEquals(listOf(0, 1), emptyVideo.unselectedTracks)
        assertEquals(1, emptyVideo.closedCount)

        // 3) Normal MP4/MOV whose first keyframe (1.2 MiB) exceeds initial 256 KiB buffer -> grows cleanly and passes
        val normalMovLargeKeyframe = FakeSampleSource(
            listOf(
                FakeTrack("audio/mp4a-latm", listOf(512)),
                FakeTrack("video/quicktime", listOf(1_200_000, 40_000))
            )
        )
        assertTrue(
            AudioMediaGuard.hasReadableVideoSample(
                openSource = { normalMovLargeKeyframe },
                initialBufferBytes = 256 * 1024,
                maxBufferBytes = 4 * 1024 * 1024
            )
        )
        assertTrue(normalMovLargeKeyframe.maxAllocatedCapacitySeen in 1_200_000..(4 * 1024 * 1024))
        assertEquals(listOf(1), normalMovLargeKeyframe.unselectedTracks)
        assertEquals(1, normalMovLargeKeyframe.closedCount)

        // 4) Oversized/corrupt sample exceeding maxBufferBytes with no readable frame -> MUST NOT blindly pass!
        val oversizedUnreadable = FakeSampleSource(
            listOf(FakeTrack("video/avc", listOf(6 * 1024 * 1024)))
        )
        assertFalse(
            "Buffer overflow at max cap must not pass without reading a positive sample",
            AudioMediaGuard.hasReadableVideoSample(
                openSource = { oversizedUnreadable },
                initialBufferBytes = 64 * 1024,
                maxBufferBytes = 512 * 1024
            )
        )
        assertEquals(512 * 1024, oversizedUnreadable.maxAllocatedCapacitySeen)
        assertEquals(1, oversizedUnreadable.closedCount)

        // 5) High-bitrate MOV/MP4 where IDR frame 0 exceeds cap but frame 1 fits -> advances & passes without false rejection
        val movWithSmallerSecondFrame = FakeSampleSource(
            listOf(FakeTrack("video/hevc", listOf(1_000_000, 120_000)))
        )
        assertTrue(
            AudioMediaGuard.hasReadableVideoSample(
                openSource = { movWithSmallerSecondFrame },
                initialBufferBytes = 64 * 1024,
                maxBufferBytes = 512 * 1024
            )
        )
        assertEquals(512 * 1024, movWithSmallerSecondFrame.maxAllocatedCapacitySeen)
        assertEquals(1, movWithSmallerSecondFrame.closedCount)

        // 6) Unexpected runtime exception during read -> returns false and STILL closes extractor
        val throwingClosed = AtomicInteger(0)
        assertFalse(
            AudioMediaGuard.hasReadableVideoSample({
                object : VideoTrackSampleSource {
                    override val trackCount: Int = 1
                    override fun getTrackMime(trackIndex: Int): String = "video/avc"
                    override fun selectTrack(trackIndex: Int) = Unit
                    override fun unselectTrack(trackIndex: Int) = Unit
                    override val sampleTrackIndex: Int = 0
                    override fun readSampleData(buffer: java.nio.ByteBuffer): Int {
                        throw IllegalStateException("corrupt extractor state")
                    }
                    override fun advance(): Boolean = false
                    override fun close() {
                        throwingClosed.incrementAndGet()
                    }
                }
            })
        )
        assertEquals(1, throwingClosed.get())

        // 7) Bytecode-level API 24 compatibility check on compiled DownloadManager classes (no MediaExtractor.getSampleSize)
        val dmBinaryPrefix = DownloadManager::class.java.name.replace('.', '/')
        val codeSourceUrl = checkNotNull(DownloadManager::class.java.protectionDomain?.codeSource?.location)
        val codeSourceFile = File(codeSourceUrl.toURI())
        val dmClassPayloads = mutableListOf<Pair<String, ByteArray>>()
        if (codeSourceFile.isFile) {
            java.util.jar.JarFile(codeSourceFile).use { jar ->
                val entries = jar.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    if (!entry.isDirectory &&
                        (name == "$dmBinaryPrefix.class" ||
                            (name.startsWith("$dmBinaryPrefix$") && name.endsWith(".class")))
                    ) {
                        dmClassPayloads += name to jar.getInputStream(entry).use { it.readBytes() }
                    }
                }
            }
        } else if (codeSourceFile.isDirectory) {
            val pkgDir = File(codeSourceFile, dmBinaryPrefix).parentFile
            pkgDir?.listFiles()?.forEach { f ->
                if (f.isFile &&
                    (f.name == "DownloadManager.class" ||
                        (f.name.startsWith("DownloadManager$") && f.name.endsWith(".class")))
                ) {
                    dmClassPayloads += f.name to f.readBytes()
                }
            }
        }
        assertTrue("Expected compiled DownloadManager class entries", dmClassPayloads.size >= 2)
        val forbiddenMethodUtf8 = "getSampleSize".toByteArray(Charsets.UTF_8)
        for ((entryName, bytes) in dmClassPayloads) {
            assertFalse(
                "Compiled $entryName must not reference API 28+ MediaExtractor.getSampleSize (minSdk 24)",
                indexOfBytes(bytes, forbiddenMethodUtf8) >= 0
            )
        }
    }

    // ---- Item 2: Live Photo real video track validation & DownloadPlatform.VIDEO scoping ----

    @Test
    fun selectValidatedMotionVideoFile_rejectsNonVideoBeforeRemuxAndPreservesValidMovOrMp4() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r24_motion").toFile()
        try {
            val motionFile = File(dir, "motion.bin").apply { writeBytes(ByteArray(32) { 1 }) }
            val remuxedFile = File(dir, "motion.mp4")

            // Case 1: audio-only M4A (no video track) -> rejected BEFORE even calling remuxToMp4
            val remuxCalledForAudio = AtomicBoolean(false)
            val chosenAudio = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = motionFile,
                remuxedFile = remuxedFile,
                remuxToMp4 = { _, dst ->
                    remuxCalledForAudio.set(true)
                    dst.writeBytes(ByteArray(32) { 2 })
                    true
                },
                hasVideoTrack = { false }
            )
            assertNull(chosenAudio)
            assertFalse("Must not remux non-video motion file", remuxCalledForAudio.get())

            // Case 2: valid MOV -> remux succeeds & remuxed output has readable video track -> choose remuxedFile
            val chosenMov = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = motionFile,
                remuxedFile = remuxedFile,
                remuxToMp4 = { _, dst -> dst.writeBytes(ByteArray(32) { 2 }); true },
                hasVideoTrack = { true }
            )
            assertEquals(remuxedFile, chosenMov)

            // Case 3: valid MP4 where remux returns false -> original already validated with video track -> choose motionFile
            remuxedFile.delete()
            val chosenMp4 = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = motionFile,
                remuxedFile = remuxedFile,
                remuxToMp4 = { _, _ -> false },
                hasVideoTrack = { it == motionFile }
            )
            assertEquals(motionFile, chosenMp4)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun evaluateDownloadedMedia_scopesStrictGuardToVideoPlatformAndProtectsCloudDriveAndMp4Fallback() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r25_scope").toFile()
        try {
            // 1) Cloud drive & generic tasks with .mp3 containing non-audio/arbitrary bytes MUST pass through untouched
            val textChunk = File(dir, "cloud.part").apply { writeBytes("<html>cloud file</html>".toByteArray()) }
            for (nonVideoPlatform in listOf(DownloadPlatform.BAIDU, DownloadPlatform.QUARK, DownloadPlatform.GITHUB, DownloadPlatform.MAGNET, "")) {
                assertFalse(
                    AudioMediaGuard.requiresBuiltInAudioValidation(
                        platform = nonVideoPlatform,
                        fileName = "song.mp3",
                        url = "https://pan.example.com/song.mp3",
                        isSpecialPostProcess = false
                    )
                )
                val decision = AudioMediaGuard.evaluateDownloadedMedia(
                    platform = nonVideoPlatform,
                    fileName = "song.mp3",
                    url = "https://pan.example.com/song.mp3",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(textChunk)
                )
                assertEquals(DownloadedMediaGuardDecision.Allow("song.mp3"), decision)
            }

            // 2) VIDEO platform audio task MUST require built-in validation, normal .mp4 does not force bypass
            assertTrue(
                AudioMediaGuard.requiresBuiltInAudioValidation(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "bgm.mp3",
                    url = "https://cdn.example.com/stream",
                    isSpecialPostProcess = false
                )
            )
            assertFalse(
                AudioMediaGuard.requiresBuiltInAudioValidation(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "video.mp4",
                    url = "https://cdn.example.com/video.mp4",
                    isSpecialPostProcess = false
                )
            )

            // 3) VIDEO platform .mp4 fallback when parse probe missed/failed: pure MP3 saved as .mp3, pure M4A saved as .m4a, real MP4 kept as .mp4
            val mp3Chunk = File(dir, "id3.part").apply {
                writeBytes(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, 16) + ByteArray(64))
            }
            assertEquals(
                DownloadedMediaGuardDecision.Allow("work/clip.mp3"),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "work/clip.mp4",
                    url = "https://cdn.example.com/no_ext",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(mp3Chunk)
                )
            )

            val genericIsomM4a = File(dir, "isom_m4a.part").apply {
                writeBytes(buildMinimalIsoBmff("isom", listOf("iso2"), "soun"))
            }
            assertEquals(
                DownloadedMediaGuardDecision.Allow("work.m4a"),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "work.mp4",
                    url = "https://cdn.example.com/no_ext",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(genericIsomM4a)
                )
            )

            // Fake string-concatenated "moov....soun" without valid ISO box structure must NOT trigger .mp4 -> .m4a rename
            val fakeConcatIsom = File(dir, "fake_concat_isom.part").apply {
                writeBytes(buildFtypBox("isom", "iso2") + ByteArray(64) + "moov....trak....hdlr....soun....mp4a".toByteArray())
            }
            assertEquals(
                DownloadedMediaGuardDecision.Allow("work.mp4"),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "work.mp4",
                    url = "https://cdn.example.com/no_ext",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(fakeConcatIsom)
                )
            )

            // Real MP4 video with BOTH video and audio tracks (vide + soun) MUST remain .mp4
            val realMp4Video = File(dir, "real_mp4.part").apply {
                writeBytes(buildMinimalIsoBmff("isom", listOf("iso2", "avc1"), "vide", "soun"))
            }
            assertEquals(
                DownloadedMediaGuardDecision.Allow("work.mp4"),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "work.mp4",
                    url = "https://cdn.example.com/real.mp4",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(realMp4Video)
                )
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Item 3: Real container-based final audio extension, no spoofing, multi-chunk tail & generic isom ----

    @Test
    fun audioValidation_resolvesRealContainerTypeWithoutSpoofingAndRejectsFakePayloads() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r25_audio").toFile()
        try {
            // Actual M4A disguised with .mp3 URL/filename -> renamed to .m4a (preserving folder)
            val m4aFile = File(dir, "m4a.bin").apply {
                writeBytes(buildMinimalIsoBmff("M4A ", listOf("isom", "M4A "), "soun"))
            }
            assertEquals(
                DownloadedMediaGuardDecision.Allow("专辑/bgm.m4a"),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "专辑/bgm.mp3",
                    url = "https://cdn.example.com/wrong.mp3",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(m4aFile)
                )
            )

            // Fake string-concatenated M4A without valid ISO moov/trak/mdia/hdlr box structure MUST be rejected
            val fakeConcatM4a = File(dir, "fake_m4a.bin").apply {
                writeBytes(buildFtypBox("M4A ", "isom", "M4A ") + "moov....trak....hdlr....soun".toByteArray())
            }
            assertEquals(
                DownloadedMediaGuardDecision.Reject(AudioPayloadRejectReason.UNSUPPORTED_OR_INVALID),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "专辑/bgm.m4a",
                    url = "https://cdn.example.com/fake.m4a",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(fakeConcatM4a)
                )
            )

            // Actual MP3 disguised with .m4a filename -> renamed to .mp3
            val mp3File = File(dir, "mp3.bin").apply {
                writeBytes(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, 16) + ByteArray(64))
            }
            assertEquals(
                DownloadedMediaGuardDecision.Allow("bgm.mp3"),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "bgm.m4a",
                    url = "https://cdn.example.com/wrong.m4a",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(mp3File)
                )
            )

            // Other containers (Ogg / FLAC / WAV / ADTS AAC / WebM audio) MUST keep honest extensions, NEVER spoofed as mp3/m4a
            val ogg = "OggS\u0000\u0002\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000vorbis".toByteArray()
            assertEquals("ogg", AudioMediaGuard.validateAudioPayload(ogg, "audio/mpeg", "https://x/a.mp3").detectedExtension)

            val flac = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(), 0, 0, 0, 34)
            assertEquals("flac", AudioMediaGuard.validateAudioPayload(flac, "audio/mpeg", "https://x/a.mp3").detectedExtension)

            val wav = "RIFF\u0024\u0000\u0000\u0000WAVEfmt ".toByteArray()
            assertEquals("wav", AudioMediaGuard.validateAudioPayload(wav, "audio/mp4", "https://x/a.m4a").detectedExtension)

            val adts = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50.toByte(), 0x80.toByte(), 0x02.toByte(), 0x1F.toByte(), 0xFC.toByte())
            assertEquals("aac", AudioMediaGuard.validateAudioPayload(adts, "audio/mpeg", "https://x/a.mp3").detectedExtension)

            val webmAudio = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + "webm....A_OPUS".toByteArray()
            assertEquals("webm", AudioMediaGuard.validateAudioPayload(webmAudio, "audio/mp4", "https://x/a.m4a").detectedExtension)

            // Reject HTML / JSON / plain text / image / video with typed enum reasons
            assertEquals(
                AudioPayloadRejectReason.HTML_OR_XML,
                AudioMediaGuard.validateAudioPayload("<!DOCTYPE html><html>403</html>".toByteArray(), "audio/mpeg", "https://x/a.mp3").rejectReason
            )
            assertEquals(
                AudioPayloadRejectReason.JSON,
                AudioMediaGuard.validateAudioPayload("""{"code":403,"msg":"denied"}""".toByteArray(), "audio/mp4", "https://x/a.m4a").rejectReason
            )
            assertEquals(
                AudioPayloadRejectReason.PLAIN_TEXT,
                AudioMediaGuard.validateAudioPayload("Access denied by upstream CDN server.".toByteArray(), "application/octet-stream", "https://x/a.mp3").rejectReason
            )
            assertEquals(
                AudioPayloadRejectReason.VIDEO,
                AudioMediaGuard.validateAudioPayload(
                    buildMinimalIsoBmff("isom", listOf("iso2", "avc1"), "vide", "soun"),
                    "audio/mp4",
                    "https://x/a.m4a"
                ).rejectReason
            )
            assertEquals(
                AudioPayloadRejectReason.UNSUPPORTED_OR_INVALID,
                AudioMediaGuard.validateAudioPayload(
                    buildFtypBox("isom", "iso2", "avc1") + "moov....trak....hdlr....vide".toByteArray(),
                    "audio/mp4",
                    "https://x/a.m4a"
                ).rejectReason
            )

            // Multi-chunk tail moov across 3 chunks (moov/hdlr split right across c1 & tiny final chunk c2)
            val mdat70k = buildIsoBox("mdat", ByteArray(70_000))
            val tailAudioMoov = buildMoovWithHandlers(listOf("soun"))
            val splitAudioAt = tailAudioMoov.size - 11 // splits right inside hdlr payload/tail
            val c0 = File(dir, "c0").apply { writeBytes(buildFtypBox("isom", "mp42") + mdat70k) }
            val c1 = File(dir, "c1").apply { writeBytes(tailAudioMoov.copyOfRange(0, splitAudioAt)) }
            val c2 = File(dir, "c2").apply { writeBytes(tailAudioMoov.copyOfRange(splitAudioAt, tailAudioMoov.size)) }
            val validGeneric = AudioMediaGuard.validateAudioChunks(listOf(c0, c1, c2))
            assertTrue(validGeneric.isValid)
            assertEquals("m4a", validGeneric.detectedExtension)

            val tailVideoAudioMoov = buildMoovWithHandlers(listOf("vide", "soun"))
            val splitVideoAt = tailVideoAudioMoov.size - 15
            val v1 = File(dir, "v1").apply { writeBytes(tailVideoAudioMoov.copyOfRange(0, splitVideoAt)) }
            val v2 = File(dir, "v2").apply { writeBytes(tailVideoAudioMoov.copyOfRange(splitVideoAt, tailVideoAudioMoov.size)) }
            val invalidVideo = AudioMediaGuard.validateAudioChunks(listOf(c0, v1, v2))
            assertFalse(invalidVideo.isValid)
            assertEquals(AudioPayloadRejectReason.VIDEO, invalidVideo.rejectReason)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun isoBmffStructuredTracks_acceptsM4aWithVideoMetadataRejectsFakeMarkersHandlesVideoWithAudioCrossChunkAndScopesToVideoPlatform() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r27b_iso").toFile()
        try {
            // 1) Valid M4A whose metadata (udta/meta/ilst), handler name, and mdat contain "video", "vide", "avc1", "qt  "
            val metaText = "title=Official Music Video 4K;comment=from video clip vide avc1 hev1 hvc1 qt  ".toByteArray()
            val metaHdlr = buildHdlrBox("mdir", "appl video metadata")
            val udta = buildIsoBox("udta", buildIsoBox("meta", ByteArray(4), metaHdlr, buildIsoBox("ilst", metaText)))
            val taggedM4aBytes = buildFtypBox("M4A ", "isom", "mp42", "M4A ") +
                buildMoovWithHandlers(
                    handlerTypes = listOf("soun"),
                    handlerName = "SoundHandler (extracted from music video / vide)",
                    extraMoovChildren = listOf(udta)
                ) +
                buildIsoBox("mdat", "audio frames mentioning video vide avc1".toByteArray())
            val taggedM4aFile = File(dir, "tagged.m4a").apply { writeBytes(taggedM4aBytes) }

            val validatedM4a = AudioMediaGuard.validateAudioFile(taggedM4aFile, "audio/mp4", "https://cdn.example.com/bgm.m4a")
            assertTrue("Valid M4A with 'video' metadata must not be rejected", validatedM4a.isValid)
            assertEquals("m4a", validatedM4a.detectedExtension)
            assertEquals(
                DownloadedMediaGuardDecision.Allow("song.m4a"),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "song.mp3",
                    url = "https://cdn.example.com/song.mp3",
                    isSpecialPostProcess = false,
                    chunkFiles = listOf(taggedM4aFile)
                )
            )
            assertEquals("m4a", AudioMediaGuard.detectPureAudioFromFile(taggedM4aFile))
            // Must NOT pass Live Photo motion video precheck because it has no real vide track
            assertNull(
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = taggedM4aFile,
                    remuxedFile = File(dir, "remux_tagged.mp4"),
                    remuxToMp4 = { _, _ -> true },
                    hasVideoTrack = { true }
                )
            )

            // 2) Fake placeholder markers: ftyp(isom/M4A) + udta/free/mdat containing "soun"/"mp4a"/"vide" without real trak/mdia/hdlr
            val fakeText = "soun mp4a Opus alac vide avc1 moov trak mdia hdlr".toByteArray()
            val placeholderNoTrak = File(dir, "placeholder.bin").apply {
                writeBytes(
                    buildFtypBox("isom", "mp42", "M4A ") +
                        buildIsoBox("free", fakeText) +
                        buildIsoBox("moov", buildIsoBox("udta", fakeText)) +
                        buildIsoBox("mdat", fakeText)
                )
            }
            val fakeAudioRes = AudioMediaGuard.validateAudioFile(placeholderNoTrak, "audio/mp4", "https://cdn.example.com/fake.m4a")
            assertFalse("Container without real soun hdlr track must be rejected", fakeAudioRes.isValid)
            assertEquals(AudioPayloadRejectReason.UNSUPPORTED_OR_INVALID, fakeAudioRes.rejectReason)
            assertNull(AudioMediaGuard.detectPureAudioFromFile(placeholderNoTrak))
            assertNull(
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = placeholderNoTrak,
                    remuxedFile = File(dir, "remux_fake.mp4"),
                    remuxToMp4 = { _, _ -> true },
                    hasVideoTrack = { true }
                )
            )

            // 3) MP4 video with BOTH video and audio tracks + 64-bit extended mdat (>96 KiB) + moov at tail split across 4 chunks
            val ftyp = buildFtypBox("isom", "iso2", "mp41")
            val extMdatPayload = 96 * 1024
            val extMdatTotal = 16 + extMdatPayload
            val extMdat = ByteArray(extMdatTotal).also { buf ->
                writeInt32BE(buf, 0, 1)
                "mdat".toByteArray().copyInto(buf, 4)
                writeInt64BE(buf, 8, extMdatTotal.toLong())
            }
            val dualMoov = buildMoovWithHandlers(listOf("soun", "vide")) // soun first, vide second!
            val fullDualMp4 = ftyp + extMdat + dualMoov
            val p0 = fullDualMp4.size - dualMoov.size + 6 // inside moov header
            val p1 = fullDualMp4.size - 28                // inside second trak/mdia/hdlr(vide)
            val chunks = listOf(
                File(dir, "dual_0.part").apply { writeBytes(fullDualMp4.copyOfRange(0, 40_000)) },
                File(dir, "dual_1.part").apply { writeBytes(fullDualMp4.copyOfRange(40_000, p0)) },
                File(dir, "dual_2.part").apply { writeBytes(fullDualMp4.copyOfRange(p0, p1)) },
                File(dir, "dual_3.part").apply { writeBytes(fullDualMp4.copyOfRange(p1, fullDualMp4.size)) }
            )
            assertEquals(
                DownloadedMediaGuardDecision.Reject(AudioPayloadRejectReason.VIDEO),
                AudioMediaGuard.evaluateDownloadedMedia(
                    platform = DownloadPlatform.VIDEO,
                    fileName = "bgm.m4a",
                    url = "https://cdn.example.com/disguised_video.m4a",
                    isSpecialPostProcess = false,
                    chunkFiles = chunks
                )
            )
            assertNull("Video with audio track must never be detected as pure audio", AudioMediaGuard.detectPureAudioFromChunks(chunks))

            val fullDualFile = File(dir, "dual_full.mp4").apply { writeBytes(fullDualMp4) }
            assertEquals(
                fullDualFile,
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = fullDualFile,
                    remuxedFile = File(dir, "dual_remux.mp4"),
                    remuxToMp4 = { _, _ -> false },
                    hasVideoTrack = { true }
                )
            )

            // 4) Non-VIDEO platforms (cloud drives) remain completely unaffected even on placeholder/fake containers
            for (cloudPlatform in listOf(DownloadPlatform.BAIDU, DownloadPlatform.QUARK, DownloadPlatform.GITHUB, "")) {
                assertEquals(
                    DownloadedMediaGuardDecision.Allow("cloud_audio.m4a"),
                    AudioMediaGuard.evaluateDownloadedMedia(
                        platform = cloudPlatform,
                        fileName = "cloud_audio.m4a",
                        url = "https://pan.example.com/cloud_audio.m4a",
                        isSpecialPostProcess = false,
                        chunkFiles = listOf(placeholderNoTrak)
                    )
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- Item 4: Mixed-post entry consistency & mode-switch batch generation guard ----

    @Test
    fun mixedPostSaveMode_enforcesCardPreviewSelectedAndBatchWhileKeepingAudioAndBgmIndependent() {
        val image = VideoMedia(kind = VideoMediaKind.IMAGE, url = "https://cdn.example.com/1.jpg")
        val live = VideoMedia(
            kind = VideoMediaKind.IMAGE,
            url = "https://cdn.example.com/2.jpg",
            motionUrl = "https://cdn.example.com/2.mp4"
        )
        val video = VideoMedia(kind = VideoMediaKind.VIDEO, url = "https://cdn.example.com/v.mp4")
        val audio = VideoMedia(kind = VideoMediaKind.AUDIO, url = "https://cdn.example.com/a.mp3")
        val all = listOf(image, live, video, audio)

        // STATIC: images + audio allowed, video disallowed in card/preview/filter
        assertTrue(isMediaAllowedInSaveMode(image, MediaSaveMode.STATIC, showSaveModeSelector = true))
        assertTrue(canDownloadInPreview(live, MediaSaveMode.STATIC, showSaveModeSelector = true))
        assertFalse(isMediaAllowedInSaveMode(video, MediaSaveMode.STATIC, showSaveModeSelector = true))
        assertFalse(canDownloadInPreview(video, MediaSaveMode.STATIC, showSaveModeSelector = true))
        assertTrue(isMediaAllowedInSaveMode(audio, MediaSaveMode.STATIC, showSaveModeSelector = true))
        assertEquals(listOf(image, live, audio), filterAllowedMediasForSaveMode(all, MediaSaveMode.STATIC, true))

        // LIVE_PHOTO: images/live + audio allowed, video disallowed
        assertTrue(isMediaAllowedInSaveMode(live, MediaSaveMode.LIVE_PHOTO, showSaveModeSelector = true))
        assertFalse(isMediaAllowedInSaveMode(video, MediaSaveMode.LIVE_PHOTO, showSaveModeSelector = true))
        assertFalse(canDownloadInPreview(video, MediaSaveMode.LIVE_PHOTO, showSaveModeSelector = true))

        // VIDEO: video + audio allowed, images disallowed in card/preview/filter
        assertFalse(isMediaAllowedInSaveMode(image, MediaSaveMode.VIDEO, showSaveModeSelector = true))
        assertFalse(canDownloadInPreview(image, MediaSaveMode.VIDEO, showSaveModeSelector = true))
        assertTrue(isMediaAllowedInSaveMode(video, MediaSaveMode.VIDEO, showSaveModeSelector = true))
        assertTrue(canDownloadInPreview(video, MediaSaveMode.VIDEO, showSaveModeSelector = true))
        assertEquals(listOf(video, audio), filterAllowedMediasForSaveMode(all, MediaSaveMode.VIDEO, true))

        // Mode switch during in-flight batch prevents stale completion from polluting new mode's batchAddedCount
        val initial = VideoResultDownloadState()
        val oldGen = initial.batchGeneration
        val started = initial.onBatchDownloadAllClick(listOf("img1", "img2")).state
        val switched = started.onSaveModeChanged()
        assertEquals(oldGen + 1L, switched.batchGeneration)
        assertFalse(switched.batchInFlight)
        assertNull(switched.batchAddedCount)

        val newBatch = switched.onBatchDownloadAllClick(listOf("vid1")).state
        assertTrue(newBatch.batchInFlight)
        val newGen = newBatch.batchGeneration

        // Stale oldGen finishes first -> must NOT clear batchInFlight or set batchAddedCount for new mode
        val afterStale = newBatch.completeBatch(
            attemptedKeys = listOf("img1", "img2"),
            succeededKeys = setOf("img1", "img2"),
            all = true,
            expectedGeneration = oldGen
        )
        assertTrue(afterStale.batchInFlight)
        assertNull(afterStale.batchAddedCount)
        assertTrue(afterStale.isQueued("img1"))

        // Current newGen finishes -> updates batchAddedCount to 1 cleanly
        val afterCurrent = afterStale.completeBatch(
            attemptedKeys = listOf("vid1"),
            succeededKeys = setOf("vid1"),
            all = true,
            expectedGeneration = newGen
        )
        assertFalse(afterCurrent.batchInFlight)
        assertEquals(1, afterCurrent.batchAddedCount)
    }

    // ---- Item 4 (Fix 5): Bounded concurrency, dedup, cancellation & REAL VideoHttp.probeContentType tests ----

    @Test
    fun guardAudioAndResolveMusicMime_dedupsBoundsConcurrencyHandlesFailuresAndStripsAudioMotion() = runBlocking {
        val sharedHeaders = mapOf("Referer" to "https://www.douyin.com/")
        val dupUrl = "https://cdn.example.com/shared_audio_stream"
        val medias = buildList {
            add(VideoMedia(kind = VideoMediaKind.VIDEO, url = dupUrl, headers = sharedHeaders))
            add(VideoMedia(kind = VideoMediaKind.VIDEO, url = dupUrl, headers = sharedHeaders))
            add(
                VideoMedia(
                    kind = VideoMediaKind.IMAGE,
                    url = "https://cdn.example.com/p1.jpg",
                    motionUrl = "https://cdn.example.com/motion_is_audio",
                    headers = sharedHeaders
                )
            )
            for (i in 1..6) {
                add(VideoMedia(kind = VideoMediaKind.VIDEO, url = "https://cdn.example.com/v$i", headers = sharedHeaders))
            }
        }
        val parsed = VideoParseResult(
            platform = VideoPlatform.DOUYIN,
            url = "https://www.douyin.com/note/2",
            title = "probe-test",
            medias = medias,
            music = VideoBackgroundMusic(url = dupUrl, title = "BGM", headers = sharedHeaders)
        )

        val probeCalls = AtomicInteger(0)
        val inFlight = AtomicInteger(0)
        val maxObservedConcurrency = AtomicInteger(0)

        val result = VideoParseRepository.guardAudioAndResolveMusicMime(
            result = parsed,
            maxConcurrency = 3
        ) { url, _ ->
            probeCalls.incrementAndGet()
            val cur = inFlight.incrementAndGet()
            maxObservedConcurrency.accumulateAndGet(cur, ::maxOf)
            try {
                delay(30)
                when (url) {
                    dupUrl -> "audio/mpeg"
                    "https://cdn.example.com/motion_is_audio" -> "audio/mp4"
                    "https://cdn.example.com/v1" -> throw RuntimeException("simulated timeout/network error")
                    else -> "video/mp4"
                }
            } finally {
                inFlight.decrementAndGet()
            }
        }

        assertEquals(8, probeCalls.get())
        assertTrue("Expected concurrency <= 3, got ${maxObservedConcurrency.get()}", maxObservedConcurrency.get() <= 3)

        val videos = result.medias.filter { it.kind == VideoMediaKind.VIDEO }
        val images = result.medias.filter { it.kind == VideoMediaKind.IMAGE }
        assertEquals(6, videos.size)
        assertTrue(videos.any { it.url == "https://cdn.example.com/v1" })
        assertEquals(1, images.size)
        assertEquals("", images[0].motionUrl)
        assertEquals("audio/mpeg", result.music?.mimeType)
    }

    @Test
    fun videoHttpProbeContentType_headFallbackToRangeClosesAllResponses() = runBlocking {
        val openBodies = AtomicInteger(0)
        val methodsSeen = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                synchronized(methodsSeen) { methodsSeen += "${req.method}:${req.header("Range").orEmpty()}" }
                if (req.method == "HEAD") {
                    buildTrackedResponse(req, 405, null, openBodies)
                } else {
                    buildTrackedResponse(req, 206, "audio/mpeg", openBodies)
                }
            })
            .build()

        val ct = VideoHttp.probeContentType(
            url = "https://probe.example.com/stream",
            headers = mapOf("Referer" to "https://www.douyin.com/"),
            clientProvider = { client },
            timeoutMs = 2_000L
        )
        assertEquals("audio/mpeg", ct)
        assertEquals(listOf("HEAD:", "GET:bytes=0-0"), methodsSeen)
        assertEquals("Every OkHttp ResponseBody must be closed", 0, openBodies.get())
    }

    @Test
    fun videoHttpProbeContentType_slowResponseTimesOutPromptlyWithoutLeakingResponse() = runBlocking {
        val openBodies = AtomicInteger(0)
        val interrupted = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                try {
                    Thread.sleep(2_000L)
                } catch (_: InterruptedException) {
                    interrupted.set(true)
                    throw IOException("cancelled")
                }
                buildTrackedResponse(req, 200, "video/mp4", openBodies)
            })
            .build()

        val startMs = System.currentTimeMillis()
        val ct = VideoHttp.probeContentType(
            url = "https://probe.example.com/slow",
            clientProvider = { client },
            timeoutMs = 250L
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNull(ct)
        assertTrue("Expected timeout promptly (<1500ms), took ${elapsedMs}ms", elapsedMs < 1_500L)
        // Give dispatcher a brief moment if background call finishes tearing down
        delay(80)
        assertEquals("Timed-out probe must not leak ResponseBody", 0, openBodies.get())
    }

    @Test
    fun videoHttpProbeContentType_cancellationPropagatesAndCancelsCallWithoutLeaking() = runBlocking {
        val openBodies = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val callObservedCancel = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val call = chain.call()
                started.complete(Unit)
                val deadline = System.currentTimeMillis() + 3_000L
                while (System.currentTimeMillis() < deadline) {
                    if (call.isCanceled()) {
                        callObservedCancel.set(true)
                        break
                    }
                    try {
                        Thread.sleep(20L)
                    } catch (_: InterruptedException) {
                        callObservedCancel.set(true)
                        break
                    }
                }
                // Even if an interceptor returns a Response right after cancellation,
                // VideoHttp.executeProbeContentType MUST close it synchronously in onResponse.
                buildTrackedResponse(req, 200, "video/mp4", openBodies)
            })
            .build()

        val job = async {
            VideoHttp.probeContentType(
                url = "https://probe.example.com/cancel",
                clientProvider = { client },
                timeoutMs = 3_000L
            )
        }
        withTimeout(2_000L) { started.await() }
        job.cancel()
        var cancelled = false
        try {
            job.await()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("CancellationException must propagate", cancelled)
        // Wait briefly for interceptor thread to observe cancel and return tracked response
        val waitUntil = System.currentTimeMillis() + 1_000L
        while (!callObservedCancel.get() && System.currentTimeMillis() < waitUntil) {
            delay(20)
        }
        delay(50)
        assertTrue("Underlying OkHttp Call must be cancelled", callObservedCancel.get())
        assertEquals("Cancelled probe must not leak ResponseBody", 0, openBodies.get())
    }

    @Test
    fun videoHttpProbeContentType_stripsCookieAndAuthorizationOnCrossHostOrDowngradeAndHandlesInvalidHeaders() = runBlocking {
        val openBodies = AtomicInteger(0)
        val seenRequests = mutableListOf<Triple<String, String?, String?>>() // (url, Cookie, Authorization)
        val seenReferers = mutableListOf<String?>()

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val urlStr = req.url.toString()
                synchronized(seenRequests) {
                    seenRequests += Triple(urlStr, req.header("Cookie"), req.header("Authorization"))
                    seenReferers += req.header("Referer")
                }
                when (urlStr) {
                    "https://video.weibo.com/media/play?id=1" ->
                        buildTrackedResponse(req, 302, null, openBodies, location = "https://cdn.other-host.example/live.mp4")
                    "https://cdn.other-host.example/live.mp4" ->
                        buildTrackedResponse(req, 200, "video/mp4", openBodies)
                    "https://weibo.com/same-origin-a" ->
                        buildTrackedResponse(req, 302, null, openBodies, location = "/same-origin-b")
                    "https://weibo.com/same-origin-b" ->
                        buildTrackedResponse(req, 200, "audio/mpeg", openBodies)
                    "https://weibo.com/downgrade-a" ->
                        buildTrackedResponse(req, 302, null, openBodies, location = "http://weibo.com/downgrade-b")
                    "http://weibo.com/downgrade-b" ->
                        buildTrackedResponse(req, 200, "audio/mp4", openBodies)
                    else -> buildTrackedResponse(req, 404, null, openBodies)
                }
            })
            .build()

        val authHeaders = mapOf(
            "Cookie" to "SUB=TOP_SECRET_COOKIE",
            "Authorization" to "Bearer SECRET_TOKEN",
            "Referer" to "https://weibo.com/"
        )

        // 1) Cross-host 302 MUST strip Cookie and Authorization while preserving Referer and closing all responses
        val crossCt = VideoHttp.probeContentType(
            url = "https://video.weibo.com/media/play?id=1",
            headers = authHeaders,
            clientProvider = { client },
            timeoutMs = 2_000L
        )
        assertEquals("video/mp4", crossCt)
        assertEquals(2, seenRequests.size)
        assertEquals("SUB=TOP_SECRET_COOKIE", seenRequests[0].second)
        assertEquals("Bearer SECRET_TOKEN", seenRequests[0].third)
        assertNull("Cross-host redirect MUST strip Cookie", seenRequests[1].second)
        assertNull("Cross-host redirect MUST strip Authorization", seenRequests[1].third)
        assertEquals("https://weibo.com/", seenReferers[1])
        assertEquals(0, openBodies.get())

        // 2) Same-origin relative redirect keeps Cookie cleanly
        seenRequests.clear()
        val sameCt = VideoHttp.probeContentType(
            url = "https://weibo.com/same-origin-a",
            headers = authHeaders,
            clientProvider = { client },
            timeoutMs = 2_000L
        )
        assertEquals("audio/mpeg", sameCt)
        assertEquals("SUB=TOP_SECRET_COOKIE", seenRequests[1].second)
        assertEquals(0, openBodies.get())

        // 3) HTTPS -> HTTP downgrade on same host MUST strip Cookie and Authorization
        seenRequests.clear()
        val downCt = VideoHttp.probeContentType(
            url = "https://weibo.com/downgrade-a",
            headers = authHeaders,
            clientProvider = { client },
            timeoutMs = 2_000L
        )
        assertEquals("audio/mp4", downCt)
        assertNull("HTTPS->HTTP downgrade MUST strip Cookie", seenRequests[1].second)
        assertNull("HTTPS->HTTP downgrade MUST strip Authorization", seenRequests[1].third)
        assertEquals(0, openBodies.get())

        // 4) Malformed header characters MUST NOT throw IllegalArgumentException out of probeContentType
        val invalidHeaderCt = VideoHttp.probeContentType(
            url = "https://weibo.com/same-origin-b",
            headers = mapOf("X-Bad\r\nName" to "value", "X-Bad-Val" to "中文\n非法", "Referer" to "https://weibo.com/"),
            clientProvider = { client },
            timeoutMs = 2_000L
        )
        assertEquals("audio/mpeg", invalidHeaderCt)
        assertEquals(0, openBodies.get())
    }

    @Test
    fun audioMediaGuard_rejectsId3TextUtf16BomReservedAdtsAndHevcMkvVideo() {
        val id3PlainText = "ID3 error: forbidden upstream response".toByteArray(Charsets.US_ASCII)
        assertFalse(AudioMediaGuard.validateAudioPayload(id3PlainText, "audio/mpeg", "https://cdn.example.com/a.mp3").isValid)

        val utf16LeJson = byteArrayOf(
            0xFF.toByte(), 0xFE.toByte(),
            '{'.code.toByte(), 0x00, '"'.code.toByte(), 0x00, 'e'.code.toByte(), 0x00, 'r'.code.toByte(), 0x00
        )
        val utf16Res = AudioMediaGuard.validateAudioPayload(utf16LeJson, "application/octet-stream", "https://cdn.example.com/a.mp3")
        assertFalse(utf16Res.isValid)
        assertEquals(AudioPayloadRejectReason.PLAIN_TEXT, utf16Res.rejectReason)

        // Reserved ADTS sampleFreqIdx = 13 (0b1101 -> byte2 = 0x34)
        val reservedAdts = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x34, 0x80.toByte(), 0x02, 0x1F, 0xFC.toByte())
        assertFalse(AudioMediaGuard.validateAudioPayload(reservedAdts, "audio/aac", "https://cdn.example.com/a.aac").isValid)

        // EBML MKV with V_MPEGH (HEVC) video codec MUST be rejected as VIDEO
        val hevcMkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + "matroska....V_MPEGH/ISO/HEVC".toByteArray()
        val hevcRes = AudioMediaGuard.validateAudioPayload(hevcMkv, "audio/webm", "https://cdn.example.com/a.mka")
        assertFalse(hevcRes.isValid)
        assertEquals(AudioPayloadRejectReason.VIDEO, hevcRes.rejectReason)
    }

    @Test
    fun selectValidatedMotionVideoFile_prefersNativeStandardMp4WithoutRemuxPreservesNegativePtsAudioRejectsEmptyStblRemuxAndRemuxesMovOrFragmented() {
        val dir = java.nio.file.Files.createTempDirectory("yunx_r33b_motion_mp4").toFile()
        try {
            // 1) Standard unfragmented MP4 with video + negative-PTS elst AAC audio (named motion.bin without .mp4 ext):
            //    MUST validate hasVideoTrack first, return motionFile directly, NEVER invoke remuxToMp4, and preserve bytes/tracks.
            val negPtsElst = buildElstBox(segmentDuration = 10_031, mediaTime = 2048) // priming delay -> negative initial PTS
            val sounTrak = buildFullMediaTrak(
                handlerType = "soun",
                sampleEntryFourCc = "mp4a",
                sampleSizes = listOf(371, 372, 330),
                extraTrakChildren = listOf(buildIsoBox("edts", negPtsElst))
            )
            val videTrak = buildFullMediaTrak(
                handlerType = "vide",
                sampleEntryFourCc = "avc1",
                sampleSizes = listOf(97_687, 11_621, 576),
                extraTrakChildren = listOf(buildIsoBox("edts", buildElstBox(10_000, 1024)))
            )
            val standardDualMp4Bytes = buildFtypBox("isom", "isom", "iso2", "avc1", "mp41") +
                buildIsoBox("moov", sounTrak, videTrak) +
                buildIsoBox("mdat", ByteArray(256) { (it and 0xFF).toByte() })
            val standardDualFile = File(dir, "motion.bin").apply { writeBytes(standardDualMp4Bytes) }
            val remuxCallsDual = AtomicInteger(0)
            val hasVideoCallsDual = AtomicInteger(0)
            val chosenDual = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = standardDualFile,
                remuxedFile = File(dir, "unused_remux_dual.mp4"),
                remuxToMp4 = { _, _ ->
                    remuxCallsDual.incrementAndGet()
                    true
                },
                hasVideoTrack = { f ->
                    if (f == standardDualFile) hasVideoCallsDual.incrementAndGet()
                    true
                }
            )
            assertEquals(standardDualFile, chosenDual)
            assertEquals(1, hasVideoCallsDual.get())
            assertEquals("Standard unfragmented MP4 must skip remuxToMp4", 0, remuxCallsDual.get())
            assertTrue("Original negative-PTS audio & video bytes must remain untouched", standardDualFile.readBytes().contentEquals(standardDualMp4Bytes))

            // 2) Legitimate silent/mute standard MP4 (mp41/mp42, stsz & compact stz2, including tail-moov + 64-bit mdat):
            //    MUST also pass directly without invoking remuxToMp4.
            val silentStszMp4 = File(dir, "silent_mp42.bin").apply {
                writeBytes(
                    buildFtypBox("mp42", "isom", "mp42") +
                        buildIsoBox("moov", buildFullMediaTrak("vide", "avc1", listOf(4096, 1024))) +
                        buildIsoBox("mdat", ByteArray(64) { 7 })
                )
            }
            val remuxCallsSilent = AtomicInteger(0)
            assertEquals(
                silentStszMp4,
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = silentStszMp4,
                    remuxedFile = File(dir, "unused_remux_silent.mp4"),
                    remuxToMp4 = { _, _ -> remuxCallsSilent.incrementAndGet(); true },
                    hasVideoTrack = { it == silentStszMp4 }
                )
            )
            assertEquals(0, remuxCallsSilent.get())

            val ext64Mdat = ByteArray(16 + 128).also { buf ->
                writeInt32BE(buf, 0, 1)
                "mdat".toByteArray().copyInto(buf, 4)
                writeInt64BE(buf, 8, (16 + 128).toLong())
            }
            val silentStz2TailMoov = File(dir, "silent_stz2_tail.bin").apply {
                writeBytes(
                    buildFtypBox("mp41", "isom", "mp41") +
                        ext64Mdat +
                        buildIsoBox("moov", buildFullMediaTrak("vide", "hvc1", listOf(120, 80), useCompactStz2 = true))
                )
            }
            val remuxCallsStz2 = AtomicInteger(0)
            assertEquals(
                silentStz2TailMoov,
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = silentStz2TailMoov,
                    remuxedFile = File(dir, "unused_remux_stz2.mp4"),
                    remuxToMp4 = { _, _ -> remuxCallsStz2.incrementAndGet(); true },
                    hasVideoTrack = { it == silentStz2TailMoov }
                )
            )
            assertEquals(0, remuxCallsStz2.get())

            // 3) Reject unreadable video, fake/empty video sample table, disguised pure audio, and brand-only empty mdat:
            // 3a) Structurally valid standard MP4 whose MediaExtractor sample check fails -> null & no remux
            val remuxCallsUnreadable = AtomicInteger(0)
            assertNull(
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = standardDualFile,
                    remuxedFile = File(dir, "unreadable_remux.mp4"),
                    remuxToMp4 = { _, _ -> remuxCallsUnreadable.incrementAndGet(); true },
                    hasVideoTrack = { false }
                )
            )
            assertEquals(0, remuxCallsUnreadable.get())

            // 3b) Fake video MP4 with empty stbl or stsz(sample_count=0) -> rejected by precheck even if hasVideoTrack returns true
            val emptyVideoStblFile = File(dir, "fake_empty_vide_stbl.mp4").apply {
                writeBytes(
                    buildFtypBox("isom", "mp42") +
                        buildIsoBox(
                            "moov",
                            buildIsoBox("trak", buildIsoBox("mdia", buildHdlrBox("vide"), buildIsoBox("minf", buildIsoBox("stbl"))))
                        ) +
                        buildIsoBox("mdat", ByteArray(32) { 1 })
                )
            }
            assertNull(
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = emptyVideoStblFile,
                    remuxedFile = File(dir, "fake_empty_vide_remux.mp4"),
                    remuxToMp4 = { _, _ -> true },
                    hasVideoTrack = { true }
                )
            )

            val zeroSampleVideoFile = File(dir, "fake_zero_sample_vide.mp4").apply {
                writeBytes(
                    buildFtypBox("isom", "mp42") +
                        buildIsoBox("moov", buildFullMediaTrak("vide", "avc1", emptyList())) +
                        buildIsoBox("mdat", ByteArray(32) { 1 })
                )
            }
            assertNull(
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = zeroSampleVideoFile,
                    remuxedFile = File(dir, "fake_zero_vide_remux.mp4"),
                    remuxToMp4 = { _, _ -> true },
                    hasVideoTrack = { true }
                )
            )

            // 3c) Disguised pure-audio isom container with non-empty soun stsd/stsz & mdat -> rejected before remux
            val disguisedAudioIsom = File(dir, "audio_only_disguised.mp4").apply {
                writeBytes(
                    buildFtypBox("isom", "iso2", "mp41") +
                        buildIsoBox("moov", buildFullMediaTrak("soun", "mp4a", listOf(371, 372))) +
                        buildIsoBox("mdat", ByteArray(64) { 2 })
                )
            }
            val remuxCallsAudioIsom = AtomicInteger(0)
            assertNull(
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = disguisedAudioIsom,
                    remuxedFile = File(dir, "audio_isom_remux.mp4"),
                    remuxToMp4 = { _, _ -> remuxCallsAudioIsom.incrementAndGet(); true },
                    hasVideoTrack = { true }
                )
            )
            assertEquals(0, remuxCallsAudioIsom.get())

            // 3d) Standard brand + non-empty sample table metadata BUT 0-byte mdat -> must NOT bypass remux as valid MP4
            val emptyMdatMp4 = File(dir, "empty_mdat.mp4").apply {
                writeBytes(
                    buildFtypBox("isom", "mp42") +
                        buildIsoBox("moov", buildFullMediaTrak("vide", "avc1", listOf(1024))) +
                        buildIsoBox("mdat")
                )
            }
            val remuxCallsEmptyMdat = AtomicInteger(0)
            assertNull(
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = emptyMdatMp4,
                    remuxedFile = File(dir, "empty_mdat_remux.mp4"),
                    remuxToMp4 = { _, _ -> remuxCallsEmptyMdat.incrementAndGet(); false },
                    hasVideoTrack = { false }
                )
            )
            assertEquals(0, remuxCallsEmptyMdat.get())

            // 4) R32G regression: QuickTime .mov goes through remuxToMp4; if remuxedFile has an empty 8-byte stbl on soun
            //    (or 0-sample soun stsz), MUST NOT adopt broken remuxedFile and MUST fall back to validated motionFile!
            val validMovBytes = buildFtypBox("qt  ", "qt  ") +
                buildIsoBox("moov", sounTrak, videTrak) +
                buildIsoBox("mdat", ByteArray(128) { 9 })
            val validMovFile = File(dir, "weibo_live.mov").apply { writeBytes(validMovBytes) }
            val brokenR32gRemuxBytes = buildFtypBox("mp42", "isom", "mp42") +
                buildIsoBox("mdat", ByteArray(128) { 9 }) +
                buildIsoBox(
                    "moov",
                    buildIsoBox("trak", buildIsoBox("mdia", buildHdlrBox("soun"), buildIsoBox("minf", buildIsoBox("stbl")))),
                    videTrak
                )
            val remuxBrokenOut = File(dir, "r32g_broken_remux.mp4")
            val remuxCallsBroken = AtomicInteger(0)
            val chosenOnEmptyStblRemux = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = validMovFile,
                remuxedFile = remuxBrokenOut,
                remuxToMp4 = { _, dst ->
                    remuxCallsBroken.incrementAndGet()
                    dst.writeBytes(brokenR32gRemuxBytes)
                    true
                },
                hasVideoTrack = { true }
            )
            assertEquals(1, remuxCallsBroken.get())
            assertEquals("Must not adopt remuxed MP4 with empty audio stbl; must fall back to validated source", validMovFile, chosenOnEmptyStblRemux)

            val zeroAudioSamplesRemuxBytes = buildFtypBox("mp42", "isom", "mp42") +
                buildIsoBox("mdat", ByteArray(128) { 9 }) +
                buildIsoBox("moov", buildFullMediaTrak("soun", "mp4a", emptyList()), videTrak)
            val chosenOnZeroAudioRemux = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = validMovFile,
                remuxedFile = File(dir, "zero_audio_remux.mp4"),
                remuxToMp4 = { _, dst -> dst.writeBytes(zeroAudioSamplesRemuxBytes); true },
                hasVideoTrack = { true }
            )
            assertEquals(validMovFile, chosenOnZeroAudioRemux)

            // 5) QuickTime .mov (both qt major_brand and qt in compatible_brands) still invokes remuxToMp4 and adopts clean MP4
            val cleanRemuxOut = File(dir, "clean_remux.mp4")
            val remuxCallsCleanMov = AtomicInteger(0)
            val chosenCleanMov = AudioMediaGuard.selectValidatedMotionVideoFile(
                motionFile = validMovFile,
                remuxedFile = cleanRemuxOut,
                remuxToMp4 = { _, dst ->
                    remuxCallsCleanMov.incrementAndGet()
                    dst.writeBytes(standardDualMp4Bytes)
                    true
                },
                hasVideoTrack = { true }
            )
            assertEquals(1, remuxCallsCleanMov.get())
            assertEquals(cleanRemuxOut, chosenCleanMov)

            val hybridQtCompatFile = File(dir, "hybrid_qt.bin").apply {
                writeBytes(
                    buildFtypBox("isom", "isom", "qt  ") +
                        buildIsoBox("moov", videTrak) +
                        buildIsoBox("mdat", ByteArray(64) { 3 })
                )
            }
            val remuxCallsHybridQt = AtomicInteger(0)
            assertEquals(
                cleanRemuxOut,
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = hybridQtCompatFile,
                    remuxedFile = cleanRemuxOut,
                    remuxToMp4 = { _, dst -> remuxCallsHybridQt.incrementAndGet(); dst.writeBytes(standardDualMp4Bytes); true },
                    hasVideoTrack = { true }
                )
            )
            assertEquals(1, remuxCallsHybridQt.get())

            val headerlessMovFile = File(dir, "headerless_qt.mov").apply {
                writeBytes(
                    buildIsoBox("wide") +
                        buildIsoBox("mdat", ByteArray(64) { 4 }) +
                        buildIsoBox("moov", videTrak)
                )
            }
            val remuxCallsHeaderlessMov = AtomicInteger(0)
            assertEquals(
                cleanRemuxOut,
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = headerlessMovFile,
                    remuxedFile = cleanRemuxOut,
                    remuxToMp4 = { _, dst -> remuxCallsHeaderlessMov.incrementAndGet(); dst.writeBytes(standardDualMp4Bytes); true },
                    hasVideoTrack = { true }
                )
            )
            assertEquals(1, remuxCallsHeaderlessMov.get())

            // 6) Fragmented MP4s (mvex, moof, styp) MUST NOT bypass remux; they still invoke remuxToMp4
            val fragmentedMvexMoof = File(dir, "frag_mvex_moof.mp4").apply {
                val initVideTrak = buildFullMediaTrak("vide", "avc1", emptyList()) // fMP4 init moov has 0 stsz samples
                writeBytes(
                    buildFtypBox("isom", "iso2", "mp41") +
                        buildIsoBox("moov", initVideTrak, buildIsoBox("mvex", ByteArray(16))) +
                        buildIsoBox("moof", ByteArray(24)) +
                        buildIsoBox("mdat", ByteArray(96) { 5 })
                )
            }
            val remuxCallsFrag1 = AtomicInteger(0)
            assertEquals(
                cleanRemuxOut,
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = fragmentedMvexMoof,
                    remuxedFile = cleanRemuxOut,
                    remuxToMp4 = { _, dst -> remuxCallsFrag1.incrementAndGet(); dst.writeBytes(standardDualMp4Bytes); true },
                    hasVideoTrack = { true }
                )
            )
            assertEquals(1, remuxCallsFrag1.get())

            val fragmentedWithStyp = File(dir, "frag_styp.mp4").apply {
                writeBytes(
                    buildFtypBox("isom", "mp42") +
                        buildIsoBox("moov", videTrak) +
                        buildIsoBox("styp", "msdh\u0000\u0000\u0000\u0000msdhmsix".toByteArray()) +
                        buildIsoBox("mdat", ByteArray(96) { 6 })
                )
            }
            val remuxCallsFrag2 = AtomicInteger(0)
            assertEquals(
                cleanRemuxOut,
                AudioMediaGuard.selectValidatedMotionVideoFile(
                    motionFile = fragmentedWithStyp,
                    remuxedFile = cleanRemuxOut,
                    remuxToMp4 = { _, dst -> remuxCallsFrag2.incrementAndGet(); dst.writeBytes(standardDualMp4Bytes); true },
                    hasVideoTrack = { true }
                )
            )
            assertEquals(1, remuxCallsFrag2.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun buildTrackedResponse(
        request: okhttp3.Request,
        code: Int,
        contentType: String?,
        openBodies: AtomicInteger,
        location: String? = null
    ): Response {
        openBodies.incrementAndGet()
        val closed = AtomicBoolean(false)
        val body = object : ResponseBody() {
            override fun contentType() = contentType?.toMediaType()
            override fun contentLength() = 0L
            override fun source(): BufferedSource = Buffer()
            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    openBodies.decrementAndGet()
                }
            }
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else if (code in 300..399) "Found" else "ERR")
            .apply {
                if (contentType != null) header("Content-Type", contentType)
                if (location != null) header("Location", location)
            }
            .body(body)
            .build()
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
        val payloadLen = payloads.sumOf { it.size }
        val total = 8 + payloadLen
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

    private fun buildHdlrBox(handlerType: String, handlerName: String = "Handler"): ByteArray {
        val nameBytes = (handlerName + "\u0000").toByteArray(Charsets.UTF_8)
        val payload = ByteArray(24 + nameBytes.size)
        handlerType.toByteArray(Charsets.US_ASCII).copyInto(payload, 8, 0, 4)
        nameBytes.copyInto(payload, 24)
        return buildIsoBox("hdlr", payload)
    }

    private fun buildMoovWithHandlers(
        handlerTypes: List<String>,
        handlerName: String = "Handler",
        extraMoovChildren: List<ByteArray> = emptyList()
    ): ByteArray {
        val traks = handlerTypes.map { h ->
            buildIsoBox("trak", buildIsoBox("mdia", buildHdlrBox(h, handlerName)))
        }
        return buildIsoBox("moov", *(traks + extraMoovChildren).toTypedArray())
    }

    private fun buildMinimalIsoBmff(
        majorBrand: String,
        compatBrands: List<String>,
        vararg handlerTypes: String
    ): ByteArray {
        val ftyp = buildFtypBox(majorBrand, *compatBrands.toTypedArray())
        val moov = buildMoovWithHandlers(handlerTypes.toList())
        val mdat = buildIsoBox("mdat", byteArrayOf(0, 1, 2, 3))
        return ftyp + moov + mdat
    }

    private fun buildElstBox(segmentDuration: Int, mediaTime: Int): ByteArray {
        val full = ByteArray(20) // version/flags(4) + entry_count(4) + segment_duration(4) + media_time(4) + rate(4)
        writeInt32BE(full, 4, 1)
        writeInt32BE(full, 8, segmentDuration)
        writeInt32BE(full, 12, mediaTime)
        writeInt32BE(full, 16, 0x00010000)
        return buildIsoBox("elst", full)
    }

    private fun buildStsdBox(sampleEntryFourCc: String): ByteArray {
        val sampleEntry = buildIsoBox(sampleEntryFourCc, ByteArray(28))
        val header = ByteArray(8).also { writeInt32BE(it, 4, 1) } // version/flags + entry_count=1
        return buildIsoBox("stsd", header, sampleEntry)
    }

    private fun buildStszBox(sampleSizes: List<Int>): ByteArray {
        val payload = ByteArray(12 + sampleSizes.size * 4)
        writeInt32BE(payload, 4, 0) // variable sample size
        writeInt32BE(payload, 8, sampleSizes.size)
        sampleSizes.forEachIndexed { idx, sz ->
            writeInt32BE(payload, 12 + idx * 4, sz)
        }
        return buildIsoBox("stsz", payload)
    }

    private fun buildStz2Box(sampleSizes: List<Int>): ByteArray {
        val payload = ByteArray(12 + sampleSizes.size * 2)
        payload[7] = 16 // 16-bit field_size
        writeInt32BE(payload, 8, sampleSizes.size)
        sampleSizes.forEachIndexed { idx, sz ->
            val off = 12 + idx * 2
            payload[off] = ((sz ushr 8) and 0xFF).toByte()
            payload[off + 1] = (sz and 0xFF).toByte()
        }
        return buildIsoBox("stz2", payload)
    }

    private fun buildFullMediaTrak(
        handlerType: String,
        sampleEntryFourCc: String,
        sampleSizes: List<Int>,
        useCompactStz2: Boolean = false,
        extraTrakChildren: List<ByteArray> = emptyList()
    ): ByteArray {
        val stsd = buildStsdBox(sampleEntryFourCc)
        val sizeBox = if (useCompactStz2) buildStz2Box(sampleSizes) else buildStszBox(sampleSizes)
        val stbl = buildIsoBox("stbl", stsd, sizeBox)
        val minf = buildIsoBox("minf", stbl)
        val mdia = buildIsoBox("mdia", buildHdlrBox(handlerType), minf)
        return buildIsoBox("trak", *(extraTrakChildren + mdia).toTypedArray())
    }

    private fun writeInt32BE(buf: ByteArray, off: Int, value: Int) {
        buf[off] = ((value ushr 24) and 0xFF).toByte()
        buf[off + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[off + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[off + 3] = (value and 0xFF).toByte()
    }

    private fun writeInt64BE(buf: ByteArray, off: Int, value: Long) {
        writeInt32BE(buf, off, (value ushr 32).toInt())
        writeInt32BE(buf, off + 4, (value and 0xFFFFFFFFL).toInt())
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
