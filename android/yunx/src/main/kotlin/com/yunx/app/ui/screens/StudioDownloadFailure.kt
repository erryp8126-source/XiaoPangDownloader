/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.ui.screens

import android.content.Context
import android.content.Intent

/** The embedding app may supply presentation for YunX's existing download errors. */
object StudioDownloadFailure {
    data class Presentation(
        val summary: String,
        val detailsLabel: String,
        val allowRetry: Boolean,
        val showDetails: () -> Unit,
    )
    data class NotificationInfo(val summary: String, val detailsLabel: String, val action: Pair<String, Intent>?)

    var present: ((Context, String, () -> Unit) -> Presentation)? = null
    var notification: ((Context, String) -> NotificationInfo)? = null
}
