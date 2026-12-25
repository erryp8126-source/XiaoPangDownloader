package com.deniscerri.ytdl.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopLanPushLogicTest {

    @Test
    fun allowsPrivateLanAndLoopbackHostsAndRejectsPublicOrMetadataHosts() {
        assertTrue(DesktopLanPushLogic.isAllowedLanHost("192.168.1.23"))
        assertTrue(DesktopLanPushLogic.isAllowedLanHost("10.0.0.5"))
        assertTrue(DesktopLanPushLogic.isAllowedLanHost("172.16.0.1"))
        assertTrue(DesktopLanPushLogic.isAllowedLanHost("172.31.255.254"))
        assertTrue(DesktopLanPushLogic.isAllowedLanHost("127.0.0.1"))
        assertTrue(DesktopLanPushLogic.isAllowedLanHost("localhost"))

        assertFalse(DesktopLanPushLogic.isAllowedLanHost("8.8.8.8"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost("172.15.0.1"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost("172.32.0.1"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost("169.254.169.254"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost("evil.com"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost("0.0.0.0"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost("010.0.0.1"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost("192.168.001.5"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost("192.168.1.01"))
        assertFalse(DesktopLanPushLogic.isAllowedLanHost(""))

        assertTrue(DesktopLanPushLogic.isValidToken("0123456789abcdef0123456789abcdef"))
        assertFalse(DesktopLanPushLogic.isValidToken("short"))
        assertFalse(DesktopLanPushLogic.isValidToken("0123456789abcdef\r\nX-Inject: 1"))
        assertFalse(DesktopLanPushLogic.isValidToken("0123456789abcdef!@#$"))
    }

    @Test
    fun parsesPairingUrlsEnforcesSecurityBoundsAndBuildsValidHttpRequest() {
        val token = "0123456789abcdef0123456789abcdef"
        val ok = DesktopLanPushLogic.parsePairingInput("  http://192.168.31.88:18766/?token=$token  ")
        assertTrue(ok is DesktopLanPushLogic.ParseResult.Ok)
        val ep = (ok as DesktopLanPushLogic.ParseResult.Ok).endpoint
        assertEquals("192.168.31.88", ep.host)
        assertEquals(18766, ep.port)
        assertEquals(token, ep.token)
        assertEquals("192.168.31.88:18766 · 012345…", DesktopLanPushLogic.maskEndpoint(ep))

        assertEquals(
            DesktopLanPushLogic.ParseResult.Error(DesktopLanPushLogic.ParseError.PUBLIC_HOST_REJECTED),
            DesktopLanPushLogic.parsePairingInput("http://example.com:18766/?token=$token")
        )
        assertEquals(
            DesktopLanPushLogic.ParseResult.Error(DesktopLanPushLogic.ParseError.MISSING_OR_WEAK_TOKEN),
            DesktopLanPushLogic.parsePairingInput("http://192.168.1.5:18766/?token=short")
        )
        assertEquals(
            DesktopLanPushLogic.ParseResult.Error(DesktopLanPushLogic.ParseError.INVALID_PORT),
            DesktopLanPushLogic.parsePairingInput("http://192.168.1.5:80/?token=$token")
        )

        val rawReq = DesktopLanPushLogic.buildRawHttpRequest(ep, "https://v.douyin.com/abc/?a=1&b=2").toString(Charsets.UTF_8)
        assertTrue(rawReq.startsWith("POST /api/send HTTP/1.1\r\n"))
        assertTrue(rawReq.contains("X-XiaoPang-Token: $token\r\n"))
        assertTrue(rawReq.contains("""{"url":"https://v.douyin.com/abc/?a=1&b=2"}"""))

        assertEquals(200, DesktopLanPushLogic.parseHttpStatusCode("HTTP/1.1 200 OK"))
        assertEquals(401, DesktopLanPushLogic.parseHttpStatusCode("HTTP/1.1 401 Unauthorized"))
        assertNull(DesktopLanPushLogic.parseHttpStatusCode("garbage"))

        assertEquals(DesktopLanPushLogic.PushStatus.SENT, DesktopLanPushLogic.classifyResponse(200))
        assertEquals(DesktopLanPushLogic.PushStatus.TOKEN_INVALID, DesktopLanPushLogic.classifyResponse(401))
        assertEquals(DesktopLanPushLogic.PushStatus.BAD_LINK, DesktopLanPushLogic.classifyResponse(400))
        assertEquals(DesktopLanPushLogic.PushStatus.NETWORK_ERROR, DesktopLanPushLogic.classifyResponse(null))
    }

    @Test
    fun extractsMediaUrlFromShareTextAndRejectsUnsafeSchemes() {
        assertEquals(
            "https://v.douyin.com/6LyZSlqHrC4/",
            DesktopLanPushLogic.extractMediaUrl("复制打开抖音 https://v.douyin.com/6LyZSlqHrC4/ 看看")
        )
        assertNull(DesktopLanPushLogic.extractMediaUrl("javascript:alert(1)"))
        assertNull(DesktopLanPushLogic.extractMediaUrl("file:///etc/passwd"))
    }
}
