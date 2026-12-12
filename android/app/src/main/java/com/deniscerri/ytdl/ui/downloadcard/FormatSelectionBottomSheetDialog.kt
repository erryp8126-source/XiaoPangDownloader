package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.DialogInterface
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.FormatViewModel
import com.deniscerri.ytdl.ui.adapter.FormatAdapter
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.deniscerri.ytdl.util.FormatUtil
import com.deniscerri.ytdl.util.UiUtil
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class FormatSelectionBottomSheetDialog(
    private val _listener: OnFormatClickListener? = null,
    private val _multipleFormatsListener: OnMultipleFormatClickListener? = null
) : BottomSheetDialogFragment(), FormatAdapter.OnItemClickListener {

    private lateinit var formatViewModel: FormatViewModel
    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: FormatAdapter
    private var formats: List<Format> = listOf()

    private var canMultiSelectAudio: Boolean = false
    private var isAudioOnly: Boolean = false
    private var isCuratedMode: Boolean = true
    private var modeInitialized: Boolean = false

    private var curatedVideos = StudioFormatCurator.CuratedFormats(emptyList(), emptyList(), null, emptySet())
    private var curatedAudios = StudioFormatCurator.CuratedFormats(emptyList(), emptyList(), null, emptySet())

    private lateinit var behavior: BottomSheetBehavior<View>
    private lateinit var formatUtil: FormatUtil
    private lateinit var sheetView: View
    private lateinit var continueInBackgroundSnackBar: Snackbar
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var sharedPreferences: SharedPreferences

    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var okBtn: Button
    private lateinit var bottomBar: View
    private lateinit var refreshBtn: Button
    private lateinit var filterBtn: Button
    private lateinit var modeGroup: ChipGroup
    private lateinit var chipCurated: Chip
    private lateinit var chipAll: Chip
    private lateinit var tabLayout: TabLayout

    private var preselected = false

    private lateinit var listener: OnFormatClickListener
    private lateinit var multipleFormatsListener: OnMultipleFormatClickListener

    private var currentFormatSource: String? = null

    enum class FormatSorting {
        filesize, container, codec, id
    }

    enum class FormatCategory {
        ALL, SUGGESTED, SMALLEST, GENERIC
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        formatViewModel = ViewModelProvider(requireActivity())[FormatViewModel::class.java]
        formatUtil = FormatUtil(requireContext())
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
    }

    @SuppressLint("RestrictedApi")
    override fun setupDialog(dialog: Dialog, style: Int) {
        super.setupDialog(dialog, style)
        val themedContext = ContextThemeWrapper(requireContext(), R.style.StudioTheme)
        sheetView = LayoutInflater.from(themedContext).inflate(R.layout.format_select_bottom_sheet, null)
        dialog.setContentView(sheetView)

        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?: (sheetView.parent as View)
            bottomSheet.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            val cornerPx = 24f * resources.displayMetrics.density
            sheetView.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                setColor(themedContext.getColor(R.color.studio_result_background))
                cornerRadii = floatArrayOf(cornerPx, cornerPx, cornerPx, cornerPx, 0f, 0f, 0f, 0f)
            }
            sheetView.clipToOutline = true
            behavior = BottomSheetBehavior.from(bottomSheet)
            val maxSheetHeight = (resources.displayMetrics.heightPixels * 0.84f).toInt()
            sheetView.findViewById<ConstraintLayout>(R.id.format_sheet_root)?.maxHeight = maxSheetHeight
            behavior.maxHeight = maxSheetHeight
            behavior.peekHeight = maxSheetHeight
            behavior.skipCollapsed = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }

        titleText = sheetView.findViewById(R.id.bottom_sheet_title)
        subtitleText = sheetView.findViewById(R.id.bottom_sheet_subtitle)
        titleText.setOnClickListener {
            recyclerView.scrollToPosition(0)
        }

        adapter = FormatAdapter(this, requireActivity())
        recyclerView = sheetView.findViewById(R.id.recyclerView)
        recyclerView.layoutManager = GridLayoutManager(themedContext, 1)
        recyclerView.itemAnimator = null
        recyclerView.adapter = adapter

        refreshBtn = sheetView.findViewById(R.id.format_refresh)
        okBtn = sheetView.findViewById(R.id.format_ok)
        bottomBar = sheetView.findViewById(R.id.format_bottom_bar)
        filterBtn = sheetView.findViewById(R.id.format_filter)
        modeGroup = sheetView.findViewById(R.id.format_mode_group)
        chipCurated = sheetView.findViewById(R.id.chip_mode_curated)
        chipAll = sheetView.findViewById(R.id.chip_mode_all)
        val shimmers = sheetView.findViewById<ShimmerFrameLayout>(R.id.format_list_shimmer)

        tabLayout = sheetView.findViewById(R.id.format_tablayout)
        tabLayout.addTab(tabLayout.newTab().setText(R.string.video))
        tabLayout.addTab(tabLayout.newTab().setText(R.string.audio))
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                renderActiveFormats(scrollToTop = true)
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {
                recyclerView.scrollToPosition(0)
            }
        })

        chipCurated.setOnClickListener {
            if (!isCuratedMode) {
                isCuratedMode = true
                renderActiveFormats(scrollToTop = true)
            }
        }
        chipAll.setOnClickListener {
            if (isCuratedMode) {
                isCuratedMode = false
                renderActiveFormats(scrollToTop = true)
            }
        }

        _listener?.apply { listener = this }
        _multipleFormatsListener?.apply { multipleFormatsListener = this }

        lifecycleScope.launch {
            formatViewModel.formats.collectLatest { incoming ->
                if (incoming.isEmpty()) {
                    this@FormatSelectionBottomSheetDialog.dismiss()
                    return@collectLatest
                }
                formats = incoming
                val items = formatViewModel.selectedItems.value
                isAudioOnly = items.firstOrNull()?.type == DownloadType.audio
                canMultiSelectAudio = formatViewModel.canMultiSelectAudio.value && !isAudioOnly
                val preferCompat = items.firstOrNull()?.videoPreferences?.compatibilityMode == true

                adapter.isAudioOnlyMode = isAudioOnly
                adapter.setCanMultiSelectAudio(canMultiSelectAudio)
                adapter.hasSeparateAudio = canMultiSelectAudio

                titleText.setText(
                    if (isAudioOnly) R.string.studio_select_audio_quality
                    else R.string.studio_select_video_quality
                )

                if (isAudioOnly) {
                    curatedAudios = StudioFormatCurator.curateAudioFormats(incoming)
                    curatedVideos = StudioFormatCurator.CuratedFormats(emptyList(), emptyList(), null, emptySet())
                } else if (canMultiSelectAudio) {
                    val vList = incoming.filter { StudioFormatCurator.isVideo(it) }
                    val aList = incoming.filter { !StudioFormatCurator.isVideo(it) }
                    curatedVideos = StudioFormatCurator.curateVideoFormats(vList, hasSeparateAudio = true, preferCompatibility = preferCompat)
                    curatedAudios = StudioFormatCurator.curateAudioFormats(aList)
                } else {
                    curatedVideos = StudioFormatCurator.curateVideoFormats(incoming, hasSeparateAudio = false, preferCompatibility = preferCompat)
                    curatedAudios = StudioFormatCurator.CuratedFormats(emptyList(), emptyList(), null, emptySet())
                }

                tabLayout.isVisible = canMultiSelectAudio

                val canSwitchSource = items.isNotEmpty() && items.all { it.url.isYoutubeURL() }
                filterBtn.isVisible = canSwitchSource

                if (!preselected) {
                    preselectCurrentFormats()
                    preselected = true
                }

                updateAudioTabLabel()
                renderActiveFormats(scrollToTop = false)

                shimmers.visibility = View.GONE
                shimmers.stopShimmer()
                recyclerView.isVisible = true
                bottomBar.isVisible = true
            }
        }

        lifecycleScope.launch {
            formatViewModel.showRefreshBtn.collectLatest {
                refreshBtn.isVisible = it
            }
        }

        lifecycleScope.launch {
            combine(formatViewModel.updatingFormatsUrls, formatViewModel.selectedItems) { urls, items ->
                items.any { urls.contains(it.url) }
            }.distinctUntilChanged().collectLatest { updating ->
                refreshBtn.isEnabled = !updating
                filterBtn.isEnabled = !updating
                okBtn.isEnabled = !updating
                chipCurated.isEnabled = !updating
                chipAll.isEnabled = !updating
                if (updating) {
                    preselected = false
                    modeInitialized = false
                    adapter.selectedVideoFormat = null
                    adapter.selectedSingleAudioFormat = null
                    adapter.selectedAudioFormats.clear()
                    refreshBtn.isVisible = true
                    bottomBar.isVisible = false
                    recyclerView.isVisible = false
                    shimmers.isVisible = true
                    shimmers.startShimmer()
                } else {
                    bottomBar.isVisible = formats.isNotEmpty()
                    refreshBtn.text = getString(R.string.update)
                    recyclerView.isVisible = true
                    shimmers.visibility = View.GONE
                    shimmers.stopShimmer()
                }
            }
        }

        lifecycleScope.launch {
            formatViewModel.updateFormatsProgress.collectLatest { progress ->
                if (progress != null) refreshBtn.text = "${progress.first}/${progress.second}"
            }
        }

        lifecycleScope.launch {
            formatViewModel.formatUpdates.collect { event ->
                when (event) {
                    is FormatViewModel.FormatUpdateEvent.Unavailable -> {
                        Snackbar.make(sheetView, event.message, Snackbar.LENGTH_SHORT).show()
                    }
                    is FormatViewModel.FormatUpdateEvent.Error -> {
                        UiUtil.handleNoResults(requireActivity(), event.message, null, false, continued = {}, closed = {}, cookieFetch = {})
                    }
                    else -> {}
                }
            }
        }

        refreshBtn.setOnClickListener { triggerFormatRefresh(false) }
        refreshBtn.setOnLongClickListener {
            triggerFormatRefresh(true)
            true
        }

        okBtn.setOnClickListener {
            returnFormats()
            dismiss()
        }

        initSourcePicker()
    }

    private fun triggerFormatRefresh(longPressed: Boolean) {
        val distinctItems = formatViewModel.selectedItems.value.distinctBy { it.url }
        val itemsToUpdate = if (distinctItems.size > 1) {
            distinctItems.filter { it.allFormats.isEmpty() }.ifEmpty { distinctItems }
        } else distinctItems

        if (itemsToUpdate.size > 10 && _multipleFormatsListener != null) {
            continueInBackgroundSnackBar = Snackbar.make(sheetView, R.string.update_formats_background, Snackbar.LENGTH_LONG)
            continueInBackgroundSnackBar.setAction(R.string.ok) {
                formatViewModel.cancelUpdateFormats()
                _multipleFormatsListener.onContinueOnBackground()
                this@FormatSelectionBottomSheetDialog.dismiss()
            }
            continueInBackgroundSnackBar.show()
        }

        formatViewModel.updateFormats(itemsToUpdate.map { it.url }, currentFormatSource, longPressed)
    }

    private fun initSourcePicker() {
        filterBtn.setOnClickListener {
            val items = formatViewModel.selectedItems.value
            if (items.isEmpty() || !items.all { it.url.isYoutubeURL() }) return@setOnClickListener

            val themed = ContextThemeWrapper(requireContext(), R.style.StudioTheme)
            val sourceSheet = BottomSheetDialog(themed)
            val rows = LinearLayout(themed).apply {
                orientation = LinearLayout.VERTICAL
                val pad = resources.getDimensionPixelSize(R.dimen.studio_sheet_pad)
                setPadding(pad, pad, pad, pad)
            }
            val heading = TextView(themed).apply {
                setText(R.string.format_source)
                setTextColor(themed.getColor(R.color.studio_result_ink))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.studio_type_heading))
            }
            rows.addView(heading)

            val availableSources = resources.getStringArray(R.array.formats_source)
            val availableSourcesValues = resources.getStringArray(R.array.formats_source_values)
            val currentSource = currentFormatSource ?: sharedPreferences.getString("formats_source", "yt-dlp")

            availableSources.forEachIndexed { idx, label ->
                val value = availableSourcesValues[idx]
                val row = LayoutInflater.from(themed).inflate(R.layout.studio_choice_row, rows, false) as MaterialButton
                row.text = label
                row.isCheckable = true
                row.isChecked = value == currentSource
                if (row.isChecked) {
                    row.setIconResource(R.drawable.ic_check)
                    row.iconTint = ColorStateList.valueOf(themed.getColor(R.color.studio_result_accent))
                    row.setTextColor(themed.getColor(R.color.studio_result_accent))
                }
                row.setOnClickListener {
                    currentFormatSource = value
                    formatViewModel.filterBy.value = FormatCategory.ALL
                    triggerFormatRefresh(true)
                    sourceSheet.dismiss()
                }
                rows.addView(row)
            }

            sourceSheet.setContentView(ScrollView(themed).apply { addView(rows) })
            sourceSheet.show()
            sourceSheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun renderActiveFormats(scrollToTop: Boolean) {
        val onAudioTab = isAudioOnly || (canMultiSelectAudio && tabLayout.selectedTabPosition == 1)
        val activeBucket = if (onAudioTab) curatedAudios else curatedVideos

        val hasCollapsed = curatedVideos.hasCollapsedVariants || curatedAudios.hasCollapsedVariants
        modeGroup.isVisible = hasCollapsed && activeBucket.hasCollapsedVariants
        if (activeBucket.hasCollapsedVariants) {
            chipCurated.text = getString(R.string.studio_format_mode_curated, activeBucket.curated.size)
            chipAll.text = getString(R.string.studio_format_mode_all, activeBucket.allSorted.size)
            chipCurated.isChecked = isCuratedMode
            chipAll.isChecked = !isCuratedMode
        }

        subtitleText.setText(
            when {
                onAudioTab && canMultiSelectAudio -> R.string.studio_format_audio_hint
                isCuratedMode && activeBucket.hasCollapsedVariants -> R.string.studio_format_curated_hint
                else -> R.string.studio_format_all_hint
            }
        )

        val shownList = if (isCuratedMode && activeBucket.hasCollapsedVariants) {
            activeBucket.curated
        } else {
            activeBucket.allSorted
        }

        adapter.recommendedFormatId = activeBucket.recommendedFormatId
        adapter.suspiciousApproxIds = curatedVideos.suspiciousApproxIds
        adapter.submitList(shownList) {
            if (scrollToTop) {
                recyclerView.scrollToPosition(0)
            }
        }
        updateConfirmButton()
    }

    private fun preselectCurrentFormats() {
        val items = formatViewModel.selectedItems.value
        if (items.isEmpty()) return

        if (isAudioOnly) {
            val agreedId = items.map { it.format.format_id }.distinct().singleOrNull()
            val matched = agreedId?.let { id -> curatedAudios.allSorted.firstOrNull { it.format_id == id } }
                ?: curatedAudios.recommendedFormatId?.let { id -> curatedAudios.curated.firstOrNull { it.format_id == id } }
                ?: curatedAudios.curated.firstOrNull()
            adapter.selectedSingleAudioFormat = matched
            if (!modeInitialized) {
                isCuratedMode = matched == null || curatedAudios.curated.any { it.format_id == matched.format_id }
                modeInitialized = true
            }
            return
        }

        val agreedVideoId = items.map { it.format.format_id }.distinct().singleOrNull()
        val matchedVideo = agreedVideoId?.let { id -> curatedVideos.allSorted.firstOrNull { it.format_id == id } }
            ?: curatedVideos.recommendedFormatId?.let { id -> curatedVideos.curated.firstOrNull { it.format_id == id } }
            ?: curatedVideos.curated.firstOrNull()
        adapter.selectedVideoFormat = matchedVideo

        if (!modeInitialized) {
            isCuratedMode = matchedVideo == null || curatedVideos.curated.any { it.format_id == matchedVideo.format_id }
            modeInitialized = true
        }

        adapter.selectedAudioFormats.clear()
        if (canMultiSelectAudio) {
            val agreedAudioSets = items.map { it.videoPreferences.audioFormatIDs.toSet() }.distinct()
            if (agreedAudioSets.size == 1) {
                val ids = items.first().videoPreferences.audioFormatIDs
                adapter.selectedAudioFormats.addAll(
                    ids.mapNotNull { id -> curatedAudios.allSorted.firstOrNull { it.format_id == id } }
                )
            }
            if (adapter.selectedAudioFormats.isEmpty() && matchedVideo != null && !StudioFormatCurator.hasAudio(matchedVideo)) {
                val defaultAudio = curatedAudios.recommendedFormatId?.let { id ->
                    curatedAudios.curated.firstOrNull { it.format_id == id }
                } ?: curatedAudios.curated.firstOrNull()
                if (defaultAudio != null) {
                    adapter.selectedAudioFormats.add(defaultAudio)
                }
            }
        }
    }

    private fun updateConfirmButton() {
        if (!this::okBtn.isInitialized || context == null) return
        if (isAudioOnly) {
            val chosen = adapter.selectedSingleAudioFormat ?: curatedAudios.curated.firstOrNull()
            okBtn.isEnabled = chosen != null
            okBtn.text = StudioFormatCurator.confirmButtonLabel(
                context = requireContext(),
                selectedFormat = chosen
            )
        } else {
            val chosenVideo = adapter.selectedVideoFormat ?: curatedVideos.curated.firstOrNull()
            val extraAudios = if (canMultiSelectAudio) adapter.selectedAudioFormats.toList() else emptyList()
            okBtn.isEnabled = chosenVideo != null
            okBtn.text = StudioFormatCurator.confirmButtonLabel(
                context = requireContext(),
                selectedFormat = chosenVideo,
                additionalAudioFormats = extraAudios,
                suspiciousApproxIds = curatedVideos.suspiciousApproxIds
            )
        }
    }

    private fun returnFormats() {
        if (isAudioOnly) {
            val chosen = adapter.selectedSingleAudioFormat ?: curatedAudios.curated.firstOrNull() ?: return
            if (_listener != null) {
                listener.onFormatClick(FormatTuple(chosen, null))
            } else {
                val res = formatViewModel.getFormatsForItemsBasedOnFormat(chosen, null)
                multipleFormatsListener.onFormatClick(res)
            }
            return
        }

        val chosenVideo = adapter.selectedVideoFormat ?: curatedVideos.curated.firstOrNull() ?: return
        if (!canMultiSelectAudio) {
            if (_listener != null) {
                listener.onFormatClick(FormatTuple(chosenVideo, null))
            } else {
                val res = formatViewModel.getFormatsForItemsBasedOnFormat(chosenVideo, null)
                multipleFormatsListener.onFormatClick(res)
            }
            return
        }

        val chosenAudios = adapter.selectedAudioFormats.toList().ifEmpty {
            if (StudioFormatCurator.hasAudio(chosenVideo)) {
                emptyList()
            } else {
                listOf(downloadViewModel.getFormat(formats, DownloadType.audio, forVideoDownload = true))
            }
        }
        if (_listener != null) {
            listener.onFormatClick(FormatTuple(chosenVideo, chosenAudios))
        } else {
            val res = formatViewModel.getFormatsForItemsBasedOnFormat(chosenVideo, chosenAudios)
            multipleFormatsListener.onFormatClick(res)
        }
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        cleanUp()
    }

    override fun onDismiss(dialog: DialogInterface) {
        cleanUp()
        super.onDismiss(dialog)
    }

    private fun cleanUp() {
        kotlin.runCatching {
            formatViewModel.filterBy.value = FormatCategory.ALL
            parentFragmentManager.beginTransaction()
                .remove(parentFragmentManager.findFragmentByTag("formatSheet")!!)
                .commit()
        }
    }

    override fun onItemSelect(item: Format, audioFormats: List<Format>?) {
        returnFormats()
        dismiss()
    }

    override fun onSelectionChanged(item: Format) {
        updateAudioTabLabel()
        updateConfirmButton()
        if (canMultiSelectAudio && StudioFormatCurator.isVideo(item) && !StudioFormatCurator.hasAudio(item) && adapter.selectedAudioFormats.isEmpty()) {
            tabLayout.getTabAt(1)?.select()
        }
    }

    private fun updateAudioTabLabel() {
        if (!tabLayout.isVisible) return
        val video = adapter.selectedVideoFormat
        val audio = adapter.selectedAudioFormats
        tabLayout.getTabAt(1)?.text = when {
            audio.isNotEmpty() -> "${getString(R.string.audio)} (${audio.size})"
            video != null && StudioFormatCurator.hasAudio(video) -> "${getString(R.string.audio)} (${getString(R.string.optional)})"
            else -> getString(R.string.audio)
        }
    }
}

interface OnFormatClickListener {
    fun onFormatClick(formatTuple: FormatTuple)
}

// format updates are not reported here, observe FormatViewModel.formatUpdates instead
interface OnMultipleFormatClickListener {
    fun onFormatClick(formatTuple: List<MultipleItemFormatTuple>)
    fun onContinueOnBackground() {}
}

class MultipleItemFormatTuple internal constructor(
    var url: String,
    var formatTuple: FormatTuple
)

class FormatTuple internal constructor(
    var format: Format?,
    var audioFormats: List<Format>?
)