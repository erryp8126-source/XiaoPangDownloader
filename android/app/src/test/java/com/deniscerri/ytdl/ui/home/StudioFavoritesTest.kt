package com.deniscerri.ytdl.ui.home

import org.junit.Assert.*
import org.junit.Test

class StudioFavoritesTest {
    private fun saved(text: String) = StudioFavorites.target(LinkRouter.route(text))

    @Test fun preservesCodesAndMagnetOptionsButRejectsInvalidInput() {
        val share = "https://pan.baidu.com/s/1ABcdefghijklmnop 提取码: 12aB"
        assertEquals(share, saved(share))
        val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=a+b&tr=https://example.org"
        assertEquals(magnet, saved(magnet))
        assertNull(saved("magnet:?"))
        assertNull(saved("https://a.test https://b.test"))
        assertNull(saved("ordinary text"))
    }

    @Test fun sameLinkUpdatesNameButDifferentQueriesStaySeparate() {
        val first = StudioFavorite(saved("watch https://example.org/v?id=A")!!, "old", 1)
        val second = first.copy(target = "https://example.org/v?id=a")
        val renamed = first.copy(name = "new")
        assertEquals(listOf(renamed, second), StudioFavorites.save(listOf(second, first), renamed))
    }

    @Test fun searchOnlyUsesNameAndSource() {
        assertTrue(StudioFavorites.matches("山间散步", "v.douyin.com", " DouYin  散步 "))
        assertTrue(StudioFavorites.matches("写真", "example.org", ""))
        assertFalse(StudioFavorites.matches("写真", "example.org", "token"))
    }
}
