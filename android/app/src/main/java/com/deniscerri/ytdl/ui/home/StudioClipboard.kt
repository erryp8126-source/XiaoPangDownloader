package com.deniscerri.ytdl.ui.home

import android.content.ClipboardManager
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import androidx.core.content.edit
import java.security.MessageDigest

internal class StudioClipboardReader {
    private var timestamp: Long? = null
    private var text: String? = null

    fun read(clipboard: ClipboardManager?): String? {
        val manager = clipboard ?: return null
        val description = manager.primaryClipDescription
        if (description == null || !description.hasMimeType("text/*")) {
            timestamp = null
            text = null
            return null
        }
        val updated = if (Build.VERSION.SDK_INT >= 26) description.timestamp.takeIf { it > 0 } else null
        if (updated != null && updated == timestamp) return text

        val clip = manager.primaryClip ?: return null
        timestamp = updated
        text = if (clip.itemCount > 0) {
            val item = clip.getItemAt(0)
            (item.text?.toString() ?: item.uri?.toString())?.trim()?.takeIf(String::isNotEmpty)
        } else null
        return text
    }
}

internal class StudioClipboardHistory(private val preferences: SharedPreferences) {
    private var fingerprints = when (val value = preferences.all[KEY]) {
        is String -> value.lineSequence().filter(String::isNotBlank).toList().takeLast(LIMIT)
        is Set<*> -> value.filterIsInstance<String>().takeLast(LIMIT)
        else -> emptyList()
    }

    init {
        // Earlier builds stored an unordered set. Preserve up to the limit on migration.
        if (preferences.all[KEY] is Set<*>) persist()
    }

    fun contains(text: String): Boolean = fingerprint(text) in fingerprints

    fun remember(text: String) {
        fingerprints = rememberClipboardFingerprint(fingerprints, fingerprint(text))
        persist()
    }

    private fun persist() {
        preferences.edit { putString(KEY, fingerprints.joinToString("\n")) }
    }

    private fun fingerprint(text: String): String = Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)),
        Base64.NO_WRAP
    )

    private companion object {
        const val KEY = "studio_seen_clipboard"
    }
}

private const val LIMIT = 50

internal fun rememberClipboardFingerprint(recent: List<String>, fingerprint: String): List<String> =
    (recent.filterNot { it == fingerprint } + fingerprint).takeLast(LIMIT)
