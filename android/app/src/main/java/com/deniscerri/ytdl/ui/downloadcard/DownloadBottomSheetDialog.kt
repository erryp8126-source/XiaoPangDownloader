package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.util.Patterns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.viewmodel.CommandTemplateViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.FormatViewModel
import com.deniscerri.ytdl.database.viewmodel.HistoryViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.receiver.ShareActivity
import com.deniscerri.ytdl.ui.BaseActivity
import com.deniscerri.ytdl.ui.more.cookies.WebViewActivity
import com.deniscerri.ytdl.util.DesktopLanPushClient
import com.deniscerri.ytdl.util.DesktopLanPushLogic
import com.deniscerri.ytdl.util.UiUtil
import com.deniscerri.ytdl.util.XPhotoFallbackClient
import com.deniscerri.ytdl.util.XPhotoFallbackParser
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.elevation.SurfaceColors
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL


class DownloadBottomSheetDialog : BottomSheetDialogFragment() {
    private lateinit var tabLayout: TabLayout
    private lateinit var viewPager2: ViewPager2
    private lateinit var fragmentAdapter : DownloadFragmentAdapter
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var historyViewModel: HistoryViewModel
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var downloadCardViewModel: DownloadCardViewModel
    private lateinit var formatViewModel: FormatViewModel
    private lateinit var commandTemplateViewModel : CommandTemplateViewModel
    private lateinit var sharedPreferences : SharedPreferences
    private lateinit var updateItem : Button
    private lateinit var view: View
    private lateinit var shimmerLoading : View
    private lateinit var title : View
    private lateinit var shimmerLoadingSubtitle : View
    private lateinit var parentActivity: BaseActivity

    private lateinit var scheduleBtn: Button
    private lateinit var downloadBtn: Button
    private var preview: DownloadMediaPreview? = null


    private lateinit var result: ResultItem
    private lateinit var type: DownloadType
    private var ignoreDuplicates: Boolean = false
    private var disableUpdateData : Boolean = false
    private var currentDownloadItem: DownloadItem? = null
    private var incognito: Boolean = false
    private var xPhotoFallbackTriggered: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloadViewModel = ViewModelProvider(requireActivity())[DownloadViewModel::class.java]
        historyViewModel = ViewModelProvider(requireActivity())[HistoryViewModel::class.java]
        resultViewModel = ViewModelProvider(requireActivity())[ResultViewModel::class.java]
        commandTemplateViewModel = ViewModelProvider(requireActivity())[CommandTemplateViewModel::class.java]
        downloadCardViewModel = ViewModelProvider(requireActivity())[DownloadCardViewModel::class.java]
        formatViewModel = ViewModelProvider(requireActivity())[FormatViewModel::class.java]
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())

        val res = downloadCardViewModel.resultItem
        val dwl = downloadCardViewModel.downloadItem

        type = arguments?.getSerializable("type") as DownloadType
        disableUpdateData = arguments?.getBoolean("disableUpdateData") == true
        ignoreDuplicates = arguments?.getBoolean("ignore_duplicates") == true

        if (res == null){
            dismiss()
            return
        }
        result = res
        currentDownloadItem = dwl
        incognito = currentDownloadItem?.incognito ?: sharedPreferences.getBoolean("incognito", false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::result.isInitialized) return
        downloadCardViewModel.setResultItem(result)
        val downloadItem = runCatching {
            if (::tabLayout.isInitialized && ::fragmentAdapter.isInitialized) getDownloadItem() else null
        }.getOrNull()
        if (downloadItem != null) {
            downloadCardViewModel.setDownloadItem(downloadItem)
            arguments?.putSerializable("type", downloadItem.type)
        }
    }

    @SuppressLint("RestrictedApi", "InflateParams")
    override fun setupDialog(dialog: Dialog, style: Int) {
        super.setupDialog(dialog, style)
        view = LayoutInflater.from(context).inflate(R.layout.download_bottom_sheet, null)
        dialog.setContentView(view)
        dialog.window?.navigationBarColor = SurfaceColors.SURFACE_1.getColor(requireActivity())
        parentActivity = activity as BaseActivity
        if (!::result.isInitialized) return
        preview = DownloadMediaPreview(
            view = view.findViewById(R.id.media_preview),
            model = resultViewModel,
            scope = lifecycleScope,
            hideCover = sharedPreferences.getStringSet("hide_thumbnails", emptySet()).orEmpty().contains("home"),
            onReparse = { initUpdateData() }
        ).also {
            it.bind(result)
        }

        view.findViewById<View>(R.id.result_back).setOnClickListener { dismiss() }
        val sendToPcBtn = view.findViewById<MaterialButton>(R.id.bottomsheet_send_to_pc)
        val pairedEndpoint = DesktopLanPushClient.loadPairedEndpoint(requireContext())
        if (pairedEndpoint != null && DesktopLanPushLogic.extractMediaUrl(result.url) != null) {
            sendToPcBtn.isVisible = true
            sendToPcBtn.setOnClickListener {
                val currentUrl = DesktopLanPushLogic.extractMediaUrl(result.url)
                if (currentUrl == null) {
                    context?.applicationContext?.let {
                        Toast.makeText(it, R.string.studio_lan_push_err_link_invalid, Toast.LENGTH_SHORT).show()
                    }
                    return@setOnClickListener
                }
                sendToPcBtn.isEnabled = false
                sendToPcBtn.setText(R.string.studio_lan_push_sending)
                lifecycleScope.launch {
                    val status = DesktopLanPushClient.sendLink(pairedEndpoint, currentUrl)
                    val appCtx = context?.applicationContext
                    if (status == DesktopLanPushLogic.PushStatus.SENT) {
                        resultViewModel.cancelUpdateItemData()
                        formatViewModel.cancelUpdateFormats()
                        if (appCtx != null) {
                            Toast.makeText(appCtx, R.string.studio_lan_push_sent, Toast.LENGTH_LONG).show()
                        }
                        if (isAdded) dismissAllowingStateLoss()
                    } else {
                        val errRes = when (status) {
                            DesktopLanPushLogic.PushStatus.TOKEN_INVALID -> R.string.studio_lan_push_err_token
                            DesktopLanPushLogic.PushStatus.BAD_LINK -> R.string.studio_lan_push_err_link_invalid
                            else -> R.string.studio_lan_push_err_connect
                        }
                        if (appCtx != null) Toast.makeText(appCtx, errRes, Toast.LENGTH_LONG).show()
                        if (isAdded) {
                            sendToPcBtn.isEnabled = true
                            sendToPcBtn.setText(R.string.studio_lan_push_send_short)
                        }
                    }
                }
            }
        }
        dialog.setOnShowListener {
            val sheet = view.parent as View
            sheet.layoutParams = sheet.layoutParams.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
            BottomSheetBehavior.from(sheet).apply {
                skipCollapsed = true
                state = BottomSheetBehavior.STATE_EXPANDED
            }
        }

        tabLayout = view.findViewById(R.id.download_tablayout)
        viewPager2 = view.findViewById(R.id.download_viewpager)
        updateItem = view.findViewById(R.id.update_item)
        viewPager2.isUserInputEnabled = sharedPreferences.getBoolean("swipe_gestures_download_card", true)


        //loading shimmers
        shimmerLoading = view.findViewById(R.id.shimmer_loading_title)
        title = view.findViewById(R.id.bottom_sheet_title)
        shimmerLoadingSubtitle = view.findViewById(R.id.shimmer_loading_subtitle)

        fun cancelLoadingData() {
            lifecycleScope.launch {
                resultViewModel.cancelUpdateItemData()
                (updateItem.parent as LinearLayout).visibility = View.VISIBLE
            }
        }

        view.findViewById<View>(R.id.studio_cancel_loading).setOnClickListener { cancelLoadingData() }

        (viewPager2.getChildAt(0) as? RecyclerView)?.apply {
            isNestedScrollingEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        var commandTemplateNr = 0
        lifecycleScope.launch{
            withContext(Dispatchers.IO){
                commandTemplateNr = commandTemplateViewModel.getTotalNumber()
                if (!Patterns.WEB_URL.matcher(result.url).matches()) commandTemplateNr++
                if(commandTemplateNr <= 0){
                    (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(2)?.isClickable = true
                }
            }
        }

        //check if the item has formats and its audio-only
        val formats = result.formats
        var isAudioOnly = formats.isNotEmpty() && formats.none { !it.format_note.contains("audio") }
        if (isAudioOnly){
            (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(1)?.isClickable = true
        }

        //remove outdated player url of 1hr so it can refetch it in the cut player
        if (result.creationTime > System.currentTimeMillis() - 3600000) result.urls = ""
        val fragmentManager = parentFragmentManager
        fragmentAdapter = DownloadFragmentAdapter(
            fragmentManager,
            lifecycle,
            result,
            currentDownloadItem,
            nonSpecific = result.url.endsWith(".txt"),
            isIncognito = incognito
        )

        viewPager2.adapter = fragmentAdapter
        viewPager2.isSaveFromParentEnabled = false

        view.post {
            when(type) {
                DownloadType.audio -> {
                    tabLayout.getTabAt(0)!!.select()
                    viewPager2.setCurrentItem(0, false)
                }
                DownloadType.video -> {
                    if (isAudioOnly){
                        tabLayout.getTabAt(0)!!.select()
                        viewPager2.setCurrentItem(0, false)
                        Toast.makeText(context, getString(R.string.audio_only_item), Toast.LENGTH_SHORT).show()
                    }else{
                        tabLayout.getTabAt(1)!!.select()
                        viewPager2.setCurrentItem(1, false)
                    }
                }
                else -> {
                    tabLayout.getTabAt(2)!!.select()
                    viewPager2.postDelayed( {
                        viewPager2.setCurrentItem(2, false)
                    }, 200)
                }
            }

            //check if the item is coming from a text file
            val isCommandOnly = (type == DownloadType.command && !Patterns.WEB_URL.matcher(result.url).matches())
            if (isCommandOnly){
                (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(0)?.isClickable = false

                (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(1)?.isClickable = false

                (updateItem.parent as LinearLayout).visibility = View.GONE
            }
        }

        sharedPreferences.edit(commit = true) {
            putString("last_used_download_type",
                type.toString())
        }


        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                if (tab!!.position == 2 && commandTemplateNr == 0){
                    tabLayout.selectTab(tabLayout.getTabAt(1))
                    val s = Snackbar.make(view, getString(R.string.add_template_first), Snackbar.LENGTH_LONG)
                    val snackbarView: View = s.view
                    val snackTextView = snackbarView.findViewById<View>(com.google.android.material.R.id.snackbar_text) as TextView
                    snackTextView.maxLines = 9999999
                    s.setAction(R.string.new_template){
                        UiUtil.showCommandTemplateCreationOrUpdatingSheet(
                            item = null, context = requireActivity(), lifeCycle = this@DownloadBottomSheetDialog, commandTemplateViewModel = commandTemplateViewModel,
                            newTemplate = {
                                commandTemplateNr = 1
                                (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(2)?.isClickable = true
                                (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(2)?.alpha = 1f
                                tabLayout.selectTab(tabLayout.getTabAt(2))
                            },
                            dismissed = {

                            }
                        )
                    }
                    s.show()
                }else if (tab.position == 1 && isAudioOnly){
                    tabLayout.selectTab(tabLayout.getTabAt(0))
                    Toast.makeText(context, getString(R.string.audio_only_item), Toast.LENGTH_SHORT).show()
                }
                else{
                    viewPager2.setCurrentItem(tab.position, false)
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {
            }

            override fun onTabReselected(tab: TabLayout.Tab?) {
            }
        })

        viewPager2.registerOnPageChangeCallback(object: ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                preview?.setTab(position)
                tabLayout.selectTab(tabLayout.getTabAt(position))
                runCatching {
                    sharedPreferences.edit(commit = true) {
                        putString("last_used_download_type",
                            listOf(DownloadType.audio, DownloadType.video, DownloadType.command)[position].toString())
                    }
                    fragmentAdapter.updateWhenSwitching(viewPager2.currentItem)
                }
            }
        })

        viewPager2.setPageTransformer(BackgroundToForegroundPageTransformer())

        val shownFields = sharedPreferences.getStringSet("modify_download_card", requireContext().resources.getStringArray(R.array.modify_download_card_values).toSet())!!.toList()

        scheduleBtn = view.findViewById<MaterialButton>(R.id.bottomsheet_schedule_button)
        scheduleBtn.visibility = if(shownFields.contains("schedule")){
            View.VISIBLE
        }else{
            View.GONE
        }
        downloadBtn = view.findViewById<Button>(R.id.bottomsheet_download_button)


        scheduleBtn.setOnClickListener{
            UiUtil.showDatePicker(fragmentManager, sharedPreferences) {
                lifecycleScope.launch {
                    resultViewModel.cancelUpdateItemData()
                    formatViewModel.cancelUpdateFormats()
                }

                scheduleBtn.isEnabled = false
                downloadBtn.isEnabled = false
                val item: DownloadItem = getDownloadItem()
                item.status = DownloadRepository.Status.Scheduled.toString()
                item.downloadStartTime = it.timeInMillis
                if (item.videoPreferences.alsoDownloadAsAudio){
                    val itemsToQueue = mutableListOf<DownloadItem>()
                    itemsToQueue.add(item)

                    getAlsoAudioDownloadItem(finished = { audioDownloadItem ->
                        audioDownloadItem.downloadStartTime = it.timeInMillis
                        audioDownloadItem.status = DownloadRepository.Status.Scheduled.toString()
                        itemsToQueue.add(audioDownloadItem)

                        lifecycleScope.launch {
                            val result = withContext(Dispatchers.IO){
                                downloadViewModel.queueDownloads(itemsToQueue, ignoreDuplicates)
                            }

                            if (result.message.isNotBlank()){
                                Toast.makeText(requireContext(), result.message, Toast.LENGTH_LONG).show()
                            }

                            withContext(Dispatchers.Main){
                                handleDuplicatesAndDismiss(result.duplicateDownloadIDs)
                            }
                        }
                    })
                }else{
                    lifecycleScope.launch {
                        val result = withContext(Dispatchers.IO){
                            downloadViewModel.queueDownloads(listOf(item), ignoreDuplicates)
                        }

                        if (result.message.isNotBlank()){
                            Toast.makeText(requireContext(), result.message, Toast.LENGTH_LONG).show()
                        }

                        withContext(Dispatchers.Main){
                            handleDuplicatesAndDismiss(result.duplicateDownloadIDs)
                        }
                    }
                }

            }
        }
        downloadBtn.setOnClickListener {
            lifecycleScope.launch {
                resultViewModel.cancelUpdateItemData()
                formatViewModel.cancelUpdateFormats()
                scheduleBtn.isEnabled = false
                downloadBtn.isEnabled = false
                val item: DownloadItem = getDownloadItem()
                if (item.videoPreferences.alsoDownloadAsAudio){
                    val itemsToQueue = mutableListOf<DownloadItem>()
                    itemsToQueue.add(item)

                    getAlsoAudioDownloadItem(finished = {
                        itemsToQueue.add(it)

                        lifecycleScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                downloadViewModel.queueDownloads(itemsToQueue, ignoreDuplicates)
                            }
                            withContext(Dispatchers.Main){
                                handleDuplicatesAndDismiss(result.duplicateDownloadIDs)
                            }
                        }
                    })
                }else{
                    val result = withContext(Dispatchers.IO) {
                        downloadViewModel.queueDownloads(listOf(item), ignoreDuplicates)
                    }
                    handleDuplicatesAndDismiss(result.duplicateDownloadIDs)
                }
            }
        }

        downloadBtn.setOnLongClickListener {
            val dd = MaterialAlertDialogBuilder(requireContext())
            dd.setTitle(getString(R.string.save_for_later))
            dd.setNegativeButton(getString(R.string.cancel)) { dialogInterface: DialogInterface, _: Int -> dialogInterface.cancel() }
            dd.setPositiveButton(getString(R.string.ok)) { _: DialogInterface?, _: Int ->
                lifecycleScope.launch(Dispatchers.IO){
                    downloadViewModel.putToSaved(getDownloadItem())
                    dismiss()
                }
            }
            dd.show()
            true
        }

        val link = view.findViewById<Button>(R.id.bottom_sheet_link)
        link.visibility = if(shownFields.contains("url")){
            View.VISIBLE
        }else{
            View.GONE
        }

        if (Patterns.WEB_URL.matcher(result.url).matches()){
            link.setText(R.string.studio_open_source)
            link.setOnClickListener{
                UiUtil.openLinkIntent(requireContext(), result.url)
            }
            link.setOnLongClickListener{
                UiUtil.copyLinkToClipBoard(requireContext(), result.url)
                true
            }

            //if auto-update after the card is open is off
            if (result.title.isEmpty() && currentDownloadItem == null && sharedPreferences.getBoolean("quick_download", false)) {
                (updateItem.parent as LinearLayout).visibility = View.VISIBLE
                updateItem.setOnClickListener {
                    (updateItem.parent as LinearLayout).visibility = View.GONE
                    initUpdateData()
                }
            }else{
                (updateItem.parent as LinearLayout).visibility = View.GONE
            }

        }else{
            link.visibility = View.GONE
            (updateItem.parent as LinearLayout).visibility = View.GONE
        }

        val incognitoBtn = view.findViewById<Button>(R.id.bottomsheet_incognito)
        incognitoBtn.alpha = if (incognito) 1f else 0.65f
        incognitoBtn.setOnClickListener {
            if (incognito) {
                it.alpha = 0.65f
            }else{
                it.alpha = 1f
            }

            incognito = !incognito
            fragmentAdapter.isIncognito = incognito
            val onOff = if (incognito) getString(R.string.ok) else getString(R.string.disabled)
            Snackbar.make(incognitoBtn, "${getString(R.string.incognito)}: $onOff", Snackbar.LENGTH_SHORT).show()
        }


        //update in the background if there is no data
        if (!disableUpdateData) {
            if (arguments?.getBoolean("failureReparse") == true ||
                (result.title.isEmpty() && currentDownloadItem == null && !sharedPreferences.getBoolean("quick_download", false) && type != DownloadType.command)
            ) {
                initUpdateData()
            }else {
                val usingGenericFormatsOrEmpty = result.formats.isEmpty() || result.formats.any { it.format_note.contains("ytdlnisgeneric") }
                if (usingGenericFormatsOrEmpty && sharedPreferences.getBoolean("update_formats", false) && !sharedPreferences.getBoolean("quick_download", false)){
                    initUpdateFormats(result)
                }
            }
        }

        fun showNoResultsDialog(errMsg: String) {
            kotlin.runCatching {
                if (!isAdded) return
                UiUtil.handleNoResults(requireActivity(), errMsg,
                    url = result.url,
                    continueAnyway = true,
                    continued = {},
                    cookieFetch = {
                        val myIntent = Intent(requireContext(), WebViewActivity::class.java)
                        myIntent.putExtra("url", "https://${URL(result.url).host}")
                        cookiesFetchedResultLauncher.launch(myIntent)
                    },
                    closed = {
                        dismiss()
                    }
                )
            }
        }

        fun tryOpenXPhotoFallback(statusId: String, onNoPhotos: (() -> Unit)? = null) {
            if (xPhotoFallbackTriggered) return
            xPhotoFallbackTriggered = true
            val hostActivity = activity
            if (hostActivity == null || hostActivity.isFinishing || hostActivity.isDestroyed) {
                onNoPhotos?.invoke()
                return
            }
            Toast.makeText(hostActivity, R.string.studio_x_photo_fallback_hint, Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val xPost = runCatching { XPhotoFallbackClient.fetch(statusId) }.getOrNull()
                if (xPost != null && xPost.photos.isNotEmpty() && !hostActivity.isFinishing && !hostActivity.isDestroyed) {
                    if (hostActivity is ShareActivity) {
                        // ShareActivity finishes as soon as its NavController back stack becomes empty,
                        // so keep this sheet hidden until the X photo fallback flow finishes.
                        dialog?.hide()
                        StudioXPhotoFallbackDialog(
                            context = hostActivity,
                            owner = hostActivity,
                            post = xPost,
                            onAllDismissed = {
                                if (isAdded) dismissAllowingStateLoss()
                            }
                        ).show()
                    } else {
                        dismissAllowingStateLoss()
                        StudioXPhotoFallbackDialog(hostActivity, hostActivity, xPost).show()
                    }
                } else {
                    onNoPhotos?.invoke()
                }
            }
        }

        lifecycleScope.launch {
            resultViewModel.uiState.collect { res ->
                val errMsg = res.errorMessage ?: return@collect
                resultViewModel.uiState.update { it.copy(errorMessage = null) }

                val xStatusId = if (XPhotoFallbackParser.isNoVideoInTweetError(errMsg)) {
                    XPhotoFallbackParser.extractStatusId(result.url)
                } else null
                if (xStatusId != null) {
                    tryOpenXPhotoFallback(xStatusId) { showNoResultsDialog(errMsg) }
                } else {
                    showNoResultsDialog(errMsg)
                }
            }
        }

        lifecycleScope.launch {
            resultViewModel.updatingData.collectLatest {
                preview?.setResolving(it)
                kotlin.runCatching {
                    if (it){
                        title.visibility = View.GONE
                        shimmerLoading.visibility = View.VISIBLE
                        shimmerLoadingSubtitle.visibility = View.VISIBLE
                        (updateItem.parent as LinearLayout).visibility = View.GONE
                        downloadBtn.isEnabled = false
                        scheduleBtn.isEnabled = false
                    }else{
                        title.visibility = View.VISIBLE
                        shimmerLoading.visibility = View.GONE
                        shimmerLoadingSubtitle.visibility = View.GONE
                        downloadBtn.isEnabled = true
                        scheduleBtn.isEnabled = true
                    }
                }
            }
        }

        lifecycleScope.launch {
            resultViewModel.updateResultData.collectLatest { result ->
                if (result == null) return@collectLatest
                kotlin.runCatching {
                    lifecycleScope.launch(Dispatchers.Main) {
                        if (result.size == 1 && result[0] != null) {
                            val res = result[0]!!
                            this@DownloadBottomSheetDialog.result = res
                            preview?.bind(res)
                            fragmentAdapter.setResultItem(res)

                            title.visibility = View.VISIBLE
                            shimmerLoading.visibility = View.GONE
                            shimmerLoadingSubtitle.visibility = View.GONE

                            val usingGenericFormatsOrEmpty = res.formats.isEmpty() || res.formats.any { it.format_note.contains("ytdlnisgeneric") }
                            downloadCardViewModel.setResultItem(res)
                            if (usingGenericFormatsOrEmpty && sharedPreferences.getBoolean("update_formats", false)){
                                initUpdateFormats(res)
                            }

                        }else if (result.size > 1) {
                            val ids = result.map { it!!.id }.toLongArray()
                            if (MultiResultCardLogic.shouldUseCardList(result.size, isShareActivity = activity is ShareActivity)) {
                                findNavController().navigate(
                                    R.id.action_downloadBottomSheetDialog_to_multiResultListDialog,
                                    bundleOf(
                                        "resultIDs" to ids,
                                        "type" to type
                                    )
                                )
                            } else {
                                findNavController().navigate(
                                    R.id.action_downloadBottomSheetDialog_to_selectPlaylistItemsDialog,
                                    bundleOf("resultIDs" to ids)
                                )
                            }
                        } else if (result.isEmpty()) {
                            val xStatusId = XPhotoFallbackParser.extractStatusId(this@DownloadBottomSheetDialog.result.url)
                            if (xStatusId != null) {
                                tryOpenXPhotoFallback(xStatusId)
                            }
                        }

                        resultViewModel.updateResultData.emit(null)
                    }

                }
            }
        }

        lifecycleScope.launch {
            launch{
                downloadViewModel.alreadyExistsUiState.collectLatest { res ->
                    if (res.isNotEmpty() && activity is ShareActivity){
                        withContext(Dispatchers.Main){
                            val bundle = bundleOf(
                                Pair("duplicates", ArrayList(res))
                            )
                            delay(500)
                            findNavController().navigate(R.id.action_downloadBottomSheetDialog_to_downloadsAlreadyExistDialog2, bundle)
                        }
                        downloadViewModel.alreadyExistsUiState.value = mutableListOf()
                    }
                }
            }
        }

        lifecycleScope.launch {
            formatViewModel.formatUpdates.collect { event ->
                kotlin.runCatching {
                    when (event) {
                        is FormatViewModel.FormatUpdateEvent.Updated -> {
                            if (event.url != result.url) return@runCatching
                            val formats = event.formats
                            isAudioOnly = formats.isNotEmpty() && formats.none { !it.format_note.contains("audio") }
                            if (isAudioOnly){
                                (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(1)?.isClickable = true
                                Toast.makeText(context, getString(R.string.audio_only_item), Toast.LENGTH_SHORT).show()
                                tabLayout.getTabAt(0)!!.select()
                                viewPager2.setCurrentItem(0, false)
                            }
                            if (formats.isNotEmpty()){
                                result.formats = formats
                            }
                        }
                        is FormatViewModel.FormatUpdateEvent.Error -> {
                            // an open format sheet reports it itself
                            if (parentFragmentManager.findFragmentByTag("formatSheet") != null) return@runCatching
                            resultViewModel.uiState.update { it.copy(processing = false, errorMessage = event.message) }
                        }
                        else -> {}
                    }
                }
            }
        }
    }

    private var cookiesFetchedResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            sharedPreferences.edit().putBoolean("use_cookies", true).apply()
            updateItem.isVisible = true
            initUpdateData()
        }
    }

    private fun getDownloadItem(selectedTabPosition: Int = tabLayout.selectedTabPosition) : DownloadItem {
        return fragmentAdapter.getDownloadItem(selectedTabPosition)
    }

    private fun getAlsoAudioDownloadItem(finished: (it: DownloadItem) -> Unit) {
        try {
            val ff = fragmentAdapter.fragments[0] as DownloadAudioFragment
            getDownloadItem(1).videoPreferences.audioFormatIDs.apply {
                if (this.isNotEmpty()) {
                    ff.updateSelectedAudioFormat(this.first())
                }
            }
            finished(ff.downloadItem)
        }catch (e: Exception){
            val fragmentLifecycleCallback = object:
                FragmentManager.FragmentLifecycleCallbacks() {

                override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
                    fragmentManager?.unregisterFragmentLifecycleCallbacks(this)
                    val ff = (f as DownloadAudioFragment)
                    ff.requireView().post {
                        ff.updateSelectedAudioFormat(getDownloadItem(1).videoPreferences.audioFormatIDs.first())
                        finished(ff.downloadItem)
                    }
                    super.onFragmentStarted(fm, f)
                }


            }

            fragmentManager?.registerFragmentLifecycleCallbacks(fragmentLifecycleCallback, true)
            viewPager2.setCurrentItem(0, true)
        }
    }

    private fun initUpdateData() {
        kotlin.runCatching {
            if (result.url.isBlank()) {
                dismiss()
                return
            }
            if (resultViewModel.updatingData.value) return

            lifecycleScope.launch(Dispatchers.IO) {
                resultViewModel.updateItemData(result)
            }
        }
    }

    private fun initUpdateFormats(res: ResultItem){
        formatViewModel.updateFormats(listOf(res.url))
    }

    override fun onStop() {
        preview?.stop()
        super.onStop()
    }

    override fun onDismiss(dialog: DialogInterface) {
        preview?.stop()
        preview = null
        lifecycleScope.launch {
            resultViewModel.cancelUpdateItemData()
            formatViewModel.cancelUpdateFormats()
            super.onDismiss(dialog)
        }
    }

    private fun handleDuplicatesAndDismiss(res: List<DownloadViewModel.AlreadyExistsIDs>) {
        if (activity is ShareActivity && res.isNotEmpty()) {
            //let the lifecycle listener handle it
        }else{
            dismiss()
        }
    }
}
