package com.deniscerri.ytdl.ui.more.settings.updating

import android.os.Bundle
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.more.settings.STUDIO_FORMAT_KEYS
import com.deniscerri.ytdl.ui.more.settings.STUDIO_HIDDEN_LEGACY_FORMAT_KEYS
import com.deniscerri.ytdl.ui.more.settings.retainStudioSettings
import com.deniscerri.ytdl.ui.more.settings.BaseSettingsFragment
import com.deniscerri.ytdl.ui.more.settings.SettingsRegistry
import com.deniscerri.ytdl.util.UiUtil


open class UpdateSettingsFragment : BaseSettingsFragment() {
    override val title: Int = R.string.updating

    override fun onResume() {
        super.onResume()
        // version / channel may have changed in the yt-dlp screen
        findPreference<Preference>("ytdlp_update_screen")?.let { UpdateSettingsModule.bindLogic(it, this) }
    }

    protected open fun includesSetting(key: String): Boolean =
        key !in (STUDIO_FORMAT_KEYS + STUDIO_HIDDEN_LEGACY_FORMAT_KEYS + "packages")

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val preferenceXMLRes = R.xml.updating_preferences
        setPreferencesFromResource(preferenceXMLRes, rootKey)
        retainStudioSettings(::includesSetting)
        SettingsRegistry.bindFragment(this, preferenceXMLRes)

        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        findPreference<Preference>("reset_preferences")?.setOnPreferenceClickListener {
            UiUtil.showGenericConfirmDialog(requireContext(), getString(R.string.reset), getString(R.string.reset_preferences_in_screen)) {
                resetPreferences(preferences.edit(), preferenceXMLRes)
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
