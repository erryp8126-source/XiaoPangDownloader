package com.deniscerri.ytdl.ui.home

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.databinding.StudioFavoriteRowBinding
import com.deniscerri.ytdl.databinding.StudioFavoritesBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

internal class StudioFavoritesDialog(
    private val context: Context,
    private val owner: LifecycleOwner,
    route: LinkRouter.Result,
    private val open: (String) -> Unit
) : DefaultLifecycleObserver {
    private val current = StudioFavorites.target(route)
    private val store = StudioFavoriteStore(context)
    private val ui = StudioFavoritesBinding.inflate(LayoutInflater.from(context))
    private val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.studio_fav_title)
        .setView(ui.root)
        .setNegativeButton(android.R.string.cancel, null)
        .create()
    private var editor: AlertDialog? = null
    private var items = emptyList<StudioFavorite>()
    private var shown = emptyList<StudioFavorite>()
    private var busy = false
    private val dates = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    private val sources = mutableMapOf<String, String>()

    private fun source(target: String) = sources.getOrPut(target) {
        when (val route = LinkRouter.route(target)) {
            is LinkRouter.Result.YtDlp -> route.host
            is LinkRouter.Result.Yunx.Magnet -> context.getString(R.string.studio_magnet_clip)
            is LinkRouter.Result.Yunx -> route.host ?: context.getString(R.string.studio_cloud_clip)
            is LinkRouter.Result.Invalid -> context.getString(R.string.studio_link_fallback)
        }
    }

    fun show() {
        owner.lifecycle.addObserver(this)
        dialog.setOnDismissListener {
            editor?.dismiss()
            owner.lifecycle.removeObserver(this)
        }
        ui.savedLinks.adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView?.let { StudioFavoriteRowBinding.bind(it) }
                    ?: StudioFavoriteRowBinding.inflate(LayoutInflater.from(context), parent, false)
                val item = getItem(position)
                val origin = source(item.target)
                val date = dates.format(Date(item.added))
                row.linkName.text = item.name.ifBlank { origin }
                row.linkDetail.text = if (item.name.isBlank()) date else "$origin · $date"
                row.openLink.setOnClickListener {
                    if (!busy) {
                        dialog.dismiss()
                        open(item.target)
                    }
                }
                row.editLink.setOnClickListener { if (!busy) edit(item.target, item) }
                return row.root
            }
        }
        ui.searchLinks.doAfterTextChanged { render() }
        ui.saveCurrent.setOnClickListener {
            if (!busy && current != null) edit(current, items.find { it.target == current })
        }
        dialog.show()
        update()
    }

    private fun render() {
        val query = ui.searchLinks.text.toString()
        shown = items.filter { StudioFavorites.matches(it.name, source(it.target), query) }
        (ui.savedLinks.adapter as BaseAdapter).notifyDataSetChanged()
        ui.savedLinks.isVisible = shown.isNotEmpty()
        ui.emptyLinks.isVisible = shown.isEmpty()
        ui.emptyLinks.setText(if (items.isEmpty()) R.string.studio_fav_empty else R.string.studio_fav_no_match)
        // Leave vertical room for matches while the keyboard is open on short screens.
        ui.saveCurrent.isVisible = current != null &&
            (query.isBlank() || context.resources.configuration.screenHeightDp >= 600)
        ui.saveCurrent.setText(if (items.any { it.target == current }) R.string.studio_fav_saved else R.string.studio_fav_add)
    }

    private fun update(change: ((List<StudioFavorite>) -> List<StudioFavorite>)? = null) {
        busy = true
        ui.searchLinks.isEnabled = false
        ui.saveCurrent.isEnabled = false
        owner.lifecycleScope.launch {
            try {
                items = store.access(change)
                if (!dialog.isShowing) return@launch
                if (change != null) ui.searchLinks.text.clear()
                render()
                ui.savedLinks.setSelection(0)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (change == null) dialog.dismiss()
                Toast.makeText(context, R.string.studio_fav_error, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
                ui.searchLinks.isEnabled = true
                ui.saveCurrent.isEnabled = true
            }
        }
    }

    private fun edit(target: String, existing: StudioFavorite?) {
        val name = EditText(context).apply {
            setSingleLine()
            isSaveEnabled = false
            hint = context.getString(R.string.studio_fav_name)
            setText(existing?.name)
            setSelection(text.length)
        }
        val padding = context.resources.getDimensionPixelSize(R.dimen.studio_token_space_lg)
        val field = FrameLayout(context).apply {
            setPadding(padding, padding, padding, 0)
            addView(name, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        editor = MaterialAlertDialogBuilder(context)
            .setTitle(source(target))
            .setView(field)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.studio_fav_save) { _, _ ->
                val item = StudioFavorite(target, name.text.toString().trim(), System.currentTimeMillis())
                update { StudioFavorites.save(it, item) }
            }.apply {
                if (existing != null) setNeutralButton(R.string.studio_fav_remove) { _, _ ->
                    editor = MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.studio_fav_confirm)
                        .setMessage(existing.name.ifBlank { source(target) })
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.studio_fav_remove) { _, _ ->
                            update { list -> list.filterNot { it.target == target } }
                        }.show()
                }
            }.show()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        editor?.dismiss()
        dialog.dismiss()
    }
}
