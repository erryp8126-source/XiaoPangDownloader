package com.deniscerri.ytdl.util

import com.deniscerri.ytdl.util.DownloadFailure.Action
import com.deniscerri.ytdl.util.DownloadFailure.Source
import com.deniscerri.ytdl.util.DownloadFailure.Type
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadFailureTest {
    private data class Case(val error: String, val type: Type, val actions: List<Action> = emptyList())

    @Test
    fun parseFailureDistinguishesRefusedProxyFromRemoteSite() {
        val error = "ERROR: [generic] qa: Unable to download webpage: ('Unable to connect to proxy', " +
            "NewConnectionError(HTTPConnection(host='127.0.0.1', port=7890): [Errno 111] Connection refused))"
        assertEquals(true, DownloadFailure.isExplicitProxyFailure(error))
        assertEquals(listOf(Action.PROXY_SETTINGS), DownloadFailure.classify(error, Source.YT_DLP).actions)
        assertFalse(DownloadFailure.isExplicitProxyFailure("Connection refused"))
        assertEquals(listOf(Action.REPARSE), DownloadFailure.classify("HTTP Error 403: Forbidden", Source.YT_DLP).actions)
        assertFalse(DownloadFailure.classify(error, Source.YUNX).actions.contains(Action.PROXY_SETTINGS))
    }

    private val cases = listOf(
        Case("ERROR: [twitter] Unable to download webpage", Type.OTHER),
        Case("ERROR: unable to download video data: HTTP Error 403: Forbidden",
            Type.LINK_REJECTED, listOf(Action.REPARSE)),
        Case("HTTP Error 403: Forbidden (requested through proxy)", Type.LINK_REJECTED, listOf(Action.REPARSE)),
        Case("ERROR: [twitter] Unable to download webpage: HTTP Error 429: Too Many Requests", Type.RATE_LIMITED),
        Case("ERROR: HTTP Error 503: Service Unavailable", Type.SERVER, listOf(Action.RETRY)),
        Case("下载失败 HTTP 503", Type.SERVER, listOf(Action.RETRY)),
        Case("ERROR: [youtube] Sign in to confirm you're not a bot. Use --cookies-from-browser or --cookies.",
            Type.LOGIN, listOf(Action.COOKIES)),
        Case("Cookie expired", Type.LOGIN, listOf(Action.COOKIES)),
        Case("ERROR: unable to write data: [Errno 28] No space left on device",
            Type.NO_SPACE, listOf(Action.STORAGE_SETTINGS)),
        Case("ERROR: unable to open for writing: [Errno 13] Permission denied",
            Type.NO_WRITE_PERMISSION, listOf(Action.STORAGE_SETTINGS)),
        Case("Could not move the downloaded file to Download/Video", Type.STORAGE, listOf(Action.STORAGE_SETTINGS)),
        Case("未授予存储权限，无法保存到下载目录", Type.NO_WRITE_PERMISSION, listOf(Action.STORAGE_SETTINGS)),
        Case("ERROR: [youtube] Unable to download webpage: The read operation timed out",
            Type.TIMEOUT, listOf(Action.RETRY, Action.CHECK_PROXY)),
        Case("HTTPSConnectionPool: Read timed out.", Type.TIMEOUT, listOf(Action.RETRY, Action.CHECK_PROXY)),
        Case("Unable to connect to proxy: [Errno 111] Connection refused",
            Type.CONNECTION, listOf(Action.PROXY_SETTINGS)),
        Case("Temporary failure in name resolution", Type.CONNECTION, listOf(Action.PROXY_SETTINGS)),
        Case("HTTP Error 407: Proxy Authentication Required", Type.CONNECTION, listOf(Action.PROXY_SETTINGS)),
        Case("ERROR: [youtube] Video unavailable", Type.UNAVAILABLE),
        Case("ERROR: [youtube] Private video. Sign in if you've been granted access", Type.PRIVATE),
        Case("ERROR: [youtube] Video unavailable. This video is not available in your country", Type.REGION),
        Case("ERROR: [youtube] The uploader has not made this video available in your country", Type.REGION),
        Case("链接已失效或需要 Referer", Type.LINK_REJECTED, listOf(Action.REPARSE)),
    )

    @Test
    fun classifiesYtDlpErrorsAndReturnsRelevantActions() {
        cases.forEach { (error, type, actions) ->
            assertEquals(error, DownloadFailure.Result(type, actions), DownloadFailure.classify(error, Source.YT_DLP))
        }
    }

    @Test
    fun yunxNeverSuggestsProxyAndUsesItsOwnAccountPage() {
        (cases.map(Case::error) + listOf("ProxyError", "Failed to resolve", "网络连接失败", "登录已过期"))
            .forEach { error ->
                val actions = DownloadFailure.classify(error, Source.YUNX).actions
                assertFalse(error, actions.any { it == Action.PROXY_SETTINGS || it == Action.CHECK_PROXY })
            }
        assertEquals(DownloadFailure.Result(Type.CONNECTION),
            DownloadFailure.classify("Connection refused", Source.YUNX))
        assertEquals(DownloadFailure.Result(Type.TIMEOUT, listOf(Action.RETRY)),
            DownloadFailure.classify("timed out", Source.YUNX))
        assertEquals(DownloadFailure.Result(Type.LOGIN, listOf(Action.YUNX_ACCOUNT)),
            DownloadFailure.classify("登录已过期", Source.YUNX))
    }

    @Test
    fun selectsFailureFromLogWithoutTreatingCommandArgumentsAsErrors() {
        val preamble = "Downloading:\nURL: https://example.com/video\nType: video\nCommand:\n--proxy http://127.0.0.1:7890 --cookies cookies.txt\n"
        val progress = "[download] 25.0% of 32MiB"
        assertNull(DownloadFailure.logError(preamble + progress))
        val forbidden = "ERROR: unable to download video data: HTTP Error 403: Forbidden"
        val error = DownloadFailure.logError(preamble + progress + "\n" + forbidden)
        assertEquals(forbidden, error)
        assertEquals(DownloadFailure.Result(Type.LINK_REJECTED, listOf(Action.REPARSE)),
            DownloadFailure.classify(error, Source.YT_DLP))
        val exception = "java.net.UnknownHostException: Unable to resolve host"
        assertEquals("$exception\nat extractor.download(File.kt:42)",
            DownloadFailure.logError(preamble + exception + "\n    at extractor.download(File.kt:42)"))
    }

    @Test
    fun sponsorBlockTunnelFailureIsNotBlamedOnExpiredVideoLinkWhileVideo403StaysStrict() {
        val sbProxy403 = "Preprocessing: ERROR: [SponsorBlock] Unable to communicate with SponsorBlock API: " +
            "Unable to download JSON metadata: Tunnel connection failed: 403 Forbidden"
        assertEquals(
            DownloadFailure.Result(Type.CONNECTION, listOf(Action.PROXY_SETTINGS)),
            DownloadFailure.classify(sbProxy403, Source.YT_DLP)
        )
        // 视频站点本身返回 403 仍严格归类为 LINK_REJECTED
        val video403 = "ERROR: [youtube] jNQXAC9IVRw: unable to download video data: HTTP Error 403: Forbidden"
        assertEquals(
            DownloadFailure.Result(Type.LINK_REJECTED, listOf(Action.REPARSE)),
            DownloadFailure.classify(video403, Source.YT_DLP)
        )
    }
}
