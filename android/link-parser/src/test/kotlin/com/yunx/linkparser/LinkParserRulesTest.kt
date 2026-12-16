/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.linkparser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkParserRulesTest {

    @Test
    fun recognizesAllSevenDomesticVideoPlatformsAndShortLinks() {
        val cases = listOf(
            "https://b23.tv/BV1xx411c7mD" to VideoPlatformId.BILIBILI,
            "https://bili2233.cn/AbC123" to VideoPlatformId.BILIBILI,
            "https://www.bilibili.com/video/BV1GJ411x7h7" to VideoPlatformId.BILIBILI,
            "https://v.douyin.com/iRNB2abc/" to VideoPlatformId.DOUYIN,
            "https://jx.douyin.com/AbCdEf12" to VideoPlatformId.DOUYIN,
            "https://www.douyin.com/video/7123456789012345678" to VideoPlatformId.DOUYIN,
            "https://www.douyin.com/note/7701659885695950747" to VideoPlatformId.DOUYIN,
            "https://www.douyin.com/slides/7701659885695950747" to VideoPlatformId.DOUYIN,
            "https://xhslink.com/o/12345abcde" to VideoPlatformId.XHS,
            "https://www.xiaohongshu.com/explore/65a1b2c3d4e5f6a7b8c9" to VideoPlatformId.XHS,
            "https://v.kuaishou.com/abc123" to VideoPlatformId.KUAISHOU,
            "https://www.kuaishou.com/short-video/3xabc123def" to VideoPlatformId.KUAISHOU,
            "https://weibo.com/1234567890/AbCdEf123" to VideoPlatformId.WEIBO,
            "https://video.weibo.com/show?fid=1034:499999999999" to VideoPlatformId.WEIBO,
            "https://www.acfun.cn/v/ac12345678" to VideoPlatformId.ACFUN,
            "https://www.pixiv.net/artworks/123456789" to VideoPlatformId.PIXIV
        )
        for ((url, expected) in cases) {
            val parsed = requireNotNull(VideoLinkRules.parse(url)) { url }
            assertEquals(url, expected, parsed.platform)
        }
    }

    @Test
    fun enforcesHostBoundariesPortsCredentialsCaseAndSubdomains() {
        for (spoof in listOf(
            "https://example.org/b23.tv/ABC",
            "https://example.org/?redirect=https://v.douyin.com/abc123",
            "https://example.org/path?ref=bilibili.com/video/BV1GJ411x7h7",
            "https://b23.tv.example.org/ABC",
            "https://notb23.tv/ABC",
            "https://b23.tv@example.org/ABC"
        )) {
            assertNull(spoof, VideoLinkRules.parse(spoof))
        }

        val valid = mapOf(
            "https://b23.tv:443/ABC" to VideoPlatformId.BILIBILI,
            "https://user:pass@v.douyin.com/ShareId/" to VideoPlatformId.DOUYIN,
            "HTTPS://B23.TV/MixedCase" to VideoPlatformId.BILIBILI,
            "https://member:sample@www.bilibili.com:443/video/BV1GJ411x7h7" to VideoPlatformId.BILIBILI,
            "https://photo.xiaohongshu.com/explore/123456abcdef" to VideoPlatformId.XHS
        )
        for ((url, platform) in valid) {
            val parsed = requireNotNull(VideoLinkRules.parse(url)) { url }
            assertEquals(url, platform, parsed.platform)
            assertEquals(url, "https:" + url.substringAfter(':'), parsed.url)
        }
    }

    @Test
    fun unwrapsYunxViewDataAndDetectsMagnets() {
        val encoded = "yunx://resolve?url=https%3A%2F%2Fpan.quark.cn%2Fs%2Fabc123&pwd=x9k2"
        assertTrue(DeepLinkRules.isYunxResolveUri(encoded))
        assertEquals("https://pan.quark.cn/s/abc123?pwd=x9k2", DeepLinkRules.unwrapYunxViewData(encoded))
        assertNull(DeepLinkRules.unwrapYunxViewData("yunx://resolve?"))

        assertTrue(DeepLinkRules.isMagnet("MAGNET:?xt=urn:btih:ABC123"))
        assertFalse(DeepLinkRules.isMagnet("magnet:"))
        assertFalse(DeepLinkRules.isMagnet("magnet:?"))
        assertTrue(DeepLinkRules.isEmptyMagnet("magnet:?"))
        assertTrue(DeepLinkRules.isEmptyMagnet("  MAGNET:?  "))
        assertFalse(DeepLinkRules.isEmptyMagnet("magnet:?xt=urn:btih:ABC123"))
    }

    @Test
    fun validatesCloudShareHostsStrictly() {
        for (host in listOf("pan.quark.cn", "sub.123pan.cn", "pan.baidu.com", "lanzoux.com", "my.lanzoui.com")) {
            assertTrue(host, ShareLinkHostRules.isSupportedCloudShareHost(host))
        }
        for (spoof in listOf("pan.quark.cn.example.org", "notlanzoux.com", "example.org", "")) {
            assertFalse(spoof, ShareLinkHostRules.isSupportedCloudShareHost(spoof))
        }
    }

    @Test
    fun recognizesDouyinSlidesPreservingIdQueryOriginalUrlAndHostBoundaries() {
        val raw = "https://www.douyin.com/slides/7701659885695950747?from=share&is_slides=1"
        val parsed = requireNotNull(VideoLinkRules.parse("看看这个图集 $raw 复制打开"))
        assertEquals(VideoPlatformId.DOUYIN, parsed.platform)
        assertEquals("7701659885695950747", parsed.id)
        assertEquals(raw, parsed.url)
        assertFalse(parsed.isShortLink)

        val bareDomain = requireNotNull(VideoLinkRules.parse("HTTPS://douyin.com/slides/7701659885695950747"))
        assertEquals("7701659885695950747", bareDomain.id)
        assertEquals("https://douyin.com/slides/7701659885695950747", bareDomain.url)

        val shortSample = requireNotNull(VideoLinkRules.parse("https://v.douyin.com/6LyZSlqHrC4/"))
        assertEquals(VideoPlatformId.DOUYIN, shortSample.platform)
        assertTrue(shortSample.isShortLink)
        assertEquals("", shortSample.id)
        assertEquals("https://v.douyin.com/6LyZSlqHrC4/", shortSample.url)

        for (spoof in listOf(
            "https://example.org/www.douyin.com/slides/7701659885695950747",
            "https://notdouyin.com/slides/7701659885695950747",
            "https://douyin.com.example.org/slides/7701659885695950747"
        )) {
            assertNull(spoof, VideoLinkRules.parse(spoof))
        }
    }

    @Test
    fun keepsStandardLanzouAndPremiumILanzouIndependentAndBoundsTrustedFallbacks() {
        assertTrue(ShareLinkHostRules.isStandardLanzouHost("www.lanzou.com"))
        assertTrue(ShareLinkHostRules.isStandardLanzouHost("pan.lanzoui.com"))
        assertTrue(ShareLinkHostRules.isStandardLanzouHost("user.lanzn.com"))
        assertFalse(ShareLinkHostRules.isStandardLanzouHost("www.ilanzou.com"))
        assertTrue(ShareLinkHostRules.isPremiumILanzouHost("www.ilanzou.com"))
        assertFalse(ShareLinkHostRules.isPremiumILanzouHost("www.lanzou.com"))

        val candidates = ShareLinkHostRules.buildStandardLanzouCandidateUrls(
            "http://user:secret@www.lanzou.com/inD1m2kc7oab?token=priv#frag"
        )
        assertEquals(4, candidates.size)
        assertEquals("https://www.lanzou.com/inD1m2kc7oab", candidates.first())
        assertTrue(candidates.contains("https://pan.lanzoui.com/inD1m2kc7oab"))
        assertTrue(candidates.all { it.startsWith("https://") && !it.contains("secret") && !it.contains("token=") })
        assertTrue(candidates.none { it.contains("ilanzou") })

        // 蓝奏优享独立，绝不混入标准蓝奏备用域名
        val ilanzou = ShareLinkHostRules.buildStandardLanzouCandidateUrls("https://www.ilanzou.com/s/AbCdEf")
        assertEquals(listOf("https://www.ilanzou.com/s/AbCdEf"), ilanzou)

        // lanzov.com 属于标准蓝奏域名族，且支持从含中文逗号/提取码的整段分享文案中提取干净 URL
        assertTrue(ShareLinkHostRules.isStandardLanzouHost("wwyi.lanzov.com"))
        assertFalse(ShareLinkHostRules.isPremiumILanzouHost("wwyi.lanzov.com"))
        val fromSentence = ShareLinkHostRules.buildStandardLanzouCandidateUrls(
            "公众意见表下载链接：https://wwyi.lanzov.com/inD1m2kc7oab，密码:6q0c"
        )
        assertEquals(
            listOf(
                "https://wwyi.lanzov.com/inD1m2kc7oab",
                "https://pan.lanzoui.com/inD1m2kc7oab",
                "https://www.lanzoui.com/inD1m2kc7oab",
                "https://www.lanzouv.com/inD1m2kc7oab"
            ),
            fromSentence
        )
    }
}
