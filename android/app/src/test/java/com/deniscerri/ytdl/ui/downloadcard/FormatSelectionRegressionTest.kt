package com.deniscerri.ytdl.ui.downloadcard

import android.content.SharedPreferences
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.VideoPreferences
import com.deniscerri.ytdl.util.FormatUtil
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatSelectionRegressionTest {

    private fun fakePreferences(vararg entries: Pair<String, Any>): SharedPreferences {
        val map = entries.toMap()
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getString" -> map[args[0] as String] as? String ?: args[1]
                "getBoolean" -> map[args[0] as String] as? Boolean ?: args[1]
                "contains" -> (args[0] as String) in map
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences
    }

    private fun sampleVideo(
        id: String,
        container: String,
        vcodec: String,
        width: Int,
        height: Int,
        note: String,
        filesize: Long
    ) = Format(
        format_id = id,
        container = container,
        vcodec = vcodec,
        acodec = "none",
        filesize = filesize,
        format_note = note,
        url = "https://cdn.example.com/$id.$container",
        _width = width.toString(),
        _height = height.toString(),
        protocol = "https"
    )

    @Test
    fun sortVideoFormatsHonorsUserCodecAndContainerPreferencesWithinSameResolution() {
        val formats = listOf(
            sampleVideo("137", container = "mp4", vcodec = "avc1.640028", width = 1920, height = 1080, note = "1080p", filesize = 45_000_000L),
            sampleVideo("399", container = "mp4", vcodec = "av01.0.08M.08", width = 1920, height = 1080, note = "1080p", filesize = 26_000_000L),
            sampleVideo("248-mkv", container = "mkv", vcodec = "vp9", width = 1920, height = 1080, note = "1080p", filesize = 33_000_000L),
            sampleVideo("136", container = "mp4", vcodec = "avc1.4d401f", width = 1280, height = 720, note = "720p", filesize = 20_000_000L)
        )

        val av1Util = FormatUtil(
            context = null,
            sharedPreferences = fakePreferences("video_codec" to "av[01]")
        )
        val sortedByAv1 = av1Util.sortVideoFormats(formats, hasSeparateAudioOverride = true)
        assertEquals("399", sortedByAv1.first().format_id)

        val mkvUtil = FormatUtil(
            context = null,
            sharedPreferences = fakePreferences("video_format" to "mkv")
        )
        val sortedByMkv = mkvUtil.sortVideoFormats(formats, hasSeparateAudioOverride = true)
        assertEquals("248-mkv", sortedByMkv.first().format_id)
    }

    @Test
    fun automaticSelectionWithoutVideoQualityPreferenceStillSelectsHighestResolution() {
        val formats = listOf(
            sampleVideo("137", container = "mp4", vcodec = "avc1.640028", width = 1920, height = 1080, note = "1080p", filesize = 45_000_000L),
            sampleVideo("313", container = "webm", vcodec = "vp9", width = 3840, height = 2160, note = "2160p", filesize = 320_000_000L),
            sampleVideo("136", container = "mp4", vcodec = "avc1.4d401f", width = 1280, height = 720, note = "720p", filesize = 20_000_000L)
        )

        val defaultUtil = FormatUtil(
            context = null,
            sharedPreferences = fakePreferences()
        )
        val sorted = defaultUtil.sortVideoFormats(formats, hasSeparateAudioOverride = true)
        assertEquals("313", sorted.first().format_id)

        // Sheet recommendation remains capped at <= 1080p without affecting auto download.
        val curated = StudioFormatCurator.curateVideoFormats(formats, hasSeparateAudio = true)
        assertEquals("137", curated.recommendedFormatId)
    }

    @Test
    fun ytdlpCodecFallbackDoesNotMisclassifyAudioOnlyOrVideoExtNoneAsVideo() {
        val audioWithAcodec = Format(
            format_id = "140",
            container = "m4a",
            vcodec = "null",
            acodec = "mp4a.40.2"
        )
        YTDLPUtil.applyMissingCodecFallback(audioWithAcodec, videoExt = null, ext = "m4a")
        assertEquals("", audioWithAcodec.vcodec)
        assertFalse(StudioFormatCurator.isVideo(audioWithAcodec))
        assertTrue(audioWithAcodec.vcodec.isBlank() || audioWithAcodec.vcodec == "none")

        val videoExtNone = Format(
            format_id = "direct-audio",
            container = "m4a",
            vcodec = "null",
            acodec = "null"
        )
        YTDLPUtil.applyMissingCodecFallback(videoExtNone, videoExt = "none", ext = "m4a")
        assertEquals("none", videoExtNone.vcodec)
        assertFalse(StudioFormatCurator.isVideo(videoExtNone))
        assertTrue(videoExtNone.vcodec.isBlank() || videoExtNone.vcodec == "none")
    }

    @Test
    fun gifAppearsInCommonVideoContainersAndSelectingGifEnablesRemoveAudio() {
        val containers = arrayOf("默认", "mp4", "webm", "mkv", "mov", "avi", "flv", "gif")
        val common = StudioFormatPicker.resolveCommonFormats(
            containers.toList(),
            DownloadVideoFragment.VIDEO_COMMON_CONTAINERS
        )
        assertEquals(listOf("mp4", "mkv", "gif"), common)
        assertTrue("gif" in common)
        assertFalse("webm" in common)

        val item = DownloadItem(
            id = 0L,
            url = "https://example.com/video",
            title = "demo",
            author = "author",
            thumb = "",
            duration = "0:10",
            type = DownloadType.video,
            format = Format(format_id = "best"),
            container = "",
            downloadSections = "",
            allFormats = mutableListOf(),
            downloadPath = "/sdcard/Download",
            website = "example",
            downloadSize = "",
            playlistTitle = "",
            audioPreferences = AudioPreferences(),
            videoPreferences = VideoPreferences(removeAudio = false, recodeVideo = false),
            extraCommands = "",
            customFileNameTemplate = "",
            SaveThumb = false,
            status = "Queued",
            downloadStartTime = 0L,
            logID = null
        )

        DownloadVideoFragment.applyVideoContainerSelection(item, "gif", "默认")
        assertEquals("gif", item.container)
        assertTrue(item.videoPreferences.removeAudio)
        assertTrue(item.videoPreferences.recodeVideo)

        DownloadVideoFragment.applyVideoContainerSelection(item, "mp4", "默认")
        assertEquals("mp4", item.container)
        assertFalse(item.videoPreferences.removeAudio)
        assertFalse(item.videoPreferences.recodeVideo)
    }
}
