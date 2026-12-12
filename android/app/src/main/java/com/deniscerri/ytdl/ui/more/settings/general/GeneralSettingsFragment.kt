package com.deniscerri.ytdl.ui.more.settings.general

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.PowerManager
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.more.settings.STUDIO_TERMINAL_KEYS
import com.deniscerri.ytdl.ui.more.settings.retainStudioSettings
import com.deniscerri.ytdl.ui.more.settings.BaseSettingsFragment
import com.deniscerri.ytdl.ui.more.settings.SettingsRegistry
import com.deniscerri.ytdl.util.ThemeUtil
import com.deniscerri.ytdl.util.UiUtil

open class GeneralSettingsFragment : BaseSettingsFragment() {
    override val title: Int = R.string.general
    private lateinit var preferences: SharedPreferences
    @SuppressLint("BatteryLife")
    protected open fun includesSetting(key: String): Boolean = key !in (STUDIO_TERMINAL_KEYS)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val preferenceXMLRes = R.xml.general_preferences
        setPreferencesFromResource(preferenceXMLRes, rootKey)
        retainStudioSettings(::includesSetting)
        SettingsRegistry.bindFragment(this, preferenceXMLRes)
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val editor = preferences.edit()

        findPreference<Preference>("reset_preferences")?.setOnPreferenceClickListener {
            UiUtil.showGenericConfirmDialog(requireContext(), getString(R.string.reset), getString(R.string.reset_preferences_in_screen)) {
                resetPreferences(editor, preferenceXMLRes)
                ThemeUtil.updateThemes()
                findNavController().currentDestination?.id?.apply {
                    findNavController().popBackStack(this,true)
                    findNavController().navigate(this)
                }
            }
            true
        }
    }

    override fun onResume() {
        val packageName: String = requireContext().packageName
        val pm = requireContext().applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            findPreference<Preference>("ignore_battery")?.isVisible = false
        }
        super.onResume()
    }
}