package com.deniscerri.ytdl.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioNetworkFailureTest {
    @Test
    fun offersProxySettingsForConnectionFailures() {
        listOf(
            "ERROR: ProxyError: Unable to connect to proxy",
            "Temporary failure in name resolution",
            "java.net.UnknownHostException: tracker.example",
            "Network is unreachable",
            "Failed to connect: connection refused",
            "HTTP Error 407: Proxy Authentication Required"
        ).forEach { assertTrue(it, StudioNetworkFailure.isConnectionError(it)) }
    }

    @Test
    fun keepsOrdinaryDownloadErrorsSeparate() {
        listOf(
            null,
            "HTTP Error 403: Forbidden",
            "Sign in to confirm your age",
            "Unsupported URL",
            "Permission denied",
            "No space left on device",
            "Unable to move the downloaded file"
        ).forEach { assertFalse(it, StudioNetworkFailure.isConnectionError(it)) }
    }
}
