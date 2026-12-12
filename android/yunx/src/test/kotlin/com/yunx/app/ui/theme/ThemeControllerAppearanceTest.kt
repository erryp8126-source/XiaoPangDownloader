/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeControllerAppearanceTest {
    @Test
    fun failedReadKeepsTheLastAppearanceAndLaterSuccessClearsTheFailure() {
        val cached = StudioAppearance(100, 101, false, 2, true, "zh-Hans", 0xFF536B51L)
        val updated = StudioAppearance(200, 0, true, 1, false, "en", null)
        val controller = ThemeController
        controller.applyAppearanceRefresh(attempted = true, updated = cached)

        assertNull(controller.applyAppearanceRefresh(attempted = false, updated = null))
        assertFalse(controller.appearanceReadFailed)

        assertNull(controller.applyAppearanceRefresh(attempted = true, updated = null))
        assertTrue(controller.appearanceReadFailed)
        assertSame(cached, controller.appearance)
        assertEquals(2, controller.darkMode)
        assertEquals(2, controller.colorMode)
        assertEquals(0xFF536B51L, controller.seedColor)

        assertNull(controller.applyAppearanceRefresh(attempted = false, updated = null))
        assertTrue(controller.appearanceReadFailed)
        assertSame(cached, controller.appearance)

        assertSame(updated, controller.applyAppearanceRefresh(attempted = true, updated = updated))
        assertFalse(controller.appearanceReadFailed)
        assertSame(updated, controller.appearance)
        assertEquals(1, controller.darkMode)
        assertEquals(1, controller.colorMode)
    }
}
