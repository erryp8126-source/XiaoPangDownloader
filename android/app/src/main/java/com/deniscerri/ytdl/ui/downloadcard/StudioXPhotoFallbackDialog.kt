package com.deniscerri.ytdl.ui.downloadcard

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatImageView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.Extensions.loadThumbnail
import com.deniscerri.ytdl.util.XPhotoFallbackClient
import com.deniscerri.ytdl.util.XPhotoFallbackParser
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.squareup.picasso.Picasso
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Material 3 dialog displaying X pure-photo posts extracted via FxTwitter/VxTwitter
 * with select-all/clear, full-screen pinch-to-zoom preview, and post-save View/Share actions.
 */
internal class StudioXPhotoFallbackDialog(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val post: XPhotoFallbackParser.XPhotoPost,
    private val onAllDismissed: (() -> Unit)? = null,
) : DefaultLifecycleObserver {

    private val selected = post.photos.map { it.index }.toMutableSet()
    private val checkboxes = mutableMapOf<Int, CheckBox>()
    private var toggleAllBtn: MaterialButton? = null
    private var dialog: AlertDialog? = null
    private var fullscreenPreview: Dialog? = null
    private var postSaveDialog: AlertDialog? = null
    private var saving = false
    private var updatingChecks = false
    private var transitioningToPostSave = false
    private var dismissedByUser = false
    private var notifiedAllDismissed = false

    private fun finishFlow() {
        owner.lifecycle.removeObserver(this)
        if (!notifiedAllDismissed) {
            notifiedAllDismissed = true
            onAllDismissed?.invoke()
        }
    }

    fun show() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }

        val headerText = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = "${post.author} · ${context.getString(R.string.studio_x_photo_count, post.photos.size, post.sourceApi)}"
            textSize = 13f
        }
        headerRow.addView(headerText)

        if (post.photos.size > 1) {
            val btn = MaterialButton(context, null, android.R.attr.borderlessButtonStyle).apply {
                textSize = 12f
                minHeight = dp(36)
                setOnClickListener {
                    if (saving) return@setOnClickListener
                    val selectAll = selected.size < post.photos.size
                    updatingChecks = true
                    selected.clear()
                    if (selectAll) {
                        post.photos.forEach { selected.add(it.index) }
                    }
                    checkboxes.forEach { (idx, cb) -> cb.isChecked = idx in selected }
                    updatingChecks = false
                    updateSelectionUi()
                }
            }
            toggleAllBtn = btn
            headerRow.addView(btn)
        }
        root.addView(headerRow)

        if (post.title.isNotBlank()) {
            val caption = TextView(context).apply {
                text = post.title
                textSize = 14f
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(8))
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
                    if (updatingChecks) return@setOnCheckedChangeListener
                    if (isChecked) selected.add(photo.index) else selected.remove(photo.index)
                    updateSelectionUi()
                }
            }
            checkboxes[photo.index] = cb
            row.addView(cb)

            val thumb = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)).apply {
                    marginStart = dp(4)
                    marginEnd = dp(12)
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = context.getString(R.string.studio_x_photo_preview_hint)
                loadThumbnail(hideThumb = false, imageURL = photo.url)
                setOnClickListener { openFullscreenPreview(photo) }
            }
            row.addView(thumb)

            val labelCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { cb.toggle() }
            }
            labelCol.addView(TextView(context).apply {
                text = context.getString(R.string.studio_x_photo_item, photo.index)
                textSize = 14f
            })
            val dimLabel = if (photo.width != null && photo.height != null) {
                "${photo.width}×${photo.height} · ${photo.ext.uppercase()} · ${context.getString(R.string.studio_x_photo_tap_zoom)}"
            } else {
                "${photo.ext.uppercase()} · ${context.getString(R.string.studio_x_photo_tap_zoom)}"
            }
            labelCol.addView(TextView(context).apply {
                text = dimLabel
                textSize = 12f
                alpha = 0.72f
            })
            row.addView(labelCol)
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
            dialog = null
            if (!transitioningToPostSave) {
                dismissedByUser = true
                finishFlow()
            }
        }
        built.setOnShowListener {
            updateSelectionUi()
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
                        val hostAlive = owner.lifecycle.currentState != Lifecycle.State.DESTROYED
                        if (res.savedCount > 0 && res.savedUris.isNotEmpty()) {
                            val summary = if (res.savedCount == res.totalCount) {
                                context.getString(R.string.studio_x_photo_saved, res.savedCount, res.folderDisplay)
                            } else {
                                context.getString(R.string.studio_x_photo_failed, res.savedCount, res.totalCount)
                            }
                            if (dismissedByUser || !hostAlive) {
                                Toast.makeText(context.applicationContext, summary, Toast.LENGTH_LONG).show()
                            } else {
                                transitioningToPostSave = true
                                if (built.isShowing) built.dismiss()
                                showPostSaveActionsDialog(summary, res.savedUris)
                            }
                        } else {
                            Toast.makeText(
                                context.applicationContext,
                                context.getString(R.string.studio_x_photo_failed, res.savedCount, res.totalCount),
                                Toast.LENGTH_LONG
                            ).show()
                            saving = false
                            if (!dismissedByUser && hostAlive) updateSelectionUi()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(
                            context.applicationContext,
                            context.getString(R.string.studio_x_photo_failed, 0, toSave.size),
                            Toast.LENGTH_LONG
                        ).show()
                        saving = false
                        if (!dismissedByUser && owner.lifecycle.currentState != Lifecycle.State.DESTROYED) {
                            updateSelectionUi()
                        }
                    }
                }
            }
        }
        built.show()
    }

    private fun openFullscreenPreview(photo: XPhotoFallbackParser.XPhotoItem) {
        fullscreenPreview?.dismiss()
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val container = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
        }

        val zoomView = ZoomablePhotoView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        Picasso.get()
            .load(photo.url)
            .resize(2048, 2048)
            .onlyScaleDown()
            .centerInside()
            .into(zoomView)
        container.addView(zoomView)

        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x99000000.toInt())
            setPadding(dp(16), dp(36), dp(12), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        val info = buildString {
            append(context.getString(R.string.studio_multi_preview_counter, photo.index, post.photos.size))
            if (photo.width != null && photo.height != null) {
                append(" · ${photo.width}×${photo.height}")
            }
        }
        topBar.addView(TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = info
            setTextColor(Color.WHITE)
            textSize = 14f
        })

        val viewer = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        topBar.addView(MaterialButton(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = context.getString(R.string.studio_multi_preview_close)
            setTextColor(Color.WHITE)
            setOnClickListener { viewer.dismiss() }
        })
        container.addView(topBar)

        viewer.setContentView(container)
        viewer.setOnDismissListener {
            Picasso.get().cancelRequest(zoomView)
            if (fullscreenPreview === viewer) fullscreenPreview = null
        }
        fullscreenPreview = viewer
        viewer.show()
    }

    private fun showPostSaveActionsDialog(summary: String, uris: List<Uri>) {
        val dlg = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.studio_x_photo_title)
            .setMessage(summary)
            .setPositiveButton(R.string.studio_x_photo_open_gallery) { _, _ ->
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uris.first(), "image/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(intent)
                }.onFailure {
                    Toast.makeText(context.applicationContext, summary, Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton(R.string.share) { _, _ ->
                runCatching {
                    val shareIntent = if (uris.size == 1) {
                        Intent(Intent.ACTION_SEND).apply {
                            type = "image/*"
                            putExtra(Intent.EXTRA_STREAM, uris.first())
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    } else {
                        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                            type = "image/*"
                            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.share)))
                }
            }
            .setNegativeButton(R.string.ok, null)
            .create()
        postSaveDialog = dlg
        dlg.setOnDismissListener {
            postSaveDialog = null
            transitioningToPostSave = false
            finishFlow()
        }
        dlg.show()
    }

    private fun updateSelectionUi() {
        val btn = dialog?.getButton(AlertDialog.BUTTON_POSITIVE)
        if (btn != null) {
            btn.isEnabled = !saving && selected.isNotEmpty()
            btn.text = context.getString(R.string.studio_x_photo_save, selected.size)
        }
        toggleAllBtn?.setText(
            if (selected.size >= post.photos.size) R.string.studio_multi_clear_selection
            else R.string.studio_multi_select_all
        )
    }

    override fun onDestroy(owner: LifecycleOwner) {
        transitioningToPostSave = false
        fullscreenPreview?.dismiss()
        postSaveDialog?.dismiss()
        dialog?.dismiss()
        owner.lifecycle.removeObserver(this)
    }

    private class ZoomablePhotoView(context: Context) : AppCompatImageView(context) {
        private val matrixTransform = Matrix()
        private var currentScale = 1f
        private var lastX = 0f
        private var lastY = 0f
        private var dragging = false

        private val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val factor = detector.scaleFactor
                    if (!factor.isFinite() || factor <= 0f) return false
                    val target = (currentScale * factor).coerceIn(1f, 5f)
                    val delta = target / currentScale
                    currentScale = target
                    if (currentScale <= 1.02f) {
                        resetZoom()
                    } else {
                        scaleType = ScaleType.MATRIX
                        matrixTransform.postScale(delta, delta, detector.focusX, detector.focusY)
                        imageMatrix = matrixTransform
                    }
                    return true
                }
            }
        )

        private val gestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (currentScale > 1.05f) {
                        resetZoom()
                    } else {
                        val d = drawable ?: return true
                        scaleType = ScaleType.MATRIX
                        val vw = width.toFloat().coerceAtLeast(1f)
                        val vh = height.toFloat().coerceAtLeast(1f)
                        val dw = d.intrinsicWidth.toFloat().coerceAtLeast(1f)
                        val dh = d.intrinsicHeight.toFloat().coerceAtLeast(1f)
                        val baseScale = minOf(vw / dw, vh / dh)
                        val dx = (vw - dw * baseScale) / 2f
                        val dy = (vh - dh * baseScale) / 2f
                        matrixTransform.reset()
                        matrixTransform.postScale(baseScale, baseScale)
                        matrixTransform.postTranslate(dx, dy)
                        matrixTransform.postScale(2.5f, 2.5f, e.x, e.y)
                        currentScale = 2.5f
                        imageMatrix = matrixTransform
                    }
                    return true
                }
            }
        )

        private fun resetZoom() {
            currentScale = 1f
            matrixTransform.reset()
            scaleType = ScaleType.FIT_CENTER
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.x
                    lastY = event.y
                    dragging = currentScale > 1.05f
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging && !scaleDetector.isInProgress && currentScale > 1.05f) {
                        matrixTransform.postTranslate(event.x - lastX, event.y - lastY)
                        imageMatrix = matrixTransform
                        lastX = event.x
                        lastY = event.y
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
            }
            return true
        }
    }
}
