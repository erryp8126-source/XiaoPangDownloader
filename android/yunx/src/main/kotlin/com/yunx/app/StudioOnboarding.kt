/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.yunx.app.data.download.StudioDownloadContract
import com.yunx.app.ui.theme.StudioAppearance

object StudioOnboarding {
    const val STATUS = "onboarding_status"
    const val COMPLETED = "onboarding_completed"
    const val GET_DOWNLOAD_DIRECTORY = "get_onboarding_download_directory"
    const val SET_DOWNLOAD_DIRECTORY = "onboarding_download_directory"
    const val DOWNLOAD_DIRECTORY = "download_directory"

    private const val PREFS = "yunx_prefs"
    private const val LEGACY_COMPLETED = "onboarding_shown"
    private const val HOST_WELCOME = "com.deniscerri.ytdl.ui.welcome.WelcomeActivity"
    private const val NEXT_INTENT = "welcome_next_intent"

    fun localCompleted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(LEGACY_COMPLETED, false)

    fun rememberHostCompletion(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(LEGACY_COMPLETED, true).apply()
    }

    fun hostCompleted(context: Context): Boolean? = runCatching {
        context.contentResolver.call(StudioAppearance.uri(context), STATUS, null, null)?.getBoolean(COMPLETED)
    }.getOrNull()

    fun legacyYunxCompleted(context: Context): Boolean = runCatching {
        context.contentResolver.call(StudioDownloadContract.tasksUri(context), STATUS, null, null)
            ?.getBoolean(COMPLETED) == true
    }.getOrDefault(false)

    fun yunxDownloadDirectory(context: Context): String? = runCatching {
        context.contentResolver.call(StudioDownloadContract.tasksUri(context), GET_DOWNLOAD_DIRECTORY, null, null)
            ?.getString(DOWNLOAD_DIRECTORY)
    }.getOrNull()

    fun setYunxDownloadDirectory(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.call(StudioDownloadContract.tasksUri(context), SET_DOWNLOAD_DIRECTORY, uri.toString(), null) != null
    }.getOrDefault(false)

    internal fun hostWelcome(context: Context, next: Intent) =
        Intent().setClassName(context.packageName, HOST_WELCOME)
            .putExtra(NEXT_INTENT, next)
}
