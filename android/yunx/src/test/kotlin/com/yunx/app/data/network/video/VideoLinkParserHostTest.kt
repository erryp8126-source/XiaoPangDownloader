/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.network.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoLinkParserHostTest {
    @Test
    fun rejectsPlatformNamesOutsideTheActualHost() {
        for (link in listOf(
            "https://example.org/b23.tv/ABC",
            "https://example.org/?redirect=https://v.douyin.com/abc123",
            "https://example.org/path?ref=bilibili.com/video/BV1GJ411x7h7",
            "https://b23.tv.example.org/ABC",
            "https://notb23.tv/ABC",
            "https://b23.tv@example.org/ABC"
        )) {
            assertNull(link, VideoLinkParser.parse(link))
        }
    }

    @Test
    fun acceptsPortsCredentialsCaseAndSubdomainsOnPlatformUrls() {
        val examples = mapOf(
            "https://b23.tv:443/ABC" to VideoPlatform.BILIBILI,
            "https://user:pass@v.douyin.com/ShareId/" to VideoPlatform.DOUYIN,
            "HTTPS://B23.TV/MixedCase" to VideoPlatform.BILIBILI,
            "https://member:sample@www.bilibili.com:443/video/BV1GJ411x7h7" to VideoPlatform.BILIBILI,
            "https://photo.xiaohongshu.com/explore/123456abcdef" to VideoPlatform.XHS
        )
        for ((url, platform) in examples) {
            val result = requireNotNull(VideoLinkParser.parse(url)) { url }
            assertEquals(url, platform, result.platform)
            assertEquals(url, "https:" + url.substringAfter(':'), result.url)
        }
    }

    @Test
    fun parsesDouyinSlidesUrlAndRoutesWebViewToNotePathKeepingOriginalUrl() {
        val slidesUrl = "https://www.douyin.com/slides/7701659885695950747?enter_from=share&is_slides=1"
        val detected = requireNotNull(VideoLinkParser.parse(slidesUrl))
        assertEquals(VideoPlatform.DOUYIN, detected.platform)
        assertEquals("7701659885695950747", detected.id)
        assertEquals(slidesUrl, detected.url)
        assertEquals(false, detected.isShortLink)
        assertEquals("note", DouyinImagePicker.webPathType(detected.url, detected.kind))

        assertNull(VideoLinkParser.parse("https://evil-douyin.com/slides/7701659885695950747"))
    }
}
