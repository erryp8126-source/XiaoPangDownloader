package com.deniscerri.ytdl.ui.home

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Material 3 dialog for handling 2+ pasted links on Android Home:
 * allows batch queueing yt-dlp links or saving all selected links to Favorites.
 */
internal class StudioMultiLinkDialog(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val entries: List<StudioMultiLinkExtractor.ExtractedEntry>,
    private val downloadType: DownloadType,
    private val downloads: DownloadViewModel,
    private val onDoneFeedback: (String) -> Unit,
) : DefaultLifecycleObserver {

    private val selectedIndices = entries.indices.toMutableSet()
    private val checkboxes = mutableMapOf<Int, CheckBox>()
    private var toggleAllBtn: MaterialButton? = null
    private var dialog: AlertDialog? = null
    private var busy = false
    private var updatingChecks = false

    fun show() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        val summaryText = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = context.getString(R.string.studio_multi_link_summary, entries.size)
            textSize = 13f
        }
        headerRow.addView(summaryText)

        val toggleBtn = MaterialButton(context, null, android.R.attr.borderlessButtonStyle).apply {
            textSize = 12f
            minHeight = dp(36)
            setOnClickListener {
                if (busy) return@setOnClickListener
                val selectAll = selectedIndices.size < entries.size
                updatingChecks = true
                selectedIndices.clear()
                if (selectAll) entries.indices.forEach { selectedIndices.add(it) }
                checkboxes.forEach { (idx, cb) -> cb.isChecked = idx in selectedIndices }
                updatingChecks = false
                updateButtons()
            }
        }
        toggleAllBtn = toggleBtn
        headerRow.addView(toggleBtn)
        root.addView(headerRow)

        val listCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        entries.forEachIndexed { idx, entry ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val cb = CheckBox(context).apply {
                isChecked = true
                setOnCheckedChangeListener { _, checked ->
                    if (updatingChecks) return@setOnCheckedChangeListener
                    if (checked) selectedIndices.add(idx) else selectedIndices.remove(idx)
                    updateButtons()
                }
            }
            checkboxes[idx] = cb
            row.addView(cb)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4)
                }
                setOnClickListener { cb.toggle() }
            }
            val badge = if (entry.engine == StudioMultiLinkExtractor.TargetEngine.YUNX) {
                "${entry.host} · YunX"
            } else {
                entry.host
            }
            textCol.addView(TextView(context).apply {
                text = badge
                textSize = 13.5f
            })
            textCol.addView(TextView(context).apply {
                text = entry.url
                textSize = 11.5f
                alpha = 0.72f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            })
            row.addView(textCol)
            listCol.addView(row)
        }

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(listCol)
        }
        root.addView(scroll)

        val built = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.studio_multi_link_title)
            .setView(root)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.studio_multi_link_save_fav, null)
            .setPositiveButton(context.getString(R.string.studio_multi_link_enqueue, selectedIndices.size), null)
            .create()

        dialog = built
        owner.lifecycle.addObserver(this)
        built.setOnDismissListener { owner.lifecycle.removeObserver(this) }
        built.setOnShowListener {
            updateButtons()

            built.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (busy || selectedIndices.isEmpty()) return@setOnClickListener
                val picked = entries.filterIndexed { idx, _ -> idx in selectedIndices }
                busy = true
                updateButtons()
                owner.lifecycleScope.launch {
                    val appCtx = context.applicationContext
                    try {
                        val store = StudioFavoriteStore(appCtx)
                        var added = 0
                        store.access { existing ->
                            var current = existing
                            val now = System.currentTimeMillis()
                            for (item in picked) {
                                val target = StudioFavorites.target(item.route) ?: continue
                                if (current.none { it.target == target }) {
                                    current = StudioFavorites.save(current, StudioFavorite(target, "", now))
                                    added++
                                }
                            }
                            current
                        }
                        val msg = if (added > 0) {
                            appCtx.getString(R.string.studio_multi_link_fav_saved, added)
                        } else {
                            appCtx.getString(R.string.studio_multi_link_fav_exists)
                        }
                        if (built.isShowing) built.dismiss()
                        onDoneFeedback(msg)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(appCtx, R.string.studio_fav_error, Toast.LENGTH_LONG).show()
                        busy = false
                        if (built.isShowing) updateButtons()
                    }
                }
            }

            built.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (busy || selectedIndices.isEmpty()) return@setOnClickListener
                val picked = entries.filterIndexed { idx, _ -> idx in selectedIndices }
                val ytdlpEntries = picked.filter { it.engine == StudioMultiLinkExtractor.TargetEngine.YT_DLP }
                val yunxCount = picked.size - ytdlpEntries.size
                if (ytdlpEntries.isEmpty()) {
                    Toast.makeText(context, R.string.studio_multi_link_yunx_only_hint, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                busy = true
                built.getButton(AlertDialog.BUTTON_POSITIVE).text = context.getString(R.string.studio_multi_state_queuing)
                updateButtons()

                owner.lifecycleScope.launch {
                    val appCtx = context.applicationContext
                    try {
                        var queued = 0
                        var skipped = 0
                        var failed = 0
                        withContext(Dispatchers.IO) {
                            for (item in ytdlpEntries) {
                                try {
                                    val dl = downloads.createDownloadItemFromResult(null, item.url, downloadType)
                                    val res = downloads.queueDownloads(
                                        listOf(dl),
                                        ignoreDuplicates = false,
                                        emitAlreadyExistsUi = false
                                    )
                                    if (res.duplicateDownloadIDs.isNotEmpty()) {
                                        downloads.deleteDownloadsByIds(res.duplicateDownloadIDs.map { it.downloadItemID })
                                        skipped++
                                    } else if (res.message.isNotBlank()) {
                                        failed++
                                    } else {
                                        queued++
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    failed++
                                }
                            }
                        }
                        val msg = if (yunxCount > 0) {
                            appCtx.getString(R.string.studio_multi_link_enqueue_summary_yunx, queued, skipped, failed, yunxCount)
                        } else {
                            appCtx.getString(R.string.studio_multi_link_enqueue_summary, queued, skipped, failed)
                        }
                        if (built.isShowing) built.dismiss()
                        onDoneFeedback(msg)
                    } catch (e: CancellationException) {
                        throw e
                    } finally {
                        busy = false
                        if (built.isShowing) updateButtons()
                    }
                }
            }
        }
        built.show()
    }

    private fun updateButtons() {
        val count = selectedIndices.size
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            isEnabled = !busy && count > 0
            if (!busy) text = context.getString(R.string.studio_multi_link_enqueue, count)
        }
        dialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = !busy && count > 0
        toggleAllBtn?.setText(
            if (count >= entries.size) R.string.studio_multi_clear_selection
            else R.string.studio_multi_select_all
        )
    }

    override fun onDestroy(owner: LifecycleOwner) {
        dialog?.dismiss()
    }
}
