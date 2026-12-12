package com.deniscerri.ytdl.ui.adapter

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.view.ContextThemeWrapper
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.ui.downloadcard.StudioFormatCurator
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.card.MaterialCardView

class FormatAdapter(
    private val onItemClickListener: OnItemClickListener,
    private val activity: Activity
) : ListAdapter<Format, FormatAdapter.ViewHolder>(
    AsyncDifferConfig.Builder(DIFF_CALLBACK).build()
) {
    var selectedVideoFormat: Format? = null
    var selectedSingleAudioFormat: Format? = null
    val selectedAudioFormats: MutableList<Format> = mutableListOf()

    var recommendedFormatId: String? = null
    var suspiciousApproxIds: Set<String> = emptySet()
    var hasSeparateAudio: Boolean = false
    var isAudioOnlyMode: Boolean = false
    private var canMultiSelectAudio: Boolean = false

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val item: MaterialCardView = itemView.findViewById(R.id.format_card_constraintLayout)
    }

    fun setCanMultiSelectAudio(enabled: Boolean) {
        canMultiSelectAudio = enabled
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val themedContext = ContextThemeWrapper(parent.context, R.style.StudioTheme)
        val cardView = LayoutInflater.from(themedContext)
            .inflate(R.layout.format_item, parent, false)
        return ViewHolder(cardView)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position) ?: return
        val card = holder.item
        val isSelected = when {
            isAudioOnlyMode -> selectedSingleAudioFormat?.format_id == item.format_id
            canMultiSelectAudio && !StudioFormatCurator.isVideo(item) ->
                selectedAudioFormats.any { it.format_id == item.format_id }
            else -> selectedVideoFormat?.format_id == item.format_id
        }

        UiUtil.populateFormatCard(
            context = card.context,
            formatCard = card,
            chosenFormat = item,
            audioFormats = null,
            showSize = true,
            isRecommended = item.format_id == recommendedFormatId,
            isSuspiciousApprox = item.format_id in suspiciousApproxIds,
            hasSeparateAudio = hasSeparateAudio,
            isSelected = isSelected
        )
        card.isChecked = isSelected

        card.setOnClickListener {
            when {
                isAudioOnlyMode -> {
                    if (isSelected) {
                        onItemClickListener.onItemSelect(item, null)
                    } else {
                        selectedSingleAudioFormat = item
                        notifyDataSetChanged()
                        onItemClickListener.onSelectionChanged(item)
                    }
                }
                !canMultiSelectAudio -> {
                    if (isSelected) {
                        onItemClickListener.onItemSelect(item, null)
                    } else {
                        selectedVideoFormat = item
                        notifyDataSetChanged()
                        onItemClickListener.onSelectionChanged(item)
                    }
                }
                else -> {
                    if (StudioFormatCurator.isVideo(item)) {
                        if (isSelected) {
                            onItemClickListener.onItemSelect(item, selectedAudioFormats.toList())
                        } else {
                            selectedVideoFormat = item
                            notifyDataSetChanged()
                            onItemClickListener.onSelectionChanged(item)
                        }
                    } else {
                        val existingIdx = selectedAudioFormats.indexOfFirst { it.format_id == item.format_id }
                        if (existingIdx >= 0) {
                            selectedAudioFormats.removeAt(existingIdx)
                        } else {
                            selectedAudioFormats.add(item)
                        }
                        notifyDataSetChanged()
                        onItemClickListener.onSelectionChanged(item)
                    }
                }
            }
        }

        card.setOnLongClickListener {
            UiUtil.showFormatDetails(item, activity)
            true
        }
    }

    interface OnItemClickListener {
        fun onItemSelect(item: Format, audioFormats: List<Format>?)
        fun onSelectionChanged(item: Format) {}
    }

    companion object {
        private val DIFF_CALLBACK: DiffUtil.ItemCallback<Format> = object : DiffUtil.ItemCallback<Format>() {
            override fun areItemsTheSame(oldItem: Format, newItem: Format): Boolean {
                return oldItem.format_id == newItem.format_id && oldItem.format_note == newItem.format_note
            }

            override fun areContentsTheSame(oldItem: Format, newItem: Format): Boolean {
                return oldItem.format_id == newItem.format_id &&
                    oldItem.format_note == newItem.format_note &&
                    oldItem.filesize == newItem.filesize &&
                    oldItem.vcodec == newItem.vcodec &&
                    oldItem.acodec == newItem.acodec &&
                    oldItem.protocol == newItem.protocol
            }
        }
    }
}
