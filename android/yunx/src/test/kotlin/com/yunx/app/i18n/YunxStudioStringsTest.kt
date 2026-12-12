/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.i18n

import com.yunx.app.i18n.support.StudioStringResources
import java.io.File
import org.junit.Test

class YunxStudioStringsTest {
    @Test
    fun traditionalChineseMatchesDefaultKeysAndPlaceholders() {
        StudioStringResources.assertParity(File("src/main/res"), "values-b+zh+Hant")
    }
}
