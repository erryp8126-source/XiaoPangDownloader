package com.deniscerri.ytdl.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XPhotoFallbackParserTest {

    @Test
    fun extractsStatusIdFromAllowedHostsAndRejectsSpoofedHosts() {
        assertEquals(
            "1546290906046816256",
            XPhotoFallbackParser.extractStatusId("https://x.com/NASA/status/1546290906046816256?s=20")
        )
        assertEquals(
            "1876543210987654321",
            XPhotoFallbackParser.extractStatusId("看看这个 https://mobile.twitter.com/i/statuses/1876543210987654321 分享")
        )
        assertNull(XPhotoFallbackParser.extractStatusId("https://evilx.com/NASA/status/1546290906046816256"))
        assertNull(XPhotoFallbackParser.extractStatusId("https://x.com/home"))
        assertNull(XPhotoFallbackParser.extractStatusId("javascript:alert(1)"))
    }

    @Test
    fun matchesNoVideoAndUnsupportedUrlErrorsOnly() {
        assertTrue(XPhotoFallbackParser.isNoVideoInTweetError("ERROR: [twitter] 123: No video could be found in this tweet"))
        assertTrue(XPhotoFallbackParser.isNoVideoInTweetError("ERROR: Unsupported URL: https://www.nasa.gov/news/"))
        assertFalse(XPhotoFallbackParser.isNoVideoInTweetError("HTTP Error 429: Too Many Requests"))
        assertFalse(XPhotoFallbackParser.isNoVideoInTweetError("Sign in to confirm you're not a bot"))
    }

    @Test
    fun upgradesPbsMediaUrlsToOrigAndParsesFxAndVxJsonWithDedup() {
        assertEquals(
            "https://pbs.twimg.com/media/FXa1b2c?format=jpg&name=orig",
            XPhotoFallbackParser.upgradePhotoToOrigUrl("https://pbs.twimg.com/media/FXa1b2c.jpg")
        )
        assertEquals(
            "https://pbs.twimg.com/media/FXa1b2c?format=png&name=orig",
            XPhotoFallbackParser.upgradePhotoToOrigUrl("https://pbs.twimg.com/media/FXa1b2c?format=png&name=small")
        )

        val fxJson = """
            {
              "code": 200,
              "tweet": {
                "text": "Webb deep field",
                "author": { "name": "NASA", "screen_name": "NASA" },
                "media": {
                  "photos": [
                    { "type": "photo", "url": "https://pbs.twimg.com/media/ImgOne.jpg", "width": 2000, "height": 2048 }
                  ],
                  "all": [
                    { "type": "photo", "url": "https://pbs.twimg.com/media/ImgOne.jpg" },
                    { "type": "photo", "url": "https://pbs.twimg.com/media/ImgTwo.png", "width": 1200, "height": 900 },
                    { "type": "video", "url": "https://video.twimg.com/ext_tw_video/1.mp4" }
                  ]
                }
              }
            }
        """.trimIndent()

        val fxPost = XPhotoFallbackParser.parseFxTwitterJson("1546290906046816256", fxJson)
        assertNotNull(fxPost)
        assertEquals("NASA", fxPost!!.author)
        assertEquals("FxTwitter", fxPost.sourceApi)
        assertEquals(2, fxPost.photos.size)
        assertEquals("https://pbs.twimg.com/media/ImgOne?format=jpg&name=orig", fxPost.photos[0].url)
        assertEquals("jpg", fxPost.photos[0].ext)
        assertEquals(2000, fxPost.photos[0].width)
        assertEquals("https://pbs.twimg.com/media/ImgTwo?format=png&name=orig", fxPost.photos[1].url)
        assertEquals("png", fxPost.photos[1].ext)
        assertEquals("X_NASA_1546290906046816256_p1.jpg", XPhotoFallbackParser.buildSuggestedFileName(fxPost, fxPost.photos[0]))

        val vxJson = """
            {
              "text": "ESA photo",
              "user_name": "ESA/Hubble",
              "media_extended": [
                { "type": "image", "url": "https://pbs.twimg.com/media/VxOne.webp", "size": { "width": 1600, "height": 1200 } }
              ]
            }
        """.trimIndent()
        val vxPost = XPhotoFallbackParser.parseVxTwitterJson("9999999999", vxJson)
        assertNotNull(vxPost)
        assertEquals(1, vxPost!!.photos.size)
        assertEquals("webp", vxPost.photos[0].ext)
        assertEquals("X_ESA_Hubble_9999999999_p1.webp", XPhotoFallbackParser.buildSuggestedFileName(vxPost, vxPost.photos[0]))
    }

    @Test
    fun enforcesStrictApiAndPhotoAllowlistsAndDropsUntrustedRedirectOrSsrfTargets() {
        assertTrue(XPhotoFallbackParser.isAllowedApiUrl("https://api.fxtwitter.com/status/1546290906046816256"))
        assertTrue(XPhotoFallbackParser.isAllowedApiUrl("https://api.vxtwitter.com/Twitter/status/1546290906046816256"))
        assertFalse(XPhotoFallbackParser.isAllowedApiUrl("http://api.fxtwitter.com/status/1546290906046816256"))
        assertFalse(XPhotoFallbackParser.isAllowedApiUrl("https://user:pass@api.fxtwitter.com/status/1546290906046816256"))
        assertFalse(XPhotoFallbackParser.isAllowedApiUrl("http://127.0.0.1:8080/status/1"))

        assertTrue(XPhotoFallbackParser.isAllowedPhotoUrl("https://pbs.twimg.com/media/Abc123?format=jpg&name=orig"))
        assertFalse(XPhotoFallbackParser.isAllowedPhotoUrl("http://pbs.twimg.com/media/Abc123.jpg"))
        assertFalse(XPhotoFallbackParser.isAllowedPhotoUrl("https://evil.example.com/photo.jpg"))
        assertFalse(XPhotoFallbackParser.isAllowedPhotoUrl("http://127.0.0.1/secret.jpg"))
        assertFalse(XPhotoFallbackParser.isAllowedPhotoUrl("https://user:pass@pbs.twimg.com/media/Abc123.jpg"))

        assertEquals(
            "https://pbs.twimg.com/media/HttpOne?format=jpg&name=orig",
            XPhotoFallbackParser.upgradePhotoToOrigUrl("http://pbs.twimg.com/media/HttpOne.jpg")
        )

        val hostileFx = """
            {
              "code": 200,
              "tweet": {
                "text": "Hostile",
                "author": { "name": "Bad" },
                "media": {
                  "photos": [
                    { "type": "photo", "url": "http://127.0.0.1:8080/internal.jpg" },
                    { "type": "photo", "url": "https://evil.example.com/track.png" },
                    { "type": "photo", "url": "https://pbs.twimg.com/media/LegitOne.jpg" }
                  ]
                }
              }
            }
        """.trimIndent()
        val parsed = XPhotoFallbackParser.parseFxTwitterJson("123456", hostileFx)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.photos.size)
        assertEquals("https://pbs.twimg.com/media/LegitOne?format=jpg&name=orig", parsed.photos[0].url)
    }
}
