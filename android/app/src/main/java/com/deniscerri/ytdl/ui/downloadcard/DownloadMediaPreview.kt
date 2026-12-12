package com.deniscerri.ytdl.ui.downloadcard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.view.View
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.databinding.StudioMediaPreviewBinding
import com.deniscerri.ytdl.util.VideoPlayerUtil
import com.squareup.picasso.Picasso
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
internal class DownloadMediaPreview(
    view: View,
    private val model: ResultViewModel,
    private val scope: CoroutineScope,
    private val hideCover: Boolean
) {
    private val ui = StudioMediaPreviewBinding.bind(view)
    private var item: ResultItem? = null
    private var request: Job? = null
    private var player: ExoPlayer? = null
    private var resolving = false
    private var tab = 1

    init {
        ui.previewPlay.setOnClickListener { item?.let(::play) }
    }

    fun bind(media: ResultItem) {
        if (item?.url != media.url) stop()
        item = media
        val host = Uri.parse(media.url).host.orEmpty()
        val source = media.website.takeUnless { it.equals("generic", ignoreCase = true) }.orEmpty().ifBlank { host }
        ui.previewSource.text = source
        ui.previewSource.isVisible = source.isNotBlank()
        val title = media.title.trim().takeUnless { it == media.url }.orEmpty()
        ui.previewTitle.text = title
        ui.previewTitle.isVisible = title.isNotEmpty() && !title.equals(source, true)
        val duration = media.duration.takeUnless { it in setOf("-1", "0:00", "NA") }.orEmpty()
        ui.previewDetails.text = listOf(media.author, duration).filter { it.isNotBlank() && it != "NA" && !it.equals(title, true) && !it.equals(source, true) }.joinToString("  ·  ")
        ui.previewDetails.isVisible = ui.previewDetails.text.isNotEmpty()
        val caption = media.description.trim()
        ui.previewCaption.text = caption
        ui.previewCaption.isVisible = false
        ui.captionToggle.isVisible = caption.isNotEmpty() && caption !in listOf(title, media.url, media.author)
        ui.captionToggle.setText(R.string.studio_show_caption)
        ui.captionToggle.setOnClickListener {
            ui.previewCaption.isVisible = !ui.previewCaption.isVisible
            ui.captionToggle.setText(if (ui.previewCaption.isVisible) R.string.studio_hide_caption else R.string.studio_show_caption)
        }
        val copyText = caption.ifEmpty { media.title }
        ui.previewCopy.isVisible = copyText.isNotBlank()
        ui.previewCopy.setOnClickListener {
            val clipboard = it.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(it.context.getString(R.string.studio_copy_caption), copyText))
            if (android.os.Build.VERSION.SDK_INT < 33) {
                android.widget.Toast.makeText(it.context, R.string.copied_to_clipboard, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        Picasso.get().cancelRequest(ui.previewCover)
        ui.previewCover.setImageDrawable(null)
        if (!hideCover && media.thumb.startsWith("http")) {
            Picasso.get().load(media.thumb).fit().centerCrop().into(ui.previewCover)
        }
        setTab(tab)
    }

    fun setResolving(value: Boolean) {
        resolving = value
        if (value) stop()
        setTab(tab)
    }

    fun setTab(position: Int) {
        if (position != tab) stop()
        tab = position
        ui.root.isVisible = !resolving && tab != 2 && Uri.parse(item?.url.orEmpty()).scheme in setOf("http", "https")
    }

    private fun play(media: ResultItem) {
        stop()
        ui.previewPlay.isVisible = false
        ui.previewLoading.isVisible = true
        request = scope.launch {
            try {
                val tracks = withContext(Dispatchers.IO) { model.repository.getPreviewTracks(media.url) }
                val context = ui.root.context
                val sources = tracks.map { track ->
                    val factory = DefaultHttpDataSource.Factory().setDefaultRequestProperties(track.headers)
                    val input = MediaItem.Builder().setUri(track.url)
                    if (track.protocol.startsWith("m3u8")) input.setMimeType(MimeTypes.APPLICATION_M3U8)
                    DefaultMediaSourceFactory(factory).createMediaSource(input.build())
                }
                val source = if (sources.size == 1) sources.first() else MergingMediaSource(*sources.toTypedArray())
                val instance = VideoPlayerUtil.buildPlayer(context)
                player = instance
                ui.previewPlayer.player = instance
                instance.trackSelectionParameters = instance.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, tab == 0).build()
                instance.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (player === instance) unavailable()
                    }
                })
                ui.previewLoading.isVisible = false
                ui.previewPlayer.isVisible = true
                instance.setMediaSource(source)
                instance.prepare()
                instance.play()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                unavailable()
            }
        }
    }

    private fun unavailable() {
        stop()
        ui.previewPlay.setText(R.string.studio_preview_retry)
        ui.previewNotice.isVisible = true
    }

    fun stop() {
        request?.cancel()
        request = null
        val previous = player
        player = null
        ui.previewPlayer.player = null
        previous?.release()
        ui.previewPlayer.isVisible = false
        ui.previewLoading.isVisible = false
        ui.previewNotice.isVisible = false
        ui.previewPlay.isVisible = true
        ui.previewPlay.setText(R.string.studio_play_preview)
    }
}
