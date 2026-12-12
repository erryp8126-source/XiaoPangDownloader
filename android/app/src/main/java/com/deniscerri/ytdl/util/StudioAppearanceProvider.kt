package com.deniscerri.ytdl.util

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.ui.welcome.WelcomeActivity
import com.yunx.app.StudioOnboarding
import com.yunx.app.ui.theme.StudioAppearance

/** The app process owns preferences. YunX accesses only this appearance contract. */
class StudioAppearanceProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val appContext = context ?: return null
        val preferences = PreferenceManager.getDefaultSharedPreferences(appContext)
        return when (method) {
            StudioOnboarding.STATUS -> Bundle().apply {
                putBoolean(StudioOnboarding.COMPLETED, !WelcomeActivity.isNeeded(preferences))
            }
            StudioAppearance.READ -> {
                val appearance = ThemeUtil.appearance(preferences)
                Bundle().apply {
                    putInt(StudioAppearance.THEME, appearance.baseTheme)
                    putInt(StudioAppearance.CONTRAST, appearance.contrastTheme)
                    putBoolean(StudioAppearance.WALLPAPER, appearance.wallpaperColors)
                    putInt(StudioAppearance.DARK, appearance.darkMode)
                    putBoolean(StudioAppearance.TOKEN_PALETTE, appearance.tokenPalette)
                    putString(StudioAppearance.LOCALE_TAGS, LocaleUtil.explicitLanguageTags(appContext))
                    putLong(StudioAppearance.SEED_COLOR, appearance.seedColor ?: StudioAppearance.NO_SEED)
                }
            }
            StudioAppearance.SET_SEED -> {
                val seed = extras?.getLong(StudioAppearance.SEED_COLOR, StudioAppearance.NO_SEED)
                    ?: return null
                if (seed != StudioAppearance.NO_SEED && seed !in 0L..0xFFFFFFFFL) return null
                preferences.edit {
                    if (seed == StudioAppearance.NO_SEED) remove(StudioAppearance.SEED_COLOR)
                    else putLong(StudioAppearance.SEED_COLOR, seed)
                }
                Handler(Looper.getMainLooper()).post { ThemeUtil.updateThemes() }
                Bundle.EMPTY
            }
            StudioAppearance.SET_DARK -> {
                val mode = extras?.getInt(StudioAppearance.DARK, -1) ?: -1
                val theme = listOf("System", "Light", "Dark").getOrNull(mode) ?: return null
                preferences.edit { putString("ytdlnis_theme", theme) }
                Handler(Looper.getMainLooper()).post { ThemeUtil.applyDarkMode(mode) }
                Bundle.EMPTY
            }
            else -> super.call(method, arg, extras)
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
