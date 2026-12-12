/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.network

import android.content.Intent
import com.yunx.app.data.download.MagnetLink
import com.yunx.app.data.network.video.VideoLinkParser
import com.yunx.app.util.DeepLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YunxLinkRecognitionSnapshotTest {
    @Test
    fun allSevenVideoPlatformsExposeStableResourceIdsKindsAndUrls() {
        val examples = listOf(
            Video("DOUYIN", "video", "1234567890123456789", "https://www.douyin.com/video/1234567890123456789?from=share"),
            Video("XHS", "note", "65abcd0123ff", "https://www.xiaohongshu.com/explore/65abcd0123ff?xsec_token=a%2Bb"),
            Video("KUAISHOU", "photo", "Photo42", "https://www.kuaishou.com/short-video/Photo42"),
            Video("WEIBO", "status", "Abc123xyz", "https://weibo.com/12345678/Abc123xyz"),
            Video("ACFUN", "ac", "123456", "https://www.acfun.cn/v/ac123456"),
            Video("BILIBILI", "video", "BV1GJ411x7h7", "https://www.bilibili.com/video/BV1GJ411x7h7?p=2"),
            Video("PIXIV", "artwork", "123456", "https://www.pixiv.net/en/artworks/123456")
        )
        examples.forEach { expected ->
            assertEquals(expected, videoSnapshot("转发「示例」 ${expected.url}，打开看看"))
        }
    }

    @Test
    fun shortLinksHaveNoResourceIdBeforeNetworkExpansion() {
        val examples = listOf(
            Video("DOUYIN", "short", "", "https://v.douyin.com/Example42/?from=share", short = true),
            Video("XHS", "short", "", "https://xhslink.com/a/Sample42?token=a%2Bb", short = true),
            Video("KUAISHOU", "short", "", "https://v.kuaishou.com/Example42", short = true),
            Video("BILIBILI", "short", "", "https://B23.TV/BvSample", short = true)
        )
        examples.forEach { expected ->
            val input = "HTTPS:" + expected.url.substringAfter(':')
            assertEquals(expected, videoSnapshot(input))
        }
    }

    @Test
    fun sharePlatformIdResourceIdAndPasswordSurviveAnAndroidShare() {
        val examples = listOf(
            Share("https://pan.quark.cn/s/Share42?pwd=QK42", "QUARK", "Share42", "QK42"),
            Share("https://drive.uc.cn/s/UcShare42", "UC", "UcShare42", "Txt9"),
            Share("https://pan.xunlei.com/s/Xl-file_42?pwd=XL42", "XUNLEI", "Xl-file_42", "XL42"),
            Share("https://pan.baidu.com/s/1Baidu_42?pwd=BD42", "BAIDU", "Baidu_42", "BD42"),
            Share("https://yun.139.com/shareweb/#/w/i/Mobile_42", "C139", "Mobile_42", "Txt9"),
            Share("https://www.123pan.com/s/Ab123-Cd456?pwd=P123", "PAN123", "Ab123-Cd456", "P123"),
            Share("https://42.share.123pan.cn/123pan/Cd456-Ef789", "PAN123", "Cd456-Ef789", "Txt9"),
            Share("https://www.123pan.cn/api/srr?sk=Ef789-Gh012&st=s", "PAN123", "Ef789-Gh012", "Txt9"),
            Share("https://115cdn.com/s/sws8lxs36jf?password=MP42", "PAN115", "sws8lxs36jf", "MP42"),
            Share("https://115rc.com/s/sws8lxs36jf", "PAN115", "sws8lxs36jf", "Txt9"),
            Share("https://115.com/sws8lxs36jf-n307/", "PAN115", "sws8lxs36jf", "n307"),
            Share("https://www.guangyapan.com/s/Gy-file_42", "GUANGYA", "Gy-file_42", "Txt9"),
            Share("https://abc.lanzn.com/iXnuF4c8sqmb?passcode=LZ42", "LANZOU", "iXnuF4c8sqmb", "LZ42"),
            Share("https://abc.ilanzou.com/s/Pro-file_42?pass=IL42", "ILANZOU", "Pro-file_42", "IL42")
        )
        for ((url, platform, id, password) in examples) {
            val text = "分享链接：$url\n提取码：Txt9"
            val forwarded = DeepLinks.textFrom(Intent.ACTION_SEND, null, "  $text  ")
            assertEquals(text, forwarded)
            assertShare(requireNotNull(forwarded), platform, id, password)
        }
    }

    @Test
    fun commandRecognitionKeeps139CodeTypesAndTheXunleiTextFallback() {
        assertEquals(
            C139Kouling(code = "移动云盘", codeType = 2, password = "A139"),
            C139KoulingParser.parse("分享：/*移动云盘:/ 访问码：A139")
        )
        assertEquals(
            C139Kouling(code = "Code-42", codeType = 1),
            C139KoulingParser.parse("分享：/*Code-42:/")
        )
        assertNull(C139KoulingParser.parse("访问码：A139"))

        assertEquals("迅雷示例资源42", XunleiKouling.normalize(" 「迅雷示例资源42」 "))
        assertTrue(XunleiKouling.looksLikeKouling("「迅雷示例资源42」"))
        assertTrue(XunleiKouling.looksLikeKouling("迅雷示例资源42"))
        assertFalse(XunleiKouling.looksLikeKouling("AB42"))
    }

    @Test
    fun magnetDisplayNameDecodesPercentSpaceButPreservesTheLiteralPlus() {
        val magnet = "MAGNET:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567" +
            "&dn=中文+示例%20文件&tr=https://tracker.example/announce&tr=udp://tracker.example:1337"
        val forwarded = requireNotNull(DeepLinks.textFrom(Intent.ACTION_SEND, null, "  $magnet  "))
        assertEquals(magnet, forwarded)
        assertTrue(MagnetLink.isMagnet(forwarded))
        assertEquals("中文+示例 文件", MagnetLink.displayName(forwarded))
        assertEquals("0123456789ABCDEF0123456789ABCDEF01234567", MagnetLink.infoHash(forwarded))

        assertFalse(MagnetLink.isMagnet("magnet:"))
        assertFalse(MagnetLink.isMagnet("magnet:?"))
        assertEquals("", MagnetLink.infoHash("magnet:?"))
    }

    @Test
    fun emptyMagnetIsRecognizedAsAnInvalidInputForTheDownloadDialog() {
        for (input in listOf("magnet:?", "  MAGNET:?  ")) {
            assertTrue(MagnetLink.isEmptyMagnet(input))
            assertFalse(MagnetLink.isMagnet(input))
        }
        val valid = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
        assertFalse(MagnetLink.isEmptyMagnet(valid))
        assertTrue(MagnetLink.isMagnet(valid))
        assertFalse(MagnetLink.isEmptyMagnet("https://example.org/file.mp4"))
    }

    @Test
    fun viewIntentDecodesYunxUrlsOnceAndPreservesAnEmbeddedPassword() {
        val deepLink = "yunx://resolve?url=https%3A%2F%2Fpan.quark.cn%2Fs%2FShare42%3Ffrom%3Da%252Bb&pwd=QK42"
        val decoded = DeepLinks.textFrom(Intent.ACTION_VIEW, deepLink, null)
        assertEquals("https://pan.quark.cn/s/Share42?from=a%2Bb&pwd=QK42", decoded)
        assertShare(requireNotNull(decoded), "QUARK", "Share42", "QK42")

        val existing = "YUNX://resolve?url=https%3A%2F%2Fdrive.uc.cn%2Fs%2FUcShare42%3Fpwd%3DUC42&pwd=No42"
        assertEquals("https://drive.uc.cn/s/UcShare42?pwd=UC42", DeepLinks.textFrom(Intent.ACTION_VIEW, existing, null))
        assertEquals(deepLink, DeepLinks.textFrom(Intent.ACTION_SEND, null, deepLink))
        assertNull(DeepLinks.textFrom(Intent.ACTION_VIEW, "yunx://resolve?pwd=QK42", null))
        assertNull(DeepLinks.textFrom(Intent.ACTION_PROCESS_TEXT, null, "  "))
    }

    @Test
    fun yunxParsersRecognizeTheFirstLinkWithoutScanningTheSecond() {
        val video = "https://b23.tv/Example42"
        val share = "https://pan.quark.cn/s/Share42?pwd=QK42"
        assertEquals(Video("BILIBILI", "short", "", video, short = true), videoSnapshot("$video $share"))
        assertNull(ShareLinkParser.parse("$video $share"))
        assertNull(videoSnapshot("$share $video"))
        assertShare("$share $video", "QUARK", "Share42", "QK42")
        assertShare("$share https://drive.uc.cn/s/Another42?pwd=UC42", "QUARK", "Share42", "QK42")
    }

    @Test
    fun retainsTheLegacyCloudSchemeAndRejects123SrrOnAnUnrelatedHost() {
        assertNull(ShareLinkParser.parse("HTTPS://PAN.QUARK.CN/s/Share42?pwd=QK42"))
        assertNull(ShareLinkParser.parse("https://example.org/api/srr?sk=Ab123-Cd456"))
    }

    private fun videoSnapshot(input: String): Video? =
        VideoLinkParser.parse(input)?.let { Video(it.platform.name, it.kind, it.id, it.url, it.isShortLink) }

    private fun assertShare(input: String, platform: String, id: String, password: String?) {
        val actual = requireNotNull(ShareLinkParser.parse(input)) { input }
        assertEquals(input, platform, actual.platform.name)
        assertEquals(input, id, actual.shareId)
        assertEquals(input, password, actual.pwd)
    }

    private data class Video(
        val platformId: String,
        val kind: String,
        val resourceId: String,
        val url: String,
        val short: Boolean = false
    )

    private data class Share(val url: String, val platformId: String, val shareId: String, val password: String)
}
