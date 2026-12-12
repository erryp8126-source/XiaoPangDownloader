/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.ui

import com.yunx.app.MainActivity.Section
import com.yunx.app.StudioSectionState
import com.yunx.app.ui.navigation.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioSectionNavigationTest {
    @Test
    fun hostSectionLaunchFinishesWhenClosed() {
        val state = StudioSectionState(Section.ACCOUNTS)
        assertEquals(Section.ACCOUNTS, state.section)
        assertTrue(state.sectionOnly)
        assertTrue(state.closeSection())
    }

    @Test
    fun multiTabSessionOpeningAccountSectionReturnsToDownloadTabWithoutFinishing() {
        val state = StudioSectionState(null)
        assertFalse(state.sectionOnly)

        state.onNewIntent(Section.ACCOUNTS)
        assertEquals(Section.ACCOUNTS, state.section)
        assertFalse(state.sectionOnly)

        val (tabDuring, saved) = resolveStudioSectionTab(state.section, MainTab.Download, null)
        assertEquals(MainTab.Drive, tabDuring)
        assertEquals(MainTab.Download, saved)

        assertFalse(state.closeSection())
        assertNull(state.section)

        val (restoredTab, savedAfter) = resolveStudioSectionTab(state.section, tabDuring, saved)
        assertEquals(MainTab.Download, restoredTab)
        assertNull(savedAfter)
    }

    @Test
    fun multiTabSessionOpeningDownloadSettingsRestoresDownloadTabInsteadOfResolve() {
        val state = StudioSectionState(null)
        state.onNewIntent(Section.DOWNLOAD)

        val (tabDuring, saved) = resolveStudioSectionTab(state.section, MainTab.Download, null)
        assertEquals(MainTab.Settings, tabDuring)
        assertEquals(MainTab.Download, saved)

        assertFalse(state.closeSection())
        val (restoredTab, savedAfter) = resolveStudioSectionTab(state.section, tabDuring, saved)
        assertEquals(MainTab.Download, restoredTab)
        assertNull(savedAfter)
    }

    @Test
    fun tabIntentTransitionsHostSectionSessionIntoMultiTabMode() {
        val state = StudioSectionState(Section.NETWORK)
        assertTrue(state.sectionOnly)

        state.onNewIntent(null)
        assertNull(state.section)
        assertFalse(state.sectionOnly)

        state.onNewIntent(Section.ACCOUNTS)
        assertFalse(state.closeSection())
        assertNull(state.section)
    }
}
