package com.deniscerri.ytdl.ui.downloads

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.os.BundleCompat
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_COMPLETED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_DOWNLOADING
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_FAILED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_PAUSED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_PENDING
import com.yunx.app.data.download.StudioDownloadContract as Contract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal class YunxTaskClient(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val uri = Contract.tasksUri(context)

    fun observe(): Flow<List<YunxTask>?> = changes().map { load() }

    private fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(uri, false, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.buffer(Channel.CONFLATED)

    private suspend fun load(): List<YunxTask>? = withContext(Dispatchers.IO) {
        runCatching {
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(Contract.ID)
                val name = cursor.getColumnIndexOrThrow(Contract.NAME)
                val status = cursor.getColumnIndexOrThrow(Contract.STATUS)
                val received = cursor.getColumnIndexOrThrow(Contract.RECEIVED)
                val size = cursor.getColumnIndexOrThrow(Contract.SIZE)
                val hasFile = cursor.getColumnIndexOrThrow(Contract.HAS_FILE)
                val error = cursor.getColumnIndexOrThrow(Contract.ERROR)
                buildList {
                    while (cursor.moveToNext()) {
                        add(YunxTask(
                            id = cursor.getLong(id),
                            name = cursor.getString(name),
                            status = cursor.getInt(status),
                            received = cursor.getLong(received),
                            size = cursor.getLong(size),
                            hasFile = cursor.getInt(hasFile) != 0,
                            error = cursor.getString(error).orEmpty()
                        ))
                    }
                }
            }
        }.getOrNull()
    }

    suspend fun change(task: YunxTask, action: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            resolver.call(uri, action, task.id.toString(), null)?.getBoolean(Contract.ACCEPTED) == true
        }.getOrDefault(false)
    }

    suspend fun open(task: YunxTask): Intent? = withContext(Dispatchers.IO) {
        runCatching {
            resolver.call(uri, Contract.OPEN_FILE, task.id.toString(), null)?.let {
                BundleCompat.getParcelable(it, Contract.INTENT, Intent::class.java)
            }
        }.getOrNull()
    }
}

internal data class YunxTask(
    val id: Long,
    val name: String,
    val status: Int,
    val received: Long,
    val size: Long,
    val hasFile: Boolean,
    val error: String = ""
) {
    val page: DownloadQueueMainFragment.Page?
        get() = when (status) {
            STATUS_DOWNLOADING, STATUS_PAUSED -> DownloadQueueMainFragment.Page.ACTIVE
            STATUS_PENDING -> DownloadQueueMainFragment.Page.QUEUED
            STATUS_COMPLETED -> DownloadQueueMainFragment.Page.COMPLETED
            STATUS_FAILED -> DownloadQueueMainFragment.Page.FAILED
            else -> null
        }

    val progress: Int?
        get() = if (size > 0) (received.toDouble() / size * 100).coerceIn(0.0, 100.0).toInt() else null
}
