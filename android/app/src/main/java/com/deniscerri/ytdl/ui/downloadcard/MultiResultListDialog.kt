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
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.BatchTargetResolution
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.CardSpec
import com.deniscerri.ytdl.ui.downloadcard.MultiResultCardLogic.CardStrings
import com.deniscerri.ytdl.util.DownloadFailure
import com.deniscerri.ytdl.util.DownloadFailureUi
import com.deniscerri.ytdl.util.Extensions.loadThumbnail
import com.deniscerri.ytdl.util.FileUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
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

        savedInstanceState?.getStringArrayList(KEY_SELECTED_ROW_KEYS)?.let { restored ->
            sessionViewModel.restoreSelection(restored)
        }

        val ids = arguments?.getLongArray("resultIDs")
        if (ids == null || ids.isEmpty()) {
            dismiss()
            return
        }
        resultItemIDs = ids.toList()
        @Suppress("DEPRECATION")
        requestedType = (arguments?.getSerializable("type") as? DownloadType) ?: DownloadType.video
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::sessionViewModel.isInitialized) {
            outState.putStringArrayList(
                KEY_SELECTED_ROW_KEYS,
                ArrayList(sessionViewModel.uiState.value.selectedKeys)
            )
        }
    }

    internal fun openSingleOptions(row: MultiResultRow, forceReparse: Boolean = false) {
        if (findNavController().currentDestination?.id == R.id.multiResultListDialog) {
            downloadCardViewModel.setResultItem(row.item)
            downloadCardViewModel.setDownloadItem(null)
            findNavController().navigate(
                R.id.action_multiResultListDialog_to_downloadBottomSheetDialog,
                bundleOf(
                    "result" to row.item,
                    "type" to row.spec.primaryType,
                    "disableUpdateData" to (!forceReparse && row.item.formats.isNotEmpty()),
                    "failureReparse" to forceReparse
                )
            )
        }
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
        val selectToggleBtn = sheetView.findViewById<MaterialButton>(R.id.multi_select_toggle)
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
            onToggleSelect = { rowKey ->
                sessionViewModel.toggleRowSelection(rowKey)
            },
            onPreviewClick = { row ->
                if (childFragmentManager.findFragmentByTag(MultiResultPreviewDialog.TAG) == null) {
                    MultiResultPreviewDialog.newInstance(row.rowKey)
                        .show(childFragmentManager, MultiResultPreviewDialog.TAG)
                }
            },
            onPrimaryClick = { row ->
                sessionViewModel.enqueueSingle(
                    appContext = requireContext().applicationContext,
                    downloadViewModel = downloadViewModel,
                    sharedPreferences = sharedPreferences,
                    rowKey = row.rowKey,
                    slot = RowActionSlot.PRIMARY,
                    defaultLabel = strings.defaultValueLabel
                )
            },
            onPrimaryLongClick = { row ->
                if (row.primaryState == ActionState.FAILED && !row.lastError.isNullOrBlank()) {
                    val proxyConfigured = sharedPreferences.getString("proxy", "").orEmpty().trim().isNotEmpty()
                    DownloadFailureUi(row.lastError, DownloadFailure.Source.YT_DLP, proxyConfigured)
                        .details(
                            context = themedContext,
                            retry = {
                                sessionViewModel.enqueueSingle(
                                    appContext = requireContext().applicationContext,
                                    downloadViewModel = downloadViewModel,
                                    sharedPreferences = sharedPreferences,
                                    rowKey = row.rowKey,
                                    slot = RowActionSlot.PRIMARY,
                                    defaultLabel = strings.defaultValueLabel
                                )
                            },
                            reparse = { openSingleOptions(row, forceReparse = true) }
                        )
                    true
                } else {
                    false
                }
            },
            onAudioClick = { row ->
                sessionViewModel.enqueueSingle(
                    appContext = requireContext().applicationContext,
                    downloadViewModel = downloadViewModel,
                    sharedPreferences = sharedPreferences,
                    rowKey = row.rowKey,
                    slot = RowActionSlot.AUDIO,
                    defaultLabel = strings.defaultValueLabel
                )
            },
            onGifClick = { row ->
                sessionViewModel.enqueueSingle(
                    appContext = requireContext().applicationContext,
                    downloadViewModel = downloadViewModel,
                    sharedPreferences = sharedPreferences,
                    rowKey = row.rowKey,
                    slot = RowActionSlot.GIF,
                    defaultLabel = strings.defaultValueLabel
                )
            },
            onExpandOptions = { row ->
                openSingleOptions(row, forceReparse = false)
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

        selectToggleBtn.setOnClickListener {
            sessionViewModel.toggleSelectAll()
        }

        downloadAllBtn.setOnClickListener {
            val currentState = sessionViewModel.uiState.value
            val validKeys = currentState.rows.map { it.rowKey }
            val selectedSnapshot = MultiResultCardLogic.pruneSelection(currentState.selectedKeys, validKeys)
            val isSelectedMode = currentState.selectedKeys.isNotEmpty()
            sessionViewModel.enqueueBatch(
                appContext = requireContext().applicationContext,
                downloadViewModel = downloadViewModel,
                sharedPreferences = sharedPreferences,
                selectedMode = isSelectedMode,
                selectedKeysSnapshot = selectedSnapshot,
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
                val allKeys = state.rows.map { it.rowKey }
                val selectionSummary = MultiResultCardLogic.summarizeSelection(state.selectedKeys, allKeys)

                val countLabel = if (selectionSummary.hasSelection) {
                    themedContext.getString(
                        R.string.studio_multi_selected_count,
                        selectionSummary.selectedCount,
                        selectionSummary.totalCount
                    )
                } else {
                    themedContext.getString(R.string.studio_multi_count, state.rows.size)
                }

                val postTitle = state.postTitle
                if (postTitle != null) {
                    postTitleView.isVisible = true
                    postTitleView.text = postTitle
                    itemCountView.text = countLabel
                    itemCountView.setTextColor(themedContext.getColor(R.color.studio_result_muted))
                    itemCountView.textSize = 12f
                    itemCountView.paint.isFakeBoldText = false
                } else {
                    postTitleView.isVisible = false
                    itemCountView.text = countLabel
                    itemCountView.setTextColor(themedContext.getColor(R.color.studio_result_ink))
                    itemCountView.textSize = 17f
                    itemCountView.paint.isFakeBoldText = true
                }

                selectToggleBtn.setText(
                    if (selectionSummary.allSelected) R.string.studio_multi_clear_selection
                    else R.string.studio_multi_select_all
                )
                selectToggleBtn.isEnabled = !state.batchBusy && state.rows.isNotEmpty()

                if (selectionSummary.hasSelection) {
                    downloadAllBtn.text = themedContext.getString(
                        R.string.studio_multi_download_selected,
                        selectionSummary.selectedCount
                    )
                    downloadAllBtn.isEnabled = !state.batchBusy
                } else {
                    downloadAllBtn.setText(R.string.studio_multi_download_all)
                    val anyActionable = state.rows.any { it.primaryState.isEnabled }
                    downloadAllBtn.isEnabled = !state.batchBusy && anyActionable
                }

                val uiRows = state.rows.map { row ->
                    MultiResultUiRow(row = row, isSelected = row.rowKey in state.selectedKeys)
                }
                cardAdapter.submitList(uiRows)
            }
        }

        lifecycleScope.launch {
            sessionViewModel.batchEvents.collect { summary ->
                if (summary.emptySelection) {
                    Snackbar.make(sheetView, R.string.studio_multi_selection_empty, Snackbar.LENGTH_SHORT).show()
                    return@collect
                }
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
                val snackbar = Snackbar.make(sheetView, msg, Snackbar.LENGTH_LONG)
                if (summary.failed > 0 && summary.failedRowKeys.isNotEmpty()) {
                    val proxyConfigured = sharedPreferences.getString("proxy", "").orEmpty().trim().isNotEmpty()
                    val failureUi = DownloadFailureUi(
                        summary.lastError.orEmpty(),
                        DownloadFailure.Source.YT_DLP,
                        proxyConfigured = proxyConfigured
                    )
                    val retryOnlyFailed: () -> Unit = {
                        sessionViewModel.retryFailedRows(
                            appContext = requireContext().applicationContext,
                            downloadViewModel = downloadViewModel,
                            sharedPreferences = sharedPreferences,
                            failedRowKeys = summary.failedRowKeys,
                            defaultLabel = strings.defaultValueLabel
                        )
                    }
                    val firstFailedRow = sessionViewModel.uiState.value.rows
                        .firstOrNull { it.rowKey == summary.failedRowKeys.first() }
                    val primaryAction = failureUi.actions.firstOrNull { action ->
                        proxyConfigured || (action != DownloadFailure.Action.PROXY_SETTINGS && action != DownloadFailure.Action.CHECK_PROXY)
                    }
                    when (primaryAction) {
                        DownloadFailure.Action.REPARSE -> {
                            if (firstFailedRow != null) {
                                snackbar.setAction(R.string.studio_failure_reparse) {
                                    openSingleOptions(firstFailedRow, forceReparse = true)
                                }
                            } else {
                                snackbar.setAction(R.string.studio_multi_retry_failed) { retryOnlyFailed() }
                            }
                        }
                        DownloadFailure.Action.PROXY_SETTINGS, DownloadFailure.Action.CHECK_PROXY -> {
                            snackbar.setAction(failureUi.label(primaryAction)) {
                                failureUi.perform(themedContext, primaryAction, retryOnlyFailed, null)
                            }
                        }
                        else -> {
                            snackbar.setAction(R.string.studio_multi_retry_failed) { retryOnlyFailed() }
                        }
                    }
                }
                snackbar.show()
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

    companion object {
        private const val KEY_SELECTED_ROW_KEYS = "multi_selected_row_keys"
    }
}

internal enum class RowActionSlot { PRIMARY, AUDIO, GIF }

internal data class MultiResultRow(
    val rowKey: String,
    val index: Int,
    val item: ResultItem,
    val displayTitle: String,
    val spec: CardSpec,
    val primaryState: ActionState,
    val audioState: ActionState,
    val gifState: ActionState = ActionState.IDLE,
    val lastError: String? = null,
)

internal data class MultiResultUiRow(
    val row: MultiResultRow,
    val isSelected: Boolean,
)

internal data class BatchSummary(
    val queued: Int,
    val skipped: Int,
    val failed: Int,
    val failedRowKeys: List<String> = emptyList(),
    val lastError: String? = null,
    val emptySelection: Boolean = false,
)

internal class MultiResultSessionViewModel : ViewModel() {

    data class UiState(
        val loaded: Boolean = false,
        val postTitle: String? = null,
        val rows: List<MultiResultRow> = emptyList(),
        val selectedKeys: Set<String> = emptySet(),
        val batchBusy: Boolean = false,
    )

    val uiState = MutableStateFlow(UiState())
    val batchEvents = MutableSharedFlow<BatchSummary>(extraBufferCapacity = 1)

    private var loadedIds: List<Long>? = null
    private var pendingRestoredKeys: Set<String>? = null

    fun restoreSelection(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val restoredSet = keys.toSet()
        if (uiState.value.loaded) {
            val validKeys = uiState.value.rows.map { it.rowKey }
            uiState.update { it.copy(selectedKeys = MultiResultCardLogic.pruneSelection(restoredSet, validKeys)) }
        } else {
            pendingRestoredKeys = restoredSet
        }
    }

    fun toggleRowSelection(rowKey: String) {
        uiState.update { state ->
            val validKeys = state.rows.map { it.rowKey }.toSet()
            if (rowKey !in validKeys) return@update state
            state.copy(selectedKeys = MultiResultCardLogic.toggleSelection(state.selectedKeys, rowKey))
        }
    }

    fun toggleSelectAll() {
        uiState.update { state ->
            val allKeys = state.rows.map { it.rowKey }
            state.copy(selectedKeys = MultiResultCardLogic.toggleSelectAll(state.selectedKeys, allKeys))
        }
    }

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
                        thumb = item.thumb,
                        website = item.website,
                    )
                    MultiResultRow(
                        rowKey = MultiResultCardLogic.buildRowKey(idx, item),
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
            val validKeys = built.second.map { it.rowKey }
            val restored = pendingRestoredKeys?.let { MultiResultCardLogic.pruneSelection(it, validKeys) } ?: emptySet()
            pendingRestoredKeys = null
            uiState.value = UiState(
                loaded = true,
                postTitle = built.first,
                rows = built.second,
                selectedKeys = restored,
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
        rowKey: String,
        slot: RowActionSlot,
        defaultLabel: String,
    ) {
        val row = uiState.value.rows.firstOrNull { it.rowKey == rowKey } ?: return
        val currentState = when (slot) {
            RowActionSlot.PRIMARY -> row.primaryState
            RowActionSlot.AUDIO -> row.audioState
            RowActionSlot.GIF -> row.gifState
        }
        if (!currentState.isEnabled) return

        updateRowState(rowKey, slot, MultiResultCardLogic.transition(currentState, ActionEvent.Click), error = null)

        viewModelScope.launch {
            val (event, errorMsg) = withContext(Dispatchers.IO) {
                enqueueOneInternal(
                    appContext = appContext,
                    downloadViewModel = downloadViewModel,
                    sharedPreferences = sharedPreferences,
                    item = row.item,
                    targetType = when (slot) {
                        RowActionSlot.AUDIO -> DownloadType.audio
                        RowActionSlot.GIF -> DownloadType.video
                        RowActionSlot.PRIMARY -> row.spec.primaryType
                    },
                    defaultLabel = defaultLabel,
                    forceGifRecode = slot == RowActionSlot.GIF,
                )
            }
            updateRowState(
                rowKey = rowKey,
                slot = slot,
                next = MultiResultCardLogic.transition(ActionState.QUEUING, event),
                error = errorMsg
            )
            if (event == ActionEvent.EnqueueFailed) {
                batchEvents.tryEmit(
                    BatchSummary(
                        queued = 0,
                        skipped = 0,
                        failed = 1,
                        failedRowKeys = listOf(rowKey),
                        lastError = errorMsg
                    )
                )
            }
        }
    }

    fun enqueueBatch(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        selectedMode: Boolean,
        selectedKeysSnapshot: Set<String>,
        defaultLabel: String,
    ) {
        if (uiState.value.batchBusy) return
        val rowsSnapshot = uiState.value.rows
        val resolution = MultiResultCardLogic.resolveBatchTargets(
            rows = rowsSnapshot,
            selectedKeysSnapshot = selectedKeysSnapshot,
            selectedMode = selectedMode,
            keyOf = { it.rowKey }
        )
        val targets = when (resolution) {
            BatchTargetResolution.EmptySelection -> {
                batchEvents.tryEmit(BatchSummary(queued = 0, skipped = 0, failed = 0, emptySelection = true))
                return
            }
            is BatchTargetResolution.Ready -> resolution.targets
        }

        enqueueTargetsInternal(appContext, downloadViewModel, sharedPreferences, targets, defaultLabel)
    }

    fun retryFailedRows(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        failedRowKeys: List<String>,
        defaultLabel: String,
    ) {
        if (uiState.value.batchBusy) return
        val failedKeySet = failedRowKeys.toSet()
        val targets = uiState.value.rows.filter { it.rowKey in failedKeySet && it.primaryState == ActionState.FAILED }
        if (targets.isEmpty()) return
        enqueueTargetsInternal(appContext, downloadViewModel, sharedPreferences, targets, defaultLabel)
    }

    private fun enqueueTargetsInternal(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        targets: List<MultiResultRow>,
        defaultLabel: String,
    ) {
        uiState.update { it.copy(batchBusy = true) }

        viewModelScope.launch {
            var queued = 0
            var skipped = 0
            var failed = 0
            val failedRowKeys = mutableListOf<String>()
            var lastError: String? = null

            val snapshot = withContext(Dispatchers.IO) {
                loadExistingSnapshot(
                    appContext,
                    downloadViewModel,
                    sharedPreferences,
                    targets.map { it.item }
                )
            }

            for (row in targets) {
                val latestRow = uiState.value.rows.firstOrNull { it.rowKey == row.rowKey } ?: continue
                val preCheck = snapshot.stateFor(latestRow.item, latestRow.spec.primaryType)
                if (latestRow.primaryState.isTerminalQueuedOrDone) {
                    skipped++
                    continue
                }
                if (preCheck.isTerminalQueuedOrDone) {
                    updateRowState(latestRow.rowKey, RowActionSlot.PRIMARY, preCheck, error = null)
                    skipped++
                    continue
                }

                updateRowState(
                    latestRow.rowKey,
                    RowActionSlot.PRIMARY,
                    MultiResultCardLogic.transition(latestRow.primaryState, ActionEvent.Click),
                    error = null
                )
                val (event, errorMsg) = withContext(Dispatchers.IO) {
                    enqueueOneInternal(
                        appContext = appContext,
                        downloadViewModel = downloadViewModel,
                        sharedPreferences = sharedPreferences,
                        item = latestRow.item,
                        targetType = latestRow.spec.primaryType,
                        defaultLabel = defaultLabel,
                        preloadedSnapshot = snapshot
                    )
                }
                val finalState = MultiResultCardLogic.transition(ActionState.QUEUING, event)
                updateRowState(latestRow.rowKey, RowActionSlot.PRIMARY, finalState, error = errorMsg)
                when (event) {
                    ActionEvent.EnqueueSucceeded -> queued++
                    is ActionEvent.DuplicateDetected -> skipped++
                    ActionEvent.EnqueueFailed -> {
                        failed++
                        failedRowKeys.add(latestRow.rowKey)
                        if (!errorMsg.isNullOrBlank()) lastError = errorMsg
                    }
                    ActionEvent.Click -> Unit
                }
            }

            uiState.update { it.copy(batchBusy = false) }
            batchEvents.tryEmit(
                BatchSummary(
                    queued = queued,
                    skipped = skipped,
                    failed = failed,
                    failedRowKeys = failedRowKeys,
                    lastError = lastError
                )
            )
        }
    }

    private suspend fun enqueueOneInternal(
        appContext: android.content.Context,
        downloadViewModel: DownloadViewModel,
        sharedPreferences: SharedPreferences,
        item: ResultItem,
        targetType: DownloadType,
        defaultLabel: String,
        forceGifRecode: Boolean = false,
        preloadedSnapshot: ExistingSnapshot? = null,
    ): Pair<ActionEvent, String?> {
        return try {
            val snapshot = if (!forceGifRecode) {
                preloadedSnapshot ?: loadExistingSnapshot(appContext, downloadViewModel, sharedPreferences, listOf(item))
            } else null
            if (snapshot != null) {
                val existingState = snapshot.stateFor(item, targetType)
                if (existingState == ActionState.ALREADY_QUEUED) {
                    return ActionEvent.DuplicateDetected(alreadyDownloaded = false) to null
                }
                if (existingState == ActionState.ALREADY_DOWNLOADED) {
                    return ActionEvent.DuplicateDetected(alreadyDownloaded = true) to null
                }
            }

            val downloadItem: DownloadItem = downloadViewModel.createDownloadItemFromResult(
                result = item,
                givenType = targetType
            )
            if (forceGifRecode || (targetType == DownloadType.video && downloadItem.container.equals("gif", ignoreCase = true))) {
                DownloadVideoFragment.applyVideoContainerSelection(
                    downloadItem = downloadItem,
                    selectedContainer = "gif",
                    defaultLabel = defaultLabel
                )
            }

            val res = downloadViewModel.queueDownloads(
                listOf(downloadItem),
                ignoreDuplicates = forceGifRecode,
                emitAlreadyExistsUi = false
            )
            if (!forceGifRecode && res.duplicateDownloadIDs.isNotEmpty()) {
                val downloaded = res.duplicateDownloadIDs.any { it.historyItemID != null } ||
                    (snapshot?.isInArchive(item) == true)
                downloadViewModel.deleteDownloadsByIds(res.duplicateDownloadIDs.map { it.downloadItemID })
                ActionEvent.DuplicateDetected(alreadyDownloaded = downloaded) to null
            } else if (res.message.isNotBlank()) {
                ActionEvent.EnqueueFailed to DownloadFailure.sanitizeDetail(res.message)
            } else {
                ActionEvent.EnqueueSucceeded to null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ActionEvent.EnqueueFailed to DownloadFailure.sanitizeDetail(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun updateRowState(rowKey: String, slot: RowActionSlot, next: ActionState, error: String?) {
        uiState.update { state ->
            state.copy(
                rows = state.rows.map { row ->
                    if (row.rowKey != rowKey) row
                    else when (slot) {
                        RowActionSlot.PRIMARY -> row.copy(primaryState = next, lastError = error)
                        RowActionSlot.AUDIO -> row.copy(audioState = next, lastError = error ?: row.lastError)
                        RowActionSlot.GIF -> row.copy(gifState = next, lastError = error ?: row.lastError)
                    }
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
    private val onToggleSelect: (String) -> Unit,
    private val onPreviewClick: (MultiResultRow) -> Unit,
    private val onPrimaryClick: (MultiResultRow) -> Unit,
    private val onPrimaryLongClick: (MultiResultRow) -> Boolean,
    private val onAudioClick: (MultiResultRow) -> Unit,
    private val onGifClick: (MultiResultRow) -> Unit,
    private val onExpandOptions: (MultiResultRow) -> Unit,
) : ListAdapter<MultiResultUiRow, MultiResultCardAdapter.Holder>(DIFF) {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val checkbox: MaterialCheckBox = view.findViewById(R.id.multi_card_checkbox)
        val thumbContainer: View = view.findViewById(R.id.multi_thumb_container)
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
        val uiRow = getItem(position)
        val row = uiRow.row

        holder.checkbox.setOnCheckedChangeListener(null)
        holder.checkbox.isChecked = uiRow.isSelected
        holder.checkbox.contentDescription = row.displayTitle
        holder.checkbox.setOnCheckedChangeListener { _, _ ->
            onToggleSelect(row.rowKey)
        }

        holder.thumb.loadThumbnail(hideThumb, row.item.thumb)
        holder.thumbContainer.setOnClickListener { onPreviewClick(row) }

        val dur = row.item.duration.trim()
        val hasDuration = dur.isNotEmpty() && dur != "-1" && dur != "0:00" && dur != "0"
        holder.duration.isVisible = hasDuration
        if (hasDuration) holder.duration.text = dur

        holder.title.text = row.displayTitle

        holder.primaryBtn.text = MultiResultCardLogic.primaryButtonText(row.spec, row.primaryState, strings)
        holder.primaryBtn.isEnabled = row.primaryState.isEnabled
        applyPrimaryTint(holder.primaryBtn, row.primaryState)
        holder.primaryBtn.setOnClickListener { onPrimaryClick(row) }
        holder.primaryBtn.setOnLongClickListener { onPrimaryLongClick(row) }

        holder.audioBtn.isVisible = row.spec.showAudioSecondary || row.spec.showGifSecondary
        if (row.spec.showAudioSecondary) {
            holder.audioBtn.text = MultiResultCardLogic.audioButtonText(row.audioState, strings)
            holder.audioBtn.isEnabled = row.audioState.isEnabled
            holder.audioBtn.setOnClickListener { onAudioClick(row) }
        } else if (row.spec.showGifSecondary) {
            holder.audioBtn.text = MultiResultCardLogic.gifButtonText(row.gifState, strings)
            holder.audioBtn.isEnabled = row.gifState.isEnabled
            holder.audioBtn.setOnClickListener { onGifClick(row) }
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
        private val DIFF = object : DiffUtil.ItemCallback<MultiResultUiRow>() {
            override fun areItemsTheSame(oldItem: MultiResultUiRow, newItem: MultiResultUiRow): Boolean =
                oldItem.row.rowKey == newItem.row.rowKey

            override fun areContentsTheSame(oldItem: MultiResultUiRow, newItem: MultiResultUiRow): Boolean =
                oldItem == newItem
        }
    }
}
