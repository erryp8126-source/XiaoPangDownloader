package com.deniscerri.ytdl.util

import androidx.preference.PreferenceManager
import com.google.android.material.navigation.NavigationBarView

object NavbarUtil {
    fun applyLabels(bar: NavigationBarView) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(bar.context)
        bar.labelVisibilityMode = when (preferences.getString("label_visibility", "always")) {
            "always" -> NavigationBarView.LABEL_VISIBILITY_LABELED
            "selected" -> NavigationBarView.LABEL_VISIBILITY_SELECTED
            "never" -> NavigationBarView.LABEL_VISIBILITY_UNLABELED
            else -> NavigationBarView.LABEL_VISIBILITY_AUTO
        }
    }
}
