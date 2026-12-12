package com.deniscerri.ytdl.ui.adapter

import android.app.Activity
import android.content.SharedPreferences
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AlreadyExistsItem
import com.squareup.picasso.Picasso
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.card.MaterialCardView

class AlreadyExistsAdapter(onItemClickListener: OnItemClickListener, activity: Activity) : ListAdapter<AlreadyExistsItem, AlreadyExistsAdapter.ViewHolder>(AsyncDifferConfig.Builder(
    DIFF_CALLBACK
).build()) {
    data class ExistingTask(val title: String, val thumb: String, val status: Int, val url: String)
    var existingTasks: Map<Long, ExistingTask> = emptyMap()

    private val onItemClickListener: OnItemClickListener
    private val activity: Activity
    private val sharedPreferences: SharedPreferences

    init {
        this.onItemClickListener = onItemClickListener
        this.activity = activity
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(activity)
    }

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val cardView: MaterialCardView

        init {
            cardView = itemView.findViewById(R.id.download_card_view)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val cardView = LayoutInflater.from(parent.context)
            .inflate(R.layout.already_exists_item, parent, false)
        return ViewHolder(cardView)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val alreadyExistsItem = getItem(position) ?: return
        val card = holder.cardView
        card.tag = alreadyExistsItem.downloadItem.id.toString()
        val item = alreadyExistsItem.downloadItem

        val existing = existingTasks[item.id]
        val thumbnail = card.findViewById<ImageView>(R.id.downloads_image_view)
        val hideThumb = sharedPreferences.getStringSet("hide_thumbnails", emptySet()).orEmpty().contains("queue")
        val icon = if (item.type == DownloadType.audio) R.drawable.ic_music else R.drawable.ic_video
        val image = existing?.thumb.orEmpty().ifBlank { item.thumb }
        val picasso = Picasso.get()
        picasso.cancelRequest(thumbnail)
        thumbnail.setImageResource(icon)
        if (!hideThumb && image.isNotBlank()) {
            picasso.load(image).placeholder(icon).error(icon).fit().centerInside().into(thumbnail)
        }
        card.findViewById<TextView>(R.id.title).text = existing?.title.orEmpty().ifBlank { item.title.ifBlank { item.url } }
        val status = existing?.status ?: R.string.studio_archive
        card.findViewById<TextView>(R.id.studio_task_status).apply {
            setText(status)
            val color = when (status) {
                R.string.studio_done -> R.color.studio_result_success
                R.string.paused -> R.color.studio_result_warning
                else -> R.color.studio_result_muted
            }
            setTextColor(context.getColor(color))
        }

        val menu = card.findViewById<View>(R.id.options)
        menu.isVisible = true
        menu.setOnClickListener {
            val popup = PopupMenu(activity, it)
            popup.menuInflater.inflate(R.menu.already_exists_menu, popup.menu)
            if (Build.VERSION.SDK_INT > 27) popup.menu.setGroupDividerEnabled(true)

            popup.setOnMenuItemClickListener { m ->
                when(m.itemId){
                    R.id.edit -> {
                        onItemClickListener.onEditItem(alreadyExistsItem, position)
                        popup.dismiss()
                    }
                    R.id.delete -> {
                        onItemClickListener.onDeleteItem(alreadyExistsItem, position)
                        popup.dismiss()
                    }
                    R.id.copy_url -> {
                        UiUtil.copyLinkToClipBoard(activity, item.url)
                        popup.dismiss()
                    }
                }
                true
            }

            popup.show()

        }

        card.setOnLongClickListener {
            onItemClickListener.onDeleteItem(alreadyExistsItem, position)
            true
        }

        card.setOnClickListener { onItemClickListener.onViewExisting(alreadyExistsItem) }

    }

    interface OnItemClickListener {
        fun onEditItem(alreadyExistsItem: AlreadyExistsItem, position: Int)
        fun onDeleteItem(alreadyExistsItem: AlreadyExistsItem, position: Int)
        fun onViewExisting(item: AlreadyExistsItem)
    }

    companion object {
        private val DIFF_CALLBACK: DiffUtil.ItemCallback<AlreadyExistsItem> = object : DiffUtil.ItemCallback<AlreadyExistsItem>() {
            override fun areItemsTheSame(oldItem: AlreadyExistsItem, newItem: AlreadyExistsItem): Boolean {
                return oldItem.downloadItem.id == newItem.downloadItem.id
            }

            override fun areContentsTheSame(oldItem: AlreadyExistsItem, newItem: AlreadyExistsItem): Boolean {
                return oldItem.downloadItem.id == newItem.downloadItem.id && oldItem.downloadItem.title == newItem.downloadItem.title && oldItem.downloadItem.author == newItem.downloadItem.author && oldItem.downloadItem.thumb == newItem.downloadItem.thumb
            }
        }
    }
}
