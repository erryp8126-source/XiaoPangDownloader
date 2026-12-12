package com.deniscerri.ytdl.ui.downloadcard

import android.content.Context
import android.widget.TextView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.util.FileUtil
import com.google.android.material.card.MaterialCardView
import java.util.Locale

internal fun populateStudioQualityCard(context: Context, formatCard: MaterialCardView, chosenFormat: Format,
                                      audioFormats: List<Format>? = null, showSize: Boolean = true): Long {
    val size = chosenFormat.filesize.let { if (it > 10) it + audioFormats.orEmpty().sumOf { audio -> audio.filesize } else it }
    val labels = StudioFormatCurator.Labels.from(context)
    val idLower = chosenFormat.format_id.lowercase(Locale.ROOT)
    val isAutoGeneric = idLower in setOf("", "0", "best", "ba", "bv") || chosenFormat.format_note.equals("best", ignoreCase = true)
    val isWorstGeneric = idLower in setOf("worst", "wa", "wv") || chosenFormat.format_note.equals("worst", ignoreCase = true)
    val primaryTier = when {
        isAutoGeneric -> null
        isWorstGeneric -> labels.badgeSaver
        StudioFormatCurator.isVideo(chosenFormat) -> {
            StudioFormatCurator.resolutionTier(chosenFormat)?.let { tier ->
                when {
                    tier >= 4320 -> "8K"
                    tier >= 2160 -> "4K"
                    tier >= 1440 -> "2K"
                    else -> "${tier}P"
                }
            }
        }
        else -> StudioFormatCurator.audioBitrateKbps(chosenFormat)?.let { "${it} kbps" }
    }
    val container = chosenFormat.container.uppercase(Locale.ROOT).takeUnless { it in setOf("", "?", "DEFAULT", "NONE", "NA") }
    val estimated = if (showSize && size > 1L) {
        val converted = FileUtil.convertFileSize(size)
        if (converted == "?") null
        else if (chosenFormat.isFilesizeApprox || audioFormats?.any { it.isFilesizeApprox } == true) {
            context.getString(R.string.studio_estimate, converted)
        } else {
            converted
        }
    } else null
    val codecHint = if (StudioFormatCurator.isGenericPlaceholder(chosenFormat)) {
        null
    } else if (StudioFormatCurator.isVideo(chosenFormat)) {
        StudioFormatCurator.videoCodecLabel(StudioFormatCurator.detectVideoCodec(chosenFormat))
    } else {
        StudioFormatCurator.audioCodecLabel(StudioFormatCurator.detectAudioCodec(chosenFormat))
    }
    formatCard.findViewById<TextView>(R.id.studio_format_summary).text =
        listOfNotNull(primaryTier, container, codecHint, estimated)
            .distinctBy { it.uppercase(Locale.ROOT) }
            .joinToString(" · ")
            .ifEmpty { labels.let { context.getString(R.string.studio_auto_quality) } }
    return if (showSize) size else 0
}
