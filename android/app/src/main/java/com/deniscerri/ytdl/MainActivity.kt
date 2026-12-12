package com.deniscerri.ytdl

import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.forEach
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import androidx.navigation.ui.setupWithNavController
import androidx.preference.PreferenceManager
import com.anggrayudi.storage.file.getAbsolutePath
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.viewmodel.CookieViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.database.viewmodel.SettingsViewModel
import com.deniscerri.ytdl.ui.BaseActivity
import androidx.core.widget.NestedScrollView
import com.deniscerri.ytdl.ui.downloads.DownloadQueueMainFragment
import com.deniscerri.ytdl.ui.more.settings.SettingsActivity
import com.deniscerri.ytdl.ui.welcome.WelcomeActivity
import com.deniscerri.ytdl.work.background.UpdateCheckWorker
import com.deniscerri.ytdl.util.ApkInstallUtil
import com.deniscerri.ytdl.util.BgUtilsPoTokenGeneratorUtil
import com.deniscerri.ytdl.util.CrashListener
import com.deniscerri.ytdl.util.NavbarUtil
import com.deniscerri.ytdl.util.ThemeUtil
import com.deniscerri.ytdl.util.UpdateUtil
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.elevation.SurfaceColors
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigation.NavigationView
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import kotlin.system.exitProcess


class MainActivity : BaseActivity() {

    lateinit var context: Context
    private lateinit var preferences: SharedPreferences
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var cookieViewModel: CookieViewModel
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var settingsViewModel: SettingsViewModel
    private lateinit var downloadCardViewModel: DownloadCardViewModel
    private var navigationView: NavigationView? = null
    private var navigationBarView: NavigationBarView? = null
    private lateinit var navHostFragment : NavHostFragment
    private lateinit var navController : NavController
    private var navigationShownForDestination = true
    private var keyboardVisible = false
    private var loadingRuntimeDialog: androidx.appcompat.app.AlertDialog? = null

    lateinit var installLauncher: ActivityResultLauncher<Intent>
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // first run: the welcome flow asks for permissions and update preferences, then reopens this
        if (WelcomeActivity.isNeeded(PreferenceManager.getDefaultSharedPreferences(this))) {
            startActivity(Intent(this, WelcomeActivity::class.java).putExtra(WelcomeActivity.EXTRA_NEXT_INTENT, intent))
            finish()
            return
        }
        CrashListener(this).registerExceptionHandler()
        ThemeUtil.updateTheme(this)
        window.navigationBarColor = SurfaceColors.SURFACE_2.getColor(this)
        setContentView(R.layout.activity_main)
        context = baseContext

        resultViewModel = ViewModelProvider(this)[ResultViewModel::class.java]
        cookieViewModel = ViewModelProvider(this)[CookieViewModel::class.java]
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        settingsViewModel = ViewModelProvider(this)[SettingsViewModel::class.java]
        downloadCardViewModel = ViewModelProvider(this)[DownloadCardViewModel::class.java]
        preferences = PreferenceManager.getDefaultSharedPreferences(context)

        if (preferences.getBoolean("incognito", false)) {
            lifecycleScope.launch(Dispatchers.IO){
                resultViewModel.deleteAll()
            }
        }

        // new users already went through the permissions page, so only the required ones are re-checked
        askPermissions(includeOptional = !preferences.getBoolean(WelcomeActivity.PREF_COMPLETED, false))

        navHostFragment = supportFragmentManager.findFragmentById(R.id.frame_layout) as NavHostFragment
        navController = navHostFragment.findNavController()
        kotlin.runCatching {
            navigationView = findViewById(R.id.navigationView)
        }
        kotlin.runCatching {
            navigationBarView = findViewById(R.id.bottomNavigationView)
        }

        if (savedInstanceState == null && intent.action != Intent.ACTION_VIEW) {
            when (preferences.getString("start_destination", "Home")) {
                "History" -> openStudioDownloads(DownloadQueueMainFragment.Page.COMPLETED)
                "Queue" -> openStudioDownloads(DownloadQueueMainFragment.Page.QUEUED)
                "More" -> navController.navigate(R.id.moreFragment)
            }
        }

        val topLevel = setOf(R.id.homeFragment, R.id.downloadQueueMainFragment, R.id.moreFragment)
        navigationBarView?.apply {
            NavbarUtil.applyLabels(this)
            if (this is BottomNavigationView) {
                ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { _, insets ->
                    keyboardVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
                    updateNavigationVisibility()
                    insets
                }
            }
            setupWithNavController(navController)
            setOnItemReselectedListener {
                if (it.itemId == R.id.homeFragment) {
                    (navHostFragment.childFragmentManager.primaryNavigationFragment?.view as? NestedScrollView)
                        ?.smoothScrollTo(0, 0)
                }
            }
            val downloadsBadge = getOrCreateBadge(R.id.downloadQueueMainFragment)
            lifecycleScope.launch {
                downloadViewModel.activePausedDownloadsCount.collectLatest { count ->
                    downloadsBadge.isVisible = count > 0
                    if (count > 0) downloadsBadge.number = count else downloadsBadge.clearNumber()
                }
            }
            navController.addOnDestinationChangedListener { _, destination, _ ->
                if (destination is androidx.navigation.FloatingWindow) return@addOnDestinationChangedListener
                if (destination.id in topLevel) showBottomNavigation() else hideBottomNavigation()
            }
        }

        navigationView?.apply {
            setupWithNavController(navController)
            getHeaderView(0).findViewById<TextView>(R.id.title).text = ThemeUtil.getStyledAppName(this@MainActivity)
        }

        cookieViewModel.updateCookiesFile()
        installLauncher = ApkInstallUtil.registerInstallLauncher(this)

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val useBgUtilPoTokenServer = preferences.getBoolean("use_bgutils_potoken_generator", false)
                val bgUtilsMethod = preferences.getString("bgutils_potoken_method", "server")
                val requiresServer = useBgUtilPoTokenServer && bgUtilsMethod == "server"
                if (requiresServer) {
                    BgUtilsPoTokenGeneratorUtil.acquireServer(this@MainActivity)
                }
            }
        }

        val intent = intent
        handleIntents(intent)

        callAutoUpdates(firstRun = intent.getBooleanExtra(WelcomeActivity.EXTRA_FROM_WELCOME, false))
        UpdateCheckWorker.sync(applicationContext)
    }
    override fun onSaveInstanceState(savedInstanceState: Bundle) {
        super.onSaveInstanceState(savedInstanceState)
        savedInstanceState.putBundle("nav_state", navController.saveState())
    }
    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        navController.restoreState(savedInstanceState.getBundle("nav_state"))
    }

    fun hideBottomNavigation() {
        navigationShownForDestination = false
        updateNavigationVisibility()
    }

    fun showBottomNavigation() {
        navigationShownForDestination = true
        updateNavigationVisibility()
    }

    private fun updateNavigationVisibility() {
        val visible = navigationShownForDestination && !keyboardVisible
        val bar = navigationBarView ?: return
        if (bar.isVisible == visible) return
        val frame = findViewById<FragmentContainerView>(R.id.frame_layout)
        bar.isVisible = visible
        if (bar is BottomNavigationView) {
            frame.updateLayoutParams<ConstraintLayout.LayoutParams> {
                bottomToTop = if (visible) R.id.bottomNavigationView else ConstraintLayout.LayoutParams.UNSET
                bottomToBottom = if (visible) ConstraintLayout.LayoutParams.UNSET else ConstraintLayout.LayoutParams.PARENT_ID
            }
        }
    }

    internal fun openStudioProxySettings() {
        startActivity(SettingsActivity.open(this, R.id.studioNetworkSettingsFragment))
    }

    internal fun openFailureReparse(url: String, type: DownloadType) {
        if (url.isBlank() || navController.currentDestination?.id == R.id.downloadBottomSheetDialog) return
        downloadCardViewModel.setResultItem(downloadViewModel.createEmptyResultItem(url))
        downloadCardViewModel.setDownloadItem(null)
        navController.navigate(R.id.downloadBottomSheetDialog, Bundle().apply {
            putSerializable("type", type)
            putBoolean("failureReparse", true)
        })
    }

    private fun openFailedTaskAction(id: Long, retry: Boolean) {
        if (id <= 0L) return
        lifecycleScope.launch {
            val item = withContext(Dispatchers.IO) {
                runCatching { downloadViewModel.getItemByID(id) }.getOrNull()
            } ?: return@launch
            if (item.status != DownloadRepository.Status.Error.toString()) return@launch
            if (retry) {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.retry)
                    .setMessage(item.title.ifBlank { item.url })
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.retry) { _, _ -> downloadViewModel.resumeDownload(id) }
                    .show()
            } else {
                openFailureReparse(item.url, item.type)
            }
        }
    }

    internal fun openStudioDownloads(page: DownloadQueueMainFragment.Page, reconfigure: Long = 0L) {
        if (navController.currentDestination?.id == R.id.downloadQueueMainFragment) {
            navController.currentBackStackEntry?.savedStateHandle?.set(
                DownloadQueueMainFragment.REQUEST,
                DownloadQueueMainFragment.arguments(page, reconfigure)
            )
            return
        }
        navController.popBackStack(R.id.homeFragment, false)
        navController.navigate(
            R.id.downloadQueueMainFragment,
            DownloadQueueMainFragment.arguments(page, reconfigure)
        )
    }

    fun disableBottomNavigation(){
        navigationBarView?.menu?.forEach { it.isEnabled = false }
        navigationView?.menu?.forEach { it.isEnabled = false }
    }

    fun enableBottomNavigation(){
        navigationBarView?.menu?.forEach { it.isEnabled = true }
        navigationView?.menu?.forEach { it.isEnabled = true }
    }

    override fun onResume() {
        super.onResume()
        window.statusBarColor = getColor(android.R.color.transparent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntents(intent)
    }

    private fun handleIntents(intent: Intent) {
        val action = intent.action
        val type = intent.type
        if (Intent.ACTION_SEND == action && type != null) {
            Log.e(TAG, action)
            try {
                val uri = if (Build.VERSION.SDK_INT >= 33){
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                }else{
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }

                var downloadType = DownloadType.valueOf(preferences.getString("preferred_download_type", "video")!!)
                if (preferences.getBoolean("quick_download", false) || downloadType == DownloadType.command) {
                    val docFile = DocumentFile.fromSingleUri(this, uri!!)
                    if (docFile?.exists() == true){
                        val bundle = Bundle()
                        val path = docFile.getAbsolutePath(this)
                        if (downloadType == DownloadType.auto) {
                            downloadType = downloadViewModel.getDownloadType(null, path)
                        }

                        downloadCardViewModel.setResultItem(downloadViewModel.createEmptyResultItem(path))
                        downloadCardViewModel.setDownloadItem(null)
                        bundle.putSerializable("type", downloadType)
                        navController.navigate(R.id.downloadBottomSheetDialog, bundle)
                        return
                    }
                }

                val `is` = contentResolver.openInputStream(uri!!)
                val textBuilder = StringBuilder()
                val reader: Reader = BufferedReader(
                    InputStreamReader(
                        `is`, Charset.forName(
                            StandardCharsets.UTF_8.name()
                        )
                    )
                )
                var c: Int
                while (reader.read().also { c = it } != -1) {
                    textBuilder.append(c.toChar())
                }
                val bundle = Bundle()
                bundle.putString("url", textBuilder.toString())
                navController.popBackStack(R.id.homeFragment, false)
                navController.navigate(
                    R.id.searchResultsFragment,
                    bundle
                )
            } catch (e: Exception) {
                Toast.makeText(context, "Couldn't read file", Toast.LENGTH_LONG).show()
                e.printStackTrace()
            }
        }else if (action == Intent.ACTION_VIEW){
            val consumed = consumeDestination(
                intent::getStringExtra,
                intent::getLongExtra,
                intent::removeExtra
            ) ?: return
            when(consumed.destination){
                "ProxySettings" -> openStudioProxySettings()
                "FailureStorage" -> startActivity(SettingsActivity.open(this, R.id.folderSettingsFragment))
                "FailureRetry" -> openFailedTaskAction(consumed.failureDownloadId, retry = true)
                "FailureReparse" -> openFailedTaskAction(consumed.failureDownloadId, retry = false)
                "Cookies" -> if (navController.currentDestination?.id != R.id.cookiesFragment) {
                    navController.navigate(R.id.cookiesFragment)
                }
                "Downloads" -> openStudioDownloads(DownloadQueueMainFragment.Page.COMPLETED)
                "Queue" -> openStudioDownloads(
                    if (consumed.tab == "error") DownloadQueueMainFragment.Page.FAILED
                    else DownloadQueueMainFragment.Page.ACTIVE,
                    consumed.reconfigureId
                )
                "Search" -> {
                    val bundle = Bundle()
                    bundle.putBoolean("search", true)
                    navController.popBackStack(R.id.homeFragment, false)
                    navController.navigate(
                        R.id.searchResultsFragment,
                        bundle
                    )
                }
            }
        }
    }

    private fun callAutoUpdates(firstRun : Boolean = false) {
        resultViewModel.checkForUpdates { //on app update found
            if (preferences.getBoolean("automatic_backup", false)) {
                settingsViewModel.backup()
            }
        }
        if (preferences.getBoolean("auto_update_ytdlp", false)){
            CoroutineScope(SupervisorJob()).launch {
                try {
                    val hasActiveQueuedDownloads = DBManager.getInstance(this@MainActivity).downloadDao.getDownloadsCountByStatus(listOf("Active", "Queued")) > 0
                    if (hasActiveQueuedDownloads) return@launch

                    if (firstRun) {
                        Snackbar.make(findViewById(R.id.frame_layout), context.getString(R.string.ytdl_updating_started), Snackbar.LENGTH_LONG).apply {
                            anchorView = navigationBarView
                            show()
                        }
                    }

                    val updateRes = withContext(Dispatchers.IO) {
                        UpdateUtil(this@MainActivity).updateYTDL()
                    }

                    if (updateRes.status == UpdateUtil.YTDLPUpdateStatus.DONE) {
                        val version = RuntimeManager.getInstance().version(context)
                        val message = this@MainActivity.getString(R.string.ytld_update_success) + " [${version}]"
                        Snackbar.make(findViewById(R.id.frame_layout), message, Snackbar.LENGTH_LONG).apply {
                            anchorView = navigationBarView
                            show()
                        }
                    }
                } catch (err: Exception) {}
            }
        }
    }


    companion object {
        private const val TAG = "MainActivity"

        internal data class ConsumedDestination(
            val destination: String,
            val tab: String? = null,
            val reconfigureId: Long = 0L,
            val failureDownloadId: Long = 0L,
        )

        internal fun consumeDestination(
            getString: (String) -> String?,
            getLong: (String, Long) -> Long,
            remove: (String) -> Unit,
        ): ConsumedDestination? {
            val destination = getString("destination") ?: return null
            val consumed = ConsumedDestination(
                destination = destination,
                tab = getString("tab"),
                reconfigureId = getLong("reconfigure", 0L),
                failureDownloadId = getLong("failureDownloadId", 0L),
            )
            remove("destination")
            remove("tab")
            remove("reconfigure")
            remove("failureDownloadId")
            return consumed
        }
    }
}
