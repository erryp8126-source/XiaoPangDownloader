package com.deniscerri.ytdl.util

import com.deniscerri.ytdl.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconResourcesTest {

    @Test
    fun defaultAppIconUsesStudioLauncherAndAllVariantsHavePreV26AndV26Resources() {
        assertEquals(R.mipmap.studio_launcher, ThemeUtil.AppIcon.Default.iconResource)

        val resDir = File("src/main/res")
        assertTrue("Expected res directory at ${resDir.absolutePath}", resDir.isDirectory)

        val densities = listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
        val requiredPreV26Names = listOf(
            "studio_launcher",
            "ic_launcher_light",
            "ic_launcher_round_light",
            "ic_launcher_dark",
            "ic_launcher_round_dark",
            "ic_launcher_blue",
            "ic_launcher_round_blue",
            "ic_launcher_green",
            "ic_launcher_round_green",
        )
        val requiredV26Names = listOf(
            "studio_launcher",
            "ic_launcher_light",
            "ic_launcher_round_light",
            "ic_launcher_dark",
            "ic_launcher_round_dark",
            "ic_launcher_blue",
            "ic_launcher_round_blue",
            "ic_launcher_green",
            "ic_launcher_round_green",
        )

        val v26Dir = File(resDir, "mipmap-anydpi-v26")
        for (name in requiredV26Names) {
            val xml = File(v26Dir, "$name.xml")
            assertTrue("Missing adaptive v26 icon XML: ${xml.path}", xml.isFile && xml.length() > 0L)
        }

        for (density in densities) {
            val dir = File(resDir, "mipmap-$density")
            for (name in requiredPreV26Names) {
                val hasWebp = File(dir, "$name.webp").let { it.isFile && it.length() > 0L }
                val hasPng = File(dir, "$name.png").let { it.isFile && it.length() > 0L }
                assertTrue(
                    "Missing pre-v26 fallback icon ($density/$name.[webp|png]) for API 24/25",
                    hasWebp || hasPng
                )
            }
        }
    }

    @Test
    fun unitTestJvmDefaultsToUtf8ForChinesePathsAndResources() {
        assertEquals("UTF-8", System.getProperty("file.encoding"))
        val sample = "小庞下载器 · 中文路径测试"
        val bytes = sample.toByteArray()
        assertEquals(sample, String(bytes, Charsets.UTF_8))
    }
}
