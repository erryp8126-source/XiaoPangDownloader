package com.deniscerri.ytdl.ui.home

import android.content.Intent
import com.yunx.app.data.network.ShareLinkParser
import com.yunx.app.data.network.video.VideoLinkParser
import com.yunx.app.data.network.video.VideoPlatform
import com.yunx.app.util.DeepLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkRouterTest {
    @Test
    fun matchesYunxVideoParserAndDeepLinksAcrossAllSevenPlatforms() {
        val examples = listOf(
            "9.29 复制打开抖音【口令】 https://v.douyin.com/abc-_D/，打开抖音。9@" to VideoPlatform.DOUYIN,
            "https://v.douyin.com/6LyZSlqHrC4/" to VideoPlatform.DOUYIN,
            "https://www.douyin.com/video/1234567890123456789" to VideoPlatform.DOUYIN,
            "https://www.douyin.com/note/7701659885695950747" to VideoPlatform.DOUYIN,
            "https://www.douyin.com/slides/7701659885695950747?from=share&is_slides=1" to VideoPlatform.DOUYIN,
            "小红书笔记丨口令「A1b2」 https://xhslink.com/a/Sample42 复制这条信息" to VideoPlatform.XHS,
            "https://www.xiaohongshu.com/explore/65abcd0123ff?xsec_token=example" to VideoPlatform.XHS,
            "https://b23.tv/BvSample" to VideoPlatform.BILIBILI,
            "HTTPS://B23.TV/BvSample" to VideoPlatform.BILIBILI,
            "https://www.bilibili.com/video/BV1GJ411x7h7" to VideoPlatform.BILIBILI,
            "https://v.kuaishou.com/xyZ1" to VideoPlatform.KUAISHOU,
            "https://www.kuaishou.com/f/XxxXxx" to VideoPlatform.KUAISHOU,
            "https://weibo.com/12345678/Abc123xyz" to VideoPlatform.WEIBO,
            "https://www.acfun.cn/v/ac123456" to VideoPlatform.ACFUN,
            "https://www.pixiv.net/en/artworks/123456" to VideoPlatform.PIXIV
        )
        for ((text, platform) in examples) {
            val parsed = requireNotNull(VideoLinkParser.parse(text)) { text }
            assertEquals(text, platform, parsed.platform)
            val host = java.net.URI(parsed.url).host.lowercase(java.util.Locale.ROOT)
            assertEquals(text, LinkRouter.Result.Yunx.Video(parsed.url, host, platform), LinkRouter.route(text))
            val route = LinkRouter.route(text) as LinkRouter.Result.Yunx.Video
            val forwarded = requireNotNull(DeepLinks.textFrom(Intent.ACTION_SEND, null, route.text))
            assertEquals(text, parsed, VideoLinkParser.parse(forwarded))
            assertEquals(text, LinkRouter.Result.YtDlp(parsed.url, host), LinkRouter.route(text, preferYunxVideo = false))
        }
    }

    @Test
    fun recognizesYunxDeepLinkWithoutDuplicatingItsDecoder() {
        val deepLink = "yunx://resolve?url=https%3A%2F%2Fpan.quark.cn%2Fs%2FAbcd&pwd=1234"
        val decoded = requireNotNull(DeepLinks.textFrom(Intent.ACTION_VIEW, deepLink, null))
        assertEquals("1234", ShareLinkParser.parse(decoded)?.pwd)
        assertEquals(LinkRouter.Result.Yunx.NetDisk(decoded, "pan.quark.cn"), LinkRouter.route(deepLink))
        assertEquals(LinkRouter.Result.Invalid(LinkRouter.Reason.InvalidLink), LinkRouter.route("yunx://resolve?pwd=1234"))
    }

    @Test
    fun routesMediaUrlsWithoutLosingTheirQuery() {
        val url = "https://example.org/video.mp4?token=one%2Btwo#part"
        assertEquals(LinkRouter.Result.YtDlp(url, "example.org"), LinkRouter.route("标题： $url。"))
        val youtube = "https://www.youtube.com/watch?v=example1234"
        assertNull(VideoLinkParser.parse(youtube))
        assertEquals(LinkRouter.Result.YtDlp(youtube, "www.youtube.com"), LinkRouter.route(youtube))
    }

    @Test
    fun routesSupportedCloudShares() {
        val shares = mapOf(
            "pan.quark.cn" to "/s/sample1",
            "drive.uc.cn" to "/s/sample2",
            "pan.xunlei.com" to "/s/sample-id",
            "pan.baidu.com" to "/s/1sample_id",
            "yun.139.com" to "/shareweb/#/w/i/sample-id",
            "www.123pan.com" to "/s/2785Vv-T4Ded",
            "123865.cn" to "/s/2785Vv-T4Ded",
            "8.share.123pan.cn" to "/123pan/2785Vv-T4Ded",
            "www.123pan.cn" to "/api/srr?sk=2785Vv-T4Ded&st=s",
            "115cdn.com" to "/s/sws8lxs36jf",
            "115.com" to "/sws8lxs36jf-n307/",
            "www.guangyapan.com" to "/s/sample-id",
            "abc.ilanzou.com" to "/s/sample-id",
            "abc.lanzn.com" to "/iXnuF4c8sqmb"
        )
        shares.forEach { (host, path) ->
            val url = "https://$host$path"
            assertEquals(url, LinkRouter.Result.Yunx.NetDisk(url, host), LinkRouter.route(url))
        }
    }

    @Test
    fun preservesShareTextAndItsExtractionCode() {
        val text = "分享给你： https://pan.baidu.com/s/1Example?from=share\n提取码：a1b2"
        assertEquals(LinkRouter.Result.Yunx.NetDisk(text, "pan.baidu.com"), LinkRouter.route(text))
        assertEquals(LinkRouter.Result.Yunx.NetDisk(text, "pan.baidu.com"), LinkRouter.route(text, preferYunxVideo = false))
        assertNull(VideoLinkParser.parse(text))
        val share = requireNotNull(DeepLinks.textFrom(Intent.ACTION_SEND, null, text))
        assertEquals("a1b2", ShareLinkParser.parse(share)?.pwd)
    }

    @Test
    fun recognizesBareAndExplicitCodesAndFormattedCommands() {
        for (text in listOf("a1b2", "ABCD", "提取码：A1B2Z9", "口令：夸克示例", "「迅雷示例资源」", "/*移动云盘:/")) {
            assertEquals(text, LinkRouter.Result.Yunx.NetDisk(text), LinkRouter.route(text))
        }
    }

    @Test
    fun reportsEmptyAndUnrecognizedTextSeparately() {
        assertNull(VideoLinkParser.parse(" \n "))
        assertEquals(LinkRouter.Result.Invalid(LinkRouter.Reason.Empty), LinkRouter.route(" \n "))
        for (text in listOf("普通短文字", "abcde", "example.org/video.mp4", "https://")) {
            assertEquals(text, LinkRouter.Result.Invalid(LinkRouter.Reason.InvalidLink), LinkRouter.route(text))
        }
    }

    @Test
    fun rejectsMultipleLinksAndNonHttpSchemes() {
        val videoAndCloud = "https://v.douyin.com/abc123/ https://pan.quark.cn/s/share1"
        assertEquals(VideoPlatform.DOUYIN, VideoLinkParser.parse(videoAndCloud)?.platform)
        assertEquals(LinkRouter.Result.Invalid(LinkRouter.Reason.MultipleLinks), LinkRouter.route(videoAndCloud))
        assertEquals(
            LinkRouter.Result.Invalid(LinkRouter.Reason.MultipleLinks),
            LinkRouter.route("https://pan.quark.cn/s/abc，https://example.org/video.mp4")
        )
        for (text in listOf("ftp://example.org/movie.mp4", "file:///tmp/movie.mp4", "ed2k://link", "thunder://link")) {
            assertNull(VideoLinkParser.parse(text))
            assertEquals(text, LinkRouter.Result.Invalid(LinkRouter.Reason.UnsupportedScheme), LinkRouter.route(text))
        }
    }

    @Test
    fun routesMagnetWithItsNameAndTrackerThroughTheExistingShareIntent() {
        val magnet = "magnet:?xt=urn:btih:ABC123&dn=Sample%20file&tr=https://tracker.example/announce"
        val route = LinkRouter.Result.Yunx.Magnet(magnet)
        assertEquals(route, LinkRouter.route(magnet))
        assertEquals(route, LinkRouter.route("MAGNET:" + magnet.substringAfter(':'), preferYunxVideo = false))
        assertEquals(route, LinkRouter.route("示例磁力：${magnet}，复制打开"))
        assertEquals(route, LinkRouter.clipboardSuggestion(magnet))
        assertEquals(magnet, DeepLinks.textFrom(Intent.ACTION_SEND, null, route.text))
    }

    @Test
    fun rejectsAnEmptyMagnetAndAdditionalIndependentLinks() {
        val magnet = "magnet:?xt=urn:btih:ABC123&dn=test&tr=udp://tracker.example:1337"
        val web = "https://b23.tv/ABC"
        val multiple = LinkRouter.Result.Invalid(LinkRouter.Reason.MultipleLinks)
        assertEquals(multiple, LinkRouter.route("$magnet $web"))
        assertEquals(multiple, LinkRouter.route("$web，$magnet"))
        assertNull(LinkRouter.clipboardSuggestion("$magnet $web"))
        assertEquals(LinkRouter.Result.Invalid(LinkRouter.Reason.InvalidLink), LinkRouter.route("magnet:?"))
        assertNull(LinkRouter.clipboardSuggestion("magnet:?"))
    }

    @Test
    fun clipboardSuggestionsRequireARecognizableLinkOrMarkedCode() {
        for (text in listOf("a1b2", "ABCD", "1234", "密码：1234", "普通短文字", "")) {
            assertNull(text, LinkRouter.clipboardSuggestion(text))
        }
        assertEquals(LinkRouter.Result.Yunx.NetDisk("ABCD"), LinkRouter.route("ABCD"))
        for (text in listOf(
            "提取码：a1b2", "访问码:ABCD", "/*移动云盘:/", "「迅雷示例资源」",
            "口令：夸克示例", "http://example.org/movie.mp4",
            "https://pan.quark.cn/s/Abcd 提取码：a1b2"
        )) {
            assertEquals(text, LinkRouter.route(text), LinkRouter.clipboardSuggestion(text))
        }
    }

    @Test
    fun doesNotRouteAnUnrelatedOriginAsACloudShare() {
        for (url in listOf(
            "https://pan.quark.cn.example.org/s/abc",
            "https://example.org/pan.baidu.com/s/1Example",
            "https://example.org/watch?v=https://pan.quark.cn/s/abc"
        )) {
            assertEquals(LinkRouter.Result.YtDlp(url, java.net.URI(url).host), LinkRouter.route(url))
        }
    }

    @Test
    fun ignoresVideoPlatformNamesOutsideTheUrlHost() {
        for (url in listOf(
            "https://example.org/b23.tv/ABC",
            "https://example.org/?redirect=https://v.douyin.com/abc123",
            "https://notb23.tv/ABC",
            "https://b23.tv.example.org/ABC",
            "https://b23.tv@example.org/ABC"
        )) {
            assertNull(url, VideoLinkParser.parse(url))
            assertEquals(url, LinkRouter.Result.YtDlp(url, java.net.URI(url).host), LinkRouter.route(url))
        }
    }
}
