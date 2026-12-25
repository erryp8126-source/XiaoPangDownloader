package com.deniscerri.ytdl.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioMultiLinkExtractorTest {

    @Test
    fun extractsDeduplicatedOrderedLinksAcrossYtDlpAndYunx() {
        val pasted = """
            第一条 https://www.youtube.com/watch?v=jNQXAC9IVRw，
            重复条 https://www.youtube.com/watch?v=jNQXAC9IVRw
            第二条 https://x.com/NASA/status/1546290906046816256。
            第三条 https://v.douyin.com/6LyZSlqHrC4/
            无效链接 javascript:alert(1)
        """.trimIndent()

        val items = StudioMultiLinkExtractor.extract(pasted, preferYunxVideo = true)
        assertEquals(3, items.size)
        assertEquals("https://www.youtube.com/watch?v=jNQXAC9IVRw", items[0].url)
        assertEquals(StudioMultiLinkExtractor.TargetEngine.YT_DLP, items[0].engine)
        assertEquals("https://x.com/NASA/status/1546290906046816256", items[1].url)
        assertEquals(StudioMultiLinkExtractor.TargetEngine.YT_DLP, items[1].engine)
        assertEquals("https://v.douyin.com/6LyZSlqHrC4/", items[2].url)
        assertEquals(StudioMultiLinkExtractor.TargetEngine.YUNX, items[2].engine)
    }

    @Test
    fun ignoresEmptyAndInvalidInputs() {
        assertTrue(StudioMultiLinkExtractor.extract("   ").isEmpty())
        assertTrue(StudioMultiLinkExtractor.extract("普通中文文本没有链接").isEmpty())
        assertTrue(StudioMultiLinkExtractor.extract("file:///etc/passwd javascript:void(0)").isEmpty())
    }
}
