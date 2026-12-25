package com.deniscerri.ytdl.ui.downloadcard

import android.content.Context
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import java.util.Locale

/**
 * Pure decision, format-label, and button-state logic for [MultiResultListDialog].
 */
object MultiResultCardLogic {

    const val MULTI_RESULT_CARD_LIMIT = 20

    private const val YTDLNIS_SEARCH_SENTINEL = "YTDLNIS_SEARCH"
    private val ignoredContainers = setOf("", "default", "none", "unknown", "null", "?")

    enum class MediaKind { GIF, VIDEO, AUDIO }

    enum class ActionState {
        IDLE,
        QUEUING,
        QUEUED,
        ALREADY_QUEUED,
        ALREADY_DOWNLOADED,
        FAILED;

        val isEnabled: Boolean
            get() = this == IDLE || this == FAILED

        val isTerminalQueuedOrDone: Boolean
            get() = this == QUEUED || this == ALREADY_QUEUED || this == ALREADY_DOWNLOADED
    }

    sealed interface ActionEvent {
        data object Click : ActionEvent
        data object EnqueueSucceeded : ActionEvent
        data class DuplicateDetected(val alreadyDownloaded: Boolean) : ActionEvent
        data object EnqueueFailed : ActionEvent
    }

    data class CardStrings(
        val downloadGif: String = "GIF · 直接下载",
        val downloadVideoFormat: String = "视频 %1\$s · 直接下载",
        val downloadVideoGeneric: String = "视频 · 直接下载",
        val downloadAudioFormat: String = "音频 %1\$s · 直接下载",
        val downloadAudioGeneric: String = "音频 · 直接下载",
        val queuing: String = "加入中…",
        val queued: String = "已加入队列",
        val alreadyInQueue: String = "已在队列",
        val alreadyDownloaded: String = "已下载",
        val failedRetry: String = "失败 · 重试",
        val audioIdle: String = "音频",
        val audioQueued: String = "音频 · 已加入队列",
        val audioInQueue: String = "音频 · 已在队列",
        val audioDownloaded: String = "音频 · 已下载",
        val audioRetry: String = "音频 · 重试",
        val gifIdle: String = "存为 GIF",
        val gifQueued: String = "GIF · 已加入队列",
        val gifRetry: String = "GIF · 重试",
        val itemFallback: String = "第 %1\$d 项",
        val defaultValueLabel: String = "默认",
    ) {
        companion object {
            fun from(context: Context): CardStrings = CardStrings(
                downloadGif = context.getString(R.string.studio_multi_download_gif),
                downloadVideoFormat = context.getString(R.string.studio_multi_download_video_format),
                downloadVideoGeneric = context.getString(R.string.studio_multi_download_video),
                downloadAudioFormat = context.getString(R.string.studio_multi_download_audio_format),
                downloadAudioGeneric = context.getString(R.string.studio_multi_download_audio),
                queuing = context.getString(R.string.studio_multi_state_queuing),
                queued = context.getString(R.string.studio_multi_state_queued),
                alreadyInQueue = context.getString(R.string.studio_multi_state_in_queue),
                alreadyDownloaded = context.getString(R.string.studio_multi_state_downloaded),
                failedRetry = context.getString(R.string.studio_multi_state_retry),
                audioIdle = context.getString(R.string.audio),
                audioQueued = context.getString(R.string.studio_multi_audio_queued),
                audioInQueue = context.getString(R.string.studio_multi_audio_in_queue),
                audioDownloaded = context.getString(R.string.studio_multi_audio_downloaded),
                audioRetry = context.getString(R.string.studio_multi_audio_retry),
                gifIdle = context.getString(R.string.studio_multi_save_gif),
                gifQueued = context.getString(R.string.studio_multi_gif_queued),
                gifRetry = context.getString(R.string.studio_multi_gif_retry),
                itemFallback = context.getString(R.string.studio_multi_item_fallback),
                defaultValueLabel = context.getString(R.string.defaultValue),
            )
        }
    }

    data class CardSpec(
        val mediaKind: MediaKind,
        val primaryType: DownloadType,
        val resolvedContainer: String?,
        val idlePrimaryLabel: String,
        val showAudioSecondary: Boolean,
        val showGifSecondary: Boolean = false,
    )

    data class SelectionSummary(
        val selectedCount: Int,
        val totalCount: Int,
    ) {
        val hasSelection: Boolean get() = selectedCount > 0
        val allSelected: Boolean get() = totalCount > 0 && selectedCount >= totalCount
    }

    sealed interface BatchTargetResolution<out T> {
        data class Ready<T>(val targets: List<T>, val isSelectedMode: Boolean) : BatchTargetResolution<T>
        data object EmptySelection : BatchTargetResolution<Nothing>
    }

    /**
     * Builds a unique, stable row key even when ResultItem.id == 0, duplicate IDs, or shared URLs occur.
     */
    fun buildRowKey(ordinal: Int, item: ResultItem): String =
        "row_${ordinal}:${item.id}:${item.playlistIndex ?: -1}:${item.url.trim().hashCode()}"

    fun toggleSelection(current: Set<String>, rowKey: String): Set<String> =
        if (rowKey in current) current - rowKey else current + rowKey

    fun toggleSelectAll(current: Set<String>, allRowKeys: List<String>): Set<String> {
        val valid = allRowKeys.toSet()
        val active = current.intersect(valid)
        return if (active.size >= valid.size && valid.isNotEmpty()) emptySet() else valid
    }

    fun pruneSelection(current: Set<String>, validRowKeys: Collection<String>): Set<String> {
        if (current.isEmpty()) return emptySet()
        val validSet = validRowKeys.toSet()
        return current.filterTo(LinkedHashSet()) { it in validSet }
    }

    fun summarizeSelection(selectedKeys: Set<String>, allRowKeys: List<String>): SelectionSummary {
        val validCount = pruneSelection(selectedKeys, allRowKeys).size
        return SelectionSummary(selectedCount = validCount, totalCount = allRowKeys.size)
    }

    /**
     * Resolves batch enqueue targets strictly according to the selection snapshot at press time.
     * When [selectedMode] is true (user tapped "Download selected"), an empty/stale selection
     * MUST NOT silently fall back to downloading all items.
     */
    fun <T> resolveBatchTargets(
        rows: List<T>,
        selectedKeysSnapshot: Set<String>,
        selectedMode: Boolean,
        keyOf: (T) -> String,
    ): BatchTargetResolution<T> {
        if (rows.isEmpty()) return BatchTargetResolution.EmptySelection
        if (!selectedMode) {
            return BatchTargetResolution.Ready(targets = rows, isSelectedMode = false)
        }
        val targets = rows.filter { keyOf(it) in selectedKeysSnapshot }
        return if (targets.isEmpty()) {
            BatchTargetResolution.EmptySelection
        } else {
            BatchTargetResolution.Ready(targets = targets, isSelectedMode = true)
        }
    }

    fun shouldUseCardList(resultCount: Int, isShareActivity: Boolean = false): Boolean =
        !isShareActivity && resultCount in 2..MULTI_RESULT_CARD_LIMIT

    fun extractPostTitle(items: List<ResultItem>): String? =
        items.firstNotNullOfOrNull { item ->
            item.playlistTitle.trim().removeSurrounding("\"")
                .takeIf { it.isNotEmpty() && it != YTDLNIS_SEARCH_SENTINEL }
        }

    fun resolveItemDisplayTitle(
        item: ResultItem,
        oneBasedIndex: Int,
        fallbackTemplate: String = "第 %1\$d 项"
    ): String {
        val cleanTitle = item.title.trim()
        if (cleanTitle.isNotEmpty()) return cleanTitle
        val fallback = String.format(Locale.getDefault(), fallbackTemplate, oneBasedIndex)
        val source = item.author.trim().ifEmpty { item.website.trim() }
        return if (source.isNotEmpty()) "$fallback · $source" else fallback
    }

    fun cleanContainerName(raw: String?, defaultValueLabel: String = "默认"): String? {
        val trimmed = raw.orEmpty().trim()
        if (trimmed.isEmpty() || trimmed.equals(defaultValueLabel, ignoreCase = true)) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in ignoredContainers) return null
        return trimmed.uppercase(Locale.ROOT)
    }

    fun buildCardSpec(
        formats: List<Format>,
        requestedType: DownloadType,
        url: String = "",
        chosenFormat: Format? = null,
        chosenAudioFormats: List<Format> = emptyList(),
        videoContainerPref: String = "",
        audioContainerPref: String = "",
        compatibilityMode: Boolean = false,
        strings: CardStrings = CardStrings(),
        thumb: String = "",
        website: String = "",
    ): CardSpec {
        val videoFormats = formats.filter { StudioFormatCurator.isVideo(it) }
        val audioOnlyFormats = formats.filter { !StudioFormatCurator.isVideo(it) && StudioFormatCurator.hasAudio(it) }
        val isAudioOnlySource = formats.isNotEmpty() && videoFormats.isEmpty() && audioOnlyFormats.isNotEmpty()

        val effectiveType = if (requestedType == DownloadType.audio || isAudioOnlySource) {
            DownloadType.audio
        } else {
            DownloadType.video
        }

        if (effectiveType == DownloadType.audio) {
            val selectedAudio = chosenFormat
                ?: StudioFormatCurator.curateAudioFormats(audioOnlyFormats.ifEmpty { formats }).allSorted.firstOrNull()
            val container = resolveSavedAudioContainer(selectedAudio, audioContainerPref, strings.defaultValueLabel)
            val label = if (container != null) {
                String.format(Locale.getDefault(), strings.downloadAudioFormat, container)
            } else {
                strings.downloadAudioGeneric
            }
            return CardSpec(
                mediaKind = MediaKind.AUDIO,
                primaryType = DownloadType.audio,
                resolvedContainer = container,
                idlePrimaryLabel = label,
                showAudioSecondary = false,
            )
        }

        val hasSeparateAudio = audioOnlyFormats.isNotEmpty()
        val selectedVideo = chosenFormat
            ?: StudioFormatCurator.curateVideoFormats(
                formats = videoFormats,
                hasSeparateAudio = hasSeparateAudio,
                preferCompatibility = compatibilityMode
            ).allSorted.firstOrNull()

        val effectiveAudios = chosenAudioFormats.ifEmpty {
            if (selectedVideo != null && !StudioFormatCurator.hasAudio(selectedVideo) && hasSeparateAudio) {
                listOfNotNull(StudioFormatCurator.curateAudioFormats(audioOnlyFormats).allSorted.firstOrNull())
            } else {
                emptyList()
            }
        }

        val container = resolveSavedVideoContainer(
            selectedVideo = selectedVideo,
            effectiveAudios = effectiveAudios,
            url = url,
            videoContainerPref = videoContainerPref,
            compatibilityMode = compatibilityMode,
            defaultValueLabel = strings.defaultValueLabel,
        )
        val isGif = container == "GIF"
        val hasConcreteFormats = formats.any { !StudioFormatCurator.isGenericPlaceholder(it) }
        val hasExtractableAudio = !hasConcreteFormats || formats.any { StudioFormatCurator.hasAudio(it) }
        val showAudioSecondary = !isGif && hasExtractableAudio
        val showGifSecondary = !isGif && !showAudioSecondary && isLoopingGifCandidate(formats, url, thumb, website)

        val label = when {
            isGif -> strings.downloadGif
            container != null -> String.format(Locale.getDefault(), strings.downloadVideoFormat, container)
            else -> strings.downloadVideoGeneric
        }

        return CardSpec(
            mediaKind = if (isGif) MediaKind.GIF else MediaKind.VIDEO,
            primaryType = DownloadType.video,
            resolvedContainer = container,
            idlePrimaryLabel = label,
            showAudioSecondary = showAudioSecondary,
            showGifSecondary = showGifSecondary,
        )
    }

    internal fun isLoopingGifCandidate(
        formats: List<Format>,
        url: String,
        thumb: String,
        website: String,
    ): Boolean {
        val siteLower = website.trim().lowercase(Locale.ROOT)
        if (siteLower in setOf("giphy", "tenor", "gfycat", "redgifs")) return true
        if (isAnimatedGifUrl(url) || isAnimatedGifUrl(thumb)) return true
        return formats.any { f ->
            f.container.trim().equals("gif", ignoreCase = true) ||
                f.vcodec.trim().equals("gif", ignoreCase = true) ||
                f.format_note.trim().lowercase(Locale.ROOT) in setOf("gif", "animated_gif", "animated-gif") ||
                isAnimatedGifUrl(f.url.orEmpty())
        }
    }

    private fun isAnimatedGifUrl(raw: String): Boolean {
        val clean = raw.trim().substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false
        return clean.endsWith(".gif") ||
            clean.contains("/tweet_video/") ||
            clean.contains("/tweet_video_thumb/") ||
            clean.contains("giphy.com/") ||
            clean.contains("tenor.com/") ||
            clean.contains("redgifs.com/")
    }

    private fun resolveSavedVideoContainer(
        selectedVideo: Format?,
        effectiveAudios: List<Format>,
        url: String,
        videoContainerPref: String,
        compatibilityMode: Boolean,
        defaultValueLabel: String,
    ): String? {
        if (compatibilityMode) return "MP4"

        val pref = cleanContainerName(videoContainerPref, defaultValueLabel)
        if (pref != null) return pref

        if (selectedVideo != null && !StudioFormatCurator.isGenericPlaceholder(selectedVideo)) {
            val vExt = cleanContainerName(selectedVideo.container, defaultValueLabel)
            if (vExt == "GIF" || selectedVideo.vcodec.trim().equals("gif", ignoreCase = true)) {
                return "GIF"
            }
            if (!StudioFormatCurator.hasAudio(selectedVideo) && effectiveAudios.isNotEmpty()) {
                val allMp4Audio = effectiveAudios.all { audio ->
                    val aExt = cleanContainerName(audio.container, defaultValueLabel)
                    val aCodec = StudioFormatCurator.detectAudioCodec(audio)
                    val rawAcodec = audio.acodec.trim().lowercase(Locale.ROOT)
                    aExt in setOf("M4A", "MP4", "AAC", "MP3") ||
                        aCodec == StudioFormatCurator.AudioCodecFamily.AAC ||
                        aCodec == StudioFormatCurator.AudioCodecFamily.MP3 ||
                        rawAcodec.contains("aac") ||
                        rawAcodec.startsWith("mp4a") ||
                        rawAcodec.contains("mp3")
                }
                val allWebmAudio = effectiveAudios.all { audio ->
                    val aExt = cleanContainerName(audio.container, defaultValueLabel)
                    val aCodec = StudioFormatCurator.detectAudioCodec(audio)
                    val rawAcodec = audio.acodec.trim().lowercase(Locale.ROOT)
                    aExt in setOf("WEBM", "OPUS", "OGG") ||
                        aCodec == StudioFormatCurator.AudioCodecFamily.OPUS ||
                        aCodec == StudioFormatCurator.AudioCodecFamily.VORBIS ||
                        rawAcodec.contains("opus") ||
                        rawAcodec.contains("vorbis")
                }
                val vCodec = StudioFormatCurator.detectVideoCodec(selectedVideo)
                if ((vExt == "MP4" || vExt == "M4V") && vCodec != StudioFormatCurator.VideoCodecFamily.VP9 && allMp4Audio) {
                    return "MP4"
                }
                if (vExt == "WEBM" && allWebmAudio) {
                    return "WEBM"
                }
                if (vExt != null) {
                    return "MKV"
                }
            }
            if (vExt != null) return vExt
        }

        val cleanUrlPath = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        if (cleanUrlPath.endsWith(".gif")) return "GIF"
        return null
    }

    private fun resolveSavedAudioContainer(
        selectedAudio: Format?,
        audioContainerPref: String,
        defaultValueLabel: String,
    ): String? {
        val pref = cleanContainerName(audioContainerPref, defaultValueLabel)
        if (pref != null && pref != "WEBM") return pref

        if (selectedAudio != null && !StudioFormatCurator.isGenericPlaceholder(selectedAudio)) {
            val ext = cleanContainerName(selectedAudio.container, defaultValueLabel)
            val codec = StudioFormatCurator.detectAudioCodec(selectedAudio)
            val rawAcodec = selectedAudio.acodec.trim().lowercase(Locale.ROOT)
            return when {
                codec == StudioFormatCurator.AudioCodecFamily.OPUS || rawAcodec.contains("opus") || ext == "OPUS" -> "OPUS"
                codec == StudioFormatCurator.AudioCodecFamily.VORBIS || rawAcodec.contains("vorbis") || ext == "OGG" -> "OGG"
                codec == StudioFormatCurator.AudioCodecFamily.AAC || rawAcodec.contains("aac") || rawAcodec.startsWith("mp4a") || ext == "M4A" -> "M4A"
                codec == StudioFormatCurator.AudioCodecFamily.MP3 || rawAcodec.contains("mp3") || ext == "MP3" -> "MP3"
                codec == StudioFormatCurator.AudioCodecFamily.FLAC || rawAcodec.contains("flac") || ext == "FLAC" -> "FLAC"
                ext != null && ext != "WEBM" && ext != "MP4" -> ext
                else -> null
            }
        }
        return null
    }

    fun initialState(inQueue: Boolean, inHistoryOrArchive: Boolean): ActionState = when {
        inQueue -> ActionState.ALREADY_QUEUED
        inHistoryOrArchive -> ActionState.ALREADY_DOWNLOADED
        else -> ActionState.IDLE
    }

    fun transition(current: ActionState, event: ActionEvent): ActionState = when (event) {
        ActionEvent.Click -> if (current.isEnabled) ActionState.QUEUING else current
        ActionEvent.EnqueueSucceeded -> ActionState.QUEUED
        is ActionEvent.DuplicateDetected -> {
            if (event.alreadyDownloaded) ActionState.ALREADY_DOWNLOADED else ActionState.ALREADY_QUEUED
        }
        ActionEvent.EnqueueFailed -> ActionState.FAILED
    }

    fun primaryButtonText(
        spec: CardSpec,
        state: ActionState,
        strings: CardStrings = CardStrings(),
    ): String = when (state) {
        ActionState.IDLE -> spec.idlePrimaryLabel
        ActionState.QUEUING -> strings.queuing
        ActionState.QUEUED -> strings.queued
        ActionState.ALREADY_QUEUED -> strings.alreadyInQueue
        ActionState.ALREADY_DOWNLOADED -> strings.alreadyDownloaded
        ActionState.FAILED -> strings.failedRetry
    }

    fun audioButtonText(
        state: ActionState,
        strings: CardStrings = CardStrings(),
    ): String = when (state) {
        ActionState.IDLE, ActionState.QUEUING -> strings.audioIdle
        ActionState.QUEUED -> strings.audioQueued
        ActionState.ALREADY_QUEUED -> strings.audioInQueue
        ActionState.ALREADY_DOWNLOADED -> strings.audioDownloaded
        ActionState.FAILED -> strings.audioRetry
    }

    fun gifButtonText(
        state: ActionState,
        strings: CardStrings = CardStrings(),
    ): String = when (state) {
        ActionState.IDLE, ActionState.QUEUING -> strings.gifIdle
        ActionState.QUEUED, ActionState.ALREADY_QUEUED, ActionState.ALREADY_DOWNLOADED -> strings.gifQueued
        ActionState.FAILED -> strings.gifRetry
    }
}
