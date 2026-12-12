package com.deniscerri.ytdl.ui.downloadcard

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.children
import com.deniscerri.ytdl.R
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import java.util.Locale

class StudioFormatPicker(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val group = ChipGroup(context)
    private var options = emptyList<String>()
    private var common = emptyList<String>()
    private var onSelect: (Int) -> Unit = {}
    private var sheet: BottomSheetDialog? = null
    var selection = ""
        set(value) {
            field = value
            render()
        }

    init {
        orientation = VERTICAL
        val heading = TextView(context).apply {
            setText(R.string.studio_output_format)
            setTextColor(context.getColor(R.color.studio_result_ink))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.studio_type_body))
        }
        addView(heading)
        addView(group)
    }

    fun bind(formats: Array<String>, frequent: List<String>, selected: String, callback: (Int) -> Unit) {
        options = formats.toList()
        common = resolveCommonFormats(options, frequent)
        onSelect = callback
        selection = selected
    }

    private fun choose(index: Int) {
        selection = options[index]
        onSelect(index)
        sheet?.dismiss()
    }

    private fun render() {
        group.removeAllViews()
        val inflater = LayoutInflater.from(context)
        for (format in common) {
            val chip = inflater.inflate(R.layout.studio_format_chip, group, false) as Chip
            group.addView(chip)
            chip.text = format.uppercase(Locale.ROOT)
            chip.isChecked = selection == format
            chip.isEnabled = isEnabled
            chip.setOnClickListener { choose(options.indexOf(format)) }
        }
        val more = inflater.inflate(R.layout.studio_format_chip, group, false) as Chip
        group.addView(more)
        val label = context.getString(R.string.studio_more_formats)
        more.text = if (selection in common) label else "$label · ${selection.uppercase(Locale.ROOT)}"
        more.isChecked = selection !in common
        more.isEnabled = isEnabled
        more.setOnClickListener {
            more.isChecked = selection !in common
            showSheet()
        }
    }

    private fun showSheet() {
        val themed = ContextThemeWrapper(context, R.style.StudioTheme)
        val dialog = BottomSheetDialog(themed)
        val rows = LinearLayout(themed).apply {
            orientation = VERTICAL
            val pad = resources.getDimensionPixelSize(R.dimen.studio_sheet_pad)
            setPadding(pad, pad, pad, pad)
        }
        val heading = TextView(themed).apply {
            setText(R.string.studio_output_format)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.studio_type_heading))
        }
        rows.addView(heading)
        options.forEachIndexed { index, option ->
            val row = LayoutInflater.from(themed).inflate(R.layout.studio_choice_row, rows, false) as MaterialButton
            row.text = option.uppercase(Locale.ROOT)
            row.isCheckable = true
            row.isChecked = option == selection
            if (row.isChecked) {
                row.setIconResource(R.drawable.ic_check)
                row.iconTint = android.content.res.ColorStateList.valueOf(context.getColor(R.color.studio_result_accent))
                row.setTextColor(context.getColor(R.color.studio_result_accent))
            }
            row.setOnClickListener { choose(index) }
            rows.addView(row)
        }
        dialog.setContentView(ScrollView(themed).apply { addView(rows) })
        sheet = dialog
        dialog.setOnDismissListener { sheet = null }
        dialog.show()
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        group.children.forEach { it.isEnabled = enabled }
    }

    override fun onDetachedFromWindow() {
        sheet?.dismiss()
        super.onDetachedFromWindow()
    }

    companion object {
        internal fun resolveCommonFormats(options: List<String>, frequent: List<String>): List<String> =
            frequent.filter { it in options }
    }
}
