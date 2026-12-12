package com.deniscerri.ytdl.util

import android.content.SharedPreferences
import com.deniscerri.ytdl.R
import com.yunx.app.ui.theme.StudioAppearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class StudioAppearanceTest {
    @Test
    fun existingMaterialYouSelectionIsRecognizedBySharedAppearance() {
        val preferences = appearancePreferences("theme_accent" to "Default", "ytdlnis_theme" to "Dark")
        val appearance = ThemeUtil.appearance(preferences)
        assertTrue(appearance.wallpaperColors)
        assertEquals(2, appearance.darkMode)
        assertTrue(appearance.tokenPalette)
    }

    @Test
    fun togglingWallpaperRestoresTheExistingStaticPreset() {
        val preferences = appearancePreferences("theme_accent" to "purple")
        ThemeUtil.setWallpaperColors(preferences, true)
        ThemeUtil.setWallpaperColors(preferences, true)
        assertTrue(ThemeUtil.appearance(preferences).wallpaperColors)
        ThemeUtil.setWallpaperColors(preferences, false)
        val appearance = ThemeUtil.appearance(preferences)
        assertFalse(appearance.wallpaperColors)
        assertEquals(R.style.Theme_Purple, appearance.baseTheme)
    }

    @Test
    fun missingLegacyStaticPresetFallsBackToTheSharedPaletteAndRetainsContrast() {
        val preferences = appearancePreferences("theme_accent" to "Default", "high_contrast" to true)
        ThemeUtil.setWallpaperColors(preferences, false)
        val appearance = ThemeUtil.appearance(preferences)
        assertFalse(appearance.wallpaperColors)
        assertTrue(appearance.tokenPalette)
        assertEquals(R.style.Pure_Blue, appearance.contrastTheme)
        assertEquals(0, appearance.darkMode)
    }

    @Test
    fun wallpaperColorsTakePrecedenceOverTheSavedCustomSeed() {
        val seed = 0xFF536B51L
        val preferences = appearancePreferences(
            "theme_accent" to "Default",
            StudioAppearance.SEED_COLOR to seed
        )

        assertTrue(ThemeUtil.appearance(preferences).wallpaperColors)
        assertNull(ThemeUtil.appearance(preferences).seedColor)
        assertEquals(seed, preferences.getLong(StudioAppearance.SEED_COLOR, 0L))
    }

    private fun appearancePreferences(vararg initial: Pair<String, Any>): SharedPreferences {
        val values = initial.toMap().toMutableMap()
        val editor = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "putString" -> {
                    values[args[0] as String] = requireNotNull(args[1])
                    proxy
                }
                "apply" -> null
                else -> error("Unexpected editor method ${method.name}")
            }
        }
        return Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getString", "getBoolean", "getLong" -> values[args[0] as String] ?: args[1]
                "edit" -> editor
                else -> error("Unexpected preference method ${method.name}")
            }
        } as SharedPreferences
    }
}
