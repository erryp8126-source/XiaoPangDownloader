package com.deniscerri.ytdl.ui.downloads

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.DownloadFailure.Source.YUNX
import com.deniscerri.ytdl.util.DownloadFailureUi
import com.deniscerri.ytdl.util.FileUtil
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_COMPLETED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_DOWNLOADING
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_FAILED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_PAUSED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_PENDING

internal class YunxTaskAdapter(private val onClick: (View, YunxTask) -> Unit) :
    ListAdapter<YunxTask, YunxTaskAdapter.Holder>(Diff) {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.studio_task_title)
        val detail: TextView = view.findViewById(R.id.studio_task_detail)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.studio_yunx_download_row, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val task = getItem(position)
        val context = holder.itemView.context
        val label = context.getString(when (task.status) {
            STATUS_PENDING -> R.string.studio_queued_tab
            STATUS_DOWNLOADING -> R.string.running
            STATUS_PAUSED -> R.string.paused
            STATUS_COMPLETED -> R.string.studio_completed
            STATUS_FAILED -> R.string.errored
            else -> R.string.downloads
        })
        holder.title.text = task.name
        holder.detail.text = when {
            task.status == STATUS_COMPLETED && task.size > 0 ->
                context.getString(R.string.studio_task_detail, label, FileUtil.convertFileSize(task.size))
            task.progress != null && task.status != STATUS_FAILED ->
                context.getString(R.string.studio_task_progress, label, task.progress)
            task.status == STATUS_FAILED && task.error.isNotBlank() ->
                DownloadFailureUi(task.error, YUNX).summary(context)
            else -> label
        }
        holder.itemView.setOnClickListener { onClick(it, task) }
    }

    private object Diff : DiffUtil.ItemCallback<YunxTask>() {
        override fun areItemsTheSame(oldItem: YunxTask, newItem: YunxTask) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: YunxTask, newItem: YunxTask) = oldItem == newItem
    }
}
