package com.deniscerri.ytdl.ui.downloadcard

import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.ActionEvent
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.ActionState
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiResultCardLogicTest {

    @Test
    fun shouldUseCardListRespectsThresholdBoundaries20And21AndShareActivity() {
        assertEquals(20, MultiResultCardLogic.MULTI_RESULT_CARD_LIMIT)

        assertFalse(MultiResultCardLogic.shouldUseCardList(0))
        assertFalse(MultiResultCardLogic.shouldUseCardList(1))
        assertTrue(MultiResultCardLogic.shouldUseCardList(2))
        assertTrue(MultiResultCardLogic.shouldUseCardList(20))
        assertFalse(MultiResultCardLogic.shouldUseCardList(21))
        assertFalse(MultiResultCardLogic.shouldUseCardList(50))

        // ShareActivity behavior must remain unchanged
        assertFalse(MultiResultCardLogic.shouldUseCardList(4, isShareActivity = true))
        assertFalse(MultiResultCardLogic.shouldUseCardList(20, isShareActivity = true))
    }

    @Test
    fun buildCardSpecComputesSavedFormatLabelsAndAudioButtonVisibility() {
        // 1. Native GIF format -> "GIF · 直接下载", no secondary audio button
        val gifFormat = Format(
            format_id = "gif-0",
            container = "gif",
            vcodec = "gif",
            acodec = "none",
            encoding = "",
            filesize = 1_200_000L,
            format_note = "GIF"
        )
        val gifSpec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(gifFormat),
            requestedType = DownloadType.video
        )
        assertEquals(MediaKind.GIF, gifSpec.mediaKind)
        assertEquals("GIF", gifSpec.resolvedContainer)
        assertEquals("GIF · 直接下载", gifSpec.idlePrimaryLabel)
        assertFalse(gifSpec.showAudioSecondary)

        // 2. Progressive MP4 video with audio -> "视频 MP4 · 直接下载", secondary audio shown
        val mp4Muxed = Format(
            format_id = "http-2176",
            container = "mp4",
            vcodec = "avc1.64001f",
            acodec = "mp4a.40.2",
            encoding = "",
            filesize = 4_500_000L,
            format_note = "1280x720"
        )
        val mp4Spec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(mp4Muxed),
            requestedType = DownloadType.video
        )
        assertEquals(MediaKind.VIDEO, mp4Spec.mediaKind)
        assertEquals("MP4", mp4Spec.resolvedContainer)
        assertEquals("视频 MP4 · 直接下载", mp4Spec.idlePrimaryLabel)
        assertTrue(mp4Spec.showAudioSecondary)

        // 3. User video_format preference set to "gif" -> saves as GIF, hides secondary audio
        val prefGifSpec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(mp4Muxed),
            requestedType = DownloadType.video,
            videoContainerPref = "gif"
        )
        assertEquals(MediaKind.GIF, prefGifSpec.mediaKind)
        assertEquals("GIF · 直接下载", prefGifSpec.idlePrimaryLabel)
        assertFalse(prefGifSpec.showAudioSecondary)

        // 4. Separate MP4 video + WebM/Opus audio merges to MKV unless compatibilityMode forces MP4
        val dashMp4Video = Format(
            format_id = "137",
            container = "mp4",
            vcodec = "avc1.640028",
            acodec = "none",
            encoding = "",
            filesize = 15_000_000L,
            format_note = "1080p"
        )
        val opusAudio = Format(
            format_id = "251",
            container = "webm",
            vcodec = "none",
            acodec = "opus",
            encoding = "",
            filesize = 2_000_000L,
            format_note = "160k audio"
        )
        val mergedMkvSpec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(dashMp4Video, opusAudio),
            requestedType = DownloadType.video
        )
        assertEquals("视频 MKV · 直接下载", mergedMkvSpec.idlePrimaryLabel)
        assertTrue(mergedMkvSpec.showAudioSecondary)

        val compatMp4Spec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(dashMp4Video, opusAudio),
            requestedType = DownloadType.video,
            compatibilityMode = true
        )
        assertEquals("视频 MP4 · 直接下载", compatMp4Spec.idlePrimaryLabel)

        // 5. Silent animation without any audio stream hides secondary audio button
        val silentMp4 = Format(
            format_id = "0",
            container = "mp4",
            vcodec = "avc1.42001e",
            acodec = "none",
            encoding = "",
            filesize = 800_000L,
            format_note = "480x360"
        )
        val silentSpec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(silentMp4),
            requestedType = DownloadType.video
        )
        assertEquals("视频 MP4 · 直接下载", silentSpec.idlePrimaryLabel)
        assertFalse(silentSpec.showAudioSecondary)

        // 6. Audio-only requested type -> "音频 OPUS · 直接下载", no secondary audio button
        val audioSpec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(dashMp4Video, opusAudio),
            requestedType = DownloadType.audio
        )
        assertEquals(MediaKind.AUDIO, audioSpec.mediaKind)
        assertEquals("音频 OPUS · 直接下载", audioSpec.idlePrimaryLabel)
        assertFalse(audioSpec.showAudioSecondary)
    }

    @Test
    fun buttonStateMachineTransitionsThroughIdleQueuedFailedRetryAndDuplicates() {
        val spec = MultiResultCardLogic.buildCardSpec(
            formats = emptyList(),
            requestedType = DownloadType.video,
            videoContainerPref = "mp4"
        )

        // Initial idle -> click -> queuing -> queued (disabled)
        var state = MultiResultCardLogic.initialState(inQueue = false, inHistoryOrArchive = false)
        assertEquals(ActionState.IDLE, state)
        assertTrue(state.isEnabled)
        assertEquals("视频 MP4 · 直接下载", MultiResultCardLogic.primaryButtonText(spec, state))

        state = MultiResultCardLogic.transition(state, ActionEvent.Click)
        assertEquals(ActionState.QUEUING, state)
        assertFalse(state.isEnabled)

        state = MultiResultCardLogic.transition(state, ActionEvent.EnqueueSucceeded)
        assertEquals(ActionState.QUEUED, state)
        assertFalse(state.isEnabled)
        assertEquals("已加入队列", MultiResultCardLogic.primaryButtonText(spec, state))

        // Further clicks on QUEUED do nothing
        assertEquals(ActionState.QUEUED, MultiResultCardLogic.transition(state, ActionEvent.Click))

        // Failure -> retry -> success
        var retryFlow = ActionState.IDLE
        retryFlow = MultiResultCardLogic.transition(retryFlow, ActionEvent.Click)
        retryFlow = MultiResultCardLogic.transition(retryFlow, ActionEvent.EnqueueFailed)
        assertEquals(ActionState.FAILED, retryFlow)
        assertTrue(retryFlow.isEnabled)
        assertEquals("失败 · 重试", MultiResultCardLogic.primaryButtonText(spec, retryFlow))

        retryFlow = MultiResultCardLogic.transition(retryFlow, ActionEvent.Click)
        assertEquals(ActionState.QUEUING, retryFlow)
        retryFlow = MultiResultCardLogic.transition(retryFlow, ActionEvent.EnqueueSucceeded)
        assertEquals(ActionState.QUEUED, retryFlow)

        // Duplicate states (in queue vs already downloaded)
        val inQueue = MultiResultCardLogic.initialState(inQueue = true, inHistoryOrArchive = false)
        assertEquals(ActionState.ALREADY_QUEUED, inQueue)
        assertFalse(inQueue.isEnabled)
        assertEquals("已在队列", MultiResultCardLogic.primaryButtonText(spec, inQueue))

        val downloaded = MultiResultCardLogic.initialState(inQueue = false, inHistoryOrArchive = true)
        assertEquals(ActionState.ALREADY_DOWNLOADED, downloaded)
        assertFalse(downloaded.isEnabled)
        assertEquals("已下载", MultiResultCardLogic.primaryButtonText(spec, downloaded))

        assertEquals(
            ActionState.ALREADY_DOWNLOADED,
            MultiResultCardLogic.transition(ActionState.QUEUING, ActionEvent.DuplicateDetected(alreadyDownloaded = true))
        )
        assertEquals(
            ActionState.ALREADY_QUEUED,
            MultiResultCardLogic.transition(ActionState.QUEUING, ActionEvent.DuplicateDetected(alreadyDownloaded = false))
        )
    }

    @Test
    fun extractPostTitleIgnoresSearchSentinelAndReturnsActualPostTitle() {
        fun item(playlistTitle: String) = ResultItem(
            id = 1L,
            url = "https://x.com/i/status/1",
            title = "Clip 1",
            author = "alice",
            duration = "0:05",
            thumb = "",
            website = "Twitter",
            playlistTitle = playlistTitle,
            formats = emptyList(),
            urls = "",
            chapters = null
        )

        assertNull(MultiResultCardLogic.extractPostTitle(listOf(item("YTDLNIS_SEARCH"), item(""))))
        assertEquals(
            "alice - Funny cats thread",
            MultiResultCardLogic.extractPostTitle(listOf(item("YTDLNIS_SEARCH"), item("alice - Funny cats thread")))
        )
    }

    @Test
    fun loopingTweetVideoExposesOptionalGifSecondaryButtonWhileNormalVideosDoNot() {
        val tweetGifMp4 = Format(
            format_id = "0",
            container = "mp4",
            vcodec = "avc1.42001e",
            acodec = "none",
            encoding = "",
            filesize = 650_000L,
            format_note = "480x360",
            url = "https://video.twimg.com/tweet_video/SampleGif.mp4"
        )
        val gifCandidateSpec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(tweetGifMp4),
            requestedType = DownloadType.video,
            url = "https://x.com/user/status/1234567890",
            thumb = "https://pbs.twimg.com/tweet_video_thumb/SampleGif.jpg",
            website = "Twitter"
        )
        assertEquals("视频 MP4 · 直接下载", gifCandidateSpec.idlePrimaryLabel)
        assertFalse(gifCandidateSpec.showAudioSecondary)
        assertTrue(gifCandidateSpec.showGifSecondary)
        assertEquals("存为 GIF", MultiResultCardLogic.gifButtonText(ActionState.IDLE))
        assertEquals("GIF · 已加入队列", MultiResultCardLogic.gifButtonText(ActionState.QUEUED))
        assertEquals("GIF · 重试", MultiResultCardLogic.gifButtonText(ActionState.FAILED))

        val normalSilentMp4 = Format(
            format_id = "0",
            container = "mp4",
            vcodec = "avc1.42001e",
            acodec = "none",
            encoding = "",
            filesize = 650_000L,
            format_note = "480x360",
            url = "https://example.com/clip.mp4"
        )
        val normalSpec = MultiResultCardLogic.buildCardSpec(
            formats = listOf(normalSilentMp4),
            requestedType = DownloadType.video,
            url = "https://example.com/watch/1"
        )
        assertFalse(normalSpec.showGifSecondary)
    }
}
