package com.deniscerri.ytdl.ui.downloadcard

import com.deniscerri.ytdl.database.models.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioFormatCuratorTest {

    private fun videoFormat(
        id: String,
        container: String = "mp4",
        vcodec: String = "avc1.640028",
        acodec: String = "",
        filesize: Long = 0L,
        approx: Boolean = false,
        note: String = "",
        width: Int? = null,
        height: Int? = null,
        fps: String? = "",
        protocol: String = ""
    ) = Format(
        format_id = id,
        container = container,
        vcodec = vcodec,
        acodec = acodec,
        filesize = filesize,
        format_note = note,
        fps = fps,
        url = "https://cdn.example.com/$id.$container",
        _width = width?.toString(),
        _height = height?.toString(),
        isFilesizeApprox = approx,
        protocol = protocol
    )

    @Test
    fun twitterDuplicateHlsAndHttpCollapsesToFourDirectRowsAndFlagsSuspiciousHlsSizes() {
        val raw = listOf(
            videoFormat("hls-1200", vcodec = "avc1.6400", acodec = "none", filesize = 1_150_000L, approx = true, note = "1920x1080", width = 1920, height = 1080, protocol = "m3u8_native"),
            videoFormat("http-10368", vcodec = "mp4", acodec = "", filesize = 9_540_000L, approx = true, note = "1920x1080", width = 1920, height = 1080, protocol = "https"),
            videoFormat("hls-512", vcodec = "avc1.64001", acodec = "none", filesize = 474_300L, approx = true, note = "1280x720", width = 1280, height = 720, protocol = "m3u8_native"),
            videoFormat("http-2176", vcodec = "unknown", acodec = "", filesize = 1_992_000L, approx = true, note = "1280x720", width = 1280, height = 720, protocol = "https"),
            videoFormat("hls-140", vcodec = "avc1.4d401", acodec = "none", filesize = 130_150L, approx = true, note = "640x360", width = 640, height = 360, protocol = "m3u8_native"),
            videoFormat("http-832", vcodec = "mp4", acodec = "", filesize = 769_600L, approx = true, note = "640x360", width = 640, height = 360, protocol = "https"),
            videoFormat("hls-45", vcodec = "avc1.4d401", acodec = "none", filesize = 42_086L, approx = true, note = "480x270", width = 480, height = 270, protocol = "m3u8_native"),
            videoFormat("http-288", vcodec = "mp4", acodec = "", filesize = 266_444L, approx = true, note = "480x270", width = 480, height = 270, protocol = "https")
        )

        val curated = StudioFormatCurator.curateVideoFormats(raw, hasSeparateAudio = false)
        assertTrue(curated.hasCollapsedVariants)
        assertEquals(listOf("http-10368", "http-2176", "http-832", "http-288"), curated.curated.map { it.format_id })
        assertEquals("http-10368", curated.recommendedFormatId)
        assertEquals(setOf("hls-1200", "hls-512", "hls-140", "hls-45"), curated.suspiciousApproxIds)

        val topRow = StudioFormatCurator.describeRow(
            format = curated.curated.first(),
            isRecommended = true,
            isSuspiciousApprox = false,
            hasSeparateAudio = false
        )
        assertEquals("1080P", topRow.badgeText)
        assertEquals("1920×1080", topRow.titleText)
        assertEquals("直链 · 兼容性好", topRow.subtitleText)
        assertEquals("约 9.1 MB", topRow.sizeText)
        assertTrue(topRow.isRecommended)
        assertFalse(topRow.isSizeUnknown)

        val hlsRow = StudioFormatCurator.describeRow(
            format = raw.first { it.format_id == "hls-1200" },
            isRecommended = false,
            isSuspiciousApprox = "hls-1200" in curated.suspiciousApproxIds,
            hasSeparateAudio = false
        )
        assertEquals("1080P", hlsRow.badgeText)
        assertEquals("流媒体 · H.264", hlsRow.subtitleText)
        assertEquals("大小未知", hlsRow.sizeText)
        assertTrue(hlsRow.isSizeUnknown)
    }

    @Test
    fun youtubeDashMultiCodecPicksCompatibleH264For1080pAndCapsRecommendationAt1080p() {
        val raw = listOf(
            videoFormat("401", container = "mp4", vcodec = "av01.0.12M.08", acodec = "none", filesize = 260_000_000L, note = "2160p (3840x2160)", width = 3840, height = 2160, protocol = "https"),
            videoFormat("313", container = "webm", vcodec = "vp9", acodec = "none", filesize = 320_000_000L, note = "2160p (3840x2160)", width = 3840, height = 2160, protocol = "https"),
            videoFormat("96", container = "mp4", vcodec = "avc1.640028", acodec = "mp4a.40.2", filesize = 42_000_000L, approx = true, note = "1080p (1920x1080)", width = 1920, height = 1080, protocol = "m3u8_native"),
            videoFormat("399", container = "mp4", vcodec = "av01.0.08M.08", acodec = "none", filesize = 26_000_000L, note = "1080p (1920x1080)", width = 1920, height = 1080, protocol = "https"),
            videoFormat("248", container = "webm", vcodec = "vp9", acodec = "none", filesize = 33_000_000L, note = "1080p (1920x1080)", width = 1920, height = 1080, protocol = "https"),
            videoFormat("137", container = "mp4", vcodec = "avc1.640028", acodec = "none", filesize = 45_000_000L, note = "1080p (1920x1080)", width = 1920, height = 1080, protocol = "https"),
            videoFormat("136", container = "mp4", vcodec = "avc1.4d401f", acodec = "none", filesize = 20_000_000L, note = "720p (1280x720)", width = 1280, height = 720, protocol = "https")
        )

        val curated = StudioFormatCurator.curateVideoFormats(raw, hasSeparateAudio = true)
        assertEquals(listOf("313", "137", "136"), curated.curated.map { it.format_id })
        assertEquals("137", curated.recommendedFormatId)

        val autoDefault = raw.sortedWith { a, b ->
            StudioFormatCurator.compareDefaultAutoVideo(a, b, hasSeparateAudio = true)
        }.first()
        assertEquals("313", autoDefault.format_id)

        val row4k = StudioFormatCurator.describeRow(
            format = curated.curated[0],
            isRecommended = false,
            isSuspiciousApprox = false,
            hasSeparateAudio = true
        )
        assertEquals("4K", row4k.badgeText)
        assertEquals("3840×2160", row4k.titleText)
        assertEquals("WEBM · VP9", row4k.subtitleText)

        val row1080 = StudioFormatCurator.describeRow(
            format = curated.curated[1],
            isRecommended = true,
            isSuspiciousApprox = false,
            hasSeparateAudio = true
        )
        assertEquals("1080P", row1080.badgeText)
        assertEquals("H.264 · 兼容性好", row1080.subtitleText)
    }

    @Test
    fun portraitVideoAnd60FpsAreHandledCleanly() {
        val portrait = videoFormat(
            id = "short-1080",
            vcodec = "avc1.64002a",
            filesize = 8_388_608L,
            note = "1080x1920",
            width = 1080,
            height = 1920,
            fps = "60",
            protocol = "https"
        )
        assertEquals(1080, StudioFormatCurator.resolutionTier(portrait))
        val row = StudioFormatCurator.describeRow(
            format = portrait,
            isRecommended = true,
            isSuspiciousApprox = false,
            hasSeparateAudio = false
        )
        assertEquals("1080P", row.badgeText)
        assertEquals("1080×1920 · 60帧", row.titleText)
        assertEquals("直链 · H.264 · 兼容性好", row.subtitleText)
        assertEquals("8 MB", row.sizeText)
    }

    @Test
    fun audioCurationAndGenericPlaceholdersPreserveExpectedRows() {
        val audios = listOf(
            Format(format_id = "251", container = "webm", vcodec = "none", acodec = "opus", filesize = 4_200_000L, format_note = "MEDIUM AUDIO", tbr = "160k", url = "https://example.com/251", protocol = "https"),
            Format(format_id = "140", container = "m4a", vcodec = "none", acodec = "mp4a.40.2", filesize = 3_400_000L, format_note = "MEDIUM AUDIO", tbr = "129k", url = "https://example.com/140", protocol = "https"),
            Format(format_id = "hls-audio-128", container = "m4a", vcodec = "none", acodec = "mp4a.40.2", filesize = 900_000L, format_note = "audio", tbr = "128k", url = "https://example.com/a.m3u8", isFilesizeApprox = true, protocol = "m3u8_native")
        )
        val curatedAudio = StudioFormatCurator.curateAudioFormats(audios)
        assertEquals(listOf("251", "140"), curatedAudio.curated.map { it.format_id })
        assertEquals("140", curatedAudio.recommendedFormatId)

        val m4aRow = StudioFormatCurator.describeRow(
            format = audios[1],
            isRecommended = true,
            isSuspiciousApprox = false,
            hasSeparateAudio = false
        )
        assertEquals("129K", m4aRow.badgeText)
        assertEquals("M4A · AAC · 兼容性好", m4aRow.subtitleText)

        val generics = listOf(
            Format(format_id = "best", container = "", vcodec = "默认", acodec = "", filesize = 0L, format_note = "最佳质量"),
            Format(format_id = "1080p_ytdlnisgeneric", container = "", vcodec = "默认", acodec = "", filesize = 0L, format_note = "1080p")
        )
        val curatedGeneric = StudioFormatCurator.curateVideoFormats(generics, hasSeparateAudio = false)
        assertFalse(curatedGeneric.hasCollapsedVariants)
        assertEquals(2, curatedGeneric.curated.size)
        val genericRow = StudioFormatCurator.describeRow(generics[0], isRecommended = false, isSuspiciousApprox = false, hasSeparateAudio = false)
        assertEquals("自动", genericRow.badgeText)
        assertEquals("", genericRow.sizeText)
    }
}
