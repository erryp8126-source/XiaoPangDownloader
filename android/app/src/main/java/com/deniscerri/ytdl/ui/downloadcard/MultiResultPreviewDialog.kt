package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.DialogInterface
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.util.DownloadFailure
import com.deniscerri.ytdl.util.DownloadFailureUi
import com.deniscerri.ytdl.util.Extensions.loadThumbnail
import com.deniscerri.ytdl.util.VideoPlayerUtil
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
internal class MultiResultPreviewDialog : DialogFragment() {

    private lateinit var sessionViewModel: MultiResultSessionViewModel
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var sharedPreferences: SharedPreferences

    private var initialRowKey: String = ""
    private var initializedPage = false

    private var pager: ViewPager2? = null
    private var counterView: TextView? = null
    private var selectCheck: MaterialCheckBox? = null
    private var loopToggleBtn: MaterialButton? = null
    private var optionsBtn: MaterialButton? = null
    private var downloadCurrentBtn: MaterialButton? = null
    private var downloadBatchBtn: MaterialButton? = null

    private var adapter: PreviewPageAdapter? = null
    private var currentRows: List<MultiResultRow> = emptyList()
    private var currentPageIndex: Int = 0
    private var loopEnabled: Boolean = false
    private var userOverrodeLoop: Boolean = false

    // Single shared ExoPlayer across all pages
    private var sharedPlayer: ExoPlayer? = null
    private var attachedHolder: PreviewPageAdapter.PageHolder? = null
    private var attachedRow: MultiResultRow? = null
    private var activeJob: Job? = null
    private var playGeneration: Long = 0L

    // Bounded in-memory adjacent (±1) track-selection preloader (zero network calls, no extra ExoPlayer)
    private val previewPreloader = MultiResultPreviewPreloader(PreviewTrackSessionCache.shared)
    private var preloadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.StudioTheme)
        sessionViewModel = ViewModelProvider(requireParentFragment())[MultiResultSessionViewModel::class.java]
        resultViewModel = ViewModelProvider(requireActivity())[ResultViewModel::class.java]
        downloadViewModel = ViewModelProvider(requireActivity())[DownloadViewModel::class.java]
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        initialRowKey = savedInstanceState?.getString(ARG_ROW_KEY)
            ?: arguments?.getString(ARG_ROW_KEY).orEmpty()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val activeKey = currentRows.getOrNull(currentPageIndex)?.rowKey ?: initialRowKey
        outState.putString(ARG_ROW_KEY, activeKey)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return super.onCreateDialog(savedInstanceState).apply {
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val themedContext = ContextThemeWrapper(requireContext(), R.style.StudioTheme)
        return LayoutInflater.from(themedContext).inflate(R.layout.dialog_multi_result_preview, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val themedContext = ContextThemeWrapper(requireContext(), R.style.StudioTheme)
        val strings = MultiResultCardLogic.CardStrings.from(themedContext)
        val hideThumb = sharedPreferences.getStringSet("hide_thumbnails", emptySet()).orEmpty().contains("home")

        pager = view.findViewById(R.id.multi_preview_pager)
        counterView = view.findViewById(R.id.multi_preview_counter)
        selectCheck = view.findViewById(R.id.multi_preview_select_check)
        loopToggleBtn = view.findViewById(R.id.multi_preview_loop_toggle)
        optionsBtn = view.findViewById(R.id.multi_preview_options_btn)
        downloadCurrentBtn = view.findViewById(R.id.multi_preview_download_current)
        downloadBatchBtn = view.findViewById(R.id.multi_preview_download_batch)

        view.findViewById<ImageButton>(R.id.multi_preview_close).setOnClickListener {
            stopActivePlayback()
            dismiss()
        }

        adapter = PreviewPageAdapter(
            themedContext = themedContext,
            hideThumb = hideThumb,
            onPlayRequested = { holder, row ->
                playPage(holder, row, forceRefresh = false)
            }
        )

        pager?.apply {
            this.adapter = this@MultiResultPreviewDialog.adapter
            offscreenPageLimit = 1
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    if (position != currentPageIndex) {
                        stopActivePlayback()
                        currentPageIndex = position
                        userOverrodeLoop = false
                        currentRows.getOrNull(position)?.let { row ->
                            loopEnabled = PreviewPlaybackLogic.isLoopingAnimation(row.item)
                        }
                    }
                    renderChrome(sessionViewModel.uiState.value, strings)
                    scheduleAdjacentPreload(position)
                }
            })
        }

        loopToggleBtn?.setOnClickListener {
            userOverrodeLoop = true
            loopEnabled = !loopEnabled
            applyLoopChrome()
        }

        optionsBtn?.setOnClickListener {
            val row = currentRows.getOrNull(currentPageIndex) ?: return@setOnClickListener
            stopActivePlayback()
            dismiss()
            (parentFragment as? MultiResultListDialog)?.openSingleOptions(row, forceReparse = false)
        }

        downloadCurrentBtn?.setOnClickListener {
            val row = currentRows.getOrNull(currentPageIndex) ?: return@setOnClickListener
            sessionViewModel.enqueueSingle(
                appContext = requireContext().applicationContext,
                downloadViewModel = downloadViewModel,
                sharedPreferences = sharedPreferences,
                rowKey = row.rowKey,
                slot = RowActionSlot.PRIMARY,
                defaultLabel = strings.defaultValueLabel
            )
        }

        downloadBatchBtn?.setOnClickListener {
            val state = sessionViewModel.uiState.value
            val validKeys = state.rows.map { it.rowKey }
            val selectedSnapshot = MultiResultCardLogic.pruneSelection(state.selectedKeys, validKeys)
            val isSelectedMode = state.selectedKeys.isNotEmpty()
            sessionViewModel.enqueueBatch(
                appContext = requireContext().applicationContext,
                downloadViewModel = downloadViewModel,
                sharedPreferences = sharedPreferences,
                selectedMode = isSelectedMode,
                selectedKeysSnapshot = selectedSnapshot,
                defaultLabel = strings.defaultValueLabel
            )
        }

        viewLifecycleOwner.lifecycleScope.launch {
            sessionViewModel.uiState.collectLatest { state ->
                if (!state.loaded || state.rows.isEmpty()) return@collectLatest
                val structureChanged = currentRows.map { it.rowKey } != state.rows.map { it.rowKey }
                currentRows = state.rows
                if (structureChanged) {
                    adapter?.submitRows(state.rows)
                }
                if (!initializedPage) {
                    val idx = state.rows.indexOfFirst { it.rowKey == initialRowKey }.takeIf { it >= 0 } ?: 0
                    currentPageIndex = idx
                    loopEnabled = PreviewPlaybackLogic.isLoopingAnimation(state.rows[idx].item)
                    pager?.setCurrentItem(idx, false)
                    initializedPage = true
                    scheduleAdjacentPreload(idx)
                } else if (structureChanged) {
                    scheduleAdjacentPreload(currentPageIndex)
                }
                renderChrome(state, strings)
            }
        }
    }

    private fun renderChrome(state: MultiResultSessionViewModel.UiState, strings: MultiResultCardLogic.CardStrings) {
        val total = state.rows.size
        if (total == 0) return
        val safeIdx = currentPageIndex.coerceIn(0, total - 1)
        val row = state.rows[safeIdx]
        val context = context ?: return

        counterView?.text = context.getString(R.string.studio_multi_preview_counter, safeIdx + 1, total)

        val isSelected = row.rowKey in state.selectedKeys
        selectCheck?.apply {
            setOnCheckedChangeListener(null)
            isChecked = isSelected
            setText(if (isSelected) R.string.studio_multi_preview_selected else R.string.studio_multi_preview_select)
            setOnCheckedChangeListener { _, _ ->
                sessionViewModel.toggleRowSelection(row.rowKey)
            }
        }

        applyLoopChrome()

        downloadCurrentBtn?.apply {
            text = if (row.primaryState == MultiResultCardLogic.ActionState.IDLE) {
                context.getString(R.string.studio_multi_preview_download_current)
            } else {
                MultiResultCardLogic.primaryButtonText(row.spec, row.primaryState, strings)
            }
            isEnabled = row.primaryState.isEnabled
        }

        val summary = MultiResultCardLogic.summarizeSelection(state.selectedKeys, state.rows.map { it.rowKey })
        downloadBatchBtn?.apply {
            if (summary.hasSelection) {
                text = context.getString(R.string.studio_multi_download_selected, summary.selectedCount)
                isEnabled = !state.batchBusy
            } else {
                setText(R.string.studio_multi_download_all)
                isEnabled = !state.batchBusy && state.rows.any { it.primaryState.isEnabled }
            }
        }
    }

    private fun applyLoopChrome() {
        val context = context ?: return
        sharedPlayer?.repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        loopToggleBtn?.setText(if (loopEnabled) R.string.studio_preview_loop_on else R.string.studio_preview_loop_off)
        loopToggleBtn?.setTextColor(
            context.getColor(if (loopEnabled) R.color.studio_result_accent else R.color.studio_result_muted)
        )
    }

    private fun scheduleAdjacentPreload(position: Int) {
        preloadJob?.cancel()
        preloadJob = null
        val rowsSnapshot = currentRows
        if (rowsSnapshot.size <= 1 || position !in rowsSnapshot.indices) return
        val itemsSnapshot = rowsSnapshot.map { it.item }
        val generation = previewPreloader.nextGeneration()
        preloadJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) {
            previewPreloader.preloadAdjacent(
                currentIndex = position,
                items = itemsSnapshot,
                generation = generation,
                isCancelled = { !coroutineContext[Job]!!.isActive },
            )
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun playPage(holder: PreviewPageAdapter.PageHolder, row: MultiResultRow, forceRefresh: Boolean) {
        stopActivePlayback()
        val generation = ++playGeneration
        attachedHolder = holder
        attachedRow = row

        val allItems = currentRows.map { it.item }
        val target = PreviewPlaybackLogic.resolveTarget(row.item, siblings = allItems)
        if (target is PreviewPlaybackLogic.PreviewTarget.Ambiguous) {
            showPageFailure(holder, row, target.reason, cacheKey = null, isAmbiguous = true)
            return
        }

        val cacheKey = target.cacheKey
        if (forceRefresh && cacheKey != null) {
            PreviewTrackSessionCache.shared.invalidate(cacheKey)
            previewPreloader.invalidate(cacheKey)
        }

        holder.playBtn.isVisible = false
        holder.failureContainer.isVisible = false
        holder.statusText.setText(R.string.studio_preview_status_resolving)
        holder.statusContainer.isVisible = true

        activeJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val resolved = PreviewPlaybackLogic.resolvePlaybackTracks(
                    item = row.item,
                    siblings = allItems,
                    forceRefresh = forceRefresh,
                    cache = PreviewTrackSessionCache.shared,
                    preloader = previewPreloader,
                    remoteFetcher = { resolvedTarget ->
                        withContext(Dispatchers.IO) {
                            when (resolvedTarget) {
                                is PreviewPlaybackLogic.PreviewTarget.DirectUrl ->
                                    resultViewModel.repository.getPreviewTracks(resolvedTarget.url, playlistIndex = null)
                                is PreviewPlaybackLogic.PreviewTarget.PlaylistItem ->
                                    resultViewModel.repository.getPreviewTracks(resolvedTarget.url, playlistIndex = resolvedTarget.playlistIndex)
                                is PreviewPlaybackLogic.PreviewTarget.Ambiguous ->
                                    throw IllegalStateException(resolvedTarget.reason)
                            }
                        }
                    }
                )
                val tracks = resolved.tracks
                val usedLocalTracks = resolved.usedLocalTracks

                if (generation != playGeneration) return@launch

                if (!userOverrodeLoop) {
                    loopEnabled = resolved.isLoopingAnimation
                }

                val context = holder.itemView.context
                val sources = tracks.map { track ->
                    val factory = DefaultHttpDataSource.Factory().setDefaultRequestProperties(track.headers)
                    val input = MediaItem.Builder().setUri(track.url)
                    if (track.protocol.startsWith("m3u8")) input.setMimeType(MimeTypes.APPLICATION_M3U8)
                    DefaultMediaSourceFactory(factory).createMediaSource(input.build())
                }
                val source = if (sources.size == 1) sources.first() else MergingMediaSource(*sources.toTypedArray())
                val playerInstance = VideoPlayerUtil.buildPlayer(context)
                if (generation != playGeneration) {
                    playerInstance.release()
                    return@launch
                }

                sharedPlayer = playerInstance
                holder.playerView.player = playerInstance
                // Prevent ViewPager2 from intercepting horizontal seek-bar drags
                holder.playerView.findViewById<View>(androidx.media3.ui.R.id.exo_progress)?.setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    false
                }

                applyLoopChrome()

                playerInstance.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (generation != playGeneration || sharedPlayer !== playerInstance) return
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                holder.statusText.setText(R.string.studio_preview_status_buffering)
                                holder.statusContainer.isVisible = true
                            }
                            Player.STATE_READY, Player.STATE_ENDED, Player.STATE_IDLE -> {
                                holder.statusContainer.isVisible = false
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (generation != playGeneration || sharedPlayer !== playerInstance) return
                        val failedUrls = tracks.map { it.url }
                        if (cacheKey != null) {
                            PreviewTrackSessionCache.shared.invalidate(cacheKey, failedUrls = failedUrls)
                            previewPreloader.invalidate(cacheKey)
                        } else {
                            PreviewTrackSessionCache.shared.invalidateHeaders(failedUrls)
                        }
                        if (usedLocalTracks) {
                            holder.playerView.post {
                                if (generation == playGeneration && sharedPlayer === playerInstance && isAdded && view != null) {
                                    playPage(holder, row, forceRefresh = true)
                                }
                            }
                            return
                        }
                        val detail = error.cause?.message ?: error.message ?: error.errorCodeName
                        showPageFailure(holder, row, detail, cacheKey = cacheKey, isAmbiguous = false)
                    }
                })

                holder.statusText.setText(R.string.studio_preview_status_buffering)
                holder.playerView.isVisible = true
                playerInstance.setMediaSource(source)
                playerInstance.prepare()
                playerInstance.play()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != playGeneration) return@launch
                if (cacheKey != null) PreviewTrackSessionCache.shared.invalidate(cacheKey)
                showPageFailure(holder, row, e.message ?: e.javaClass.simpleName, cacheKey = cacheKey, isAmbiguous = false)
            }
        }
    }

    private fun showPageFailure(
        holder: PreviewPageAdapter.PageHolder,
        row: MultiResultRow,
        rawError: String,
        cacheKey: String?,
        isAmbiguous: Boolean,
    ) {
        stopActivePlayback()
        val context = holder.itemView.context
        val proxyConfigured = sharedPreferences.getString("proxy", "").orEmpty().trim().isNotEmpty()
        val failureUi = DownloadFailureUi(rawError, DownloadFailure.Source.YT_DLP, proxyConfigured = proxyConfigured)

        holder.playBtn.setText(R.string.studio_preview_retry)
        holder.playBtn.setOnClickListener {
            if (cacheKey != null) PreviewTrackSessionCache.shared.invalidate(cacheKey)
            playPage(holder, row, forceRefresh = true)
        }

        holder.failureText.text = if (isAmbiguous) {
            context.getString(R.string.studio_preview_ambiguous_target)
        } else {
            failureUi.summary(context)
        }

        val retryAction: () -> Unit = {
            if (cacheKey != null) PreviewTrackSessionCache.shared.invalidate(cacheKey)
            playPage(holder, row, forceRefresh = true)
        }
        val reparseAction: () -> Unit = {
            if (cacheKey != null) PreviewTrackSessionCache.shared.invalidate(cacheKey)
            stopActivePlayback()
            dismiss()
            (parentFragment as? MultiResultListDialog)?.openSingleOptions(row, forceReparse = true)
        }

        val available = failureUi.actions.filter { action ->
            proxyConfigured || (action != DownloadFailure.Action.PROXY_SETTINGS && action != DownloadFailure.Action.CHECK_PROXY)
        }

        val primaryAction = available.firstOrNull()
        if (primaryAction != null && primaryAction != DownloadFailure.Action.RETRY) {
            holder.failurePrimaryBtn.setText(failureUi.label(primaryAction))
            holder.failurePrimaryBtn.setOnClickListener {
                failureUi.perform(context, primaryAction, retry = retryAction, reparse = reparseAction)
            }
            holder.failureSecondaryBtn.isVisible = true
            holder.failureSecondaryBtn.setText(R.string.studio_preview_retry)
            holder.failureSecondaryBtn.setOnClickListener { retryAction() }
        } else {
            holder.failurePrimaryBtn.setText(R.string.studio_preview_retry)
            holder.failurePrimaryBtn.setOnClickListener { retryAction() }
            val secondaryAction = available.firstOrNull { it != DownloadFailure.Action.RETRY }
                ?: DownloadFailure.Action.REPARSE
            holder.failureSecondaryBtn.isVisible = true
            holder.failureSecondaryBtn.setText(failureUi.label(secondaryAction))
            holder.failureSecondaryBtn.setOnClickListener {
                failureUi.perform(context, secondaryAction, retry = retryAction, reparse = reparseAction)
            }
        }

        holder.failureDetailsBtn.isVisible = failureUi.sanitizedRaw.isNotBlank()
        holder.failureDetailsBtn.setOnClickListener {
            failureUi.details(context, retry = retryAction, reparse = reparseAction)
        }
        holder.failureContainer.isVisible = true
    }

    private fun stopActivePlayback() {
        playGeneration++
        activeJob?.cancel()
        activeJob = null
        val prevPlayer = sharedPlayer
        sharedPlayer = null
        val prevRow = attachedRow
        attachedRow = null
        attachedHolder?.let { holder ->
            holder.playerView.player = null
            holder.playerView.isVisible = false
            holder.statusContainer.isVisible = false
            holder.failureContainer.isVisible = false
            holder.playBtn.isVisible = true
            holder.playBtn.setText(R.string.studio_play_preview)
            if (prevRow != null) {
                holder.playBtn.setOnClickListener { playPage(holder, prevRow, forceRefresh = false) }
            }
        }
        attachedHolder = null
        prevPlayer?.release()
    }

    private fun cancelPreloading(clearPrepared: Boolean) {
        preloadJob?.cancel()
        preloadJob = null
        if (clearPrepared) {
            previewPreloader.clear()
        } else {
            previewPreloader.nextGeneration()
        }
    }

    override fun onStop() {
        cancelPreloading(clearPrepared = false)
        stopActivePlayback()
        super.onStop()
    }

    override fun onDismiss(dialog: DialogInterface) {
        cancelPreloading(clearPrepared = true)
        stopActivePlayback()
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        cancelPreloading(clearPrepared = true)
        stopActivePlayback()
        pager = null
        counterView = null
        selectCheck = null
        loopToggleBtn = null
        optionsBtn = null
        downloadCurrentBtn = null
        downloadBatchBtn = null
        adapter = null
        super.onDestroyView()
    }

    private class PreviewPageAdapter(
        private val themedContext: android.content.Context,
        private val hideThumb: Boolean,
        private val onPlayRequested: (PageHolder, MultiResultRow) -> Unit,
    ) : RecyclerView.Adapter<PreviewPageAdapter.PageHolder>() {

        private var rows: List<MultiResultRow> = emptyList()

        fun submitRows(newRows: List<MultiResultRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        class PageHolder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.preview_page_title)
            val meta: TextView = view.findViewById(R.id.preview_page_meta)
            val cover: ImageView = view.findViewById(R.id.preview_page_cover)
            val playerView: PlayerView = view.findViewById(R.id.preview_page_player)
            val playBtn: MaterialButton = view.findViewById(R.id.preview_page_play)
            val statusContainer: View = view.findViewById(R.id.preview_page_status_container)
            val statusText: TextView = view.findViewById(R.id.preview_page_status_text)
            val failureContainer: View = view.findViewById(R.id.preview_page_failure_container)
            val failureText: TextView = view.findViewById(R.id.preview_page_failure_text)
            val failurePrimaryBtn: MaterialButton = view.findViewById(R.id.preview_page_failure_primary)
            val failureSecondaryBtn: MaterialButton = view.findViewById(R.id.preview_page_failure_secondary)
            val failureDetailsBtn: MaterialButton = view.findViewById(R.id.preview_page_failure_details)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val v = LayoutInflater.from(themedContext).inflate(R.layout.item_multi_result_preview_page, parent, false)
            return PageHolder(v)
        }

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val row = rows[position]
            holder.title.text = row.displayTitle
            val dur = row.item.duration.trim().takeUnless { it in setOf("", "-1", "0:00", "0", "NA") }
            val container = row.spec.resolvedContainer
            holder.meta.text = listOfNotNull(dur, container).joinToString(" · ")
            holder.meta.isVisible = holder.meta.text.isNotEmpty()
            holder.cover.loadThumbnail(hideThumb, row.item.thumb)
            holder.playerView.player = null
            holder.playerView.isVisible = false
            holder.statusContainer.isVisible = false
            holder.failureContainer.isVisible = false
            holder.playBtn.isVisible = true
            holder.playBtn.setText(R.string.studio_play_preview)
            holder.playBtn.setOnClickListener { onPlayRequested(holder, row) }
        }
    }

    companion object {
        const val TAG = "MultiResultPreviewDialog"
        private const val ARG_ROW_KEY = "row_key"

        fun newInstance(rowKey: String): MultiResultPreviewDialog =
            MultiResultPreviewDialog().apply {
                arguments = bundleOf(ARG_ROW_KEY to rowKey)
            }
    }
}
