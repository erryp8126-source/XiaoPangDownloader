package com.deniscerri.ytdl.ui.more.settings.downloading

import android.os.Bundle
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.more.settings.STUDIO_NETWORK_KEYS
import com.deniscerri.ytdl.ui.more.settings.STUDIO_COOKIE_KEY
import com.deniscerri.ytdl.ui.more.settings.retainStudioSettings
import com.deniscerri.ytdl.ui.more.settings.BaseSettingsFragment
import com.deniscerri.ytdl.ui.more.settings.SettingsRegistry
import com.deniscerri.ytdl.util.UiUtil

open class DownloadSettingsFragment : BaseSettingsFragment() {
    override val title: Int = R.string.downloads

    protected open fun includesSetting(key: String): Boolean = key != STUDIO_COOKIE_KEY && key !in STUDIO_NETWORK_KEYS

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val preferenceXMLRes = R.xml.downloading_preferences
        setPreferencesFromResource(preferenceXMLRes, rootKey)
        retainStudioSettings(::includesSetting)
        SettingsRegistry.bindFragment(this, preferenceXMLRes)

        val prefs = PreferenceManager.getDefaultSharedPreferences(requireActivity())
        val editor = prefs.edit()

        findPreference<Preference>("reset_preferences")?.setOnPreferenceClickListener {
            UiUtil.showGenericConfirmDialog(requireContext(), getString(R.string.reset), getString(R.string.reset_preferences_in_screen)) {
                resetPreferences(editor, preferenceXMLRes)
                requireActivity().recreate()
                findNavController().currentDestination?.id?.apply {
                    findNavController().popBackStack(this,true)
                    findNavController().navigate(this)
                }
            }
            true
        }
    }

}