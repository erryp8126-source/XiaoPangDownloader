package com.deniscerri.ytdl.ui.more.settings.general

import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.core.content.edit
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.ui.adapter.IconsSheetAdapter
import com.deniscerri.ytdl.ui.more.settings.SettingHost
import com.deniscerri.ytdl.ui.more.settings.SettingModule
import com.deniscerri.ytdl.util.LocaleUtil
import com.deniscerri.ytdl.util.ThemeUtil
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.color.DynamicColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.collections.forEach

object GeneralSettingsModule : SettingModule {
    override fun bindLogic(
        pref: Preference,
        host: SettingHost
    ) {
        val context = pref.context
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        var activeDownloadCount = 0
        WorkManager.getInstance(context).getWorkInfosByTagLiveData("download").observe(host.hostLifecycleOwner){
            activeDownloadCount = 0
            it.forEach {w ->
                if (w.state == WorkInfo.State.RUNNING) activeDownloadCount++
            }
        }

        val resultViewModel = ViewModelProvider(host.hostViewModelStoreOwner)[ResultViewModel::class.java]

        when(pref.key) {
            "app_language" -> {
                pref.apply {
                    val supported = LocaleUtil.supportedLocales(context)
                    summary = LocaleUtil.displayName(LocaleUtil.currentLocale(), supported)

                    setOnPreferenceClickListener {
                        LocaleUtil.showPicker(host.getHostContext()) {
                            summary = LocaleUtil.displayName(LocaleUtil.currentLocale(), supported)
                            host.refreshUI()
                        }
                        true
                    }
                }
            }
            "label_visibility" -> {
                pref.apply {
                    isVisible = !context.resources.getBoolean(R.bool.uses_side_nav)
                    setOnPreferenceChangeListener { _, _ ->
                        ThemeUtil.recreateMain()
                        host.refreshUI()
                        true
                    }
                }
            }
            "start_destination" -> {
                val values = listOf("Home", "History", "Queue", "More")
                val labels = listOf(R.string.home, R.string.studio_completed, R.string.studio_queued_tab, R.string.studio_my)
                    .map(context::getString).toTypedArray()
                val current = preferences.getString("start_destination", "Home")
                pref.summary = labels[values.indexOf(current).coerceAtLeast(0)]
                pref.setOnPreferenceClickListener {
                    MaterialAlertDialogBuilder(host.getHostContext())
                        .setTitle(R.string.preferred_home_screen)
                        .setSingleChoiceItems(labels, values.indexOf(current).coerceAtLeast(0)) { dialog, index ->
                            preferences.edit { putString("start_destination", values[index]) }
                            host.refreshUI()
                            dialog.dismiss()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                    true
                }
            }

            "ytdlnis_theme" -> {
                (pref as ListPreference).apply {
                    summary = entry
                    setOnPreferenceChangeListener { _, newValue ->
                        val dialog = MaterialAlertDialogBuilder(host.getHostContext())
                        dialog.setTitle(context.getString(R.string.app_icon_change))
                        dialog.setNegativeButton(context.getString(R.string.cancel)) { dialogInterface: DialogInterface, _: Int -> dialogInterface.cancel() }
                        dialog.setPositiveButton(context.getString(R.string.ok)) { _: DialogInterface?, _: Int ->
                            summary = when(newValue){
                                "System" -> {
                                    context.getString(R.string.system)
                                }

                                "Dark" -> {
                                    context.getString(R.string.dark)
                                }

                                else -> {
                                    context.getString(R.string.light)
                                }
                            }
                            preferences.edit(commit = true){
                                putString(pref.key, newValue.toString())
                            }
                            ThemeUtil.updateThemes()
                            host.refreshUI()
                        }
                        dialog.show()
                        false
                    }
                }
            }
            "ytdlnis_icon" -> {
                pref.apply {
                    val currentValue = preferences.getString("ytdlnis_icon", "default")
                    ThemeUtil.availableIcons.firstOrNull { it.activityAlias == currentValue }?.let {
                        summary = context.getString(it.nameResource)
                    }

                    setOnPreferenceClickListener {
                        val bottomSheet = BottomSheetDialog(host.getHostContext())
                        bottomSheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
                        bottomSheet.setContentView(R.layout.generic_list)

                        val recycler = bottomSheet.findViewById<RecyclerView>(R.id.download_recyclerview)!!
                        recycler.layoutManager = GridLayoutManager(context, 3)
                        recycler.adapter = IconsSheetAdapter(host)

                        bottomSheet.show()
                        val displayMetrics = DisplayMetrics()
                        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                        wm.defaultDisplay.getMetrics(displayMetrics)
                        bottomSheet.behavior.peekHeight = displayMetrics.heightPixels
                        bottomSheet.window!!.setLayout(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        false
                    }
                }
            }
            "studio_wallpaper_colors" -> {
                val toggle = pref as SwitchPreferenceCompat
                val accent = preferences.getString("theme_accent", "blue") ?: "blue"
                toggle.isVisible = DynamicColors.isDynamicColorAvailable()
                toggle.isChecked = accent == "Default"
                toggle.setOnPreferenceChangeListener { _, enabled ->
                    ThemeUtil.setWallpaperColors(preferences, enabled == true)
                    ThemeUtil.updateThemes()
                    host.refreshUI()
                    true
                }
            }
            "studio_seed_color" -> {
                pref.isEnabled = preferences.getString("theme_accent", "blue") != "Default"
                pref.setOnPreferenceClickListener {
                    host.getHostContext().startActivity(
                        com.yunx.app.MainActivity.openSection(context, com.yunx.app.MainActivity.Section.PALETTE)
                    )
                    true
                }
            }
            "theme_accent" -> {
                (pref as ListPreference).apply {
                    val options = entryValues.zip(entries).filterNot { (value, _) -> value == "Default" }
                    entryValues = options.map { it.first }.toTypedArray()
                    entries = options.map { it.second }.toTypedArray()
                    isEnabled = value != "Default" || !DynamicColors.isDynamicColorAvailable()
                    summary = if (isEnabled && preferences.contains(com.yunx.app.ui.theme.StudioAppearance.SEED_COLOR)) {
                        context.getString(R.string.studio_custom_colors)
                    } else entry ?: if (!isEnabled) context.getString(R.string.studio_wallpaper_colors) else context.getString(R.string.defaultValue)
                    setOnPreferenceChangeListener { _, selection ->
                        preferences.edit {
                            putString("theme_accent", selection as String)
                            remove(com.yunx.app.ui.theme.StudioAppearance.SEED_COLOR)
                        }
                        ThemeUtil.updateThemes()
                        host.refreshUI()
                        true
                    }
                }
            }
            "high_contrast" -> {
                (pref as SwitchPreferenceCompat).apply {
                    setOnPreferenceChangeListener { _, _ ->
                        ThemeUtil.updateThemes()
                        host.refreshUI()
                        true
                    }
                }
            }
            "show_terminal" -> {
                (pref as SwitchPreferenceCompat).apply {
                    setOnPreferenceChangeListener { pref, _ ->
                        val packageManager = context.packageManager
                        val aliasComponentName =
                            ComponentName(context, "com.deniscerri.ytdl.terminalShareAlias")
                        if ((pref as SwitchPreferenceCompat).isChecked){
                            packageManager.setComponentEnabledSetting(aliasComponentName,
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                PackageManager.DONT_KILL_APP)
                        }else{
                            packageManager.setComponentEnabledSetting(aliasComponentName,
                                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                                PackageManager.DONT_KILL_APP)
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
            "display_over_apps" -> {
                (pref as SwitchPreferenceCompat).apply {
                    isChecked = Settings.canDrawOverlays(context)
                    setOnPreferenceChangeListener { _, _ ->
                        runCatching {
                            val i = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + context.packageName)
                            )
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            host.getHostContext().startActivity(i)
                            host.activityResultDelegate.launch(i) {
                                host.refreshUI()
                            }
                        }
                        true
                    }
                }
            }
            "ignore_battery" -> {
                pref.apply {
                    setOnPreferenceClickListener {
                        val intent = Intent()
                        intent.action = Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
                        intent.data = Uri.parse("package:" + context.packageName)
                        host.getHostContext().startActivity(intent)
                        true
                    }
                }
            }
            "hide_thumbnails" -> {
                (pref as MultiSelectListPreference).apply {
                    values.filter { it.isNotBlank() }.apply {
                        summary = joinToString(", ") { entries[entryValues.indexOf(it)] }
                    }
                    setOnPreferenceChangeListener { _, newValues ->
                        (newValues as Set<*>).map { it as String }.filter { it.isNotBlank() }.apply {
                            summary = joinToString(", ") { entries[entryValues.indexOf(it)] }
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
            "modify_download_card" -> {
                (pref as MultiSelectListPreference).apply {
                    values.filter { it.isNotBlank() }.apply {
                        summary = joinToString(", ") { entries[entryValues.indexOf(it)] }
                    }
                    setOnPreferenceChangeListener { _, newValues ->
                        (newValues as Set<*>).map { it as String }.filter { it.isNotBlank() }.apply {
                            summary = joinToString(", ") { entries[entryValues.indexOf(it)] }
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
            "recommendations_home" -> {
                (pref as ListPreference).apply {
                    val s = context.getString(R.string.video_recommendations_summary)
                    summary = if (value.isNullOrBlank()) {
                        s
                    }else {
                        "${s}\n[${entries[entryValues.indexOf(value)]}]"
                    }
                    setOnPreferenceChangeListener { _, newValue ->
                        host.hostLifecycleOwner.lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                resultViewModel.deleteAll()
                            }
                            val s = context.getString(R.string.video_recommendations_summary)
                            summary = if ((newValue as String).isBlank()) {
                                s
                            }else {
                                "${s}\n[${entries[entryValues.indexOf(value)]}]"
                            }
                            host.findPref("api_key")?.isVisible = newValue == "yt_api"
                            host.refreshUI()
                        }
                        true
                    }
                }
            }
            "custom_home_recommendation_url" -> {
                (pref as EditTextPreference).apply {
                    title = "[${context.getString(R.string.video_recommendations)}] ${context.getString(R.string.custom)}"
                    isVisible = preferences.getString("recommendations_home", "") == "custom"

                    setOnPreferenceChangeListener { preference, newValue ->
                        host.hostLifecycleOwner.lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                resultViewModel.deleteAll()
                            }
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
            "api_key" -> {
                (pref as EditTextPreference).apply {
                    isVisible = preferences.getString("recommendations_home", "") == "yt_api"
                    val s = context.getString(R.string.api_key_summary)
                    summary = if (text.isNullOrBlank()) {
                        s
                    }else {
                        "${s}\n[${text}]"
                    }
                    setOnPreferenceChangeListener { _, newValue ->
                        host.hostLifecycleOwner.lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                resultViewModel.deleteAll()
                            }
                        }
                        val s = context.getString(R.string.api_key_summary)
                        summary = if ((newValue as String).isBlank()) {
                            s
                        }else {
                            "${s}\n[${text}]"
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
            "search_engine" -> {
                (pref as ListPreference).apply {
                    val s = context.getString(R.string.preferred_search_engine_summary)
                    summary = if (value.isNullOrBlank()) {
                        s
                    }else {
                        "${s}\n[${entries[entryValues.indexOf(value)]}]"
                    }
                    setOnPreferenceChangeListener { _, newValue ->
                        summary = if ((newValue as String).isBlank()) {
                            s
                        }else {
                            "${s}\n[${entries[entryValues.indexOf(newValue)]}]"
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
            "swipe_gesture" -> {
                (pref as MultiSelectListPreference).apply {
                    val s = context.getString(R.string.swipe_gestures_summary)
                    if (values.size == entries.size) {
                        summary = "${s}\n[${context.getString(R.string.all)}]"
                    }else if (values.size > 0) {
                        val indexes = entryValues.mapIndexed { index, _ -> index }
                        summary = "${s}\n[${entries.filterIndexed { index, _ -> indexes.contains(index) }.joinToString(", ")}]"
                    }else{
                        summary = s
                    }
                    setOnPreferenceChangeListener { _, newValue ->
                        val newValues = newValue as Set<*>
                        if (newValues.size == entries.size) {
                            summary = "${s}\n[${context.getString(R.string.all)}]"
                        }else if (newValues.isNotEmpty()) {
                            val indexes = List(newValues.size) { index -> index }
                            summary = "${s}\n[${entries.filterIndexed { index, _ -> indexes.contains(index) }.joinToString(", ")}]"
                        }else{
                            summary = s
                        }
                        host.refreshUI()
                        true
                    }
                }
            }
        }
    }
}
