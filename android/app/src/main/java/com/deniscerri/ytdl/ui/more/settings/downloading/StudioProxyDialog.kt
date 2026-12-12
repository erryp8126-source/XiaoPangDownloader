package com.deniscerri.ytdl.ui.more.settings.downloading

import android.content.Context
import android.content.DialogInterface
import android.text.InputType
import android.widget.EditText
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.StudioNetwork
import com.google.android.material.dialog.MaterialAlertDialogBuilder

fun showStudioProxyDialog(context: Context, onSaved: () -> Unit = {}) {
    val field = EditText(context).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        setSingleLine()
        setText(StudioNetwork.port(context).toString())
        selectAll()
    }
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.studio_routing)
        .setMessage(R.string.studio_route_help)
        .setView(field)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, null)
        .show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val port = field.text.toString().toIntOrNull()
        if (port == null || port !in 1..65535) {
            field.error = "1–65535"
        } else {
            StudioNetwork.setPort(context, port)
            onSaved()
            dialog.dismiss()
        }
    }
}
