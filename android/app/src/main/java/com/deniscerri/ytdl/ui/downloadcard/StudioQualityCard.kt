package com.deniscerri.ytdl.ui.downloadcard

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.TextView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.card.MaterialCardView

internal fun populateStudioQualityCard(
    context: Context,
    formatCard: MaterialCardView,
    chosenFormat: Format,
    audioFormats: List<Format>? = null,
    showSize: Boolean = true,
    isRecommended: Boolean = false
): Long {
    val size = chosenFormat.filesize.let {
        if (it > 10L) it + audioFormats.orEmpty().sumOf { audio -> audio.filesize.coerceAtLeast(0L) } else it
    }
    val labels = StudioFormatCurator.Labels.from(context)
    val summary = StudioFormatCurator.formatSimpleSummary(
        format = chosenFormat,
        additionalAudioFormats = audioFormats.orEmpty(),
        isRecommended = isRecommended,
        showSize = showSize,
        recommendedLabel = context.getString(R.string.studio_format_recommended),
        autoLabel = context.getString(R.string.studio_auto_quality),
        labels = labels
    )
    formatCard.findViewById<TextView>(R.id.studio_format_summary).text = summary
    if (!StudioFormatCurator.isGenericPlaceholder(chosenFormat)) {
        val activity = context.findHostActivity()
        if (activity != null) {
            formatCard.setOnLongClickListener {
                UiUtil.showFormatDetails(chosenFormat, activity)
                true
            }
        }
    } else {
        formatCard.setOnLongClickListener(null)
    }
    return if (showSize) size else 0L
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
