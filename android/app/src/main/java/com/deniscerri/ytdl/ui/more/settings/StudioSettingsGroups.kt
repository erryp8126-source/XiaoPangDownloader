package com.deniscerri.ytdl.ui.more.settings

import androidx.preference.PreferenceGroup
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.more.settings.downloading.DownloadSettingsFragment
import com.deniscerri.ytdl.ui.more.settings.general.GeneralSettingsFragment
import com.deniscerri.ytdl.ui.more.settings.updating.UpdateSettingsFragment
import com.deniscerri.ytdl.ui.more.settings.updating.ytdlp.YtdlpUpdateSettingsFragment

internal val STUDIO_NETWORK_KEYS = setOf(
    "proxy", "studio_prefer_yunx_video", "metered_networks", "force_ipv4", "socket_timeout", "useragent_header"
)
internal const val STUDIO_COOKIE_KEY = "use_cookies"
internal val STUDIO_FORMAT_KEYS = setOf("format_order", "update_formats")
internal val STUDIO_HIDDEN_LEGACY_FORMAT_KEYS = setOf("format_filter")
internal val STUDIO_TERMINAL_KEYS = setOf("show_terminal", "write_ytdlp_terminal")

internal fun BaseSettingsFragment.retainStudioSettings(includes: (String) -> Boolean) {
    fun prune(group: PreferenceGroup) {
        for (index in group.preferenceCount - 1 downTo 0) {
            val preference = group.getPreference(index)
            if (preference is PreferenceGroup) {
                prune(preference)
                if (preference.preferenceCount == 0) group.removePreference(preference)
            } else if (preference.key != "reset_preferences" && !includes(preference.key.orEmpty())) {
                group.removePreference(preference)
            }
        }
    }
    prune(preferenceScreen)
}

class StudioNetworkSettingsFragment : DownloadSettingsFragment() {
    override val title = R.string.studio_ytdlp_network
    override fun includesSetting(key: String) = key in STUDIO_NETWORK_KEYS
}

class StudioFormatSettingsFragment : UpdateSettingsFragment() {
    override val title = R.string.studio_format_updates
    override fun includesSetting(key: String) = key in STUDIO_FORMAT_KEYS
}

class StudioTerminalSettingsFragment : GeneralSettingsFragment() {
    override val title = R.string.studio_terminal_options
    override fun includesSetting(key: String) = key in STUDIO_TERMINAL_KEYS
}

class StudioCustomSourceFragment : YtdlpUpdateSettingsFragment() {
    override val title = R.string.studio_custom_ytdlp_source
    override fun includesSetting(key: String) = key == "ytdlp_source_label"
}
