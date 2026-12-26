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
        val legacyCleaned = AudioMediaGuard.sanitizeParseResult(parsed) { media ->
            if (media.url.endsWith("no_ext_audio")) "audio/mpeg" else "video/mp4"
        }
        assertEquals(0, legacyCleaned.medias.count { it.kind == VideoMediaKind.VIDEO })
        assertEquals(2, legacyCleaned.medias.size)
        assertEquals(audioMotionImg.motionUrl, legacyCleaned.medias[0].motionUrl)

        // 2) Named motionContentTypeProvider independently strips extensionless audio motionUrl
        val motionCleaned = AudioMediaGuard.sanitizeParseResult(
            result = parsed,
            motionContentTypeProvider = { media ->
                when (media.motionUrl) {
                    audioMotionImg.motionUrl -> "audio/mpeg"
                    realMotionImg.motionUrl -> "video/mp4"
                    else -> null
                }
            },
            contentTypeProvider = { media ->
                if (media.url.endsWith("no_ext_audio")) "audio/mpeg" else "video/mp4"
            }
        )
        assertEquals(2, motionCleaned.medias.size)
        assertEquals("", motionCleaned.medias[0].motionUrl)
        assertEquals("", motionCleaned.medias[0].quality)
        assertEquals(realMotionImg.motionUrl, motionCleaned.medias[1].motionUrl)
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
                writeBytes(buildFtypBox("isom", "iso2") + ByteArray(64) + "moov....trak....hdlr....soun....mp4a".toByteArray())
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

            val realMp4Video = File(dir, "real_mp4.part").apply {
                writeBytes(buildFtypBox("isom", "iso2", "avc1") + "moov....trak....hdlr....vide....soun".toByteArray())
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
                writeBytes(buildFtypBox("M4A ", "isom", "M4A ") + "moov....trak....hdlr....soun".toByteArray())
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
                    buildFtypBox("isom", "iso2", "avc1") + "moov....trak....hdlr....vide".toByteArray(),
                    "audio/mp4",
                    "https://x/a.m4a"
                ).rejectReason
            )

            // Multi-chunk tail reading across 3 chunks (tiny final chunk): catches both valid generic isom M4A and moov-at-end MP4 video
            val c0 = File(dir, "c0").apply { writeBytes(buildFtypBox("isom", "mp42") + ByteArray(70_000) { 0 }) }
            val c1 = File(dir, "c1").apply { writeBytes("moov....trak....hdlr....soun".toByteArray()) }
            val c2 = File(dir, "c2").apply { writeBytes("....mp4a1234".toByteArray()) }
            val validGeneric = AudioMediaGuard.validateAudioChunks(listOf(c0, c1, c2))
            assertTrue(validGeneric.isValid)
            assertEquals("m4a", validGeneric.detectedExtension)

            val v1 = File(dir, "v1").apply { writeBytes("moov....trak....hdlr....vide".toByteArray()) }
            val v2 = File(dir, "v2").apply { writeBytes("....avc15678".toByteArray()) }
            val invalidVideo = AudioMediaGuard.validateAudioChunks(listOf(c0, v1, v2))
            assertFalse(invalidVideo.isValid)
            assertEquals(AudioPayloadRejectReason.VIDEO, invalidVideo.rejectReason)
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

    private fun buildTrackedResponse(
        request: okhttp3.Request,
        code: Int,
        contentType: String?,
        openBodies: AtomicInteger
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
            .message(if (code in 200..299) "OK" else "ERR")
            .apply { if (contentType != null) header("Content-Type", contentType) }
            .body(body)
            .build()
    }

    private fun buildFtypBox(majorBrand: String, vararg compatBrands: String): ByteArray {
        val size = 16 + compatBrands.size * 4
        val buf = ByteArray(size)
        buf[0] = ((size ushr 24) and 0xFF).toByte()
        buf[1] = ((size ushr 16) and 0xFF).toByte()
        buf[2] = ((size ushr 8) and 0xFF).toByte()
        buf[3] = (size and 0xFF).toByte()
        "ftyp".toByteArray().copyInto(buf, 4)
        majorBrand.toByteArray().copyInto(buf, 8)
        compatBrands.forEachIndexed { idx, brand ->
            brand.toByteArray().copyInto(buf, 16 + idx * 4)
        }
        return buf
    }
}
