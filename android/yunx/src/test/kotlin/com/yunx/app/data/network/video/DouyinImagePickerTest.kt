/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.yunx.app.data.network.video

import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinImagePickerTest {

    private fun items(count: Int, prefix: String): List<DouyinImageItem> =
        (1..count).map { idx -> DouyinImageItem(url = "https://example.com/$prefix/$idx.webp") }

    @Test
    fun pickImages_onlySsr_returnsSsrCompleteWithoutMismatch() {
        val ssr = items(33, "ssr")
        val picked = DouyinImagePicker.pickImages(
            ssr = ssr,
            hook = emptyList(),
            dom = items(4, "dom")
        )

        assertEquals(DouyinImageSource.SSR, picked.source)
        assertEquals(ssr, picked.items)
        assertFalse(picked.isIncomplete)
        assertFalse(picked.sourceCountMismatch)
        assertEquals(33, picked.ssrCount)
        assertEquals(0, picked.hookCount)
        assertEquals(4, picked.domCount)
    }

    @Test
    fun pickImages_ssrAndHookDifferentCounts_picksLongerAndFlagsMismatch() {
        val ssrLong = items(33, "ssr")
        val hookShort = items(12, "hook")
        val pickedSsr = DouyinImagePicker.pickImages(
            ssr = ssrLong,
            hook = hookShort,
            dom = emptyList()
        )
        assertEquals(DouyinImageSource.SSR, pickedSsr.source)
        assertEquals(ssrLong, pickedSsr.items)
        assertFalse(pickedSsr.isIncomplete)
        assertTrue(pickedSsr.sourceCountMismatch)

        val ssrShort = items(9, "ssr")
        val hookLong = items(33, "hook")
        val pickedHook = DouyinImagePicker.pickImages(
            ssr = ssrShort,
            hook = hookLong,
            dom = items(3, "dom")
        )
        assertEquals(DouyinImageSource.HOOK, pickedHook.source)
        assertEquals(hookLong, pickedHook.items)
        assertFalse(pickedHook.isIncomplete)
        assertTrue(pickedHook.sourceCountMismatch)
    }

    @Test
    fun pickImages_ssrAndHookEqualCount_prefersSsrWithoutMismatch() {
        val ssr = items(5, "ssr")
        val hook = items(5, "hook")
        val picked = DouyinImagePicker.pickImages(ssr = ssr, hook = hook, dom = emptyList())

        assertEquals(DouyinImageSource.SSR, picked.source)
        assertEquals(ssr, picked.items)
        assertFalse(picked.sourceCountMismatch)
        assertFalse(picked.isIncomplete)
    }

    @Test
    fun pickImages_onlyHook_returnsHookComplete() {
        val hook = items(18, "hook")
        val picked = DouyinImagePicker.pickImages(
            ssr = emptyList(),
            hook = hook,
            dom = items(2, "dom")
        )

        assertEquals(DouyinImageSource.HOOK, picked.source)
        assertEquals(hook, picked.items)
        assertFalse(picked.isIncomplete)
        assertFalse(picked.sourceCountMismatch)
    }

    @Test
    fun pickImages_onlyDom_marksIncompleteAndDropsBlankUrls() {
        val picked = DouyinImagePicker.pickImages(
            ssr = listOf(DouyinImageItem(url = "   ")),
            hook = emptyList(),
            dom = listOf(
                DouyinImageItem(url = "https://example.com/dom/1.webp"),
                DouyinImageItem(url = ""),
                DouyinImageItem(url = "https://example.com/dom/2.webp")
            )
        )

        assertEquals(DouyinImageSource.DOM, picked.source)
        assertEquals(2, picked.items.size)
        assertTrue(picked.isIncomplete)
        assertFalse(picked.sourceCountMismatch)
        assertEquals(15_000L, DouyinImagePicker.DOM_FALLBACK_MIN_WAIT_MS)
    }

    @Test
    fun pickImages_allEmpty_returnsNoneNotIncomplete() {
        val picked = DouyinImagePicker.pickImages(
            ssr = emptyList(),
            hook = emptyList(),
            dom = listOf(DouyinImageItem(url = ""))
        )

        assertEquals(DouyinImageSource.NONE, picked.source)
        assertTrue(picked.items.isEmpty())
        assertFalse(picked.isIncomplete)
        assertFalse(picked.sourceCountMismatch)
    }

    @Test
    fun sanitizedRealPageFixture_extractsAll33ImagesWithoutTokens() {
        val stream = checkNotNull(
            javaClass.getResourceAsStream("/douyin/douyin_note_7709460871592652966_sanitized.html")
        ) { "Missing sanitized Douyin fixture" }
        val html = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }

        val forbidden = listOf(
            "x-signature", "x-expires", "msToken", "ttwid",
            "sessionid", "__ac_", "UIFID", "odin", "cookie", "token"
        )
        for (marker in forbidden) {
            assertFalse("Fixture must not contain sensitive marker: $marker", html.contains(marker, ignoreCase = true))
        }

        val extracted = DouyinSsrHtmlExtractor.extractImages(html, expectedAwemeId = "7709460871592652966")
        assertEquals(33, extracted.size)
        assertEquals(33, extracted.map { it.url }.distinct().size)
        assertTrue(extracted.all { it.url.startsWith("https://") })
        assertTrue(extracted.first().url.contains("oE2BBf0amQAYJAe7KxAG7fAlMAEzWEDHVI37AF"))
        assertTrue(extracted.last().url.contains("ogiVxuH6AAAnA7YHAEFkfgaDMfGeqcYEBBED9I"))

        val picked = DouyinImagePicker.pickImages(
            ssr = extracted,
            hook = emptyList(),
            dom = extracted.take(3)
        )
        assertEquals(DouyinImageSource.SSR, picked.source)
        assertEquals(33, picked.items.size)
        assertFalse(picked.isIncomplete)

        // Mismatched awemeId must not accidentally return this work's images
        val wrongWork = DouyinSsrHtmlExtractor.extractImages(html, expectedAwemeId = "9999999999999999999")
        assertTrue(wrongWork.isEmpty())
    }

    @Test
    fun legacyRenderData_extractsLivePhotoMotionUrlsAlignedWithImages() {
        val payload = """
            {"app":{"videoDetail":{"awemeId":"123456","images":[
              {"urlList":["https://p3.douyinpic.com/img1.webp"],"video":{"playAddr":[{"src":"https://v3.douyin.com/m1.mp4"}]}},
              {"urlList":["https://p3.douyinpic.com/img2.webp"]},
              {"urlList":["https://p3.douyinpic.com/img3.webp"],"video":{"play_addr":{"url_list":["https://v3.douyin.com/m3.mp4"]}}}
            ]}}}
        """.trimIndent()
        val encoded = URLEncoder.encode(payload, "UTF-8").replace("+", "%20")
        val html = """<html><body><script id="RENDER_DATA" type="application/json">$encoded</script></body></html>"""

        val extracted = DouyinSsrHtmlExtractor.extractImages(html, expectedAwemeId = "123456")
        assertEquals(3, extracted.size)
        assertEquals("https://p3.douyinpic.com/img1.webp", extracted[0].url)
        assertEquals("https://v3.douyin.com/m1.mp4", extracted[0].motionUrl)
        assertEquals("https://p3.douyinpic.com/img2.webp", extracted[1].url)
        assertEquals("", extracted[1].motionUrl)
        assertEquals("https://p3.douyinpic.com/img3.webp", extracted[2].url)
        assertEquals("https://v3.douyin.com/m3.mp4", extracted[2].motionUrl)
    }

    @Test
    fun webPathType_routesNoteAndSlidesToNoteAndVideoToVideo() {
        assertEquals(
            "note",
            DouyinImagePicker.webPathType("https://www.iesdouyin.com/share/slides/7701659885695950747/?region=CN&is_slides=1")
        )
        assertEquals(
            "note",
            DouyinImagePicker.webPathType("https://www.douyin.com/slides/7701659885695950747")
        )
        assertEquals(
            "note",
            DouyinImagePicker.webPathType("https://www.iesdouyin.com/share/note/7709460871592652966/")
        )
        assertEquals(
            "note",
            DouyinImagePicker.webPathType("https://www.douyin.com/video/7701659885695950747?is_slides=1")
        )
        assertEquals(
            "note",
            DouyinImagePicker.webPathType("https://www.douyin.com/video/7701659885695950747", kind = "slides")
        )
        assertEquals(
            "video",
            DouyinImagePicker.webPathType("https://www.iesdouyin.com/share/video/7123456789012345678/")
        )
    }
}
