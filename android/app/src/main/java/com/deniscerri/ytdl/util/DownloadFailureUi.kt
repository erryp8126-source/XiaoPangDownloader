package com.deniscerri.ytdl.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.view.ContextThemeWrapper
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.DownloadFailure.Action
import com.deniscerri.ytdl.util.DownloadFailure.Source
import com.deniscerri.ytdl.util.DownloadFailure.Type
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.yunx.app.MainActivity as YunxActivity

internal class DownloadFailureUi(
    val raw: String,
    private val source: Source,
    private val proxyConfigured: Boolean = true,
) {
    val sanitizedRaw: String = DownloadFailure.sanitizeDetail(raw)
    private val classification = DownloadFailure.classify(raw, source, proxyConfigured)
    val type get() = classification.type
    val actions get() = classification.actions
    val allowRetry get() = type != Type.UNAVAILABLE && type != Type.PRIVATE && type != Type.REGION

    fun summary(context: Context): String = summary(context.resources)

    fun summary(resources: android.content.res.Resources): String {
        val text = when (classification.type) {
            Type.CONNECTION -> if (source == Source.YUNX || !proxyConfigured) R.string.studio_failure_direct else R.string.studio_failure_connection
            Type.TIMEOUT -> R.string.studio_failure_timeout
            Type.LINK_REJECTED -> R.string.studio_failure_link
            Type.RATE_LIMITED -> R.string.studio_failure_rate
            Type.SERVER -> R.string.studio_failure_server
            Type.LOGIN -> if (source == Source.YUNX) R.string.studio_failure_account else R.string.studio_failure_cookies
            Type.NO_SPACE -> R.string.studio_failure_no_space
            Type.NO_WRITE_PERMISSION -> R.string.studio_failure_no_write
            Type.STORAGE -> R.string.studio_failure_storage
            Type.UNAVAILABLE -> R.string.studio_failure_unavailable
            Type.PRIVATE -> R.string.studio_failure_private
            Type.REGION -> R.string.studio_failure_region
            Type.OTHER -> return sanitizedRaw.ifBlank { resources.getString(R.string.failed_download) }
        }
        return resources.getString(text)
    }

    fun label(action: Action): Int = when (action) {
        Action.PROXY_SETTINGS -> R.string.studio_go_proxy
        Action.CHECK_PROXY -> R.string.studio_failure_check_proxy
        Action.RETRY -> if (classification.type == Type.SERVER) R.string.studio_failure_retry_later else R.string.retry
        Action.REPARSE -> R.string.studio_failure_reparse
        Action.COOKIES -> R.string.studio_failure_open_cookies
        Action.YUNX_ACCOUNT -> R.string.studio_failure_open_account
        Action.STORAGE_SETTINGS -> R.string.studio_failure_open_storage
    }

    fun perform(
        context: Context,
        action: Action,
        retry: (() -> Unit)?,
        reparse: (() -> Unit)?,
    ) {
        when (action) {
            Action.RETRY -> retry?.invoke()
            Action.REPARSE -> reparse?.invoke()
            else -> context.startActivity(yunxIntent(context, action) ?: intent(context, action))
        }
    }

    fun yunxIntent(context: Context, action: Action): Intent? {
        if (source != Source.YUNX) return null
        return when (action) {
            Action.YUNX_ACCOUNT -> YunxActivity.openSection(context, YunxActivity.Section.ACCOUNTS)
            Action.STORAGE_SETTINGS -> YunxActivity.openSection(context, YunxActivity.Section.DOWNLOAD)
            Action.REPARSE -> YunxActivity.openResolve(context)
            else -> null
        }
    }

    fun details(context: Context, retry: (() -> Unit)? = null, reparse: (() -> Unit)? = null) {
        val dialogContext = if (source == Source.YUNX) ContextThemeWrapper(context, R.style.StudioTheme) else context
        val detailText = sanitizedRaw
        val builder = MaterialAlertDialogBuilder(dialogContext)
            .setTitle(R.string.studio_failure_details)
            .setMessage(summary(context).let { if (it == detailText || detailText.isBlank()) it else "$it\n\n$detailText" })
            .setNeutralButton(R.string.studio_failure_copy) { _, _ ->
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.studio_failure_details), detailText))
                Toast.makeText(context, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
            }
        val available = actions.filter {
            (it != Action.RETRY || retry != null) && (it != Action.REPARSE || reparse != null)
        }
        val first = available.firstOrNull()
        val second = available.getOrNull(1)
        if (first == null) builder.setPositiveButton(android.R.string.ok, null)
        else builder.setPositiveButton(label(first)) { _, _ -> perform(context, first, retry, reparse) }
        if (second == null) builder.setNegativeButton(android.R.string.cancel, null)
        else builder.setNegativeButton(label(second)) { _, _ -> perform(context, second, retry, reparse) }
        builder.show()
    }

    fun showSubmission(anchor: View, retry: () -> Unit, reparse: () -> Unit) {
        val context = anchor.context
        val summary = summary(context)
        if (Action.PROXY_SETTINGS !in actions) {
            Snackbar.make(anchor, summary, Snackbar.LENGTH_LONG)
                .setAction(R.string.studio_failure_details) { details(context, retry, reparse) }.show()
            return
        }
        val message = SpannableStringBuilder(summary).append(' ')
        val linkStart = message.length
        message.append(context.getString(R.string.studio_failure_details))
        message.setSpan(object : ClickableSpan() {
            override fun onClick(widget: View) = details(context, retry, reparse)
        }, linkStart, message.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        Snackbar.make(anchor, message, Snackbar.LENGTH_LONG).apply {
            view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
                ?.movementMethod = LinkMovementMethod.getInstance()
            setAction(R.string.studio_go_proxy) { perform(context, Action.PROXY_SETTINGS, retry, reparse) }
        }.show()
    }

    companion object {
        fun intent(context: Context, action: Action, downloadId: Long = 0L): Intent =
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .putExtra("destination", when (action) {
                    Action.RETRY -> "FailureRetry"
                    Action.REPARSE -> "FailureReparse"
                    Action.COOKIES -> "Cookies"
                    Action.STORAGE_SETTINGS -> "FailureStorage"
                    Action.PROXY_SETTINGS, Action.CHECK_PROXY -> "ProxySettings"
                    Action.YUNX_ACCOUNT -> error("YunX uses its own Activity")
                }).putExtra("failureDownloadId", downloadId)
    }
}
