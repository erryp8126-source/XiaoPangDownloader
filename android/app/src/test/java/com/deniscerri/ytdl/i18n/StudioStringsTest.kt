package com.deniscerri.ytdl.i18n

import com.yunx.app.i18n.support.StudioStringResources
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioStringsTest {
    @Test
    fun chineseLocalesMatchDefaultKeysAndPlaceholders() {
        StudioStringResources.assertParity(File("src/main/res"), "values-zh", "values-zh-rTW")
    }

    @Test
    fun reportsMissingUnexpectedAndMismatchedKeys() {
        val problems = StudioStringResources.compare("values-zh-rTW", mapOf(
            "studio_missing" to "expected",
            "studio_progress" to "%1\$s · %2\$d%%",
            "studio_repeat" to "%1\$s / %1\$s",
        ), mapOf(
            "studio_extra" to "unexpected",
            "studio_progress" to "%1\$s · %2\$s%%",
            "studio_repeat" to "%s",
        ))
        assertEquals(4, problems.size)
        for (key in listOf("studio_missing", "studio_extra", "studio_progress", "studio_repeat")) {
            assertTrue(key, problems.any { key in it })
        }
    }

    @Test
    fun allowsReorderingAndEquivalentIndexedArguments() {
        val problems = StudioStringResources.compare("values-zh-rTW", mapOf(
            "studio_progress" to "%s · %d%%",
        ), mapOf(
            "studio_progress" to "%2\$d%% · %1\$s",
        ))
        assertTrue(problems.toString(), problems.isEmpty())
    }
}
