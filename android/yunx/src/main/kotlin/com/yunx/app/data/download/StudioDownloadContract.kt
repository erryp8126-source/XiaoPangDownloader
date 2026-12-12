/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.download

import android.content.Context
import android.net.Uri

object StudioDownloadContract {
    const val ID = "id"
    const val NAME = "fileName"
    const val RECEIVED = "downloadedSize"
    const val SIZE = "totalSize"
    const val STATUS = "status"
    const val HAS_FILE = "hasFile"
    const val ERROR = "errorMsg"
    const val OPEN_FILE = "open_file"
    const val PAUSE = "pause"
    const val RESUME = "resume"
    const val CANCEL = "cancel"
    const val INTENT = "intent"
    const val ACCEPTED = "accepted"

    fun tasksUri(context: Context): Uri =
        Uri.parse("content://${context.packageName}.yunx.downloads/tasks")
}
