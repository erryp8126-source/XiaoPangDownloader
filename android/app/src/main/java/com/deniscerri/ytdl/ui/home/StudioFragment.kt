package com.deniscerri.ytdl.ui.home

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.ui.downloads.DownloadQueueMainFragment
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.HistoryViewModel
import com.deniscerri.ytdl.databinding.FragmentStudioBinding
import com.deniscerri.ytdl.ui.downloadcard.StudioXPhotoFallbackDialog
import com.deniscerri.ytdl.util.DesktopLanPushClient
import com.deniscerri.ytdl.util.DesktopLanPushLogic
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.XPhotoFallbackClient
import com.deniscerri.ytdl.util.XPhotoFallbackParser
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

class StudioFragment : Fragment(R.layout.fragment_studio) {
    private var refreshHome: (() -> Unit)? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ui = FragmentStudioBinding.bind(view)
        val preferences = PreferenceManager.getDefaultSharedPreferences(view.context)
        val clipboard = view.context.getSystemService(ClipboardManager::class.java)
        val downloads = ViewModelProvider(requireActivity())[DownloadViewModel::class.java]
        val card = ViewModelProvider(requireActivity())[DownloadCardViewModel::class.java]
        val history = ViewModelProvider(this)[HistoryViewModel::class.java]
        val submission = ViewModelProvider(this)[StudioSubmission::class.java]
        val nav = findNavController()
        val entry = nav.getBackStackEntry(R.id.homeFragment)
        val clipboardHistory = StudioClipboardHistory(preferences)
        var clipboardSuggestion: String? = null

        fun routeInput(text: String) = LinkRouter.route(
            text,
            preferYunxVideo = preferences.getBoolean(LinkRouter.PREFER_YUNX_VIDEO, true)
        )

        fun showError(message: Int) {
            ui.studioError.setText(message)
            ui.studioError.isVisible = true
        }

        val navigation = requireActivity().findViewById<View>(R.id.bottomNavigationView)
        fun updateBottomPadding() {
            val systemBar = ViewCompat.getRootWindowInsets(view)
                ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            val appBar = navigation?.takeIf { it.isShown && it.width > it.height }?.height ?: 0
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, maxOf(appBar, systemBar))
        }
        navigation?.doOnLayout { updateBottomPadding() }
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets -> updateBottomPadding(); insets }

        fun readClipboard() = submission.clipboardReader.read(clipboard)

        fun hideSuggestion(remember: Boolean) {
            if (remember) clipboardSuggestion?.let(clipboardHistory::remember)
            clipboardSuggestion = null
            ui.studioClipboard.isVisible = false
        }

        val refreshClipboardSuggestion: () -> Unit = refresh@{
            if (!isResumed || !view.hasWindowFocus() || nav.currentDestination?.id != R.id.homeFragment) {
                return@refresh
            }
            val text = if (ui.studioUrl.text.isNullOrBlank()) readClipboard() else null
            if (text == null || clipboardHistory.contains(text)) {
                hideSuggestion(remember = false)
                return@refresh
            }
            val route = LinkRouter.clipboardSuggestion(
                text, preferences.getBoolean(LinkRouter.PREFER_YUNX_VIDEO, true)
            )
            val label = when (route) {
                is LinkRouter.Result.YtDlp -> route.host
                is LinkRouter.Result.Yunx.Magnet -> getString(R.string.studio_magnet_clip)
                is LinkRouter.Result.Yunx -> route.host ?: getString(R.string.studio_cloud_clip)
                else -> {
                    hideSuggestion(remember = false)
                    return@refresh
                }
            }
            clipboardSuggestion = text
            ui.studioClipboardAction.text = getString(R.string.studio_paste_and_parse, label)
            ui.studioClipboard.isVisible = true
        }
        // Android may deliver onResume before the Activity has clipboard access.
        view.doOnAttach {
            val observer = view.viewTreeObserver
            val focus = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) refreshClipboardSuggestion()
            }
            observer.addOnWindowFocusChangeListener(focus)
            view.doOnDetach { if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focus) }
        }

        fun setEditing(editing: Boolean) {
            ui.studioLinkSummary.isVisible = !editing
            ui.studioUrl.isVisible = editing
        }

        fun summarizeLink() {
            val video = routeInput(ui.studioUrl.text.toString()) as? LinkRouter.Result.YtDlp ?: return
            val file = Uri.parse(video.url).lastPathSegment.orEmpty().substringBeforeLast('.')
            val label = file.take(42).ifBlank { getString(R.string.studio_link_fallback) }
            ui.studioLinkSummary.text = if (label == video.host) label else "${video.host} · $label"
            setEditing(false)
        }

        fun multiLinksFor(text: String) = StudioMultiLinkExtractor.extract(
            text,
            preferYunxVideo = preferences.getBoolean(LinkRouter.PREFER_YUNX_VIDEO, true)
        )

        fun renderInput() {
            val input = ui.studioUrl.text.toString()
            val route = routeInput(input)
            val multi = if (route is LinkRouter.Result.Invalid && route.reason == LinkRouter.Reason.MultipleLinks) {
                multiLinksFor(input)
            } else emptyList()
            val isMultiBatch = multi.size >= 2

            ui.studioTypes.isVisible = route is LinkRouter.Result.YtDlp || isMultiBatch
            ui.studioOptions.isVisible = route is LinkRouter.Result.YtDlp
            val paired = DesktopLanPushClient.loadPairedEndpoint(view.context)
            val pushUrl = DesktopLanPushLogic.extractMediaUrl(input)
            ui.studioSendToPc.isVisible = paired != null && pushUrl != null && !isMultiBatch

            if (isMultiBatch) {
                ui.studioSubmit.text = getString(R.string.studio_multi_link_action, multi.size)
                ui.studioSubmit.setIconResource(R.drawable.ic_down)
            } else {
                ui.studioSubmit.setText(when (route) {
                    is LinkRouter.Result.Yunx.Video -> R.string.studio_parse_yunx_video
                    is LinkRouter.Result.Yunx.NetDisk -> R.string.studio_parse_yunx_disk
                    is LinkRouter.Result.Yunx.Magnet -> R.string.studio_download_magnet_yunx
                    else -> R.string.studio_start
                })
                ui.studioSubmit.setIconResource(if (route is LinkRouter.Result.Yunx) R.drawable.ic_link else R.drawable.ic_down)
            }
            ui.studioInputAction.setText(if (input.isEmpty()) R.string.studio_paste else R.string.studio_clear_link)
        }

        fun submit(review: Boolean) {
            if (nav.currentDestination?.id != R.id.homeFragment || submission.state.value.busy) return
            val rawInput = ui.studioUrl.text.toString()
            val route = routeInput(rawInput)
            if (route is LinkRouter.Result.Invalid) {
                if (route.reason == LinkRouter.Reason.MultipleLinks) {
                    val multi = multiLinksFor(rawInput)
                    if (multi.size >= 2) {
                        view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
                        val type = if (ui.studioAudio.isChecked) DownloadType.audio else DownloadType.video
                        StudioMultiLinkDialog(view.context, viewLifecycleOwner, multi, type, downloads) { msg ->
                            if (isAdded) Snackbar.make(view, msg, Snackbar.LENGTH_LONG).show()
                        }.show()
                        return
                    }
                }
                showError(route.reason.message())
                return
            }
            view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
            when (route) {
                is LinkRouter.Result.Yunx -> openYunX(route.text)
                is LinkRouter.Result.YtDlp -> {
                    val type = if (ui.studioAudio.isChecked) DownloadType.audio else DownloadType.video
                    if (review) {
                        card.setResultItem(downloads.createEmptyResultItem(route.url))
                        card.setDownloadItem(null)
                        nav.navigate(R.id.downloadBottomSheetDialog, bundleOf("type" to type))
                    } else {
                        submission.enqueue(downloads, route.url, type)
                    }
                }
                is LinkRouter.Result.Invalid -> Unit
            }
        }

        fun applyClipboard(text: String) {
            hideSuggestion(remember = true)
            clipboardHistory.remember(text)
            ui.studioUrl.setText(text)
            ui.studioUrl.setSelection(text.length)
            when (val route = routeInput(text)) {
                is LinkRouter.Result.Invalid -> {
                    if (route.reason != LinkRouter.Reason.MultipleLinks || multiLinksFor(text).size < 2) {
                        showError(route.reason.message())
                    }
                }
                is LinkRouter.Result.YtDlp -> summarizeLink()
                is LinkRouter.Result.Yunx -> Unit
            }
        }

        ui.studioLinkSummary.setOnClickListener {
            setEditing(true)
            ui.studioUrl.requestFocus()
            view.context.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(ui.studioUrl, InputMethodManager.SHOW_IMPLICIT)
        }
        ui.studioUrl.setOnFocusChangeListener { _, focused -> if (!focused) summarizeLink() }
        ui.studioUrl.doAfterTextChanged {
            ui.studioError.isVisible = false
            if (!it.isNullOrEmpty()) hideSuggestion(remember = true)
            renderInput()
        }

        ui.studioTypes.check(
            if (preferences.getBoolean(AUDIO_ONLY, false)) R.id.studio_audio else R.id.studio_video
        )
        ui.studioTypes.addOnButtonCheckedListener { _, button, checked ->
            if (checked) preferences.edit { putBoolean(AUDIO_ONLY, button == R.id.studio_audio) }
        }
        ui.studioInputAction.setOnClickListener {
            if (ui.studioUrl.text.isNotEmpty()) {
                setEditing(true)
                ui.studioUrl.text.clear()
                ui.studioUrl.requestFocus()
            } else {
                readClipboard()?.let(::applyClipboard) ?: showError(R.string.studio_empty_clip)
            }
        }
        ui.studioClipboardDismiss.setOnClickListener { hideSuggestion(remember = true) }
        ui.studioClipboardAction.setOnClickListener {
            clipboardSuggestion?.let {
                applyClipboard(it)
                submit(review = true)
            }
        }
        ui.studioFavorites.setOnClickListener {
            StudioFavoritesDialog(view.context, viewLifecycleOwner, routeInput(ui.studioUrl.text.toString())) { target ->
                setEditing(true)
                ui.studioUrl.setText(target)
                summarizeLink()
                submit(review = true)
            }.show()
        }
        ui.studioSubmit.setOnClickListener { submit(review = false) }
        ui.studioOptions.setOnClickListener { submit(review = true) }
        ui.studioSendToPc.setOnClickListener {
            val endpoint = DesktopLanPushClient.loadPairedEndpoint(view.context) ?: return@setOnClickListener
            val mediaUrl = DesktopLanPushLogic.extractMediaUrl(ui.studioUrl.text.toString()) ?: return@setOnClickListener
            ui.studioSendToPc.isEnabled = false
            ui.studioSendToPc.setText(R.string.studio_lan_push_sending)
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val status = DesktopLanPushClient.sendLink(endpoint, mediaUrl)
                    val msgRes = when (status) {
                        DesktopLanPushLogic.PushStatus.SENT -> R.string.studio_lan_push_sent
                        DesktopLanPushLogic.PushStatus.TOKEN_INVALID -> R.string.studio_lan_push_err_token
                        DesktopLanPushLogic.PushStatus.BAD_LINK -> R.string.studio_lan_push_err_link_invalid
                        DesktopLanPushLogic.PushStatus.SERVER_ERROR,
                        DesktopLanPushLogic.PushStatus.NETWORK_ERROR -> R.string.studio_lan_push_err_connect
                    }
                    if (isAdded) Snackbar.make(view, msgRes, Snackbar.LENGTH_LONG).show()
                } finally {
                    if (isAdded) {
                        ui.studioSendToPc.isEnabled = true
                        ui.studioSendToPc.setText(R.string.studio_lan_push_send_quick)
                    }
                }
            }
        }
        ui.studioUrl.setOnEditorActionListener { _, action, _ ->
            action == EditorInfo.IME_ACTION_GO && ui.studioSubmit.performClick()
        }
        renderInput()
        refreshHome = {
            renderInput()
            refreshClipboardSuggestion()
        }

        ui.studioCounts.setOnClickListener { (requireActivity() as MainActivity).openStudioDownloads(DownloadQueueMainFragment.Page.ACTIVE) }
        ui.studioHistory.setOnClickListener { (requireActivity() as MainActivity).openStudioDownloads(DownloadQueueMainFragment.Page.COMPLETED) }
        ui.studioShortcuts.addStudioRow(R.drawable.ic_link, getString(R.string.studio_yunx),
            getString(R.string.studio_yunx_description)) {
            openYunX("")
        }
        fun lanShortcutSubtitle(): String {
            val paired = DesktopLanPushClient.loadPairedEndpoint(view.context)
            return if (paired != null) {
                getString(R.string.studio_lan_push_paired, DesktopLanPushLogic.maskEndpoint(paired))
            } else {
                getString(R.string.studio_lan_push_desc)
            }
        }
        val lanShortcutRow = LayoutInflater.from(view.context)
            .inflate(R.layout.studio_home_row, ui.studioShortcuts, false)
        lanShortcutRow.findViewById<ImageView>(R.id.studio_row_icon).setImageResource(R.drawable.outline_arrow_forward_24)
        lanShortcutRow.findViewById<TextView>(R.id.studio_row_title).setText(R.string.studio_lan_push_title)
        val lanDetailView = lanShortcutRow.findViewById<TextView>(R.id.studio_row_detail)
        lanDetailView.text = lanShortcutSubtitle()
        lanShortcutRow.setOnClickListener {
            StudioLanPushDialog(view.context, viewLifecycleOwner, ui.studioUrl.text.toString()) {
                lanDetailView.text = lanShortcutSubtitle()
                renderInput()
            }.show()
        }
        ui.studioShortcuts.addView(lanShortcutRow)
        ui.studioShortcuts.addStudioRow(R.drawable.ic_search, getString(R.string.studio_advanced),
            getString(R.string.studio_search_advanced_detail)) {
            nav.navigate(R.id.searchResultsFragment)
        }
        val prevRefresh = refreshHome
        refreshHome = {
            prevRefresh?.invoke()
            lanDetailView.text = lanShortcutSubtitle()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(downloads.activeDownloadsCount, downloads.queuedDownloadsCount) { active, queued ->
                        getString(R.string.studio_counts, active, queued)
                    }.collect {
                        ui.studioCounts.text = it
                        ui.studioCounts.isVisible = true
                    }
                }
                launch {
                    history.recentDownloads.collect { items ->
                        ui.studioRecentEmpty.isVisible = items.isEmpty()
                        ui.studioRecentItems.removeAllViews()
                        for (item in items) {
                            val date = DateFormat.getDateFormat(view.context).format(Date(item.time * 1000L))
                            val detail = listOf(item.author.ifBlank { item.website }, date)
                                .filter(String::isNotBlank).joinToString(" · ")
                            val title = item.title.ifBlank {
                                item.downloadPath.firstOrNull()?.let { FileUtil.displayNameOf(view.context, it) }.orEmpty()
                            }.ifBlank { getString(R.string.studio_link_fallback) }
                            val icon = if (item.type == DownloadType.audio) R.drawable.baseline_audio_file_24
                                else R.drawable.baseline_video_file_24
                            ui.studioRecentItems.addStudioRow(icon, title, detail) {
                                viewLifecycleOwner.lifecycleScope.launch openRecent@{
                                    val file = item.downloadPath.singleOrNull()?.takeIf { FileUtil.checkExists(it) }
                                    if (nav.currentDestination?.id != R.id.homeFragment) return@openRecent
                                    if (file != null) FileUtil.openFileIntent(view.context, file)
                                    else (requireActivity() as MainActivity).openStudioDownloads(DownloadQueueMainFragment.Page.COMPLETED)
                                }
                            }
                        }
                    }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            entry.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch {
                    submission.state.collect { state ->
                        ui.studioFavorites.isEnabled = !state.busy
                        ui.studioSubmit.isEnabled = !state.busy
                        ui.studioOptions.isEnabled = !state.busy
                        state.failure?.let { failure ->
                            val xStatusId = if (XPhotoFallbackParser.isNoVideoInTweetError(failure.raw)) {
                                XPhotoFallbackParser.extractStatusId(failure.url)
                            } else null
                            if (xStatusId != null) {
                                viewLifecycleOwner.lifecycleScope.launch {
                                    val xPost = runCatching { XPhotoFallbackClient.fetch(xStatusId) }.getOrNull()
                                    if (xPost != null && xPost.photos.isNotEmpty() && isAdded) {
                                        StudioXPhotoFallbackDialog(requireActivity(), viewLifecycleOwner, xPost).show()
                                    } else if (isAdded) {
                                        val uiFailure = com.deniscerri.ytdl.util.DownloadFailureUi(
                                            failure.raw, com.deniscerri.ytdl.util.DownloadFailure.Source.YT_DLP
                                        )
                                        fun retry() = submission.enqueue(downloads, failure.url, failure.type)
                                        fun reparse() = (requireActivity() as MainActivity).openFailureReparse(failure.url, failure.type)
                                        uiFailure.showSubmission(view, ::retry, ::reparse)
                                    }
                                }
                            } else {
                                val uiFailure = com.deniscerri.ytdl.util.DownloadFailureUi(
                                    failure.raw, com.deniscerri.ytdl.util.DownloadFailure.Source.YT_DLP
                                )
                                fun retry() = submission.enqueue(downloads, failure.url, failure.type)
                                fun reparse() = (requireActivity() as MainActivity).openFailureReparse(failure.url, failure.type)
                                uiFailure.showSubmission(view, ::retry, ::reparse)
                            }
                        }
                        state.feedback?.let { Snackbar.make(view, it, Snackbar.LENGTH_LONG).show() }
                        if (state.failure != null || state.feedback != null) submission.state.value = StudioSubmission.State()
                    }
                }
                launch {
                    downloads.alreadyExistsUiState.collect { duplicates ->
                        if (duplicates.isNotEmpty() && nav.currentDestination?.id != R.id.multiResultListDialog) {
                            nav.navigate(R.id.downloadsAlreadyExistDialog, bundleOf("duplicates" to ArrayList(duplicates)))
                            downloads.alreadyExistsUiState.value = emptyList()
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        view?.post { refreshHome?.invoke() }
    }

    override fun onDestroyView() {
        refreshHome = null
        super.onDestroyView()
    }

    private fun ViewGroup.addStudioRow(icon: Int, title: String, detail: String, onClick: () -> Unit) {
        val row = LayoutInflater.from(context).inflate(R.layout.studio_home_row, this, false)
        row.findViewById<ImageView>(R.id.studio_row_icon).setImageResource(icon)
        row.findViewById<TextView>(R.id.studio_row_title).text = title
        row.findViewById<TextView>(R.id.studio_row_detail).text = detail
        row.setOnClickListener { onClick() }
        addView(row)
    }

    private fun LinkRouter.Reason.message() = when (this) {
        LinkRouter.Reason.MultipleLinks -> R.string.studio_invalid_multiple
        LinkRouter.Reason.UnsupportedScheme -> R.string.studio_invalid_scheme
        LinkRouter.Reason.Empty, LinkRouter.Reason.InvalidLink -> R.string.studio_invalid
    }

    private fun openYunX(text: String) {
        val launch = Intent(requireContext(), com.yunx.app.MainActivity::class.java)
        if (text.isNotBlank()) {
            launch.action = Intent.ACTION_SEND
            launch.type = "text/plain"
            launch.putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(launch)
    }

    private companion object {
        const val AUDIO_ONLY = "studio_audio_only"
    }
}

class StudioSubmission : ViewModel() {
    internal val clipboardReader = StudioClipboardReader()

    data class Failure(val raw: String, val url: String, val type: DownloadType)
    data class State(val busy: Boolean = false, val failure: Failure? = null, val feedback: Int? = null)
    val state = MutableStateFlow(State())

    fun enqueue(downloads: DownloadViewModel, url: String, type: DownloadType) {
        if (state.value.busy) return
        state.value = State(busy = true)
        viewModelScope.launch {
            state.value = try {
                val result = withContext(Dispatchers.IO) {
                    val item = downloads.createDownloadItemFromResult(null, url, type)
                    downloads.queueDownloads(listOf(item))
                }
                when {
                    result.duplicateDownloadIDs.isNotEmpty() -> State()
                    result.message.isNotBlank() -> State(failure = Failure(result.message, url, type))
                    else -> State(feedback = R.string.studio_queued)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State(failure = Failure(e.message ?: e.javaClass.simpleName, url, type))
            }
        }
    }
}
