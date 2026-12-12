package com.deniscerri.ytdl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainActivityDestinationTest {
    @Test
    fun consumesDestinationExtrasOnceAndLeavesUnrelatedExtrasIntact() {
        val extras = mutableMapOf<String, Any>(
            "destination" to "FailureRetry",
            "failureDownloadId" to 42L,
            "tab" to "error",
            "reconfigure" to 9L,
            "unrelated" to "keep",
        )
        val getString: (String) -> String? = { key -> extras[key] as? String }
        val getLong: (String, Long) -> Long = { key, default -> (extras[key] as? Long) ?: default }
        val remove: (String) -> Unit = { key -> extras.remove(key) }

        val first = MainActivity.consumeDestination(getString, getLong, remove)
        assertEquals(
            MainActivity.Companion.ConsumedDestination(
                destination = "FailureRetry",
                tab = "error",
                reconfigureId = 9L,
                failureDownloadId = 42L,
            ),
            first
        )
        assertEquals(mapOf<String, Any>("unrelated" to "keep"), extras)

        val secondOnRecreate = MainActivity.consumeDestination(getString, getLong, remove)
        assertNull(secondOnRecreate)
    }
}
