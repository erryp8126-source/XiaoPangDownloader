/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.yunx.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.mutableStateOf
import com.yunx.app.crash.CrashHandler
import com.yunx.app.data.download.MagnetLink
import com.yunx.app.ui.MainScreen
import com.yunx.app.ui.navigation.MainTab
import com.yunx.app.ui.screens.SafetyNoticeDialog
import com.yunx.app.ui.theme.ComposeEmptyActivityTheme
import com.yunx.app.ui.theme.LocaleController
import com.yunx.app.ui.theme.ThemeController
import com.yunx.app.util.ArchiveProbe
import com.yunx.app.util.DeepLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    /**
     * 外部来源（目前是实况通知点击）请求直接打开的 Tab；null = 不指定，落在默认「解析」页。
     * 用 mutableStateOf 而不是 rememberSaveable：Compose 读它会自动重组，onNewIntent 里改它即可切页。
     */
    private var sectionState = StudioSectionState()
    private val studioSection = mutableStateOf<Section?>(null)

    private val pendingTab = mutableStateOf<MainTab?>(null)

    /** 深链接 / 分享 / 选中文本拿到的待解析文本（分享链接、中文口令、带链接的文案都行） */
    private val pendingLink = mutableStateOf<String?>(null)
    private val pendingLinkVersion = mutableStateOf(0L)

    /** 直链 / 磁力：交给下载页「添加下载任务」预填（磁力只有 Gopeed 引擎能下） */
    private val pendingAddUrl = mutableStateOf<String?>(null)

    /**
     * 应用内语言：在 Activity 建立 Context 前就按已保存语言替换 Configuration，
     * 这样整页字符串（以及 Compose 里所有 stringResource）从第一次组合起就是目标语言。
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleController.wrap(newBase))
    }

    // ★ 通知权限不再在启动时申请/引导：统一收到引导页第 3 页（见 ui/screens/OnboardingPermissionPage.kt），
    //   之后只有设置页里的手动入口（「通知栏下载进度」）会再申请，避免每次启动都弹窗打扰。
    override fun onCreate(savedInstanceState: Bundle?) {
        // 应用内主题设置：始终深色/浅色时提前切换窗口主题，避免冷启动闪错背景色
        // （values-night 只跟随系统；应用内「始终深色」但系统浅色时，需显式使用深色窗口主题）
        ThemeController.init(this)
        when (ThemeController.darkMode) {
            1 -> setTheme(R.style.Theme_ComposeEmptyActivity_Light)
            2 -> setTheme(R.style.Theme_ComposeEmptyActivity_Dark)
        }
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            sectionState = StudioSectionState(sectionFromIntent(intent))
        } else {
            val restoredSection = Section.entries.firstOrNull { it.name == savedInstanceState.getString(STATE_SECTION) }
            val restoredSectionOnly = savedInstanceState.getBoolean(STATE_SECTION_ONLY, restoredSection != null)
            sectionState = StudioSectionState(restoredSection, restoredSectionOnly)
        }
        studioSection.value = sectionState.section
        // ★ 调试构建开放 WebView 远程调试：真机上排查登录页问题（DevTools / chrome://inspect / CDP）
        //   只能靠它 —— 登录页的失败往往只发生在页面内部的 XHR 上，应用的加载回调看不到。
        //   用 FLAG_DEBUGGABLE 判断而不是 BuildConfig：为一行代码去打开 buildConfig 特性不划算。
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            android.webkit.WebView.setWebContentsDebuggingEnabled(true)
        }
        enableEdgeToEdge()
        runCatching {
            val hits = ArchiveProbe.fast(this).toMutableList()
            if (entryMismatch(this)) hits.add(4)
            if (hits.isNotEmpty()) {
                CrashHandler.terminate(hits.joinToString(","))
            }
        }
        // 实况通知点击进来：直接把初始 Tab 落成「下载」页；深链接 / 分享则把文本交给解析页。
        // ★ 只在首次创建时处理：旋转/进程重建会带着同一个 intent 再走一次 onCreate，重复消费会重复解析。
        if (savedInstanceState == null) {
            pendingTab.value = tabFromIntent(intent)
            handleDeepLink(intent)
        } else {
            pendingTab.value = MainTab.entries.firstOrNull { it.name == savedInstanceState.getString(STATE_TAB) }
            pendingLink.value = savedInstanceState.getString(STATE_LINK)
            pendingLinkVersion.value = savedInstanceState.getLong(STATE_LINK_VERSION, 0L)
            pendingAddUrl.value = savedInstanceState.getString(STATE_URL)
        }
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            startActivity(Intent().setClassName(this, "com.deniscerri.ytdl.MainActivity"))
            finish()
            return
        }
        if (StudioOnboarding.localCompleted(this)) {
            showMain()
        } else {
            lifecycleScope.launch {
                when (withContext(Dispatchers.IO) { StudioOnboarding.hostCompleted(applicationContext) }) {
                    true -> {
                        StudioOnboarding.rememberHostCompletion(applicationContext)
                        showMain()
                    }
                    false -> {
                        startActivity(StudioOnboarding.hostWelcome(this@MainActivity, intent))
                        finish()
                    }
                    null -> showMain()
                }
            }
        }
    }

    private fun showMain() {
        setContent {
            LaunchedEffect(Unit) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    withFrameNanos { }
                    val snapshot = ThemeController.refreshAppearance(applicationContext)
                    if (snapshot != null && LocaleController.cacheStudioLocale(applicationContext, snapshot.localeTags)) {
                        recreate()
                    }
                }
            }
            ComposeEmptyActivityTheme {
                MainScreen(
                    studioSection = studioSection.value,
                    onCloseStudioSection = ::closeStudioSection,
                    openTab = pendingTab.value,
                    onOpenTabConsumed = { pendingTab.value = null },
                    incomingLink = pendingLink.value,
                    incomingLinkVersion = pendingLinkVersion.value,
                    onIncomingLinkConsumed = { pendingLink.value = null },
                    incomingAddUrl = pendingAddUrl.value,
                    onIncomingAddUrlConsumed = { pendingAddUrl.value = null }
                )
                SafetyNoticeDialog()
            }
        }
    }

    private fun closeStudioSection() {
        if (sectionState.closeSection()) {
            finish()
        } else {
            studioSection.value = sectionState.section
        }
    }

    /**
     * 应用已在前台时再点实况通知：SINGLE_TOP 让系统把 intent 送到这里（而不是再起一个实例），
     * 更新 pendingTab 后由 MainScreen 消费并切到「下载」Tab。
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SECTION, sectionState.section?.name)
        outState.putBoolean(STATE_SECTION_ONLY, sectionState.sectionOnly)
        outState.putString(STATE_TAB, pendingTab.value?.name)
        outState.putString(STATE_LINK, pendingLink.value)
        outState.putLong(STATE_LINK_VERSION, pendingLinkVersion.value)
        outState.putString(STATE_URL, pendingAddUrl.value)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sectionState.onNewIntent(sectionFromIntent(intent))
        studioSection.value = sectionState.section
        tabFromIntent(intent)?.let { pendingTab.value = it }
        handleDeepLink(intent)
    }

    /**
     * 深链接 / 系统分享 / 选中文本解析：把 intent 里的文本交给解析链路。
     *
     * 磁力与普通链接分开：磁力只有 Gopeed 引擎能下，不能走分享解析，直接预填下载页；
     * 其余（分享链接 / 中文口令 / 一整句带链接的文案）统一交给解析页，
     * 由 `ResolveViewModel.startVideoResolve` → `startResolve` 自己识别。
     */
    private fun handleDeepLink(intent: Intent?) {
        val text = DeepLinks.textFrom(
            action = intent?.action,
            data = intent?.dataString,
            extraText = extraText(intent)
        ) ?: return
        if (MagnetLink.isMagnet(text)) {
            pendingAddUrl.value = text
            pendingTab.value = MainTab.Download
        } else {
            pendingLinkVersion.value += 1L
            pendingLink.value = text
            pendingTab.value = MainTab.Resolve
        }
    }

    /** 文本类 action 携带的正文：ACTION_SEND 用 EXTRA_TEXT，PROCESS_TEXT 用 EXTRA_PROCESS_TEXT */
    private fun extraText(intent: Intent?): String? = when (intent?.action) {
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
        Intent.ACTION_PROCESS_TEXT ->
            intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        else -> null
    }

    /** 实况通知（EXTRA_OPEN_TAB=download）→ 下载 Tab；其余情况不指定 Tab */
    private fun tabFromIntent(intent: Intent?): MainTab? =
        when (intent?.getStringExtra(EXTRA_OPEN_TAB)) {
            TAB_DOWNLOAD -> MainTab.Download
            TAB_RESOLVE -> MainTab.Resolve
            else -> null
        }

    enum class Section { DOWNLOAD, DISPLAY, NETWORK, ACCOUNTS, BACKUP, ABOUT, DIAGNOSTICS, PALETTE }

    private fun sectionFromIntent(intent: Intent?): Section? {
        if (intent?.action != ACTION_STUDIO_SETTINGS) return null
        return Section.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_SECTION) }
    }

    companion object {
        private const val STATE_SECTION = "studio_section"
        private const val STATE_SECTION_ONLY = "studio_section_only"
        private const val STATE_TAB = "studio_pending_tab"
        private const val STATE_LINK = "studio_pending_link"
        private const val STATE_LINK_VERSION = "studio_pending_link_version"
        private const val STATE_URL = "studio_pending_download_url"
        private const val ACTION_STUDIO_SETTINGS = "com.yunx.app.action.STUDIO_SETTINGS"
        private const val EXTRA_SECTION = "com.yunx.app.extra.STUDIO_SETTINGS_SECTION"

        fun openSection(context: Context, section: Section) =
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_STUDIO_SETTINGS)
                .putExtra(EXTRA_SECTION, section.name)

        /** 「点击后打开哪个 Tab」的 intent extra 键（由 DownloadService 的通知 contentIntent 写入） */
        const val EXTRA_OPEN_TAB = "com.yunx.app.extra.OPEN_TAB"

        /** [EXTRA_OPEN_TAB] 的取值：打开「下载」Tab */
        const val TAB_DOWNLOAD = "download"
        private const val TAB_RESOLVE = "resolve"

        fun openResolve(context: Context) = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_TAB, TAB_RESOLVE)
    }
}

internal class StudioSectionState(
    initialSection: MainActivity.Section? = null,
    initialSectionOnly: Boolean = initialSection != null
) {
    var section: MainActivity.Section? = initialSection
        private set
    var sectionOnly: Boolean = initialSectionOnly
        private set

    fun onNewIntent(nextSection: MainActivity.Section?) {
        section = nextSection
        if (nextSection == null) {
            sectionOnly = false
        }
    }

    /** Returns true when the Activity was launched exclusively for a Studio section and should finish. */
    fun closeSection(): Boolean {
        if (sectionOnly) return true
        section = null
        return false
    }
}
