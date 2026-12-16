package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.repository.HistoryRepository
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.ActionEvent
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.ActionState
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.CardSpec
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.CardStrings
import com.deniscerri.ytdl.util.Extensions.loadThumbnail
import com.deniscerri.ytdl.util.FileUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.elevation.SurfaceColors
import com.google.android.material.snackbar.Snackbar
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MultiResultListDialog : BottomSheetDialogFragment() {

    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var downloadCardViewModel: DownloadCardViewModel
    private lateinit var sessionViewModel: MultiResultSessionViewModel
    private lateinit var sharedPreferences: SharedPreferences

    private var resultItemIDs: List<Long> = emptyList()
    private var requestedType: DownloadType = DownloadType.video

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloadViewModel = ViewModelProvider(requireActivity())[DownloadViewModel::class.java]
        downloadCardViewModel = ViewModelProvider(requireActivity())[DownloadCardViewModel::class.java]
        sessionViewModel = ViewModelProvider(this)[MultiResultSessionViewModel::class.java]
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())

        val ids = arguments?.getLongArray("resultIDs")
        if (ids == null || ids.isEmpty()) {
            dismiss()
            return
        }
        resultItemIDs = ids.toList()
        @Suppress("DEPRECATION")
        requestedType = (arguments?.getSerializable("type") as? DownloadType) ?: DownloadType.video
    }

    @SuppressLint("RestrictedApi")
    override fun setupDialog(dialog: Dialog, style: Int) {
        super.setupDialog(dialog, style)
        if (resultItemIDs.isEmpty()) return

        val themedContext = ContextThemeWrapper(requireContext(), R.style.StudioTheme)
        val sheetView = LayoutInflater.from(themedContext).inflate(R.layout.fragment_multi_result_list, null)
        dialog.setContentView(sheetView)
        dialog.window?.navigationBarColor = SurfaceColors.SURFACE_1.getColor(requireActivity())

        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?: (sheetView.parent as View)
            bottomSheet.setBackgroundColor(Color.TRANSPARENT)
            val cornerPx = resources.getDimension(R.dimen.studio_token_corner_sheet)
            sheetView.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(themedContext.getColor(R.color.studio_result_background))
                cornerRadii = floatArrayOf(cornerPx, cornerPx, cornerPx, cornerPx, 0f, 0f, 0f, 0f)
            }
            sheetView.clipToOutline = true

            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val maxRatio = if (isLandscape) 0.92f else 0.86f
            val maxSheetHeight = (resources.displayMetrics.heightPixels * maxRatio).toInt()
            sheetView.findViewById<ConstraintLayout>(R.id.multi_result_sheet_root)?.maxHeight = maxSheetHeight

            BottomSheetBehavior.from(bottomSheet).apply {
                maxHeight = maxSheetHeight
                peekHeight = maxSheetHeight
                skipCollapsed = true
                state = BottomSheetBehavior.STATE_EXPANDED
            }
        }

        val postTitleView = sheetView.findViewById<TextView>(R.id.multi_post_title)
        val itemCountView = sheetView.findViewById<TextView>(R.id.multi_item_count)
        val downloadAllBtn = sheetView.findViewById<MaterialButton>(R.id.multi_download_all)
        val overflowBtn = sheetView.findViewById<ImageButton>(R.id.multi_overflow_menu)
        val recycler = sheetView.findViewById<RecyclerView>(R.id.multi_result_recycler)

        val baseBottomPad = recycler.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(sheetView) { _, insets ->
            val sysBottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            recycler.setPadding(recycler.paddingLeft, recycler.paddingTop, recycler.paddingRight, baseBottomPad + sysBottom)
            insets
        }

        val strings = CardStrings.from(themedContext)
        val hideThumb = sharedPreferences.getStringSet("hide_thumbnails", emptySet()).orEmpty().contains("home")

        val cardAdapter = MultiResultCardAdapter(
            themedContext = themedContext,
            strings = strings,
            hideThumb = hideThumb,
            onPrimaryClick = { row ->
                sessionViewModel.enqueueSingle(
                    appContext = requireContext().applicationContext,
                    downloadViewModel = downloadViewModel,
                    sharedPreferences = sharedPreferences,
                    itemId = row.item.id,
                    forAudioSecondary = false,
                    defaultLabel = strings.defaultValueLabel
                )
            },
            onAudioClick = { row ->
                sessionViewModel.enqueueSingle(
                    appContext = requireContext().applicationContext,
                    downloadViewModel = downloadViewModel,
                    sharedPreferences = sharedPreferences,
                    itemId = row.item.id,
                    forAudioSecondary = true,
                    defaultLabel = strings.defaultValueLabel
                )
            },
            onExpandOptions = { row ->
                if (findNavController().currentDestination?.id == R.id.multiResultListDialog) {
                    downloadCardViewModel.setResultItem(row.item)
                    downloadCardViewModel.setDownloadItem(null)
                    findNavController().navigate(
                        R.id.action_multiResultListDialog_to_downloadBottomSheetDialog,
                        bundleOf(
                            "result" to row.item,
                            "type" to row.spec.primaryType,
                            "disableUpdateData" to row.item.formats.isNotEmpty()
                        )
                    )
                }
            }
        )

        recycler.layoutManager = if (resources.configuration.screenWidthDp >= 600) {
            GridLayoutManager(themedContext, 2)
        } else {
            LinearLayoutManager(themedContext)
        }
        recycler.itemAnimator = null
        recycler.adapter = cardAdapter

        overflowBtn.setOnClickListener { anchor ->
            PopupMenu(themedContext, anchor).apply {
                menu.add(R.string.studio_multi_select_range).setOnMenuItemClickListener {
                    if (findNavController().currentDestination?.id == R.id.multiResultListDialog) {
                        findNavController().navigate(
                            R.id.action_multiResultListDialog_to_selectPlaylistItemsDialog,
                            bundleOf("resultIDs" to resultItemIDs.toLongArray())
                        )
                    }
                    true
                }
                show()
            }
        }

        downloadAllBtn.setOnClickListener {
            sessionViewModel.enqueueAll(
                appContext = requireContext().applicationContext,
                downloadViewModel = downloadViewModel,
                sharedPreferences = sharedPreferences,
                defaultLabel = strings.defaultValueLabel
            )
        }

        sessionViewModel.ensureLoaded(
            appContext = requireContext().applicationContext,
            downloadViewModel = downloadViewModel,
            sharedPreferences = sharedPreferences,
            ids = resultItemIDs,
            requestedType = requestedType,
            strings = strings
        )

        lifecycleScope.launch {
            sessionViewModel.uiState.collectLatest { state ->
                if (!state.loaded) return@collectLatest
                val postTitle = state.postTitle
                if (postTitle != null) {
                    postTitleView.isVisible = true
                    postTitleView.text = postTitle
                    itemCountView.text = themedContext.getString(R.string.studio_multi_count, state.rows.size)
                    itemCountView.setTextColor(themedContext.getColor(R.color.studio_result_muted))
                    itemCountView.textSize = 12f
                    itemCountView.paint.isFakeBoldText = false
                } else {
                    postTitleView.isVisible = false
                    itemCountView.text = themedContext.getString(R.string.studio_multi_count, state.rows.size)
                    itemCountView.setTextColor(themedContext.getColor(R.color.studio_result_ink))
                    itemCountView.textSize = 17f
                    itemCountView.paint.isFakeBoldText = true
                }

                val anyActionable = state.rows.any { it.primaryState.isEnabled }
                downloadAllBtn.isEnabled = !state.batchBusy && anyActionable
                cardAdapter.submitList(state.rows)
            }
        }

        lifecycleScope.launch {
            sessionViewModel.batchEvents.collect { summary ->
                val msg = when {
                    summary.failed > 0 -> themedContext.getString(
                        R.string.studio_multi_all_partial_failed,
                        summary.queued,
                        summary.skipped,
                        summary.failed
                    )
                    summary.queued > 0 && summary.skipped > 0 -> themedContext.getString(
                        R.string.studio_multi_all_queued_skipped,
                        summary.queued,
                        summary.skipped
                    )
                    summary.queued > 0 -> themedContext.getString(
                        R.string.studio_multi_all_queued,
                        summary.queued
                    )
                    else -> themedContext.getString(
                        R.string.studio_multi_all_skipped,
                        summary.skipped
                    )
                }
                Snackbar.make(sheetView, msg, Snackbar.LENGTH_LONG).show()
            }
        }

        // Refresh duplicate states whenever DownloadBottomSheetDialog closes back to this dialog
        lifecycleScope.launch {
            findNavController().currentBackStackEntryFlow.collectLatest { entry ->
                if (entry.destination.id == R.id.multiResultListDialog && sessionViewModel.uiState.value.loaded) {
                    sessionViewModel.refreshExistingStates(
                        appContext = requireContext().applicationContext,
                        downloadViewModel = downloadViewModel,
                        sharedPreferences = sharedPreferences
                    )
                }
            }
        }
    }
}

internal data class MultiResultRow(
    val index: Int,
    val item: ResultItem,
    val displayTitle: String,
    val spec: CardSpec,
    val primaryState: ActionState,
    val audioState: ActionState,
)

internal data class BatchSummary(
    val queued: Int,
    val skipped: Int,
    val failed: Int,
)

internal class MultiResultSessionViewModel : ViewModel() {

    data class UiState(
        val loaded: Boolean = false,
        val postTitle: String? = null,
        val rows: List<MultiResultRow> = emptyList(),
        val batchBusy: Boolean = false,
    )

    val uiState = MutableStateFlow(UiState())
    val batchEvents = MutableSharedFlow<BatchSummary>(extraBufferCapacity = 1)

    private var loadedIds: List<Long>? = null

    fun ensureLoaded(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        ids: List<Long>,
        requestedType: DownloadType,
        strings: CardStrings,
    ) {
        if (loadedIds == ids && uiState.value.loaded) return
        loadedIds = ids
        viewModelScope.launch {
            val built = withContext(Dispatchers.IO) {
                val db = DBManager.getInstance(appContext)
                val byId = db.resultDao.getAllByIDs(ids).associateBy { it.id }
                val ordered = ids.mapNotNull { byId[it] }
                val existing = loadExistingSnapshot(appContext, downloadViewModel, sharedPreferences, ordered)
                val videoPref = sharedPreferences.getString("video_format", "").orEmpty()
                val audioPref = sharedPreferences.getString("audio_format", "").orEmpty()
                val compat = sharedPreferences.getBoolean("compatible_video", false)

                val rows = ordered.mapIndexed { idx, item ->
                    val oneBased = item.playlistIndex ?: (idx + 1)
                    val videoFormats = item.formats.filter { StudioFormatCurator.isVideo(it) }
                    val isAudioOnlySource = item.formats.isNotEmpty() && videoFormats.isEmpty()
                    val targetType = if (requestedType == DownloadType.audio || isAudioOnlySource) {
                        DownloadType.audio
                    } else {
                        DownloadType.video
                    }
                    val previewItem = downloadViewModel.createDownloadItemFromResult(
                        result = item,
                        givenType = targetType
                    )
                    val chosenAudios = item.formats.filter {
                        previewItem.videoPreferences.audioFormatIDs.contains(it.format_id)
                    }
                    val spec = MultiResultCardLogic.buildCardSpec(
                        formats = item.formats,
                        requestedType = requestedType,
                        url = item.url,
                        chosenFormat = previewItem.format,
                        chosenAudioFormats = chosenAudios,
                        videoContainerPref = videoPref,
                        audioContainerPref = audioPref,
                        compatibilityMode = compat,
                        strings = strings,
                    )
                    MultiResultRow(
                        index = oneBased,
                        item = item,
                        displayTitle = MultiResultCardLogic.resolveItemDisplayTitle(item, oneBased, strings.itemFallback),
                        spec = spec,
                        primaryState = existing.stateFor(item, spec.primaryType),
                        audioState = existing.stateFor(item, DownloadType.audio),
                    )
                }
                MultiResultCardLogic.extractPostTitle(ordered) to rows
            }
            uiState.value = UiState(
                loaded = true,
                postTitle = built.first,
                rows = built.second,
                batchBusy = false,
            )
        }
    }

    fun refreshExistingStates(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
    ) {
        viewModelScope.launch {
            val currentRows = uiState.value.rows
            if (currentRows.isEmpty()) return@launch
            val snapshot = withContext(Dispatchers.IO) {
                loadExistingSnapshot(appContext, downloadViewModel, sharedPreferences, currentRows.map { it.item })
            }
            uiState.update { state ->
                state.copy(
                    rows = state.rows.map { row ->
                        val refreshedPrimary = snapshot.stateFor(row.item, row.spec.primaryType)
                        val refreshedAudio = snapshot.stateFor(row.item, DownloadType.audio)
                        row.copy(
                            primaryState = if (row.primaryState == ActionState.IDLE && refreshedPrimary != ActionState.IDLE) {
                                refreshedPrimary
                            } else {
                                row.primaryState
                            },
                            audioState = if (row.audioState == ActionState.IDLE && refreshedAudio != ActionState.IDLE) {
                                refreshedAudio
                            } else {
                                row.audioState
                            }
                        )
                    }
                )
            }
        }
    }

    fun enqueueSingle(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        itemId: Long,
        forAudioSecondary: Boolean,
        defaultLabel: String,
    ) {
        val row = uiState.value.rows.firstOrNull { it.item.id == itemId } ?: return
        val currentState = if (forAudioSecondary) row.audioState else row.primaryState
        if (!currentState.isEnabled) return

        updateRowState(itemId, forAudioSecondary, MultiResultCardLogic.transition(currentState, ActionEvent.Click))

        viewModelScope.launch {
            val event = withContext(Dispatchers.IO) {
                enqueueOneInternal(
                    appContext = appContext,
                    downloadViewModel = downloadViewModel,
                    sharedPreferences = sharedPreferences,
                    item = row.item,
                    targetType = if (forAudioSecondary) DownloadType.audio else row.spec.primaryType,
                    defaultLabel = defaultLabel
                )
            }
            updateRowState(
                itemId = itemId,
                forAudioSecondary = forAudioSecondary,
                next = MultiResultCardLogic.transition(ActionState.QUEUING, event)
            )
        }
    }

    fun enqueueAll(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        defaultLabel: String,
    ) {
        if (uiState.value.batchBusy) return
        uiState.update { it.copy(batchBusy = true) }

        viewModelScope.launch {
            var queued = 0
            var skipped = 0
            var failed = 0

            val snapshot = withContext(Dispatchers.IO) {
                loadExistingSnapshot(
                    appContext,
                    downloadViewModel,
                    sharedPreferences,
                    uiState.value.rows.map { it.item }
                )
            }

            val rowsSnapshot = uiState.value.rows
            for (row in rowsSnapshot) {
                val latestRow = uiState.value.rows.firstOrNull { it.item.id == row.item.id } ?: continue
                val preCheck = snapshot.stateFor(latestRow.item, latestRow.spec.primaryType)
                if (latestRow.primaryState.isTerminalQueuedOrDone) {
                    skipped++
                    continue
                }
                if (preCheck.isTerminalQueuedOrDone) {
                    updateRowState(latestRow.item.id, false, preCheck)
                    skipped++
                    continue
                }

                updateRowState(
                    latestRow.item.id,
                    false,
                    MultiResultCardLogic.transition(latestRow.primaryState, ActionEvent.Click)
                )
                val event = withContext(Dispatchers.IO) {
                    enqueueOneInternal(
                        appContext = appContext,
                        downloadViewModel = downloadViewModel,
                        sharedPreferences = sharedPreferences,
                        item = latestRow.item,
                        targetType = latestRow.spec.primaryType,
                        defaultLabel = defaultLabel
                    )
                }
                val finalState = MultiResultCardLogic.transition(ActionState.QUEUING, event)
                updateRowState(latestRow.item.id, false, finalState)
                when (event) {
                    ActionEvent.EnqueueSucceeded -> queued++
                    is ActionEvent.DuplicateDetected -> skipped++
                    ActionEvent.EnqueueFailed -> failed++
                    ActionEvent.Click -> Unit
                }
            }

            uiState.update { it.copy(batchBusy = false) }
            batchEvents.tryEmit(BatchSummary(queued = queued, skipped = skipped, failed = failed))
        }
    }

    private suspend fun enqueueOneInternal(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        item: ResultItem,
        targetType: DownloadType,
        defaultLabel: String,
    ): ActionEvent {
        return try {
            val snapshot = loadExistingSnapshot(appContext, downloadViewModel, sharedPreferences, listOf(item))
            val existingState = snapshot.stateFor(item, targetType)
            if (existingState == ActionState.ALREADY_QUEUED) {
                return ActionEvent.DuplicateDetected(alreadyDownloaded = false)
            }
            if (existingState == ActionState.ALREADY_DOWNLOADED) {
                return ActionEvent.DuplicateDetected(alreadyDownloaded = true)
            }

            val downloadItem: DownloadItem = downloadViewModel.createDownloadItemFromResult(
                result = item,
                givenType = targetType
            )
            if (targetType == DownloadType.video && downloadItem.container.equals("gif", ignoreCase = true)) {
                DownloadVideoFragment.applyVideoContainerSelection(
                    downloadItem = downloadItem,
                    selectedContainer = "gif",
                    defaultLabel = defaultLabel
                )
            }

            val res = downloadViewModel.queueDownloads(listOf(downloadItem), ignoreDuplicates = false)
            if (res.duplicateDownloadIDs.isNotEmpty()) {
                val downloaded = res.duplicateDownloadIDs.any { it.historyItemID != null } ||
                    snapshot.isInArchive(item)
                downloadViewModel.alreadyExistsUiState.value = emptyList()
                downloadViewModel.deleteWithDuplicateStatus()
                ActionEvent.DuplicateDetected(alreadyDownloaded = downloaded)
            } else {
                ActionEvent.EnqueueSucceeded
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ActionEvent.EnqueueFailed
        }
    }

    private fun updateRowState(itemId: Long, forAudioSecondary: Boolean, next: ActionState) {
        uiState.update { state ->
            state.copy(
                rows = state.rows.map { row ->
                    if (row.item.id != itemId) row
                    else if (forAudioSecondary) row.copy(audioState = next)
                    else row.copy(primaryState = next)
                }
            )
        }
    }

    private class ExistingSnapshot(
        private val activeAndQueued: List<DownloadItem>,
        private val historyItems: List<com.deniscerri.ytdl.database.models.HistoryItem>,
        private val archiveTokens: List<String>,
    ) {
        fun isInArchive(item: ResultItem): Boolean {
            val formatUrls = buildList {
                item.formats.forEach { add(it.url) }
                if (item.urls.isNotBlank()) addAll(item.urls.lineSequence().toList())
            }
            return com.deniscerri.ytdl.util.MediaDuplicateIdentity.matchesArchive(
                url = item.url,
                thumb = item.thumb,
                formatUrls = formatUrls,
                playlistIndex = item.playlistIndex,
                archiveTokens = archiveTokens
            )
        }

        fun stateFor(item: ResultItem, type: DownloadType): ActionState {
            val inQueue = activeAndQueued.any { active ->
                com.deniscerri.ytdl.util.MediaDuplicateIdentity.matchesResultAndDownload(item, type, active)
            }
            val inHistoryOrArchive = historyItems.any { h ->
                com.deniscerri.ytdl.util.MediaDuplicateIdentity.matchesResultAndHistory(item, type, h)
            } || isInArchive(item)
            return MultiResultCardLogic.initialState(inQueue = inQueue, inHistoryOrArchive = inHistoryOrArchive)
        }
    }

    private fun loadExistingSnapshot(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        items: List<ResultItem>,
    ): ExistingSnapshot {
        val db = DBManager.getInstance(appContext)
        val historyRepository = HistoryRepository(db.historyDao)
        val activeAndQueued = downloadViewModel.repository.getActiveAndQueuedDownloadsList()

        val historyItems = items.flatMap { com.deniscerri.ytdl.util.MediaDuplicateIdentity.equivalentHistoryQueryUrls(it.url) }
            .filter { it.isNotBlank() }
            .distinct()
            .flatMap { queryUrl ->
                historyRepository.getAllByURL(queryUrl).filter { h ->
                    h.downloadPath.any { path -> FileUtil.exists(path) }
                }
            }
            .distinctBy { it.id }

        val checkDuplicate = sharedPreferences.getString("prevent_duplicate_downloads", "url_type").orEmpty()
        val archiveTokens = if (checkDuplicate == "download_archive") {
            runCatching {
                File(FileUtil.getDownloadArchivePath(appContext)).useLines { lines ->
                    lines.mapNotNull { line -> line.trim().split(Regex("\\s+")).getOrNull(1) }.toList()
                }
            }.getOrElse { emptyList() }
        } else {
            emptyList()
        }

        return ExistingSnapshot(
            activeAndQueued = activeAndQueued,
            historyItems = historyItems,
            archiveTokens = archiveTokens
        )
    }
}

private class MultiResultCardAdapter(
    private val themedContext: android.content.Context,
    private val strings: CardStrings,
    private val hideThumb: Boolean,
    private val onPrimaryClick: (MultiResultRow) -> Unit,
    private val onAudioClick: (MultiResultRow) -> Unit,
    private val onExpandOptions: (MultiResultRow) -> Unit,
) : ListAdapter<MultiResultRow, MultiResultCardAdapter.Holder>(DIFF) {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.multi_card_thumb)
        val duration: TextView = view.findViewById(R.id.multi_card_duration)
        val title: TextView = view.findViewById(R.id.multi_card_title)
        val audioBtn: MaterialButton = view.findViewById(R.id.multi_card_audio_btn)
        val primaryBtn: MaterialButton = view.findViewById(R.id.multi_card_primary_btn)
        val optionsBtn: MaterialButton = view.findViewById(R.id.multi_card_options_btn)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(themedContext).inflate(R.layout.studio_multi_result_card, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position)
        holder.thumb.loadThumbnail(hideThumb, row.item.thumb)

        val dur = row.item.duration.trim()
        val hasDuration = dur.isNotEmpty() && dur != "-1" && dur != "0:00" && dur != "0"
        holder.duration.isVisible = hasDuration
        if (hasDuration) holder.duration.text = dur

        holder.title.text = row.displayTitle

        holder.primaryBtn.text = MultiResultCardLogic.primaryButtonText(row.spec, row.primaryState, strings)
        holder.primaryBtn.isEnabled = row.primaryState.isEnabled
        applyPrimaryTint(holder.primaryBtn, row.primaryState)
        holder.primaryBtn.setOnClickListener { onPrimaryClick(row) }

        holder.audioBtn.isVisible = row.spec.showAudioSecondary
        if (row.spec.showAudioSecondary) {
            holder.audioBtn.text = MultiResultCardLogic.audioButtonText(row.audioState, strings)
            holder.audioBtn.isEnabled = row.audioState.isEnabled
            holder.audioBtn.setOnClickListener { onAudioClick(row) }
        }

        holder.optionsBtn.setOnClickListener { onExpandOptions(row) }
    }

    private fun applyPrimaryTint(button: MaterialButton, state: ActionState) {
        when (state) {
            ActionState.FAILED -> {
                button.backgroundTintList = ColorStateList.valueOf(themedContext.getColor(R.color.studio_result_error))
                button.setTextColor(themedContext.getColor(R.color.studio_token_on_error))
            }
            ActionState.IDLE -> {
                button.backgroundTintList = ColorStateList.valueOf(themedContext.getColor(R.color.studio_result_accent))
                button.setTextColor(themedContext.getColor(R.color.studio_result_on_accent))
            }
            else -> {
                button.backgroundTintList = ColorStateList.valueOf(themedContext.getColor(R.color.studio_token_surface_container_highest))
                button.setTextColor(themedContext.getColor(R.color.studio_result_muted))
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<MultiResultRow>() {
            override fun areItemsTheSame(oldItem: MultiResultRow, newItem: MultiResultRow): Boolean =
                oldItem.item.id == newItem.item.id

            override fun areContentsTheSame(oldItem: MultiResultRow, newItem: MultiResultRow): Boolean =
                oldItem == newItem
        }
    }
}
