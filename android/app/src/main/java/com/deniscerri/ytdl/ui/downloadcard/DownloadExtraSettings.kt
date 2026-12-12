package com.deniscerri.ytdl.ui.downloadcard

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.FileUtil
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputLayout
import java.io.File

internal fun bindExtraSettings(view: View, showProcessing: Boolean) {
    val fields = view.findViewById<View>(R.id.preview_extra_fields)
    val toggle = view.findViewById<MaterialButton>(R.id.preview_more_settings)
    val processing = view.findViewById<View>(R.id.preview_processing_fields)
    val processingToggle = view.findViewById<MaterialButton>(R.id.preview_processing)
    processingToggle.isVisible = showProcessing
    view.findViewById<View>(R.id.studio_adjust_heading).isVisible = false

    fun render() {
        fields.isVisible = toggle.isSelected
        processing.isVisible = fields.isVisible && showProcessing && processingToggle.isSelected
        toggle.renderDisclosure()
        processingToggle.renderDisclosure()
    }

    toggle.setOnClickListener {
        toggle.isSelected = !toggle.isSelected
        render()
    }
    processingToggle.setOnClickListener {
        processingToggle.isSelected = !processingToggle.isSelected
        render()
    }
    render()
}

private fun MaterialButton.renderDisclosure() {
    setIconResource(if (isSelected) R.drawable.baseline_expand_less_24 else R.drawable.baseline_expand_more_24)
    ViewCompat.setStateDescription(this, context.getString(
        if (isSelected) R.string.studio_section_expanded else R.string.studio_section_collapsed
    ))
}

internal fun TextInputLayout.displayDownloadPath(path: String) {
    val fullPath = FileUtil.formatPath(path)
    val shortPath = fullPath.replaceFirst(Regex("^/storage/emulated/\\d+/"), "").trimEnd('/')
    editText?.setText(shortPath.ifEmpty { fullPath })
    val free = FileUtil.convertFileSize(File(fullPath).freeSpace)
    helperText = if (free == "?") null else context.getString(R.string.studio_space_available, free)
}
