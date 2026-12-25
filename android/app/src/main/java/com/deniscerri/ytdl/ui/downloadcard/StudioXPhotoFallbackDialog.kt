package com.deniscerri.ytdl.ui.downloadcard

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.Extensions.loadThumbnail
import com.deniscerri.ytdl.util.XPhotoFallbackClient
import com.deniscerri.ytdl.util.XPhotoFallbackParser
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Lightweight Material 3 dialog displaying X pure-photo posts extracted via FxTwitter/VxTwitter
 * when yt-dlp reports no video stream, allowing multi-select original photo download.
 */
internal class StudioXPhotoFallbackDialog(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val post: XPhotoFallbackParser.XPhotoPost,
) : DefaultLifecycleObserver {

    private val selected = post.photos.map { it.index }.toMutableSet()
    private var dialog: AlertDialog? = null
    private var saving = false

    fun show() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }

        val headerText = TextView(context).apply {
            text = "${post.author} · ${context.getString(R.string.studio_x_photo_count, post.photos.size, post.sourceApi)}"
            textSize = 13f
            setPadding(0, 0, 0, dp(4))
        }
        root.addView(headerText)

        if (post.title.isNotBlank()) {
            val caption = TextView(context).apply {
                text = post.title
                textSize = 14f
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(10))
            }
            root.addView(caption)
        }

        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        for (photo in post.photos) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }

            val cb = CheckBox(context).apply {
                isChecked = true
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) selected.add(photo.index) else selected.remove(photo.index)
                    updatePositiveButton()
                }
            }
            row.addView(cb)

            val thumb = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)).apply {
                    marginStart = dp(4)
                    marginEnd = dp(12)
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                loadThumbnail(hideThumb = false, imageURL = photo.url)
            }
            row.addView(thumb)

            val labelCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            labelCol.addView(TextView(context).apply {
                text = context.getString(R.string.studio_x_photo_item, photo.index)
                textSize = 14f
            })
            val dimLabel = if (photo.width != null && photo.height != null) {
                "${photo.width}×${photo.height} · ${photo.ext.uppercase()}"
            } else {
                photo.ext.uppercase()
            }
            labelCol.addView(TextView(context).apply {
                text = dimLabel
                textSize = 12f
                alpha = 0.72f
            })
            row.addView(labelCol)
            row.setOnClickListener { cb.toggle() }
            listContainer.addView(row)
        }

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(listContainer)
        }
        root.addView(scroll)

        val built = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.studio_x_photo_title)
            .setView(root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(context.getString(R.string.studio_x_photo_save, selected.size), null)
            .create()

        dialog = built
        owner.lifecycle.addObserver(this)
        built.setOnDismissListener {
            owner.lifecycle.removeObserver(this)
        }
        built.setOnShowListener {
            updatePositiveButton()
            built.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (saving || selected.isEmpty()) return@setOnClickListener
                val toSave = post.photos.filter { it.index in selected }
                saving = true
                built.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    isEnabled = false
                    text = context.getString(R.string.studio_x_photo_saving)
                }
                owner.lifecycleScope.launch {
                    try {
                        val res = XPhotoFallbackClient.savePhotos(context.applicationContext, post, toSave)
                        val msg = if (res.savedCount == res.totalCount && res.savedCount > 0) {
                            context.getString(R.string.studio_x_photo_saved, res.savedCount, res.folderDisplay)
                        } else {
                            context.getString(R.string.studio_x_photo_failed, res.savedCount, res.totalCount)
                        }
                        Toast.makeText(context.applicationContext, msg, Toast.LENGTH_LONG).show()
                        if (built.isShowing) built.dismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(
                            context.applicationContext,
                            context.getString(R.string.studio_x_photo_failed, 0, toSave.size),
                            Toast.LENGTH_LONG
                        ).show()
                        saving = false
                        updatePositiveButton()
                    }
                }
            }
        }
        built.show()
    }

    private fun updatePositiveButton() {
        val btn = dialog?.getButton(AlertDialog.BUTTON_POSITIVE) ?: return
        btn.isEnabled = !saving && selected.isNotEmpty()
        btn.text = context.getString(R.string.studio_x_photo_save, selected.size)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        dialog?.dismiss()
    }
}
