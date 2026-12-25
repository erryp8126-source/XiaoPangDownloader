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
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.databinding.StudioMediaPreviewBinding
import com.deniscerri.ytdl.util.DownloadFailure
import com.deniscerri.ytdl.util.DownloadFailureUi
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
    private val hideCover: Boolean,
    private val onReparse: (() -> Unit)? = null,
    private val sessionCache: PreviewTrackSessionCache = PreviewTrackSessionCache.shared,
) {
    private val ui = StudioMediaPreviewBinding.bind(view)
    private var item: ResultItem? = null
    private var boundTargetKey: String? = null
    private var request: Job? = null
    private var player: ExoPlayer? = null
    private var playGeneration: Long = 0L
    private var resolving = false
    private var tab = 1
    private var loopEnabled = false
    private var userOverrodeLoop = false

    init {
        ui.previewPlay.setOnClickListener { item?.let { play(it, forceRefresh = false) } }
        ui.previewLoopToggle.setOnClickListener {
            userOverrodeLoop = true
            loopEnabled = !loopEnabled
            applyLoopState()
        }
    }

    fun bind(media: ResultItem) {
        val nextTargetKey = PreviewPlaybackLogic.resolveTarget(media).cacheKey ?: media.url
        if (boundTargetKey != nextTargetKey) {
            stop()
            userOverrodeLoop = false
        }
        item = media
        boundTargetKey = nextTargetKey
        if (!userOverrodeLoop) {
            loopEnabled = PreviewPlaybackLogic.isLoopingAnimation(media)
        }
        applyLoopState()

        val host = Uri.parse(media.url).host.orEmpty()
        val source = media.website.takeUnless { it.equals("generic", ignoreCase = true) }.orEmpty().ifBlank { host }
        ui.previewSource.text = source
        ui.previewSource.isVisible = source.isNotBlank()
        val title = media.title.trim().takeUnless { it == media.url }.orEmpty()
        ui.previewTitle.text = title
        ui.previewTitle.isVisible = title.isNotEmpty() && !title.equals(source, true)
        val duration = media.duration.takeUnless { it in setOf("-1", "0:00", "NA") }.orEmpty()
        ui.previewDetails.text = listOf(media.author, duration)
            .filter { it.isNotBlank() && it != "NA" && !it.equals(title, true) && !it.equals(source, true) }
            .joinToString("  ·  ")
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
        val supported = !resolving && tab != 2 && Uri.parse(item?.url.orEmpty()).scheme in setOf("http", "https")
        ui.root.isVisible = supported
        ui.previewLoopToggle.isVisible = supported
    }

    private fun applyLoopState() {
        val context = ui.root.context
        player?.repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        ui.previewLoopToggle.setText(if (loopEnabled) R.string.studio_preview_loop_on else R.string.studio_preview_loop_off)
        ui.previewLoopToggle.setTextColor(
            context.getColor(if (loopEnabled) R.color.studio_result_accent else R.color.studio_result_muted)
        )
    }

    private fun showStatus(resId: Int) {
        ui.previewStatusText.setText(resId)
        ui.previewStatusContainer.isVisible = true
    }

    private fun hideStatus() {
        ui.previewStatusContainer.isVisible = false
    }

    private fun play(media: ResultItem, forceRefresh: Boolean) {
        stop()
        val generation = ++playGeneration
        val target = PreviewPlaybackLogic.resolveTarget(media)
        if (target is PreviewPlaybackLogic.PreviewTarget.Ambiguous) {
            showFailure(media, target.reason, cacheKey = null, isAmbiguous = true)
            return
        }

        val cacheKey = target.cacheKey
        if (forceRefresh && cacheKey != null) {
            sessionCache.invalidate(cacheKey)
        }

        ui.previewPlay.isVisible = false
        ui.previewFailureContainer.isVisible = false
        showStatus(R.string.studio_preview_status_resolving)

        request = scope.launch {
            try {
                val cached = if (!forceRefresh && cacheKey != null) sessionCache.get(cacheKey) else null
                val preParsed = if (!forceRefresh && cached == null) {
                    PreviewPlaybackLogic.selectPreviewTracksFromFormats(media.formats) { url ->
                        sessionCache.getHeaders(url)
                    }.takeIf { it.isNotEmpty() }?.also { resolved ->
                        if (cacheKey != null) sessionCache.put(cacheKey, resolved)
                    }
                } else {
                    null
                }
                val usedLocalTracks = !forceRefresh && (cached != null || preParsed != null)
                val tracks = cached ?: preParsed ?: withContext(Dispatchers.IO) {
                    when (target) {
                        is PreviewPlaybackLogic.PreviewTarget.DirectUrl ->
                            model.repository.getPreviewTracks(target.url, playlistIndex = null)
                        is PreviewPlaybackLogic.PreviewTarget.PlaylistItem ->
                            model.repository.getPreviewTracks(target.url, playlistIndex = target.playlistIndex)
                        is PreviewPlaybackLogic.PreviewTarget.Ambiguous ->
                            throw IllegalStateException(target.reason)
                    }
                }.also { resolved ->
                    if (cacheKey != null) sessionCache.put(cacheKey, resolved)
                }

                if (generation != playGeneration) return@launch

                if (!userOverrodeLoop) {
                    loopEnabled = PreviewPlaybackLogic.isLoopingAnimation(media, tracks)
                }

                val context = ui.root.context
                val sources = tracks.map { track ->
                    val factory = DefaultHttpDataSource.Factory().setDefaultRequestProperties(track.headers)
                    val input = MediaItem.Builder().setUri(track.url)
                    if (track.protocol.startsWith("m3u8")) input.setMimeType(MimeTypes.APPLICATION_M3U8)
                    DefaultMediaSourceFactory(factory).createMediaSource(input.build())
                }
                val source = if (sources.size == 1) sources.first() else MergingMediaSource(*sources.toTypedArray())
                val instance = VideoPlayerUtil.buildPlayer(context)
                if (generation != playGeneration) {
                    instance.release()
                    return@launch
                }
                player = instance
                ui.previewPlayer.player = instance
                instance.trackSelectionParameters = instance.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, tab == 0).build()
                applyLoopState()

                instance.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (generation != playGeneration || player !== instance) return
                        when (playbackState) {
                            Player.STATE_BUFFERING -> showStatus(R.string.studio_preview_status_buffering)
                            Player.STATE_READY, Player.STATE_ENDED, Player.STATE_IDLE -> hideStatus()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (generation != playGeneration || player !== instance) return
                        if (cacheKey != null) sessionCache.invalidate(cacheKey)
                        sessionCache.invalidateHeaders(tracks.map { it.url })
                        if (usedLocalTracks) {
                            ui.previewPlayer.post {
                                if (generation == playGeneration && player === instance) {
                                    play(media, forceRefresh = true)
                                }
                            }
                            return
                        }
                        val detail = error.cause?.message ?: error.message ?: error.errorCodeName
                        showFailure(media, detail, cacheKey = cacheKey, isAmbiguous = false)
                    }
                })

                showStatus(R.string.studio_preview_status_buffering)
                ui.previewPlayer.isVisible = true
                instance.setMediaSource(source)
                instance.prepare()
                instance.play()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != playGeneration) return@launch
                if (cacheKey != null) sessionCache.invalidate(cacheKey)
                showFailure(media, e.message ?: e.javaClass.simpleName, cacheKey = cacheKey, isAmbiguous = false)
            }
        }
    }

    private fun isProxyConfigured(): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(ui.root.context)
        return prefs.getString("proxy", "").orEmpty().trim().isNotEmpty()
    }

    private fun showFailure(
        media: ResultItem,
        rawError: String,
        cacheKey: String?,
        isAmbiguous: Boolean,
    ) {
        stop()
        val context = ui.root.context
        val proxyConfigured = isProxyConfigured()
        val failureUi = DownloadFailureUi(rawError, DownloadFailure.Source.YT_DLP, proxyConfigured = proxyConfigured)

        ui.previewPlay.setText(R.string.studio_preview_retry)
        ui.previewPlay.setOnClickListener {
            if (cacheKey != null) sessionCache.invalidate(cacheKey)
            item?.let { play(it, forceRefresh = true) }
        }

        ui.previewNotice.text = if (isAmbiguous) {
            context.getString(R.string.studio_preview_ambiguous_target)
        } else {
            failureUi.summary(context)
        }

        val retryAction: () -> Unit = {
            if (cacheKey != null) sessionCache.invalidate(cacheKey)
            item?.let { play(it, forceRefresh = true) }
        }
        val reparseAction: (() -> Unit)? = onReparse?.let { callback ->
            {
                if (cacheKey != null) sessionCache.invalidate(cacheKey)
                stop()
                callback()
            }
        }

        val available = failureUi.actions.filter { action ->
            (action != DownloadFailure.Action.REPARSE || reparseAction != null) &&
                (proxyConfigured || (action != DownloadFailure.Action.PROXY_SETTINGS && action != DownloadFailure.Action.CHECK_PROXY))
        }

        val primaryAction = available.firstOrNull()
        if (primaryAction != null && primaryAction != DownloadFailure.Action.RETRY) {
            ui.previewFailurePrimary.setText(failureUi.label(primaryAction))
            ui.previewFailurePrimary.setOnClickListener {
                failureUi.perform(context, primaryAction, retry = retryAction, reparse = reparseAction)
            }
            ui.previewFailureSecondary.isVisible = true
            ui.previewFailureSecondary.setText(R.string.studio_preview_retry)
            ui.previewFailureSecondary.setOnClickListener { retryAction() }
        } else {
            ui.previewFailurePrimary.setText(R.string.studio_preview_retry)
            ui.previewFailurePrimary.setOnClickListener { retryAction() }
            val secondaryAction = available.firstOrNull { it != DownloadFailure.Action.RETRY }
                ?: if (reparseAction != null) DownloadFailure.Action.REPARSE else null
            if (secondaryAction != null) {
                ui.previewFailureSecondary.isVisible = true
                ui.previewFailureSecondary.setText(failureUi.label(secondaryAction))
                ui.previewFailureSecondary.setOnClickListener {
                    failureUi.perform(context, secondaryAction, retry = retryAction, reparse = reparseAction)
                }
            } else {
                ui.previewFailureSecondary.isVisible = false
            }
        }

        ui.previewFailureDetails.isVisible = failureUi.sanitizedRaw.isNotBlank()
        ui.previewFailureDetails.setOnClickListener {
            failureUi.details(context, retry = retryAction, reparse = reparseAction)
        }
        ui.previewFailureContainer.isVisible = true
    }

    fun stop() {
        playGeneration++
        request?.cancel()
        request = null
        val previous = player
        player = null
        ui.previewPlayer.player = null
        previous?.release()
        ui.previewPlayer.isVisible = false
        hideStatus()
        ui.previewFailureContainer.isVisible = false
        ui.previewPlay.isVisible = true
        ui.previewPlay.setText(R.string.studio_play_preview)
        ui.previewPlay.setOnClickListener { item?.let { play(it, forceRefresh = false) } }
    }
}
