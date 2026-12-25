package com.deniscerri.ytdl.ui.home

import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.DesktopLanPushClient
import com.deniscerri.ytdl.util.DesktopLanPushLogic
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Material 3 dialog for pairing Android with Desktop's LAN receiver and pushing a link in 1 tap.
 */
internal class StudioLanPushDialog(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val initialLinkText: String,
    private val onPairingChanged: () -> Unit,
) : DefaultLifecycleObserver {

    private var dialog: AlertDialog? = null
    private var busy = false

    fun show() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        var paired = DesktopLanPushClient.loadPairedEndpoint(context)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }

        val statusView = TextView(context).apply {
            textSize = 13f
            setPadding(0, 0, 0, dp(8))
        }
        root.addView(statusView)

        val pairRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val pairInput = EditText(context).apply {
            hint = context.getString(R.string.studio_lan_push_pair_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            isSaveEnabled = false
        }
        pairRow.addView(pairInput, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        val pairActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        val pastePairBtn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = context.getString(R.string.studio_paste)
        }
        val savePairBtn = MaterialButton(context).apply {
            text = context.getString(R.string.studio_lan_push_pair_save)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        val clearPairBtn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = context.getString(R.string.studio_lan_push_pair_clear)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        pairActions.addView(pastePairBtn)
        pairActions.addView(savePairBtn)
        pairActions.addView(clearPairBtn)
        pairRow.addView(pairActions)
        root.addView(pairRow)

        val linkInput = EditText(context).apply {
            hint = context.getString(R.string.studio_lan_push_link_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 3
            setText(DesktopLanPushLogic.extractMediaUrl(initialLinkText).orEmpty())
        }
        root.addView(linkInput, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        fun refreshStatus() {
            val current = paired
            if (current != null) {
                statusView.text = context.getString(
                    R.string.studio_lan_push_paired,
                    DesktopLanPushLogic.maskEndpoint(current)
                )
                clearPairBtn.isVisible = true
            } else {
                statusView.text = context.getString(R.string.studio_lan_push_not_paired)
                clearPairBtn.isVisible = false
            }
            dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = !busy && current != null
        }

        pastePairBtn.setOnClickListener {
            val clip = context.getSystemService(ClipboardManager::class.java)
                ?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            if (clip.isBlank()) {
                Toast.makeText(context, R.string.studio_empty_clip, Toast.LENGTH_SHORT).show()
            } else {
                pairInput.setText(clip)
                pairInput.setSelection(pairInput.text.length)
            }
        }

        savePairBtn.setOnClickListener {
            when (val res = DesktopLanPushLogic.parsePairingInput(pairInput.text.toString())) {
                is DesktopLanPushLogic.ParseResult.Ok -> {
                    DesktopLanPushClient.savePairedEndpoint(context, res.endpoint)
                    paired = res.endpoint
                    pairInput.text.clear()
                    refreshStatus()
                    onPairingChanged()
                }
                is DesktopLanPushLogic.ParseResult.Error -> {
                    Toast.makeText(context, R.string.studio_lan_push_err_pair_invalid, Toast.LENGTH_LONG).show()
                }
            }
        }

        clearPairBtn.setOnClickListener {
            DesktopLanPushClient.clearPairedEndpoint(context)
            paired = null
            refreshStatus()
            onPairingChanged()
        }

        val built = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.studio_lan_push_title)
            .setView(root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.studio_lan_push_send, null)
            .create()

        dialog = built
        owner.lifecycle.addObserver(this)
        built.setOnDismissListener {
            owner.lifecycle.removeObserver(this)
        }
        built.setOnShowListener {
            refreshStatus()
            built.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (busy) return@setOnClickListener
                val mediaUrl = DesktopLanPushLogic.extractMediaUrl(linkInput.text.toString())
                if (mediaUrl == null) {
                    Toast.makeText(context, R.string.studio_lan_push_err_link_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val targetEndpoint = paired ?: run {
                    // Allow pasting pairing URL directly and hitting Send (after mediaUrl validates)
                    when (val parsed = DesktopLanPushLogic.parsePairingInput(pairInput.text.toString())) {
                        is DesktopLanPushLogic.ParseResult.Ok -> {
                            DesktopLanPushClient.savePairedEndpoint(context, parsed.endpoint)
                            paired = parsed.endpoint
                            onPairingChanged()
                            parsed.endpoint
                        }
                        is DesktopLanPushLogic.ParseResult.Error -> {
                            Toast.makeText(context, R.string.studio_lan_push_err_pair_invalid, Toast.LENGTH_LONG).show()
                            return@setOnClickListener
                        }
                    }
                }

                busy = true
                val sendBtn = built.getButton(AlertDialog.BUTTON_POSITIVE)
                sendBtn.isEnabled = false
                sendBtn.text = context.getString(R.string.studio_lan_push_sending)

                owner.lifecycleScope.launch {
                    try {
                        val status = DesktopLanPushClient.sendLink(targetEndpoint, mediaUrl)
                        when (status) {
                            DesktopLanPushLogic.PushStatus.SENT -> {
                                Toast.makeText(context.applicationContext, R.string.studio_lan_push_sent, Toast.LENGTH_LONG).show()
                                if (built.isShowing) built.dismiss()
                            }
                            DesktopLanPushLogic.PushStatus.TOKEN_INVALID -> {
                                Toast.makeText(context.applicationContext, R.string.studio_lan_push_err_token, Toast.LENGTH_LONG).show()
                            }
                            DesktopLanPushLogic.PushStatus.BAD_LINK -> {
                                Toast.makeText(context.applicationContext, R.string.studio_lan_push_err_link_invalid, Toast.LENGTH_LONG).show()
                            }
                            DesktopLanPushLogic.PushStatus.SERVER_ERROR,
                            DesktopLanPushLogic.PushStatus.NETWORK_ERROR -> {
                                Toast.makeText(context.applicationContext, R.string.studio_lan_push_err_connect, Toast.LENGTH_LONG).show()
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } finally {
                        busy = false
                        if (built.isShowing) {
                            sendBtn.text = context.getString(R.string.studio_lan_push_send)
                            refreshStatus()
                        }
                    }
                }
            }
        }
        built.show()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        dialog?.dismiss()
    }
}
