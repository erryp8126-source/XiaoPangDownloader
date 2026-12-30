/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.yunx.app.R
import com.yunx.app.data.network.video.VideoBackgroundMusic
import com.yunx.app.data.network.video.VideoMedia
import com.yunx.app.data.network.video.VideoMediaKind
import com.yunx.app.data.network.video.VideoParseResult
import com.yunx.app.ui.SnackbarController
import com.yunx.app.ui.items.MultiSelectAction
import com.yunx.app.ui.items.MultiSelectBar
import com.yunx.app.ui.items.logoRes
import com.yunx.app.ui.preview.MediaPlayerPane
import com.yunx.app.ui.preview.PreviewKind
import com.yunx.app.ui.preview.PreviewLauncher
import com.yunx.app.ui.preview.PreviewMedia
import com.yunx.app.ui.preview.previewNetworkHeaders
import com.yunx.app.ui.resolve.formatSize
import com.yunx.app.ui.theme.ListGroupGap
import com.yunx.app.ui.theme.listGroupShape
import com.yunx.app.util.AppStrings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 图集每页展示的张数（两列 → 每页 5 行） */
private const val IMAGE_PAGE_SIZE = 10

/** 跨 Tab 切换保存已入队集合与「已加入 N 项 · 查看」状态（in-flight 为瞬态不持久化） */
private val DownloadStateSaver: Saver<VideoResultDownloadState, List<Any>> = Saver(
    save = { state ->
        listOf(
            ArrayList(state.queuedKeys),
            state.batchAddedCount ?: -1
        )
    },
    restore = { raw ->
        @Suppress("UNCHECKED_CAST")
        val keys = (raw.getOrNull(0) as? List<String>).orEmpty().toSet()
        val addedCount = (raw.getOrNull(1) as? Int)?.takeIf { it >= 0 }
        VideoResultDownloadState(
            queuedKeys = keys,
            batchAddedCount = addedCount
        )
    }
)

/**
 * 视频/图文解析结果区：
 * 1. 合并头部（平台图标 + 作者 + 标题最多两行 + 右侧复制文案图标按钮 + 多图「选择」按钮）；
 * 2. 正文文案仅在与标题不同且非标题截断前缀时展示（折叠 3 行，可展开）；
 * 3. 单张图片：单张大卡片 + 主按钮「下载图片」（动态照片标注「动态照片」），不显示 1/1 与底部全部下载；
 * 4. 多张图片（≥ 2）：两列网格 + 分页 + 顶栏「选择」/长按多选 + 单格下载完成显示 ✓ 防重复入队 +
 *    底部「全部下载」点击后变为「已加入 N 项 · 查看」跳转下载页；
 * 5. 含视频的结果：主按钮「视频 · 下载」与「仅音频」次要按钮同行并排。
 */
@Composable
fun VideoResultSection(
    result: VideoParseResult,
    onDownloadMedia: (VideoMedia, ((Boolean) -> Unit)?) -> Unit,
    /** 「仅音频」：产物是 `.m4a`，对视频条目与主下载按钮同行并排展示 */
    onDownloadAudio: (VideoMedia, ((Boolean) -> Unit)?) -> Unit,
    /** 背景音乐卡片下载（保存为 `.mp3` 或 `.m4a`） */
    onDownloadBackgroundMusic: (VideoBackgroundMusic, ((Boolean) -> Unit)?) -> Unit = { _, cb -> cb?.invoke(false) },
    onDownloadBatch: (List<VideoMedia>, Boolean, ((Set<String>) -> Unit)?) -> Unit,
    onOpenDownloads: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val downloadableMedias = remember(result) {
        result.medias.filter { it.url.isNotBlank() || (it.kind == VideoMediaKind.VIDEO && it.audioUrl.isNotBlank()) }
    }
    val images = remember(result) {
        result.medias.filter { it.kind == VideoMediaKind.IMAGE && it.url.isNotBlank() }
    }
    val imageLayout = remember(result) { resolveImageNoteLayout(result.medias) }
    val showBodyBlock = remember(result.title, result.text) {
        shouldShowBodyText(result.title, result.text)
    }
    val showSaveModeSelector = remember(result.medias) {
        shouldShowSaveModeSelector(result.medias)
    }
    val saveModeAvailability = remember(result.medias) {
        computeSaveModeAvailability(result.medias)
    }
    val backgroundMusic = remember(result.music) {
        result.music?.takeIf { it.url.isNotBlank() }
    }

    val resultIdentity = remember(result) {
        "${result.platform.name}|${result.url}|${result.title}|${result.medias.size}|${result.medias.firstOrNull()?.url.orEmpty()}|${backgroundMusic?.url.orEmpty()}"
    }
    var saveMode by rememberSaveable(resultIdentity) {
        mutableStateOf(defaultSaveMode(saveModeAvailability))
    }
    LaunchedEffect(saveModeAvailability, saveMode) {
        if (!saveModeAvailability.isEnabled(saveMode)) {
            saveMode = defaultSaveMode(saveModeAvailability)
        }
    }
    var downloadState by rememberSaveable(resultIdentity, stateSaver = DownloadStateSaver) {
        mutableStateOf(VideoResultDownloadState())
    }

    var selectionMode by rememberSaveable(resultIdentity) { mutableStateOf(false) }
    var selectedUrls by remember(resultIdentity) { mutableStateOf(emptySet<String>()) }
    val exitSelection: () -> Unit = {
        selectionMode = false
        selectedUrls = emptySet()
    }

    BackHandler {
        if (selectionMode) exitSelection() else onBack()
    }

    val requestSingleDownload: (VideoMedia) -> Unit = { media ->
        val effectiveMode = if (showSaveModeSelector) saveMode else MediaSaveMode.LIVE_PHOTO
        if (isMediaAllowedInSaveMode(media, effectiveMode, showSaveModeSelector)) {
            val effectiveMedia = applySaveModeToMedia(media, effectiveMode)
            val key = mediaDownloadKey(media, effectiveMode)
            val transition = downloadState.onSingleClick(key)
            if (transition.shouldEnqueue) {
                downloadState = transition.state
                onDownloadMedia(effectiveMedia) { ok ->
                    downloadState = if (ok) {
                        downloadState.confirmSingleQueued(key)
                    } else {
                        downloadState.rollbackSingleFailed(key)
                    }
                }
            }
        }
    }

    val requestAudioDownload: (VideoMedia) -> Unit = { media ->
        val key = audioDownloadKey(media)
        val transition = downloadState.onSingleClick(key)
        if (transition.shouldEnqueue) {
            downloadState = transition.state
            onDownloadAudio(media) { ok ->
                downloadState = if (ok) {
                    downloadState.confirmSingleQueued(key)
                } else {
                    downloadState.rollbackSingleFailed(key)
                }
            }
        }
    }

    val requestBackgroundMusicDownload: (VideoBackgroundMusic) -> Unit = { music ->
        val key = backgroundMusicDownloadKey(music.url)
        val transition = downloadState.onSingleClick(key)
        if (transition.shouldEnqueue) {
            downloadState = transition.state
            onDownloadBackgroundMusic(music) { ok ->
                downloadState = if (ok) {
                    downloadState.confirmSingleQueued(key)
                } else {
                    downloadState.rollbackSingleFailed(key)
                }
            }
        }
    }

    val batchTargets = remember(result.medias, downloadableMedias, showSaveModeSelector, saveMode) {
        if (showSaveModeSelector) {
            selectRawBatchMediasForSaveMode(result.medias, saveMode)
        } else {
            downloadableMedias
        }
    }

    val requestDownloadAll: (List<VideoMedia>) -> Unit = { targets ->
        val effectiveMode = if (showSaveModeSelector) saveMode else MediaSaveMode.LIVE_PHOTO
        val expectedGen = downloadState.batchGeneration
        val targetPairs = targets
            .filter { isMediaAllowedInSaveMode(it, effectiveMode, showSaveModeSelector) }
            .map { media ->
                val key = mediaDownloadKey(media, effectiveMode)
                val effectiveMedia = applySaveModeToMedia(media, effectiveMode)
                key to effectiveMedia
            }.distinctBy { it.first }
        val allKeys = targetPairs.map { it.first }
        val transition = downloadState.onBatchDownloadAllClick(allKeys)
        downloadState = transition.state
        if (transition.keysToEnqueue.isNotEmpty()) {
            val keySet = transition.keysToEnqueue.toSet()
            val pendingPairs = targetPairs.filter { it.first in keySet }
            val attemptedKeys = pendingPairs.map { it.first }
            val pendingMedias = pendingPairs.map { it.second }
            onDownloadBatch(pendingMedias, false) { queuedUrls ->
                val queuedKeys = pendingPairs
                    .filter { (_, media) -> media.url in queuedUrls }
                    .map { (key, _) -> key }
                    .toSet()
                downloadState = downloadState.completeBatch(
                    attemptedKeys = attemptedKeys,
                    succeededKeys = queuedKeys,
                    all = true,
                    expectedGeneration = expectedGen
                )
            }
        }
    }

    val requestDownloadSelected: () -> Unit = {
        val effectiveMode = if (showSaveModeSelector) saveMode else MediaSaveMode.LIVE_PHOTO
        val chosen = images.filter {
            it.url in selectedUrls && isMediaAllowedInSaveMode(it, effectiveMode, showSaveModeSelector)
        }
        val chosenPairs = chosen.map { media ->
            mediaDownloadKey(media, effectiveMode) to applySaveModeToMedia(media, effectiveMode)
        }.distinctBy { it.first }
        val unqueuedKeys = downloadState.filterUnqueuedKeys(chosenPairs.map { it.first }).toSet()
        val pendingPairs = chosenPairs.filter { it.first in unqueuedKeys }
        if (pendingPairs.isEmpty()) {
            exitSelection()
        } else {
            val attemptedKeys = pendingPairs.map { it.first }
            val pendingMedias = pendingPairs.map { it.second }
            downloadState = downloadState.copy(inFlightKeys = downloadState.inFlightKeys + attemptedKeys)
            onDownloadBatch(pendingMedias, true) { queuedUrls ->
                val queuedKeys = pendingPairs
                    .filter { (_, media) -> media.url in queuedUrls }
                    .map { (key, _) -> key }
                    .toSet()
                downloadState = downloadState.completeBatch(attemptedKeys, queuedKeys, all = false)
                if (selectionMode) {
                    selectedUrls = selectedUrls - queuedUrls
                    if (selectedUrls.isEmpty()) exitSelection()
                }
            }
        }
    }

    val showBottomDownloadAllBar = !selectionMode && when (imageLayout) {
        ImageNoteLayout.SINGLE_CARD -> false
        ImageNoteLayout.GRID -> batchTargets.size >= 2
        ImageNoteLayout.NONE -> downloadableMedias.size >= 2 && batchTargets.isNotEmpty()
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (selectionMode && imageLayout == ImageNoteLayout.GRID) {
                    ImageSelectionTopBar(
                        selectedCount = selectedUrls.size,
                        allSelected = images.isNotEmpty() && selectedUrls.size == images.size,
                        onExit = exitSelection,
                        onToggleSelectAll = {
                            selectedUrls = if (selectedUrls.size == images.size) {
                                emptySet()
                            } else {
                                images.map { it.url }.toSet()
                            }
                        }
                    )
                } else {
                    VideoResultHeader(
                        result = result,
                        showSelectButton = imageLayout == ImageNoteLayout.GRID,
                        onEnterSelection = {
                            selectionMode = true
                            selectedUrls = emptySet()
                        },
                        onBack = onBack
                    )
                }

                if (showSaveModeSelector && !selectionMode) {
                    SaveModeSelectorRow(
                        selectedMode = saveMode,
                        availability = saveModeAvailability,
                        onSelectMode = { nextMode ->
                            if (nextMode != saveMode && saveModeAvailability.isEnabled(nextMode)) {
                                saveMode = nextMode
                                downloadState = downloadState.onSaveModeChanged()
                            }
                        }
                    )
                }

                when (imageLayout) {
                    ImageNoteLayout.SINGLE_CARD -> {
                        val singleImage = images.first()
                        SingleImageCardContent(
                            result = result,
                            media = singleImage,
                            saveMode = saveMode,
                            backgroundMusic = backgroundMusic,
                            musicQueued = backgroundMusic?.let {
                                downloadState.isQueued(backgroundMusicDownloadKey(it.url))
                            } ?: false,
                            showBodyBlock = showBodyBlock,
                            downloadState = downloadState.statusOf(mediaDownloadKey(singleImage, saveMode)),
                            onOpenImage = { clicked ->
                                openMediaPreview(result, images, clicked, requestSingleDownload)
                            },
                            onDownloadImage = requestSingleDownload,
                            onDownloadBackgroundMusic = requestBackgroundMusicDownload,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    ImageNoteLayout.GRID -> {
                        ImageNoteGridContent(
                            result = result,
                            images = images,
                            saveMode = saveMode,
                            backgroundMusic = backgroundMusic,
                            musicQueued = backgroundMusic?.let {
                                downloadState.isQueued(backgroundMusicDownloadKey(it.url))
                            } ?: false,
                            showBodyBlock = showBodyBlock,
                            selectionMode = selectionMode,
                            selectedUrls = selectedUrls,
                            downloadState = downloadState,
                            onOpenImage = { clicked ->
                                openMediaPreview(result, images, clicked, requestSingleDownload)
                            },
                            onToggleSelect = { media ->
                                selectedUrls = if (media.url in selectedUrls) {
                                    selectedUrls - media.url
                                } else {
                                    selectedUrls + media.url
                                }
                            },
                            onEnterSelection = { media ->
                                selectionMode = true
                                selectedUrls = selectedUrls + media.url
                            },
                            onDownloadImage = requestSingleDownload,
                            onDownloadBackgroundMusic = requestBackgroundMusicDownload,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    ImageNoteLayout.NONE -> {
                        VideoAndMixedContent(
                            result = result,
                            medias = downloadableMedias,
                            saveMode = if (showSaveModeSelector) saveMode else MediaSaveMode.LIVE_PHOTO,
                            showSaveModeSelector = showSaveModeSelector,
                            backgroundMusic = backgroundMusic,
                            musicQueued = backgroundMusic?.let {
                                downloadState.isQueued(backgroundMusicDownloadKey(it.url))
                            } ?: false,
                            showBodyBlock = showBodyBlock,
                            downloadState = downloadState,
                            onDownloadMedia = requestSingleDownload,
                            onDownloadAudio = requestAudioDownload,
                            onDownloadBackgroundMusic = requestBackgroundMusicDownload,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (showBottomDownloadAllBar) {
                    val hasMotionInBatch = saveMode == MediaSaveMode.LIVE_PHOTO && batchTargets.any(::isMotionPhoto)
                    DownloadAllBar(
                        totalCount = batchTargets.size,
                        hasMotionPhoto = hasMotionInBatch,
                        batchAddedCount = downloadState.batchAddedCount,
                        batchInFlight = downloadState.batchInFlight,
                        onDownloadAll = { requestDownloadAll(batchTargets) },
                        onOpenDownloads = onOpenDownloads
                    )
                }
            }

            if (selectionMode && imageLayout == ImageNoteLayout.GRID) {
                MultiSelectBar(
                    count = selectedUrls.size,
                    actions = listOf(
                        MultiSelectAction(
                            label = stringResource(R.string.sh_download_selected),
                            icon = Icons.Outlined.Download,
                            tint = MaterialTheme.colorScheme.primary,
                            onClick = requestDownloadSelected
                        )
                    )
                )
            }
        }
    }
}

/**
 * 合并头部：返回 + 平台图标 + 作者（与发布时间） + 标题（只显示一次，最多两行） +
 * 右侧「复制文案」图标按钮 +（多图模式）「选择」按钮。
 */
@Composable
private fun VideoResultHeader(
    result: VideoParseResult,
    showSelectButton: Boolean,
    onEnterSelection: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val authorOrPlatform = result.author.trim().ifEmpty { result.platform.displayName }
    val dateText = remember(result.timestampSeconds) { formatVideoDate(result.timestampSeconds) }
    val metaLine = if (dateText.isNotBlank()) "$authorOrPlatform  ·  $dateText" else authorOrPlatform
    val trimmedTitle = result.title.trim()
    val fallbackTitle = if (trimmedTitle.isEmpty() && result.text.isBlank()) {
        stringResource(R.string.sh_video_content)
    } else {
        trimmedTitle
    }
    val copyableCaption = result.text.trim().ifEmpty { trimmedTitle }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.sh_back)
            )
        }
        Image(
            painter = painterResource(result.platform.logoRes()),
            contentDescription = result.platform.displayName,
            modifier = Modifier.size(36.dp),
            contentScale = ContentScale.Fit
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = metaLine,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (fallbackTitle.isNotEmpty()) {
                Text(
                    text = fallbackTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (copyableCaption.isNotEmpty()) {
            IconButton(onClick = { copyVideoCaption(context, copyableCaption) }) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.sh_copy_caption),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (showSelectButton) {
            TextButton(onClick = onEnterSelection) {
                Text(stringResource(R.string.sh_select))
            }
        }
    }
}

/**
 * 正文文案块：仅在 [shouldShowBodyText] 为 true 时展示，默认折叠为 3 行，超出时可点击展开/收起。
 */
@Composable
private fun VideoBodyTextBlock(
    text: String,
    modifier: Modifier = Modifier
) {
    val cleanText = text.trim()
    if (cleanText.isEmpty()) return

    var expanded by rememberSaveable(cleanText) { mutableStateOf(false) }
    var hasOverflow by remember(cleanText) { mutableStateOf(false) }
    val canToggle = hasOverflow || expanded

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = cleanText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layoutResult ->
                if (!expanded) {
                    hasOverflow = layoutResult.hasVisualOverflow
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = canToggle) { expanded = !expanded }
        )
        if (canToggle) {
            Text(
                text = if (expanded) stringResource(R.string.sh_collapse) else stringResource(R.string.sh_expand),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clickable { expanded = !expanded }
            )
        }
    }
}

/**
 * 三选一保存方式选择条（静图 | 实况 | 视频）：
 * - 始终完整展示三项，不可用的选项置灰禁用而非隐藏；
 * - 切换后同步作用于「全部下载」与每一项的单项下载图标。
 */
@Composable
private fun SaveModeSelectorRow(
    selectedMode: MediaSaveMode,
    availability: SaveModeAvailability,
    onSelectMode: (MediaSaveMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = listOf(
        MediaSaveMode.STATIC to stringResource(R.string.sh_save_mode_static),
        MediaSaveMode.LIVE_PHOTO to stringResource(R.string.sh_save_mode_live),
        MediaSaveMode.VIDEO to stringResource(R.string.sh_media_video)
    )
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            options.forEach { (mode, label) ->
                val enabled = availability.isEnabled(mode)
                val selected = enabled && selectedMode == mode
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = enabled) { onSelectMode(mode) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = when {
                                !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                selected -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * 背景音乐卡片（位于结果列表末尾；仅在存在有效 `music.playUrl` 时显示）：
 * 显示标题、作者（有则显示）、时长（有则显示）与独立下载按钮（按 Content-Type/URL 保存为 mp3 或 m4a）。
 */
@Composable
private fun BackgroundMusicCard(
    music: VideoBackgroundMusic,
    queued: Boolean,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val titleText = music.title.trim().ifEmpty { stringResource(R.string.sh_bgm_title) }
    val durationText = remember(music.durationSeconds) { formatMusicDuration(music.durationSeconds) }
    val subtitleText = remember(music.author, durationText) {
        buildList {
            music.author.trim().takeIf { it.isNotEmpty() }?.let(::add)
            durationText.takeIf { it.isNotEmpty() }?.let(::add)
        }.joinToString("  ·  ")
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.MusicNote,
                        contentDescription = stringResource(R.string.sh_bgm_title),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.sh_bgm_title),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitleText.isNotEmpty()) {
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (queued) {
                FilledTonalButton(
                    onClick = onDownload,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.sh_added_to_downloads))
                }
            } else {
                OutlinedButton(
                    onClick = onDownload,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = stringResource(R.string.sh_download_bgm),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.sh_download))
                }
            }
        }
    }
}

/**
 * 单张图片结果布局：单张大卡片 + 一个主下载按钮（不显示 1/1 角标，也不显示底部「全部下载（1 项）」）。
 */
@Composable
private fun SingleImageCardContent(
    result: VideoParseResult,
    media: VideoMedia,
    saveMode: MediaSaveMode,
    backgroundMusic: VideoBackgroundMusic?,
    musicQueued: Boolean,
    showBodyBlock: Boolean,
    downloadState: MediaDownloadState,
    onOpenImage: (VideoMedia) -> Unit,
    onDownloadImage: (VideoMedia) -> Unit,
    onDownloadBackgroundMusic: (VideoBackgroundMusic) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val request = remember(context, media.url, media.headers) {
        ImageRequest.Builder(context)
            .data(media.url)
            .httpHeaders(previewNetworkHeaders(media.headers))
            .build()
    }
    val motion = isMotionPhoto(media)
    val saveAsMotion = motion && saveMode == MediaSaveMode.LIVE_PHOTO
    val queued = downloadState == MediaDownloadState.QUEUED

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showBodyBlock) {
            VideoBodyTextBlock(text = result.text)
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .clickable { onOpenImage(media) },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = request,
                    contentDescription = result.title.ifBlank { stringResource(R.string.sh_media_image) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 220.dp, max = 420.dp),
                    contentScale = ContentScale.Fit
                )
                if (motion) {
                    CellBadge(
                        text = stringResource(R.string.sh_motion_photo),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                    )
                }
            }
        }

        if (queued) {
            FilledTonalButton(
                onClick = { onDownloadImage(media) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (saveAsMotion) {
                        "${stringResource(R.string.sh_motion_photo)} · ${stringResource(R.string.sh_added_to_downloads)}"
                    } else {
                        stringResource(R.string.sh_added_to_downloads)
                    }
                )
            }
        } else {
            Button(
                onClick = { onDownloadImage(media) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (saveAsMotion) {
                        stringResource(R.string.sh_download_motion_photo)
                    } else {
                        stringResource(R.string.sh_download_image)
                    }
                )
            }
        }

        backgroundMusic?.let { music ->
            BackgroundMusicCard(
                music = music,
                queued = musicQueued,
                onDownload = { onDownloadBackgroundMusic(music) }
            )
        }
    }
}

/**
 * 多选态顶栏：结构与网盘多选保持一致 —— 返回键退出多选，标题显示已选张数，右侧全选/取消全选。
 */
@Composable
private fun ImageSelectionTopBar(
    selectedCount: Int,
    allSelected: Boolean,
    onExit: () -> Unit,
    onToggleSelectAll: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onExit) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.sh_exit_multi_select))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.sh_selected_count_images, selectedCount),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = if (allSelected) stringResource(R.string.sh_all_selected) else stringResource(R.string.sh_tap_image_to_select),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = onToggleSelectAll) {
            Text(if (allSelected) stringResource(R.string.sh_deselect_all) else stringResource(R.string.sh_select_all))
        }
    }
}

/**
 * 多张图片（≥ 2）网格内容：（可选）正文文案块 +（多页时）分页条 + 两列缩略图网格。
 */
@Composable
private fun ImageNoteGridContent(
    result: VideoParseResult,
    images: List<VideoMedia>,
    saveMode: MediaSaveMode,
    backgroundMusic: VideoBackgroundMusic?,
    musicQueued: Boolean,
    showBodyBlock: Boolean,
    selectionMode: Boolean,
    selectedUrls: Set<String>,
    downloadState: VideoResultDownloadState,
    onOpenImage: (VideoMedia) -> Unit,
    onToggleSelect: (VideoMedia) -> Unit,
    onEnterSelection: (VideoMedia) -> Unit,
    onDownloadImage: (VideoMedia) -> Unit,
    onDownloadBackgroundMusic: (VideoBackgroundMusic) -> Unit,
    modifier: Modifier = Modifier
) {
    val pageCount = (images.size + IMAGE_PAGE_SIZE - 1) / IMAGE_PAGE_SIZE
    var page by rememberSaveable(images) { mutableStateOf(0) }
    val pageImages = remember(page, images) {
        images.drop(page * IMAGE_PAGE_SIZE).take(IMAGE_PAGE_SIZE)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (showBodyBlock) {
            VideoBodyTextBlock(
                text = result.text,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)
            )
        }
        if (pageCount > 1) {
            ImagePagerBar(
                page = page,
                pageCount = pageCount,
                total = images.size,
                onPageChange = { page = it }
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = if (selectionMode) 96.dp else 12.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(count = pageImages.size, key = { pageImages[it].url }) { i ->
                val media = pageImages[i]
                ImageGridCell(
                    media = media,
                    index = page * IMAGE_PAGE_SIZE + i,
                    total = images.size,
                    selectionMode = selectionMode,
                    selected = media.url in selectedUrls,
                    queued = downloadState.isQueued(mediaDownloadKey(media, saveMode)),
                    onClick = { if (selectionMode) onToggleSelect(media) else onOpenImage(media) },
                    onLongClick = { onEnterSelection(media) },
                    onDownload = { onDownloadImage(media) }
                )
            }
            if (backgroundMusic != null) {
                item(
                    key = "background_music",
                    span = { GridItemSpan(maxLineSpan) }
                ) {
                    BackgroundMusicCard(
                        music = backgroundMusic,
                        queued = musicQueued,
                        onDownload = { onDownloadBackgroundMusic(backgroundMusic) },
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

/** 图集分页条：`共 N 张 · 第 1/3 页` + 上一页 / 下一页 */
@Composable
private fun ImagePagerBar(page: Int, pageCount: Int, total: Int, onPageChange: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.sh_page_info, total, page + 1, pageCount),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = { onPageChange(page - 1) }, enabled = page > 0) {
            Text(stringResource(R.string.sh_prev_page))
        }
        TextButton(onClick = { onPageChange(page + 1) }, enabled = page < pageCount - 1) {
            Text(stringResource(R.string.sh_next_page))
        }
    }
}

/**
 * 图集缩略图格子：1:1 裁剪 + 左上角「序号/总数（· 动态照片）」角标 + 右下角下载/✓ 按钮；长按进入多选。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageGridCell(
    media: VideoMedia,
    index: Int,
    total: Int,
    selectionMode: Boolean,
    selected: Boolean,
    queued: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDownload: () -> Unit
) {
    val context = LocalContext.current
    val request = remember(context, media.url, media.headers) {
        ImageRequest.Builder(context)
            .data(media.url)
            .httpHeaders(previewNetworkHeaders(media.headers))
            .build()
    }
    val motion = isMotionPhoto(media)
    val badgeText = if (motion) {
        "${index + 1}/$total · ${stringResource(R.string.sh_motion_photo)}"
    } else {
        "${index + 1}/$total"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Box {
            AsyncImage(
                model = request,
                contentDescription = stringResource(R.string.sh_image_index, index + 1),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )

            if (selected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
                )
            }

            CellBadge(
                text = badgeText,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
            )

            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = null,
                    modifier = Modifier.align(Alignment.TopEnd)
                )
            } else {
                IconButton(
                    onClick = onDownload,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .size(34.dp)
                        .background(
                            color = if (queued) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            shape = CircleShape
                        )
                ) {
                    Icon(
                        imageVector = if (queued) Icons.Outlined.Check else Icons.Outlined.Download,
                        contentDescription = if (queued) {
                            stringResource(R.string.sh_added_to_downloads)
                        } else if (motion) {
                            stringResource(R.string.sh_download_motion_photo)
                        } else {
                            stringResource(R.string.sh_download_this_image)
                        },
                        modifier = Modifier.size(18.dp),
                        tint = if (queued) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
            }
        }
    }
}

/** 缩略图角标（胶囊） */
@Composable
private fun CellBadge(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHighest
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 底部下载栏：
 * - 未点击全部下载前显示「全部下载（N 项）」；
 * - 点击入队成功后变为「已加入 N 项 · 查看」，点「查看」跳转到下载页。
 */
@Composable
private fun DownloadAllBar(
    totalCount: Int,
    hasMotionPhoto: Boolean,
    batchAddedCount: Int?,
    batchInFlight: Boolean,
    onDownloadAll: () -> Unit,
    onOpenDownloads: () -> Unit
) {
    if (totalCount <= 0) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (batchAddedCount != null) {
            FilledTonalButton(
                onClick = onOpenDownloads,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .height(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.sh_added_count_view, batchAddedCount),
                    fontWeight = FontWeight.Medium
                )
            }
        } else {
            Button(
                onClick = onDownloadAll,
                enabled = !batchInFlight,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .height(48.dp)
            ) {
                Text(
                    text = if (hasMotionPhoto) {
                        stringResource(R.string.sh_download_all_motion_count, totalCount)
                    } else {
                        stringResource(R.string.sh_download_all_count, totalCount)
                    }
                )
            }
        }
    }
}

/**
 * 含视频（或混合媒体）的结果布局：
 * - 内联首条视频播放器（默认暂停）；
 * - 视频条目采用「视频 · 下载」主按钮 + 同行并排「仅音频」次要按钮（复用 onDownloadAudio）。
 */
@Composable
private fun VideoAndMixedContent(
    result: VideoParseResult,
    medias: List<VideoMedia>,
    saveMode: MediaSaveMode,
    showSaveModeSelector: Boolean,
    backgroundMusic: VideoBackgroundMusic?,
    musicQueued: Boolean,
    showBodyBlock: Boolean,
    downloadState: VideoResultDownloadState,
    onDownloadMedia: (VideoMedia) -> Unit,
    onDownloadAudio: (VideoMedia) -> Unit,
    onDownloadBackgroundMusic: (VideoBackgroundMusic) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(ListGroupGap)
    ) {
        if (showBodyBlock) {
            item(key = "body_text") {
                VideoBodyTextBlock(
                    text = result.text,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }
        }

        firstVideoOf(result)?.let { video ->
            item(key = "inline_video") {
                InlineVideoPlayer(
                    media = video.toPreviewMedia(result.title),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
        }

        itemsIndexed(medias) { index, media ->
            val downloadAllowed = isMediaAllowedInSaveMode(media, saveMode, showSaveModeSelector)
            VideoMediaCard(
                index = index,
                count = medias.size,
                media = media,
                saveMode = saveMode,
                downloadEnabled = downloadAllowed,
                mediaQueued = downloadState.isQueued(mediaDownloadKey(media, saveMode)),
                audioQueued = downloadState.isQueued(audioDownloadKey(media)),
                onDownload = { onDownloadMedia(media) },
                onDownloadAudio = { onDownloadAudio(media) },
                onPreview = {
                    openMediaPreview(
                        result = result,
                        group = listOf(media),
                        clicked = media,
                        onDownloadMedia = if (downloadAllowed) onDownloadMedia else null
                    )
                }
            )
        }

        if (backgroundMusic != null) {
            item(key = "background_music") {
                BackgroundMusicCard(
                    music = backgroundMusic,
                    queued = musicQueued,
                    onDownload = { onDownloadBackgroundMusic(backgroundMusic) },
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

/** 结果里的第一条视频 */
private fun firstVideoOf(result: VideoParseResult): VideoMedia? =
    result.medias.firstOrNull { it.kind == VideoMediaKind.VIDEO && it.url.isNotBlank() }

/** 内联视频播放器：默认停住不播（`active = false`） */
@Composable
private fun InlineVideoPlayer(media: PreviewMedia, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(MaterialTheme.shapes.large),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        MediaPlayerPane(
            media = media,
            active = false,
            onFullscreenChanged = {},
            allowFullscreen = false,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/**
 * 媒体操作卡片：
 * - 视频：主按钮「视频 · 下载」，同一行并排放「仅音频」次要按钮；
 * - 动态照片 / 图片 / 音频：按类型显示主按钮并标注「动态照片」。
 */
@Composable
private fun VideoMediaCard(
    index: Int,
    count: Int,
    media: VideoMedia,
    saveMode: MediaSaveMode,
    downloadEnabled: Boolean,
    mediaQueued: Boolean,
    audioQueued: Boolean,
    onDownload: () -> Unit,
    onDownloadAudio: () -> Unit,
    onPreview: () -> Unit
) {
    val motion = isMotionPhoto(media)
    val saveAsMotion = motion && saveMode == MediaSaveMode.LIVE_PHOTO
    val qualitySpec = formatMediaQualitySpec(media.width, media.height, media.quality)
    val subtitle = buildList {
        if (motion) {
            add(stringResource(R.string.sh_motion_photo))
        } else if (qualitySpec.isNotBlank()) {
            add(qualitySpec)
        }
        if (media.size > 0) add(formatSize(media.size))
    }.joinToString("  ·  ")

    val headline = if (count > 1) {
        val typeLabel = if (motion) stringResource(R.string.sh_motion_photo) else videoMediaKindLabel(media.kind)
        "${index + 1}. $typeLabel"
    } else {
        subtitle
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = listGroupShape(index, count),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (headline.isNotBlank()) {
                        Text(
                            text = headline,
                            style = if (count > 1) {
                                MaterialTheme.typography.bodyLarge
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                            color = if (count > 1) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (count > 1 && subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(onClick = onPreview, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Visibility,
                        contentDescription = stringResource(R.string.sh_preview),
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (media.kind == VideoMediaKind.VIDEO) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (mediaQueued) {
                        FilledTonalButton(
                            onClick = onDownload,
                            enabled = downloadEnabled,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.sh_video_added))
                        }
                    } else {
                        Button(
                            onClick = onDownload,
                            enabled = downloadEnabled,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.sh_video_download))
                        }
                    }

                    OutlinedButton(
                        onClick = onDownloadAudio,
                        modifier = Modifier.height(46.dp)
                    ) {
                        Icon(
                            imageVector = if (audioQueued) Icons.Outlined.Check else Icons.Outlined.MusicNote,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.sh_audio_only))
                    }
                }
            } else {
                val idleLabel = when {
                    saveAsMotion -> stringResource(R.string.sh_download_motion_photo)
                    media.kind == VideoMediaKind.IMAGE -> stringResource(R.string.sh_download_image)
                    else -> stringResource(R.string.sh_download)
                }
                val queuedLabel = if (saveAsMotion) {
                    "${stringResource(R.string.sh_motion_photo)} · ${stringResource(R.string.sh_added_to_downloads)}"
                } else {
                    stringResource(R.string.sh_added_to_downloads)
                }
                if (mediaQueued) {
                    FilledTonalButton(
                        onClick = onDownload,
                        enabled = downloadEnabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(queuedLabel)
                    }
                } else {
                    Button(
                        onClick = onDownload,
                        enabled = downloadEnabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(idleLabel)
                    }
                }
            }
        }
    }
}

/** 媒体类型标签 */
private fun videoMediaKindLabel(kind: VideoMediaKind): String = when (kind) {
    VideoMediaKind.VIDEO -> AppStrings.get(R.string.sh_media_video)
    VideoMediaKind.IMAGE -> AppStrings.get(R.string.sh_media_image)
    VideoMediaKind.AUDIO -> AppStrings.get(R.string.sh_media_audio)
}

/** 发布时间戳（秒）→ `yyyy-MM-dd`；为 0 或非法时返回空串 */
private fun formatVideoDate(timestampSeconds: Long): String {
    if (timestampSeconds <= 0L) return ""
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(timestampSeconds * 1000L))
    }.getOrDefault("")
}

/** 复制完整文案原文到剪贴板并提示 */
private fun copyVideoCaption(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    runCatching {
        clipboard.setPrimaryClip(ClipData.newPlainText("yunx_video_caption", text))
    }.onSuccess {
        SnackbarController.show(AppStrings.get(R.string.sh_caption_copied))
    }
}

/** 打开全局预览页（图集传全组支持左右翻页，预览内下载走同一个防重回调） */
private fun openMediaPreview(
    result: VideoParseResult,
    group: List<VideoMedia>,
    clicked: VideoMedia,
    onDownloadMedia: ((VideoMedia) -> Unit)?
) {
    val source = group.filter { it.url.isNotBlank() }
    if (source.isEmpty()) return
    val startIndex = source.indexOfFirst { it === clicked }
    PreviewLauncher.openMedia(
        items = source.map { it.toPreviewMedia(result.title) },
        startIndex = if (startIndex >= 0) startIndex else 0,
        title = result.title.ifBlank { clicked.fileName },
        onDownload = onDownloadMedia?.let { download ->
            { index -> source.getOrNull(index)?.let(download) }
        }
    )
}

/** VideoMedia → PreviewMedia */
private fun VideoMedia.toPreviewMedia(workTitle: String): PreviewMedia {
    val playMotion = motionUrl.isNotBlank()
    return PreviewMedia(
        url = if (playMotion) motionUrl else url,
        kind = when {
            playMotion -> PreviewKind.VIDEO
            kind == VideoMediaKind.VIDEO -> PreviewKind.VIDEO
            kind == VideoMediaKind.IMAGE -> PreviewKind.IMAGE
            else -> PreviewKind.AUDIO
        },
        title = fileName.ifBlank { workTitle },
        headers = headers,
        isHls = isHls,
        audioUrl = audioUrl,
        audioHeaders = audioHeaders
    )
}
