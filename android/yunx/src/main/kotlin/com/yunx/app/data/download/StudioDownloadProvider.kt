/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.download

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import com.yunx.app.StudioOnboarding
import com.yunx.app.data.db.AppDatabase
import com.yunx.app.data.prefs.SettingsRepository
import com.yunx.app.data.db.DownloadTaskEntity
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class StudioDownloadProvider : ContentProvider() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observing = false

    override fun onCreate(): Boolean = true

    @Synchronized
    private fun observeTasks(context: Context, db: AppDatabase, uri: Uri) {
        if (observing) return
        observing = true
        scope.launch {
            db.invalidationTracker.createFlow("download_task").collect {
                context.contentResolver.notifyChange(uri, null)
            }
        }
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor? {
        val context = context ?: return null
        if (Binder.getCallingUid() != Process.myUid() || uri != StudioDownloadContract.tasksUri(context)) return null
        val db = AppDatabase.get(context)
        val cursor = db.downloadTaskDao().studioTaskRows()
        observeTasks(context, db, uri)
        cursor.setNotificationUri(context.contentResolver, uri)
        return cursor
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        if (Binder.getCallingUid() != Process.myUid()) return null
        when (method) {
            StudioOnboarding.STATUS -> return Bundle().apply {
                putBoolean(StudioOnboarding.COMPLETED, StudioOnboarding.localCompleted(context))
            }
            StudioOnboarding.GET_DOWNLOAD_DIRECTORY -> return Bundle().apply {
                putString(StudioOnboarding.DOWNLOAD_DIRECTORY, SettingsRepository(context).downloadDirUri)
            }
            StudioOnboarding.SET_DOWNLOAD_DIRECTORY -> {
                val uri = arg?.let(Uri::parse) ?: return null
                if (!DocumentsContract.isTreeUri(uri) || context.contentResolver.persistedUriPermissions.none {
                        it.uri == uri && it.isReadPermission && it.isWritePermission
                    }) return null
                SettingsRepository(context).downloadDirUri = uri.toString()
                return Bundle.EMPTY
            }
        }
        val id = arg?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return runBlocking(Dispatchers.IO) {
            val task = AppDatabase.get(context).downloadTaskDao().get(id) ?: return@runBlocking null
            when (method) {
                StudioDownloadContract.OPEN_FILE -> {
                    if (task.status != DownloadTaskEntity.STATUS_COMPLETED) return@runBlocking null
                    val intent = savedFileViewIntent(context, task.savePath, task.fileName) ?: return@runBlocking null
                    Bundle().apply { putParcelable(StudioDownloadContract.INTENT, intent) }
                }
                StudioDownloadContract.PAUSE, StudioDownloadContract.CANCEL, StudioDownloadContract.RESUME -> {
                    val accepted = DownloadRuntime.get(context).applyStudioAction(task, method)
                    Bundle().apply { putBoolean(StudioDownloadContract.ACCEPTED, accepted) }
                }
                else -> null
            }
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

internal fun savedFileViewIntent(context: Context, path: String, fileName: String = ""): Intent? {
    if (path.isBlank()) return null
    return runCatching {
        val uri: Uri
        val resolvedName: String
        if (path.startsWith("content://")) {
            uri = Uri.parse(path)
            resolvedName = DownloadSaver.queryUriDisplayName(context, context.contentResolver, uri)
                ?: fileName.substringAfterLast('/')
        } else {
            val file = File(path)
            if (!file.exists()) return null
            uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            resolvedName = file.name.ifBlank { fileName.substringAfterLast('/') }
        }
        val providerMime = if (path.startsWith("content://")) {
            runCatching { context.contentResolver.getType(uri) }.getOrNull()
                ?.takeIf { it.isNotBlank() && it != "*/*" && it != "application/octet-stream" }
        } else {
            null
        }
        val fallbackMime = DownloadSaver.mimeOf(resolvedName)
        val mime = when {
            providerMime != null -> providerMime
            fallbackMime != "application/octet-stream" -> fallbackMime
            else -> "*/*"
        }
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }.getOrNull()
}
