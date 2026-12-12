package com.deniscerri.ytdl.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class StudioClipboardHistoryTest {
    @Test
    fun retainsOnlyTheFiftyMostRecentDistinctEntries() {
        val full = (1..50).map(Int::toString)
        assertEquals((2..51).map(Int::toString), rememberClipboardFingerprint(full, "51"))
        assertEquals((2..50).map(Int::toString) + "1", rememberClipboardFingerprint(full, "1"))
    }
}
