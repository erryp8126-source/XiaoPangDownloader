package com.deniscerri.ytdl.ui.downloads

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.widget.SearchView
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.util.Extensions.createBadge
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.tabs.TabLayout
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_COMPLETED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_DOWNLOADING
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_FAILED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_PAUSED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_PENDING
import com.yunx.app.data.download.StudioDownloadContract as Contract
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DownloadQueueMainFragment : Fragment(R.layout.fragment_download_queue_main_screen) {
    enum class Page(val title: Int) {
        ACTIVE(R.string.running),
        QUEUED(R.string.studio_queued_tab),
        COMPLETED(R.string.studio_completed),
        SCHEDULED(R.string.scheduled),
        CANCELLED(R.string.cancelled),
        FAILED(R.string.errored),
        SAVED(R.string.saved),
        OVERVIEW(R.string.studio_queue_overview)
    }

    private val downloadViewModel by activityViewModels<DownloadViewModel>()
    private val downloadCardViewModel by activityViewModels<DownloadCardViewModel>()
    private lateinit var toolbar: MaterialToolbar
    private lateinit var tabs: TabLayout
    private lateinit var pager: ViewPager2
    private var page = Page.ACTIVE
    private var updatingTabs = false
    private lateinit var yunxClient: YunxTaskClient
    private lateinit var yunxList: RecyclerView
    private lateinit var yunxAdapter: YunxTaskAdapter
    private var yunxTasks: List<YunxTask>? = emptyList()
    private var taskObservation: Job? = null
    private var queueQuery = ""
    private val pendingActions = mutableSetOf<Long>()
    private val emptyYtdlpPages = mutableSetOf<Page>()
    private var hasYunxRows = false
    private var yunxCollapsedInCompact = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar = view.findViewById(R.id.downloads_toolbar)
        tabs = view.findViewById(R.id.download_tablayout)
        pager = view.findViewById(R.id.download_viewpager)
        if (resources.configuration.screenHeightDp < 480) {
            val density = resources.displayMetrics.density
            val compactToolbarPx = (40 * density).toInt()
            toolbar.minimumHeight = compactToolbarPx
            toolbar.updateLayoutParams { height = compactToolbarPx }
            tabs.updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
                height = (36 * density).toInt()
                bottomMargin = (2 * density).toInt()
            }
            val headerPadV = (2 * density).toInt()
            val yunxHeader = view.findViewById<View>(R.id.studio_yunx_tasks_header)
            yunxHeader.setPadding(yunxHeader.paddingLeft, headerPadV, yunxHeader.paddingRight, headerPadV)
            yunxHeader.setOnClickListener {
                yunxCollapsedInCompact = !yunxCollapsedInCompact
                renderYunxTasks()
            }
            val ytdlpHeader = view.findViewById<View>(R.id.studio_ytdlp_tasks_header)
            ytdlpHeader.setPadding(ytdlpHeader.paddingLeft, headerPadV, ytdlpHeader.paddingRight, headerPadV)
        }
        yunxClient = YunxTaskClient(requireContext())
        yunxAdapter = YunxTaskAdapter(::showYunxTaskActions)
        yunxList = view.findViewById<RecyclerView>(R.id.studio_yunx_tasks).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = yunxAdapter
        }
        yunxTasks = emptyList()
        queueQuery = ""
        pendingActions.clear()
        emptyYtdlpPages.clear()
        hasYunxRows = false
        view.findViewById<View>(R.id.studio_yunx_tasks_error).setOnClickListener { observeYunxTasks() }
        observeYunxTasks()
        pager.adapter = object : androidx.viewpager2.adapter.FragmentStateAdapter(this) {
            override fun getItemCount() = Page.entries.size
            override fun createFragment(position: Int) = when (Page.entries[position]) {
                Page.ACTIVE -> ActiveDownloadsFragment()
                Page.QUEUED -> QueuedDownloadsFragment()
                Page.COMPLETED -> HistoryFragment()
                Page.SCHEDULED -> ScheduledDownloadsFragment()
                Page.CANCELLED -> CancelledDownloadsFragment()
                Page.FAILED -> ErroredDownloadsFragment()
                Page.SAVED -> SavedDownloadsFragment()
                Page.OVERVIEW -> ActiveQueuedDownloadsFragment()
            }
        }
        pager.isUserInputEnabled = false
        pager.isSaveFromParentEnabled = false

        val primary = listOf(Page.ACTIVE, Page.QUEUED, Page.COMPLETED)
        primary.forEach { tabs.addTab(tabs.newTab().setText(it.title), false) }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (!updatingTabs) openPage(primary[tab.position])
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = onTabSelected(tab)
        })

        val menu = toolbar.menu
        val search = menu.findItem(R.id.studio_queue_search).actionView as SearchView
        search.queryHint = getString(R.string.search)
        search.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String) = false
            override fun onQueryTextChange(newText: String): Boolean {
                queueQuery = newText.trim()
                queuedList()?.setSearchQuery(newText)
                renderYunxTasks()
                return true
            }
        })
        toolbar.setOnMenuItemClickListener { item ->
            val target = when (item.itemId) {
                R.id.studio_scheduled_downloads -> Page.SCHEDULED
                R.id.studio_cancelled_downloads -> Page.CANCELLED
                R.id.studio_failed_downloads -> Page.FAILED
                R.id.studio_saved_downloads -> Page.SAVED
                R.id.studio_download_overview -> Page.OVERVIEW
                else -> null
            }
            if (target != null) {
                openPage(target)
                return@setOnMenuItemClickListener true
            }
            when (item.itemId) {
                R.id.studio_queue_reorder -> queuedList()?.toggleDragHandles()
                R.id.studio_pause_resume_all -> viewLifecycleOwner.lifecycleScope.launch {
                    if (downloadViewModel.pausedAllDownloads.value == DownloadViewModel.PausedAllDownloadsState.RESUME) {
                        downloadViewModel.resumeAllDownloads()
                    } else {
                        downloadViewModel.pauseAllDownloads()
                    }
                }
                R.id.clear_all -> UiUtil.showGenericDeleteAllDialog(requireContext()) { downloadViewModel.deleteAll() }
                R.id.clear_queue -> UiUtil.showGenericDeleteAllDialog(requireContext()) { downloadViewModel.cancelAllDownloads() }
                else -> return@setOnMenuItemClickListener false
            }
            true
        }

        downloadViewModel.pausedAllDownloads.observe(viewLifecycleOwner) { updatePageActions() }
        val restored = savedInstanceState?.getString(PAGE) ?: arguments?.getString(PAGE)
        val requested = Page.entries.firstOrNull { it.name == restored } ?: Page.ACTIVE
        val reconfigure = arguments?.getLong(RECONFIGURE) ?: 0L
        arguments?.remove(RECONFIGURE)
        openPage(requested, if (savedInstanceState == null) reconfigure else 0L)

        val navigator = findNavController().getBackStackEntry(R.id.downloadQueueMainFragment).savedStateHandle
        navigator.getLiveData<Bundle?>(REQUEST).observe(viewLifecycleOwner) { request ->
            if (request == null) return@observe
            navigator[REQUEST] = null
            val target = Page.entries.firstOrNull { it.name == request.getString(PAGE) } ?: Page.ACTIVE
            openPage(target, request.getLong(RECONFIGURE))
        }

        if (PreferenceManager.getDefaultSharedPreferences(requireContext()).getBoolean("show_count_downloads", false)) {
            viewLifecycleOwner.lifecycleScope.launch {
                downloadViewModel.activePausedDownloadsCount.collect { tabs.getTabAt(0)?.createBadge(it) }
            }
            viewLifecycleOwner.lifecycleScope.launch {
                combine(downloadViewModel.queuedDownloadsCount, downloadViewModel.scheduledDownloadsCount, Int::plus)
                    .collect { tabs.getTabAt(1)?.createBadge(it) }
            }
        }
    }

    private fun queuedList(): QueuedDownloadsFragment? =
        childFragmentManager.findFragmentByTag("f${Page.QUEUED.ordinal}") as? QueuedDownloadsFragment

    private fun updatePageActions() {
        val state = downloadViewModel.pausedAllDownloads.value
        toolbar.menu.findItem(R.id.studio_pause_resume_all).apply {
            isVisible = (page == Page.ACTIVE || page == Page.QUEUED) &&
                state != null && state != DownloadViewModel.PausedAllDownloadsState.HIDDEN
            isEnabled = state == DownloadViewModel.PausedAllDownloadsState.PAUSE ||
                state == DownloadViewModel.PausedAllDownloadsState.RESUME
            setTitle(if (state == DownloadViewModel.PausedAllDownloadsState.RESUME) R.string.resume_all else R.string.pause_all)
        }
        toolbar.menu.findItem(R.id.studio_queue_search).isVisible = page == Page.QUEUED
        toolbar.menu.findItem(R.id.studio_queue_reorder).isVisible = page == Page.QUEUED
    }

    private fun openPage(target: Page, reconfigure: Long = 0L) {
        if (view == null) return
        if (page == Page.QUEUED && target != page) toolbar.menu.findItem(R.id.studio_queue_search).collapseActionView()
        page = target
        val selected = when (target) {
            Page.ACTIVE -> 0
            Page.QUEUED, Page.SCHEDULED -> 1
            Page.COMPLETED -> 2
            else -> -1
        }
        val selectedTab = tabs.getTabAt(selected)
        val previousTab = tabs.getTabAt(tabs.selectedTabPosition)
        updatingTabs = true
        tabs.selectTab(selectedTab)
        updatingTabs = false
        if (selectedTab == null) {
            // TabLayout clears its selection on null but keeps the old tab view selected.
            previousTab?.view?.apply {
                isSelected = false
                isActivated = false
            }
        }
        tabs.tabSelectedIndicator.alpha = if (selectedTab == null) 0 else 255
        tabs.getChildAt(0).invalidate()
        toolbar.subtitle = if (target.ordinal > Page.COMPLETED.ordinal) getString(target.title) else null
        pager.setCurrentItem(target.ordinal, false)
        updatePageActions()
        renderYunxTasks()

        if (reconfigure == 0L) return
        NotificationUtil(requireContext()).cancelErroredNotification(reconfigure.toInt())
        viewLifecycleOwner.lifecycleScope.launch {
            val item = runCatching {
                withContext(Dispatchers.IO) { downloadViewModel.getItemByID(reconfigure) }
            }.getOrNull() ?: return@launch
            if (findNavController().currentDestination?.id != R.id.downloadQueueMainFragment) return@launch
            downloadCardViewModel.setResultItem(downloadViewModel.createResultItemFromDownload(item))
            downloadCardViewModel.setDownloadItem(item)
            findNavController().navigate(R.id.downloadBottomSheetDialog, bundleOf("type" to item.type))
        }
    }

    private fun observeYunxTasks() {
        taskObservation?.cancel()
        taskObservation = viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                yunxClient.observe().collect { tasks ->
                    yunxTasks = tasks
                    renderYunxTasks()
                }
            }
        }
    }

    private fun renderYunxTasks() {
        val root = view ?: return
        val visibleTasks = yunxTasks.orEmpty().filter { task ->
            task.page == page && (page != Page.QUEUED || task.name.contains(queueQuery, ignoreCase = true))
        }
        hasYunxRows = visibleTasks.isNotEmpty()
        val compactHeight = resources.configuration.screenHeightDp < 480
        val showYunxList = hasYunxRows && (!compactHeight || !yunxCollapsedInCompact)
        root.findViewById<View>(R.id.studio_yunx_tasks_header).isVisible = hasYunxRows
        root.findViewById<View>(R.id.studio_yunx_tasks_error).isVisible = yunxTasks == null
        yunxList.isVisible = showYunxList
        if (showYunxList) {
            val metrics = resources.displayMetrics
            val height = if (compactHeight) {
                (48 * metrics.density).toInt()
            } else {
                val rowHeight = (64 * metrics.density).toInt()
                minOf(visibleTasks.size.coerceAtMost(3) * rowHeight, (metrics.heightPixels / 4).coerceAtLeast(rowHeight))
            }
            if (yunxList.layoutParams.height != height) yunxList.updateLayoutParams { this.height = height }
        }
        yunxAdapter.submitList(visibleTasks)
        renderYtdlpSection()
    }

    internal fun updateYtdlpEmptyState(section: Page, emptyView: View, empty: Boolean) {
        if (empty) emptyYtdlpPages.add(section) else emptyYtdlpPages.remove(section)
        emptyView.isVisible = empty && (section != page || !hasYunxRows)
        if (section == page) renderYtdlpSection()
    }

    private fun renderYtdlpSection() {
        val root = view ?: return
        val empty = page in emptyYtdlpPages
        root.findViewById<View>(R.id.studio_ytdlp_tasks_header).isVisible = !hasYunxRows || !empty
        if (empty) childFragmentManager.findFragmentByTag("f${page.ordinal}")?.view
            ?.findViewById<View>(R.id.no_results)?.isVisible = !hasYunxRows
    }

    private fun showYunxTaskActions(anchor: View, task: YunxTask) {
        if (task.id in pendingActions) return
        if (task.status == STATUS_COMPLETED && task.hasFile) {
            viewLifecycleOwner.lifecycleScope.launch {
                val intent = yunxClient.open(task)
                if (intent == null || runCatching {
                        startActivity(Intent.createChooser(intent, getString(R.string.open_file)))
                    }.isFailure
                ) showYunxTaskMessage(R.string.studio_task_open_error)
            }
            return
        }
        val action = when (task.status) {
            STATUS_PENDING, STATUS_DOWNLOADING -> Contract.PAUSE to R.string.studio_task_pause
            STATUS_PAUSED -> Contract.RESUME to R.string.studio_task_resume
            STATUS_FAILED -> Contract.RESUME to R.string.retry
            else -> return
        }
        val failure = if (task.status == STATUS_FAILED && task.error.isNotBlank()) {
            com.deniscerri.ytdl.util.DownloadFailureUi(task.error, com.deniscerri.ytdl.util.DownloadFailure.Source.YUNX)
        } else null
        PopupMenu(anchor.context, anchor).apply {
            if (failure != null) {
                menu.add(R.string.studio_failure_details).setOnMenuItemClickListener {
                    failure.details(
                        anchor.context,
                        retry = { sendYunxTaskAction(task, Contract.RESUME) },
                        reparse = { startActivity(com.yunx.app.MainActivity.openResolve(anchor.context)) }
                    )
                    true
                }
            }
            if (failure?.allowRetry != false) {
                menu.add(action.second).setOnMenuItemClickListener {
                    sendYunxTaskAction(task, action.first)
                    true
                }
            }
            menu.add(R.string.studio_task_cancel).setOnMenuItemClickListener {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.studio_task_cancel)
                    .setMessage(R.string.studio_task_cancel_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.studio_task_cancel) { _, _ ->
                        sendYunxTaskAction(task, Contract.CANCEL)
                    }
                    .show()
                true
            }
            show()
        }
    }

    private fun sendYunxTaskAction(task: YunxTask, action: String) {
        if (!pendingActions.add(task.id)) return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                if (!yunxClient.change(task, action)) {
                    showYunxTaskMessage(R.string.studio_task_action_error)
                    observeYunxTasks()
                }
            } finally {
                pendingActions.remove(task.id)
            }
        }
    }

    private fun showYunxTaskMessage(resId: Int) {
        view?.let { Snackbar.make(it, resId, Snackbar.LENGTH_LONG).show() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PAGE, page.name)
    }

    override fun onDestroyView() {
        yunxList.adapter = null
        pager.adapter = null
        super.onDestroyView()
    }

    companion object {
        internal const val REQUEST = "studio_download_request"
        private const val PAGE = "studio_download_page"
        private const val RECONFIGURE = "reconfigure"

        internal fun arguments(page: Page, reconfigure: Long = 0L) =
            bundleOf(PAGE to page.name, RECONFIGURE to reconfigure)
    }
}
