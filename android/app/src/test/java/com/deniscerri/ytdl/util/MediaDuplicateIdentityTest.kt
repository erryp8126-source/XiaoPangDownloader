package com.deniscerri.ytdl.util

import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.VideoPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDuplicateIdentityTest {

    private val postUrlX = "https://x.com/UltimaShadowX/status/1577719286659006464"
    private val postUrlTwitter = "https://twitter.com/UltimaShadowX/status/1577719286659006464"

    private fun twitterFormat(mediaId: String) = Format(
        format_id = "http-2176",
        container = "mp4",
        url = "https://video.twimg.com/ext_tw_video/$mediaId/pu/vid/1280x720/sample.mp4?tag=12"
    )

    private fun gifFormat(token: String) = Format(
        format_id = "http-0",
        container = "mp4",
        url = "https://video.twimg.com/tweet_video/$token.mp4"
    )

    private fun downloadItem(
        url: String = postUrlX,
        title: String = "Test #1",
        thumb: String = "",
        format: Format = Format(),
        playlistIndex: Int? = null,
        extraCommands: String = "",
        type: DownloadType = DownloadType.video
    ) = DownloadItem(
        id = 0L,
        url = url,
        title = title,
        author = "UltimaShadowX",
        thumb = thumb,
        duration = "0:03",
        type = type,
        format = format,
        container = "mp4",
        downloadSections = "",
        allFormats = mutableListOf(format),
        downloadPath = "/sdcard/Download/YTDLnis/Video",
        website = "Twitter",
        downloadSize = "",
        playlistTitle = "",
        audioPreferences = AudioPreferences(),
        videoPreferences = VideoPreferences(),
        extraCommands = extraCommands,
        customFileNameTemplate = "",
        SaveThumb = false,
        status = "Queued",
        downloadStartTime = 0L,
        logID = null,
        playlistURL = url,
        playlistIndex = playlistIndex
    )

    private fun historyItem(
        url: String = postUrlX,
        title: String = "Test #2",
        thumb: String = "",
        format: Format = Format(),
        command: String = "",
        type: DownloadType = DownloadType.video
    ) = HistoryItem(
        id = 10L,
        url = url,
        title = title,
        author = "UltimaShadowX",
        duration = "0:03",
        thumb = thumb,
        type = type,
        time = 1_700_000_000L,
        downloadPath = listOf("/sdcard/Download/YTDLnis/Video/Test2.mp4"),
        website = "Twitter",
        format = format,
        filesize = 1024L,
        downloadId = 10L,
        command = command
    )

    private fun resultItem(
        url: String = postUrlX,
        title: String = "Test #1",
        thumb: String = "",
        format: Format = Format(),
        playlistIndex: Int? = null
    ) = ResultItem(
        id = 1L,
        url = url,
        title = title,
        author = "UltimaShadowX",
        duration = "0:03",
        thumb = thumb,
        website = "Twitter",
        playlistTitle = "",
        formats = listOf(format),
        urls = "",
        chapters = null,
        playlistURL = url,
        playlistIndex = playlistIndex
    )

    @Test
    fun distinctSubVideosInSameXPostAreNotDuplicatesWhileSameSubVideoIsBlocked() {
        val sub1Media = "1577719236209922048"
        val sub2Media = "1577719236201414657"

        // 已下载第 2 条子视频的旧记录（真实手机上的历史记录同时带有 mediaKey 和 -I "2"）
        val downloadedSub2 = historyItem(
            url = postUrlX,
            title = "UltimaShadowX - Test #1 Test #2 Test #3 Test #4 #2",
            thumb = "https://pbs.twimg.com/ext_tw_video_thumb/$sub2Media/pu/img/thumb2.jpg",
            format = twitterFormat(sub2Media),
            command = """Command:\n--newline -I "2" "$postUrlX" """
        )

        val attemptSub1 = downloadItem(
            url = postUrlX,
            title = "UltimaShadowX - Test #1 Test #2 Test #3 Test #4 #1",
            thumb = "https://pbs.twimg.com/ext_tw_video_thumb/$sub1Media/pu/img/thumb1.jpg",
            format = twitterFormat(sub1Media),
            playlistIndex = 1
        )
        val attemptSub2Again = downloadItem(
            url = postUrlTwitter,
            title = "UltimaShadowX - Test #1 Test #2 Test #3 Test #4 #2",
            thumb = "https://pbs.twimg.com/ext_tw_video_thumb/$sub2Media/pu/img/thumb2.jpg",
            format = twitterFormat(sub2Media),
            playlistIndex = 2
        )

        assertFalse(
            "Sub-video #1 must NOT be blocked by history of sub-video #2",
            MediaDuplicateIdentity.matchesDownloadAndHistory(attemptSub1, downloadedSub2)
        )
        assertTrue(
            "Same sub-video #2 must STILL be detected as duplicate across x.com/twitter.com",
            MediaDuplicateIdentity.matchesDownloadAndHistory(attemptSub2Again, downloadedSub2)
        )

        val card1 = resultItem(
            url = postUrlX,
            title = "Test #1",
            thumb = "https://pbs.twimg.com/ext_tw_video_thumb/$sub1Media/pu/img/thumb1.jpg",
            format = twitterFormat(sub1Media),
            playlistIndex = 1
        )
        val card2 = resultItem(
            url = postUrlX,
            title = "Test #2",
            thumb = "https://pbs.twimg.com/ext_tw_video_thumb/$sub2Media/pu/img/thumb2.jpg",
            format = twitterFormat(sub2Media),
            playlistIndex = 2
        )
        assertFalse(MediaDuplicateIdentity.matchesResultAndHistory(card1, DownloadType.video, downloadedSub2))
        assertTrue(MediaDuplicateIdentity.matchesResultAndHistory(card2, DownloadType.video, downloadedSub2))

        // 即使旧历史记录没有 thumb/format.url，仅靠 -I "2" 与新请求的不同 /video/1 vs /video/2 或 playlistIndex 也能区分
        val legacyIndexOnlyHistory = historyItem(
            url = postUrlX,
            title = "Legacy Indexed Item",
            thumb = "",
            format = Format(),
            command = """--newline -I "2" "$postUrlX""""
        )
        val sub1IndexOnly = downloadItem(url = "$postUrlX/video/1", title = "Item 1", playlistIndex = 1)
        val sub2IndexOnly = downloadItem(url = "$postUrlX/video/2", title = "Item 2", playlistIndex = 2)
        assertFalse(MediaDuplicateIdentity.matchesDownloadAndHistory(sub1IndexOnly, legacyIndexOnlyHistory))
        assertTrue(MediaDuplicateIdentity.matchesDownloadAndHistory(sub2IndexOnly, legacyIndexOnlyHistory))
    }

    @Test
    fun distinctGifsInSameTweetAndArchiveIdsAndLegacySingleRecordAreHandledProperly() {
        val gifA = gifFormat("Fg3abcXYZ")
        val gifB = gifFormat("Hk9mnoQRS")

        val dlGifA = downloadItem(
            url = postUrlX,
            title = "GIF 1",
            thumb = "https://pbs.twimg.com/tweet_video_thumb/Fg3abcXYZ.jpg",
            format = gifA,
            playlistIndex = 1
        )
        val dlGifB = downloadItem(
            url = postUrlX,
            title = "GIF 2",
            thumb = "https://pbs.twimg.com/tweet_video_thumb/Hk9mnoQRS.jpg",
            format = gifB,
            playlistIndex = 2
        )
        assertFalse(MediaDuplicateIdentity.matchesDownloads(dlGifA, dlGifB))
        assertTrue(MediaDuplicateIdentity.matchesDownloads(dlGifA, dlGifA.copy(id = 99L)))

        // download_archive 模式：归档文件里记录了 sub1 的媒体 ID，不应误拦 sub2，但必须拦住 sub1
        val archiveTokens = listOf("1577719236209922048")
        assertTrue(
            MediaDuplicateIdentity.matchesArchive(
                url = postUrlX,
                thumb = "https://pbs.twimg.com/ext_tw_video_thumb/1577719236209922048/pu/img/a.jpg",
                playlistIndex = 1,
                archiveTokens = archiveTokens
            )
        )
        assertFalse(
            MediaDuplicateIdentity.matchesArchive(
                url = postUrlX,
                thumb = "https://pbs.twimg.com/ext_tw_video_thumb/1577719236201414657/pu/img/b.jpg",
                playlistIndex = 2,
                archiveTokens = archiveTokens
            )
        )

        // 兼容旧单视频极简历史记录（仅保存了 status URL，没有 subIndex / thumb / format.url）
        val singleTweetUrl = "https://twitter.com/example/status/1900000000000000001"
        val legacySingleHistory = historyItem(
            url = singleTweetUrl,
            title = "Single Video Post",
            thumb = "",
            format = Format(),
            command = ""
        )
        val reDownloadSingle = downloadItem(
            url = "https://x.com/example/status/1900000000000000001",
            title = "Single Video Post",
            thumb = "https://pbs.twimg.com/ext_tw_video_thumb/1900000000000000099/pu/img/s.jpg",
            format = twitterFormat("1900000000000000099"),
            playlistIndex = null
        )
        assertTrue(MediaDuplicateIdentity.matchesDownloadAndHistory(reDownloadSingle, legacySingleHistory))

        // 非 X/Twitter 链接保持原 URL 去重语义不变
        val ytA = downloadItem(url = "https://www.youtube.com/watch?v=jNQXAC9IVRw", title = "Me at the zoo")
        val ytB = downloadItem(url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ", title = "Other")
        assertTrue(MediaDuplicateIdentity.matchesDownloads(ytA, ytA.copy(id = 5L)))
        assertFalse(MediaDuplicateIdentity.matchesDownloads(ytA, ytB))
    }
}
