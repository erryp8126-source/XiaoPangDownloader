package com.deniscerri.ytdl

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.ExecuteException
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.repository.ObserveSourcesRepository
import com.deniscerri.ytdl.services.BgUtilsPoTokenGeneratorService
import com.deniscerri.ytdl.util.ApkInstallUtil
import com.deniscerri.ytdl.util.BgUtilsPoTokenGeneratorUtil
import com.deniscerri.ytdl.util.Extensions.hasReachedEnd
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.ObserveAlarmScheduler
import com.deniscerri.ytdl.util.ThemeUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


@androidx.annotation.Keep
class App : android.content.ContextWrapper(null), com.yunx.app.HostStartup {

    override fun initialize(application: Application): Boolean {
        attachBaseContext(application)
        instance = application
        val process = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName() else
            java.io.File("/proc/self/cmdline").readText().substringBefore(0.toChar())
        com.deniscerri.ytdl.util.StudioNetwork.install(application, process.endsWith(":yunx"))
        if (process.endsWith(":yunx")) {
            com.yunx.app.ui.screens.StudioDownloadFailure.notification = { context, raw ->
                val error = com.deniscerri.ytdl.util.DownloadFailureUi(
                    raw, com.deniscerri.ytdl.util.DownloadFailure.Source.YUNX
                )
                com.yunx.app.ui.screens.StudioDownloadFailure.NotificationInfo(
                    error.summary(context), context.getString(R.string.studio_failure_details),
                    error.actions.firstNotNullOfOrNull { action ->
                        error.yunxIntent(context, action)?.let { context.getString(error.label(action)) to it }
                    }
                )
            }
            com.yunx.app.ui.screens.StudioDownloadFailure.present = { context, raw, retry ->
                com.deniscerri.ytdl.util.DownloadFailureUi(raw,
                    com.deniscerri.ytdl.util.DownloadFailure.Source.YUNX).let { error ->
                    com.yunx.app.ui.screens.StudioDownloadFailure.Presentation(
                        error.summary(context), context.getString(R.string.studio_failure_details), error.allowRetry
                    ) { error.details(context, retry) {
                        context.startActivity(com.yunx.app.MainActivity.openResolve(context))
                    } }
                }
            }
            if (Build.VERSION.SDK_INT >= 28) WebView.setDataDirectorySuffix("studio_yunx")
            com.deniscerri.ytdl.util.StudioNetwork.configureWebView(application, domestic = true)
            return true
        }

        val sharedPreferences =  PreferenceManager.getDefaultSharedPreferences(this@App)
        setDefaultValues()
        ThemeUtil.init(application)

        val processName = getProcessNameImpl()
        if (processName.endsWith(":incognito_process") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WebView.setDataDirectorySuffix("incognito_store")
            com.deniscerri.ytdl.util.StudioNetwork.configureWebView(application, domestic = false)
            return false
        }
        if (process == packageName) com.deniscerri.ytdl.util.StudioNetwork.configureWebView(application, domestic = false)

        applicationScope = CoroutineScope(SupervisorJob())
        applicationScope.launch((Dispatchers.IO)) {
            try {
                createNotificationChannels()
                initLibraries()

                val appVer = sharedPreferences.getString("version", "")!!
                if(appVer.isEmpty() || appVer != BuildConfig.VERSION_NAME){
                    sharedPreferences.edit(commit = true){
                        putString("version", BuildConfig.VERSION_NAME)
                    }
                }

                val db = DBManager.getInstance(this@App)
                val scheduler = ObserveAlarmScheduler(this@App)
                db.observeSourcesDao.getAllSources()
                    .filter { it.status == ObserveSourcesRepository.SourceStatus.ACTIVE && !it.hasReachedEnd() }
                    .forEach { scheduler.schedule(it) }         // idempotent: FLAG_UPDATE_CURRENT updates in place

            }catch (e: Exception){
                Looper.prepare().runCatching {
                    Toast.makeText(this@App, e.message, Toast.LENGTH_SHORT).show()
                }
                e.printStackTrace()
            }
        }
        return false
    }
    @Throws(ExecuteException::class)
    private fun initLibraries() {
        RuntimeManager.getInstance().init(this)
    }

    private fun setDefaultValues(){
        val SPL = 1
        val sp = PreferenceManager.getDefaultSharedPreferences(this)
        if (sp.getInt("spl", 0) != SPL) {
            PreferenceManager.setDefaultValues(this, R.xml.root_preferences, true)
            PreferenceManager.setDefaultValues(this, R.xml.downloading_preferences, true)
            PreferenceManager.setDefaultValues(this, R.xml.general_preferences, true)
            PreferenceManager.setDefaultValues(this, R.xml.processing_preferences, true)
            PreferenceManager.setDefaultValues(this, R.xml.folders_preference, true)
            PreferenceManager.setDefaultValues(this, R.xml.updating_preferences, true)
            PreferenceManager.setDefaultValues(this, R.xml.ytdlp_update_preferences, true)
            PreferenceManager.setDefaultValues(this, R.xml.app_update_preferences, true)
            PreferenceManager.setDefaultValues(this, R.xml.advanced_preferences, true)
            sp.edit().putInt("spl", SPL).apply()
        }

    }

    private fun createNotificationChannels() {
        val notificationUtil = NotificationUtil(this)
        notificationUtil.createNotificationChannel()
    }

    private fun getProcessNameImpl() : String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            packageName
        }
    }

    companion object {
        private const val TAG = "App"
        private lateinit var applicationScope: CoroutineScope
        lateinit var instance: Application
    }
}
