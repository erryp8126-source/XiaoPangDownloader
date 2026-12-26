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

import com.yunx.app.ui.screens.MediaSaveMode
import com.yunx.app.ui.screens.applySaveModeToMedia
import com.yunx.app.ui.screens.computeSaveModeAvailability
import com.yunx.app.ui.screens.defaultSaveMode
import com.yunx.app.ui.screens.formatMusicDuration
import com.yunx.app.ui.screens.mediaDownloadKey
import com.yunx.app.ui.screens.resolveBatchMediasForSaveMode
import com.yunx.app.ui.screens.shouldShowSaveModeSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioMediaGuardTest {

    @Test
    fun isAudioResource_blocksAudioContentTypesAndAudioExtensions() {
        assertTrue(AudioMediaGuard.isAudioContentType("audio/mpeg"))
        assertTrue(AudioMediaGuard.isAudioContentType("AUDIO/MP4; charset=utf-8"))
        assertTrue(AudioMediaGuard.isAudioContentType("audio/aac"))
        assertFalse(AudioMediaGuard.isAudioContentType("video/mp4"))
        assertFalse(AudioMediaGuard.isAudioContentType(null))

        assertTrue(AudioMediaGuard.isAudioExtension("https://cdn.example.com/track.mp3?sign=1"))
        assertTrue(AudioMediaGuard.isAudioExtension("https://cdn.example.com/track.M4A#frag"))
        assertTrue(AudioMediaGuard.isAudioExtension("https://cdn.example.com/track.aac"))
        assertFalse(AudioMediaGuard.isAudioExtension("https://cdn.example.com/video.mp4"))
        assertFalse(AudioMediaGuard.isAudioExtension("https://lf3-static.bytednsdoc.com/obj/ies-music/stream"))

        assertTrue(
            AudioMediaGuard.isAudioResource(
                url = "https://lf3-static.bytednsdoc.com/obj/ies-music/stream",
                contentType = "audio/mpeg"
            )
        )
    }

    @Test
    fun resolveAudioExtensionAndFileName_neverReturnsMp4() {
        assertEquals("mp3", AudioMediaGuard.resolveAudioExtension("https://cdn.example.com/a", "audio/mpeg"))
        assertEquals("m4a", AudioMediaGuard.resolveAudioExtension("https://cdn.example.com/a", "audio/mp4"))
        assertEquals("m4a", AudioMediaGuard.resolveAudioExtension("https://cdn.example.com/a", "audio/x-m4a"))
        assertEquals("m4a", AudioMediaGuard.resolveAudioExtension("https://cdn.example.com/a", "audio/aac"))
        assertEquals("mp3", AudioMediaGuard.resolveAudioExtension("https://cdn.example.com/song.mp3", null))
        assertEquals("m4a", AudioMediaGuard.resolveAudioExtension("https://cdn.example.com/song.m4a", null))
        assertEquals("m4a", AudioMediaGuard.resolveAudioExtension("https://cdn.example.com/song.aac", null))
        assertEquals("mp3", AudioMediaGuard.resolveAudioExtension("https://cdn.example.com/unknown", null))

        assertEquals(
            "demo.mp3",
            AudioMediaGuard.ensureAudioFileName("demo.mp4", "https://cdn.example.com/stream", "audio/mpeg")
        )
        assertEquals(
            "demo.m4a",
            AudioMediaGuard.ensureAudioFileName("demo.mp4", "https://cdn.example.com/song.m4a", null)
        )
    }

    @Test
    fun sanitizeParseResult_dropsAudioFromVideoAcrossAnyParser() {
        val raw = VideoParseResult(
            platform = VideoPlatform.WEIBO,
            title = "测试作品",
            medias = listOf(
                VideoMedia(url = "https://cdn.example.com/fake_video.mp3", kind = VideoMediaKind.VIDEO, fileName = "v1.mp4"),
                VideoMedia(url = "https://cdn.example.com/fake_video.m4a", kind = VideoMediaKind.VIDEO, fileName = "v2.mp4"),
                VideoMedia(url = "https://cdn.example.com/fake_video.aac", kind = VideoMediaKind.VIDEO, fileName = "v3.mp4"),
                VideoMedia(url = "https://cdn.example.com/no_ext_audio", kind = VideoMediaKind.VIDEO, fileName = "v4.mp4"),
                VideoMedia(url = "https://cdn.example.com/real_video.mp4", kind = VideoMediaKind.VIDEO, fileName = "real.mp4"),
                VideoMedia(
                    url = "https://cdn.example.com/pic.webp",
                    kind = VideoMediaKind.IMAGE,
                    motionUrl = "https://cdn.example.com/bad_motion.mp3"
                )
            )
        )

        val cleaned = AudioMediaGuard.sanitizeParseResult(raw) { media ->
            if (media.url.endsWith("no_ext_audio")) "audio/mpeg" else "video/mp4"
        }

        assertEquals(2, cleaned.medias.size)
        val remainingVideo = cleaned.medias.single { it.kind == VideoMediaKind.VIDEO }
        assertEquals("https://cdn.example.com/real_video.mp4", remainingVideo.url)
        val remainingImg = cleaned.medias.single { it.kind == VideoMediaKind.IMAGE }
        assertEquals("", remainingImg.motionUrl)
    }

    @Test
    fun sanitizedFixture7717228932101404785_blocksAudioTopLevelVideoAndExtractsLivePhotoAndBgm() {
        val stream = checkNotNull(
            javaClass.getResourceAsStream("/douyin/douyin_note_7717228932101404785_sanitized.html")
        ) { "Missing sanitized fixture 7717228932101404785" }
        val html = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }

        val forbidden = listOf(
            "x-signature", "x-expires", "msToken", "ttwid",
            "sessionid", "__ac_", "UIFID", "odin", "cookie", "token"
        )
        for (marker in forbidden) {
            assertFalse("Fixture must not contain sensitive marker: $marker", html.contains(marker, ignoreCase = true))
        }

        val detail = DouyinSsrHtmlExtractor.extractWorkDetail(html, expectedAwemeId = "7717228932101404785")
        assertNotNull(detail)
        detail!!

        // 1) 共 3 页，只有第 3 页有动态照片
        assertEquals("7717228932101404785", detail.awemeId)
        assertEquals(3, detail.images.size)
        assertEquals("", detail.images[0].motionUrl)
        assertEquals("", detail.images[1].motionUrl)
        assertTrue(detail.images[2].motionUrl.contains("v11-weba.douyinvod.com"))

        // 2) 背景音乐在 music.playUrl（14 秒）
        val music = detail.music
        assertNotNull(music)
        assertTrue(music!!.playUrl.contains("7717228932101404785_bgm.mp3"))
        assertEquals("样例背景音乐", music.title)
        assertEquals("样例音乐作者", music.author)
        assertEquals(14, music.durationSeconds)
        assertEquals("00:14", formatMusicDuration(music.durationSeconds))
        assertEquals("mp3", AudioMediaGuard.resolveAudioExtension(music.playUrl, "audio/mpeg"))

        // 3) 整篇 video 字段响应 Content-Type: audio/mpeg -> 不得生成 VIDEO 项
        assertTrue(detail.videoUrl.contains("lf3-static.bytednsdoc.com"))
        val rawMedias = detail.images.mapIndexed { idx, img ->
            VideoMedia(
                url = img.url,
                kind = VideoMediaKind.IMAGE,
                fileName = "work_${idx + 1}${if (img.motionUrl.isNotBlank()) ".jpg" else ".webp"}",
                motionUrl = img.motionUrl
            )
        } + VideoMedia(
            url = detail.videoUrl,
            kind = VideoMediaKind.VIDEO,
            fileName = "work.mp4"
        )
        val rawResult = VideoParseResult(
            platform = VideoPlatform.DOUYIN,
            title = detail.title,
            author = detail.author,
            medias = rawMedias,
            music = VideoBackgroundMusic(
                url = music.playUrl,
                title = music.title,
                author = music.author,
                durationSeconds = music.durationSeconds
            )
        )

        val guarded = AudioMediaGuard.sanitizeParseResult(rawResult) { media ->
            if (media.url.contains("lf3-static.bytednsdoc.com")) "audio/mpeg" else null
        }
        assertEquals(0, guarded.videoCount)
        assertEquals(3, guarded.imageCount)

        // 4) 保存方式三选一：有实况默认「实况」，「静图」可用，「视频」置灰不可用
        assertTrue(shouldShowSaveModeSelector(guarded.medias))
        val availability = computeSaveModeAvailability(guarded.medias)
        assertTrue(availability.canSaveStatic)
        assertTrue(availability.canSaveLivePhoto)
        assertFalse(availability.canSaveVideo)
        assertEquals(MediaSaveMode.LIVE_PHOTO, defaultSaveMode(availability))

        // 切换到「静图」：第 3 页剥离 motionUrl 并恢复 .webp 扩展名
        val staticTargets = resolveBatchMediasForSaveMode(guarded.medias, MediaSaveMode.STATIC)
        assertEquals(3, staticTargets.size)
        assertTrue(staticTargets.all { it.motionUrl.isBlank() })
        assertEquals("work_3.webp", staticTargets[2].fileName)

        // 保持「实况」：第 3 页保留 motionUrl，前 2 页为静图
        val liveTargets = resolveBatchMediasForSaveMode(guarded.medias, MediaSaveMode.LIVE_PHOTO)
        assertEquals(3, liveTargets.size)
        assertTrue(liveTargets[2].motionUrl.isNotBlank())
        assertEquals("work_3.jpg", liveTargets[2].fileName)

        // 「静图」与「实况」对第 3 页使用不同下载状态键，避免切换模式后被误跳过
        val page3 = guarded.medias[2]
        assertEquals("static:${page3.url}", mediaDownloadKey(page3, MediaSaveMode.STATIC))
        assertEquals(page3.url, mediaDownloadKey(page3, MediaSaveMode.LIVE_PHOTO))
        assertEquals("", applySaveModeToMedia(page3, MediaSaveMode.STATIC).motionUrl)

        // 错配作品 ID 不返回数据
        assertNull(DouyinSsrHtmlExtractor.extractWorkDetail(html, expectedAwemeId = "9999999999999999999"))
    }

    @Test
    fun saveMode_staticOnlyAndMixedContentDefaultsAndTargets() {
        // 纯静态图集：默认静图，实况与视频置灰
        val staticOnly = listOf(
            VideoMedia(url = "https://img.example.com/1.webp", kind = VideoMediaKind.IMAGE),
            VideoMedia(url = "https://img.example.com/2.webp", kind = VideoMediaKind.IMAGE)
        )
        val staticAvail = computeSaveModeAvailability(staticOnly)
        assertTrue(staticAvail.canSaveStatic)
        assertFalse(staticAvail.canSaveLivePhoto)
        assertFalse(staticAvail.canSaveVideo)
        assertEquals(MediaSaveMode.STATIC, defaultSaveMode(staticAvail))

        // 混合帖（图 + 真视频）：静图与视频可用，无实况时默认静图且实况置灰
        val mixed = listOf(
            VideoMedia(url = "https://img.example.com/1.jpg", kind = VideoMediaKind.IMAGE),
            VideoMedia(url = "https://vid.example.com/1.mp4", kind = VideoMediaKind.VIDEO)
        )
        val mixedAvail = computeSaveModeAvailability(mixed)
        assertTrue(mixedAvail.canSaveStatic)
        assertFalse(mixedAvail.canSaveLivePhoto)
        assertTrue(mixedAvail.canSaveVideo)
        assertEquals(MediaSaveMode.STATIC, defaultSaveMode(mixedAvail))
        assertEquals(1, resolveBatchMediasForSaveMode(mixed, MediaSaveMode.VIDEO).size)
        assertEquals(1, resolveBatchMediasForSaveMode(mixed, MediaSaveMode.STATIC).size)
    }
}
