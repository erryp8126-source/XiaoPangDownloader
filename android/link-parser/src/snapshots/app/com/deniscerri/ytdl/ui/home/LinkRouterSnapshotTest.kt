package com.deniscerri.ytdl.ui.home

import com.deniscerri.ytdl.ui.home.LinkRouter.Reason
import com.deniscerri.ytdl.ui.home.LinkRouter.Result
import com.yunx.app.data.network.ShareLinkParser
import com.yunx.app.data.network.video.VideoPlatform
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkRouterSnapshotTest {
    @Test
    fun videoRoutesKeepTheUrlAndRespectThePreferenceInBothEntryPoints() {
        val examples = listOf(
            Video("https://www.douyin.com/video/1234567890123456789?from=share", "www.douyin.com", VideoPlatform.DOUYIN),
            Video("https://v.douyin.com/Example42/", "v.douyin.com", VideoPlatform.DOUYIN),
            Video("https://www.xiaohongshu.com/explore/65abcd0123ff?xsec_token=a%2Bb", "www.xiaohongshu.com", VideoPlatform.XHS),
            Video("https://xhslink.com/a/Sample42", "xhslink.com", VideoPlatform.XHS),
            Video("https://www.kuaishou.com/short-video/Photo42", "www.kuaishou.com", VideoPlatform.KUAISHOU),
            Video("https://v.kuaishou.com/Example42", "v.kuaishou.com", VideoPlatform.KUAISHOU),
            Video("https://weibo.com/12345678/Abc123xyz", "weibo.com", VideoPlatform.WEIBO),
            Video("https://www.acfun.cn/v/ac123456", "www.acfun.cn", VideoPlatform.ACFUN),
            Video("https://www.bilibili.com/video/BV1GJ411x7h7?p=2", "www.bilibili.com", VideoPlatform.BILIBILI),
            Video("https://B23.TV/BvSample", "b23.tv", VideoPlatform.BILIBILI),
            Video("https://www.pixiv.net/en/artworks/123456", "www.pixiv.net", VideoPlatform.PIXIV)
        )
        for ((url, host, platform) in examples) {
            val text = "分享「示例口令」 $url，打开查看"
            val yunx = Result.Yunx.Video(url, host, platform)
            val ytdlp = Result.YtDlp(url, host)
            assertEntryPoints(text, yunx, yunx)
            assertEquals(text, ytdlp, LinkRouter.route(text, preferYunxVideo = false))
            assertEquals(text, ytdlp, LinkRouter.clipboardSuggestion(text, preferYunxVideo = false))
        }
    }

    @Test
    fun cloudRoutesForwardOriginalShareTextAndProviderSpecificPasswords() {
        val examples = listOf(
            Share("pan.quark.cn", "/s/Share42?pwd=QK42", "QUARK", "Share42", "QK42"),
            Share("drive.uc.cn", "/s/UcShare42", "UC", "UcShare42", "Txt9"),
            Share("pan.xunlei.com", "/s/Xl-file_42?pwd=XL42", "XUNLEI", "Xl-file_42", "XL42"),
            Share("pan.baidu.com", "/s/1Baidu_42?pwd=BD42", "BAIDU", "Baidu_42", "BD42"),
            Share("yun.139.com", "/shareweb/#/w/i/Mobile_42", "C139", "Mobile_42", "Txt9"),
            Share("www.123pan.com", "/s/Ab123-Cd456?pwd=P123", "PAN123", "Ab123-Cd456", "P123"),
            Share("42.share.123pan.cn", "/123pan/Cd456-Ef789", "PAN123", "Cd456-Ef789", "Txt9"),
            Share("www.123pan.cn", "/api/srr?sk=Ef789-Gh012&st=s", "PAN123", "Ef789-Gh012", "Txt9"),
            Share("115cdn.com", "/s/sws8lxs36jf?password=MP42", "PAN115", "sws8lxs36jf", "MP42"),
            Share("115.com", "/sws8lxs36jf-n307/", "PAN115", "sws8lxs36jf", "n307"),
            Share("www.guangyapan.com", "/s/Gy-file_42", "GUANGYA", "Gy-file_42", "Txt9"),
            Share("abc.lanzn.com", "/iXnuF4c8sqmb?passcode=LZ42", "LANZOU", "iXnuF4c8sqmb", "LZ42"),
            Share("abc.ilanzou.com", "/s/Pro-file_42?pass=IL42", "ILANZOU", "Pro-file_42", "IL42")
        )
        for ((host, path, platform, id, password) in examples) {
            val text = "分享链接：https://$host$path\n提取码：Txt9"
            val expected = Result.Yunx.NetDisk(text, host)
            assertEntryPoints(text, expected, expected)
            assertEquals(text, expected, LinkRouter.route(text, preferYunxVideo = false))
            val forwarded = (LinkRouter.route(text) as Result.Yunx.NetDisk).text
            val parsed = requireNotNull(ShareLinkParser.parse(forwarded)) { text }
            assertEquals(text, platform, parsed.platform.name)
            assertEquals(text, id, parsed.shareId)
            assertEquals(text, password, parsed.pwd)
        }
    }

    @Test
    fun typedCodesAndRecognizableCommandsHaveDifferentClipboardPolicies() {
        val examples = listOf(
            "分享：/*移动云盘:/ 访问码：A139",
            "「迅雷示例资源42」",
            "口令：夸克示例",
            "访问码：A1B2"
        )
        for (text in examples) {
            val expected = Result.Yunx.NetDisk(text)
            assertEntryPoints(text, expected, expected)
        }
        assertEntryPoints("A1B2", Result.Yunx.NetDisk("A1B2"), null)
        assertEntryPoints("密码：A1B2", Result.Yunx.NetDisk("密码：A1B2"), null)
        assertEntryPoints("迅雷示例资源42", Result.Invalid(Reason.InvalidLink), null)
    }

    @Test
    fun magnetKeepsEveryTrackerAndTheOriginalDisplayNameEncoding() {
        val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567" +
            "&dn=中文+示例%20文件&tr=https://tracker.example/announce&tr=udp://tracker.example:1337"
        val expected = Result.Yunx.Magnet(magnet)
        assertEntryPoints("分享：MAGNET:" + magnet.substringAfter(':') + "，复制打开", expected, expected)
        assertEntryPoints("magnet:?", Result.Invalid(Reason.InvalidLink), null)
    }

    @Test
    fun yunxDeepLinksDecodeOnceAndKeepAnExistingPassword() {
        val withPassword = "yunx://resolve?url=https%3A%2F%2Fpan.quark.cn%2Fs%2FShare42%3Ffrom%3Da%252Bb&pwd=QK42"
        val decoded = Result.Yunx.NetDisk("https://pan.quark.cn/s/Share42?from=a%2Bb&pwd=QK42", "pan.quark.cn")
        // The encoded deep link routes when entered, but contains no literal HTTP(S) clipboard marker.
        assertEntryPoints(withPassword, decoded, null)
        val existing = "yunx://resolve?url=https%3A%2F%2Fdrive.uc.cn%2Fs%2FUcShare42%3Fpwd%3DUC42&pwd=No42"
        assertEntryPoints(existing, Result.Yunx.NetDisk("https://drive.uc.cn/s/UcShare42?pwd=UC42", "drive.uc.cn"), null)
        assertEntryPoints("yunx://resolve?pwd=QK42", Result.Invalid(Reason.InvalidLink), null)
    }

    @Test
    fun homeRejectsMultipleIndependentLinksInEitherOrder() {
        val video = "https://b23.tv/Example42"
        val share = "https://pan.quark.cn/s/Share42?pwd=QK42"
        val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&tr=https://tracker.example/announce"
        for (text in listOf("$video $share", "$share，$video", "$magnet $video", "$video\n$magnet")) {
            val expected = Result.Invalid(Reason.MultipleLinks)
            assertEntryPoints(text, expected, null)
            assertEquals(text, expected, LinkRouter.route(text, preferYunxVideo = false))
        }
    }

    @Test
    fun homeAppliesTheHostGateAndNormalizesTheSchemeBeforeShareRecognition() {
        val foreignHost = "https://example.org/api/srr?sk=Ab123-Cd456"
        val ordinary = Result.YtDlp(foreignHost, "example.org")
        assertEntryPoints(foreignHost, ordinary, ordinary)

        val uppercase = "HTTPS://PAN.QUARK.CN/s/Share42?pwd=QK42"
        val yunx = Result.Yunx.NetDisk("https://PAN.QUARK.CN/s/Share42?pwd=QK42", "pan.quark.cn")
        assertEntryPoints(uppercase, yunx, yunx)
    }

    private fun assertEntryPoints(input: String, route: Result, suggestion: Result?) {
        assertEquals(input, route, LinkRouter.route(input))
        assertEquals(input, suggestion, LinkRouter.clipboardSuggestion(input))
    }

    private data class Video(val url: String, val host: String, val platform: VideoPlatform)

    private data class Share(
        val host: String,
        val path: String,
        val platformId: String,
        val shareId: String,
        val password: String
    )
}
