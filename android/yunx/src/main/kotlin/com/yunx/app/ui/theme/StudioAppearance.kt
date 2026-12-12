/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.ui.theme

import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.ContextThemeWrapper
import com.google.android.material.color.ColorResourcesOverride
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColorUtilitiesHelper
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.SchemeContent
import com.yunx.app.R
import java.io.File

/** The provider owns the current appearance. YunX stores its last successful read for startup. */
data class StudioAppearance(
    val baseTheme: Int,
    val contrastTheme: Int,
    val wallpaperColors: Boolean,
    val darkMode: Int,
    val tokenPalette: Boolean,
    val localeTags: String = "",
    val seedColor: Long? = null
) {
    fun colorContext(context: Context, dark: Boolean): Context {
        val config = Configuration(context.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val themed = ContextThemeWrapper(context.createConfigurationContext(config), baseTheme)
        if (tokenPalette) themed.theme.applyStyle(R.style.StudioTokenPalette, true)
        val palette = when {
            wallpaperColors -> DynamicColors.wrapContextIfAvailable(themed)
            seedColor != null -> ColorResourcesOverride.getInstance()
                ?.wrapContextIfPossible(themed, seedResources(seedColor, dark)) ?: themed
            else -> themed
        }
        if (contrastTheme != 0) palette.theme.applyStyle(contrastTheme, true)
        return palette
    }

    companion object {
        const val READ = "appearance"
        const val SET_DARK = "set-dark-mode"
        const val SET_SEED = "set-seed-color"
        const val SEED_COLOR = "studio_seed_color"
        const val LOCALE_TAGS = "localeTags"
        const val NO_SEED = -1L

        fun seedResources(seedColor: Long, dark: Boolean): Map<Int, Int> =
            MaterialColorUtilitiesHelper.createColorResourcesIdsToColorValues(
                SchemeContent(Hct.fromInt(seedColor.toInt()), dark, 0.0)
            )
        const val THEME = "baseTheme"
        const val CONTRAST = "contrastTheme"
        const val WALLPAPER = "wallpaperColors"
        const val DARK = "darkMode"
        const val TOKEN_PALETTE = "tokenPalette"
        private const val CACHE = "yunx_studio_appearance_cache"
        private const val APK_GENERATION = "apkGeneration"

        val fallback = StudioAppearance(0, 0, false, 0, true)

        internal fun isHostRunning(context: Context): Boolean =
            context.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty()
                .any { it.uid == android.os.Process.myUid() && it.processName == context.packageName }

        internal fun cached(context: Context): StudioAppearance? {
            val cache = context.getSharedPreferences(CACHE, Context.MODE_PRIVATE)
            if (cache.getString(APK_GENERATION, null) != apkGeneration(context)) return null
            return StudioAppearance(cache.getInt(THEME, 0), cache.getInt(CONTRAST, 0),
                cache.getBoolean(WALLPAPER, false), cache.getInt(DARK, 0), cache.getBoolean(TOKEN_PALETTE, true),
                cache.getString(LOCALE_TAGS, "").orEmpty(), cache.getLong(SEED_COLOR, NO_SEED).takeUnless { it == NO_SEED })
        }

        internal fun cache(context: Context, appearance: StudioAppearance) {
            context.getSharedPreferences(CACHE, Context.MODE_PRIVATE).edit()
                .putString(APK_GENERATION, apkGeneration(context))
                .putInt(THEME, appearance.baseTheme)
                .putInt(CONTRAST, appearance.contrastTheme)
                .putBoolean(WALLPAPER, appearance.wallpaperColors)
                .putInt(DARK, appearance.darkMode)
                .putBoolean(TOKEN_PALETTE, appearance.tokenPalette)
                .putString(LOCALE_TAGS, appearance.localeTags)
                .putLong(SEED_COLOR, appearance.seedColor ?: NO_SEED)
                .apply()
        }

        // Invalidate resolved resource IDs whenever Android replaces the APK.
        private fun apkGeneration(context: Context): String {
            val path = context.applicationInfo.sourceDir
            return "$path:${File(path).lastModified()}"
        }

        fun uri(context: Context): Uri = Uri.parse("content://${context.packageName}.studio.appearance")

        fun read(context: Context): StudioAppearance? =
            runCatching { context.contentResolver.call(uri(context), READ, null, null) }.getOrNull()
                ?.let {
                    StudioAppearance(it.getInt(THEME), it.getInt(CONTRAST), it.getBoolean(WALLPAPER),
                        it.getInt(DARK), it.getBoolean(TOKEN_PALETTE), it.getString(LOCALE_TAGS).orEmpty(),
                        it.getLong(SEED_COLOR, NO_SEED).takeUnless { seed -> seed == NO_SEED })
                }

        internal fun writeSeedColor(context: Context, color: Long?): Boolean =
            runCatching {
                context.contentResolver.call(uri(context), SET_SEED, null, Bundle().apply {
                    putLong(SEED_COLOR, color ?: NO_SEED)
                })
            }.getOrNull() != null

        fun writeDarkMode(context: Context, value: Int): Boolean =
            runCatching {
                context.contentResolver.call(uri(context), SET_DARK, null, Bundle().apply { putInt(DARK, value) })
            }.getOrNull() != null
    }
}
