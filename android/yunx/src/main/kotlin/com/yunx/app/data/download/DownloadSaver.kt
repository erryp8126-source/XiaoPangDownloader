/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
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
 */

package com.yunx.app.data.download

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import com.yunx.app.R
import com.yunx.app.util.AppStrings
import com.yunx.app.util.DownloadFileNames
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "YunX-DL"

/**
 * 保存目的地：**直接向最终位置流式写入**，不再经过私有缓存副本。
 *
 * 大文件下载由此把峰值存储占用从「分片 + 合并副本 + 公共副本」的 3 份降到 ≈ 1 份：
 * 上层可边写边删分片（见 [ChunkDownloader.mergeChunksToStream]），
 * 6GB 级文件在只预留约 1 倍空间的设备上也能保存成功。
 *
 * 生命周期：open() → 写入 → 校验 → commit()；中途失败/取消必须 abort() 删除半成品
 * （MediaStore 的 IS_PENDING 半成品在「下载」里不可见，却真实占空间）。
 */
class DownloadDestination internal constructor(
    /** 成功后返回上层、用于展示/删除的标识（MediaStore uri / SAF 文档 uri / 文件绝对路径） */
    val path: String,
    initialFileName: String,
    val relativeDirectory: String = "",
    private val openStream: () -> OutputStream?,
    private val onCommit: () -> String?,
    private val onAbort: () -> Unit,
    private val reservationToken: String? = null
) {
    @Volatile
    var actualFileName: String = initialFileName
        private set

    val relativeFileName: String
        get() = if (relativeDirectory.isBlank()) actualFileName else "$relativeDirectory/$actualFileName"

    private val finalized = AtomicBoolean(false)

    /** 打开目标输出流；失败返回 null，由调用方按失败处理（此时应 abort） */
    fun open(): OutputStream? = runCatching { openStream() }.getOrNull()

    /** 写入完成且大小校验通过后调用（MediaStore 置 IS_PENDING=0 并同步最终显示名） */
    fun commit() {
        try {
            runCatching { onCommit() }
                .onSuccess { resolved ->
                    if (!resolved.isNullOrBlank()) actualFileName = resolved
                }
                .onFailure { Log.e(TAG, "提交下载目标失败: ${it.message}") }
        } finally {
            releaseReservationOnce()
        }
    }

    /** 失败/取消：删除半成品，避免残留不可见的占位数据 */
    fun abort() {
        try {
            runCatching { onAbort() }.onFailure { Log.e(TAG, "清理下载目标失败: ${it.message}") }
        } finally {
            releaseReservationOnce()
        }
    }

    internal fun releaseReservationOnce() {
        if (finalized.compareAndSet(false, true)) {
            DownloadPathPolicy.releaseToken(reservationToken)
        }
    }
}

internal data class SavedDownload(
    val path: String,
    val actualFileName: String,
    val relativeFileName: String
)

/**
 * 完成文件保存到公共 Download 目录：
 * - Android 10+（Q）：MediaStore.Downloads，无需存储权限；
 * - Android 9-：Environment.getExternalStoragePublicDirectory + WRITE_EXTERNAL_STORAGE；
 * - 自定义目录：SAF 文档树。
 * 幽灵文件（文件已删但 MediaStore 残留）导致同名 insert 失败时，自动加时间戳防重保存。
 */
object DownloadSaver {

    /** 大文件拷贝缓冲：1MB（默认 copyTo 8KB 对 GB 级文件是灾难，IO 次数过多导致保存极慢） */
    private const val COPY_BUFFER_SIZE = 1 * 1024 * 1024

    /** 遗留半成品清理的年龄门槛（秒）：远大于任何一次正常保存的耗时，避免误删正在写入的记录 */
    private const val PENDING_PURGE_AGE_SEC = 3600L

    /**
     * 打开「直接向最终位置写入」的保存目的地（大文件下载主路径）。
     *
     * 与 [save] 的区别：不接收源文件、不自己做拷贝，由调用方边合并分片边写入、边删分片。
     * 三条保存路径只在「选名/建目标」阶段换候选名；**写入阶段的失败一律由调用方 abort() 处理**，
     * 绝不在写失败后换名重写整文件（旧实现在磁盘写满时会把整文件重复写多遍，残留多份不可见半成品）。
     *
     * @param fileName 可为**相对路径**（如 "文件夹A/子/文件.mp4"，用于下载整个文件夹保持目录结构）；
     *                 纯文件名时保存到根目录。
     * @param targetDirUri 自定义保存目录（SAF tree Uri，content://...）；null 时用系统默认 Download
     * @return 保存目的地；路径非法/无可用目标时返回 null
     */
    fun openDestination(
        context: Context,
        fileName: String,
        targetDirUri: String? = null
    ): DownloadDestination? {
        val safePath = DownloadPathPolicy.sanitize(
            fileName,
            fallbackName = "download_${System.currentTimeMillis()}"
        ) ?: run {
            Log.e(TAG, "拒绝不安全的下载相对路径")
            return null
        }
        val safeName = safePath.fileName
        val safeDir = safePath.relativeDirectory
        // 自定义 SAF 目录：优先走系统文档树（适配 Android 10/11+ 分区存储与 Android 9-，无需额外存储权限）
        if (!targetDirUri.isNullOrBlank()) {
            return safDestination(context, safeName, safeDir, targetDirUri)
        }
        // 默认目录：Android 10+ 优先 MediaStore；失败则回退传统文件路径（Android 9- 可用）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mediaStoreDestination(context, safeName, safeDir)?.let { return it }
            Log.e(TAG, "MediaStore 目标创建失败，回退传统路径：$safeDir/$safeName")
        }
        return legacyDestination(safeName, safeDir)
    }

    /**
     * 保存文件到下载目录（小文件/一次性拷贝场景，如 HLS 转码流）。
     * 内部即 [openDestination] + 拷贝 + commit，失败自动 abort 半成品。
     * @return 保存成功后的标识（MediaStore uri 字符串 / SAF 文档 uri / 文件绝对路径）；失败返回 null
     */
    fun save(context: Context, fileName: String, source: File, targetDirUri: String? = null): String? =
        saveDetailed(context, fileName, source, targetDirUri)?.path

    internal fun saveDetailed(
        context: Context,
        fileName: String,
        source: File,
        targetDirUri: String? = null
    ): SavedDownload? {
        val dest = openDestination(context, fileName, targetDirUri) ?: return null
        return try {
            val out = dest.open() ?: throw IllegalStateException(AppStrings.get(R.string.ed_open_target_failed))
            out.use { o -> source.inputStream().use { it.copyTo(o, COPY_BUFFER_SIZE) } }
            dest.commit()
            SavedDownload(
                path = dest.path,
                actualFileName = dest.actualFileName,
                relativeFileName = dest.relativeFileName
            )
        } catch (e: Exception) {
            Log.e(TAG, "保存异常（$fileName）: ${e.message}")
            dest.abort()
            null
        }
    }

    /**
     * SAF 文档树目标（自定义下载目录）：
     * - tree uri 由用户经系统「选择文件夹」弹窗授权（takePersistableUriPermission 持久化）；
     * - 相对路径子目录逐级查找/创建（MIME_TYPE_DIR）；
     * - 同一目录加进程内预占锁，按 `file.ext` → `file (1).ext` → `file (2).ext` 选择不冲突名称，
     *   并用真实创建后的 DISPLAY_NAME 回填给上层。
     */
    private fun safDestination(
        context: Context,
        fileName: String,
        subDir: String,
        treeUriString: String
    ): DownloadDestination? = runCatching {
        val resolver = context.contentResolver
        val treeUri = Uri.parse(treeUriString)
        // tree URI 不能直接作为 createDocument 的父目录（Android 10 抛 Invalid URI）：
        // 先取根文档 id，构建根 document URI 作为初始目录
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        // 定位（或创建）目标目录：相对路径逐级解析
        if (subDir.isNotBlank()) {
            for (part in subDir.split('/').filter { it.isNotBlank() }) {
                dirUri = getOrCreateSafDir(resolver, treeUri, dirUri, part) ?: return@runCatching null
            }
        }
        val dirDocId = DocumentsContract.getDocumentId(dirUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
        val scopeKey = "saf:$treeUri|$dirDocId"
        DownloadPathPolicy.withReservationLock {
            val existingLower = querySafChildNamesLower(resolver, childrenUri)
            for (candidate in DownloadPathPolicy.candidateSequence(fileName)) {
                if (candidate.lowercase(Locale.ROOT) in existingLower) continue
                val token = DownloadPathPolicy.tryReserveLocked(scopeKey, candidate) ?: continue
                val docUri = runCatching {
                    DocumentsContract.createDocument(
                        resolver, dirUri, storageCreationMimeOf(candidate), candidate
                    )
                }.onFailure {
                    Log.e(TAG, "SAF 创建文档失败（$candidate）: ${it.message}")
                }.getOrNull()
                if (docUri == null) {
                    DownloadPathPolicy.releaseToken(token)
                    continue
                }
                val actualName = queryUriDisplayName(context, resolver, docUri)
                    ?: candidate
                return@withReservationLock DownloadDestination(
                    path = docUri.toString(),
                    initialFileName = actualName,
                    relativeDirectory = subDir,
                    openStream = { resolver.openOutputStream(docUri) },
                    onCommit = { queryUriDisplayName(context, resolver, docUri) },
                    onAbort = { resolver.delete(docUri, null, null) },
                    reservationToken = token
                )
            }
            null
        }
    }.onFailure { Log.e(TAG, "SAF 目标创建异常（$fileName）: ${it.message}") }.getOrNull()

    /**
     * 在父文档树下查找/创建指定名称的子目录，返回其文档 uri。
     * @param treeUri 原始 tree Uri（供 buildChildDocumentsUriUsingTree / buildDocumentUriUsingTree 使用）
     * @param parentDocUri 当前父目录的 document Uri（供 createDocument 使用）
     */
    private fun getOrCreateSafDir(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri,
        name: String
    ): Uri? {
        // 先查已存在的子目录：children 查询基于 tree Uri + 父目录文档 id
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val display = cursor.getString(1)
                val mime = cursor.getString(2)
                if (display == name && mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                }
            }
        }
        // 不存在则创建（父目录必须是 document Uri）
        return DocumentsContract.createDocument(
            resolver, parentDocUri, DocumentsContract.Document.MIME_TYPE_DIR, name
        )
    }

    /** 从 SAF tree uri 提取可读目录名（如 primary:Download/MyFolder → "Download/MyFolder"） */
    fun safDirDisplay(uriString: String): String {
        return runCatching {
            val treeId = DocumentsContract.getTreeDocumentId(Uri.parse(uriString))
            treeId.substringAfterLast(':').replace("%2F", "/").replace("%2f", "/")
                .ifBlank { AppStrings.get(R.string.ed_custom_dir) }
        }.getOrDefault(AppStrings.get(R.string.ed_custom_dir))
    }

    /**
     * MediaStore.Downloads 目标（Android 10+ 默认下载目录）：
     * 1. 带尾斜杠的 RELATIVE_PATH（`Download/` 或 `Download/sub/`）查重，兼容 MediaProvider 规范化格式；
     * 2. 结合 IS_PENDING 记录、公共目录快照与进程内预占锁，按 `文件.ext` → `文件 (1).ext` 选择不冲突候选名；
     * 3. 写入后回读真实 DISPLAY_NAME；若厂商 MediaProvider 对未知/复合扩展名产生畸形后缀则删占位重试下一序号；
     * 4. 以 IS_PENDING=1 插入（写入期间对外不可见），commit 时置 0，失败/取消必须 abort() 清理。
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreDestination(
        context: Context,
        fileName: String,
        subDir: String
    ): DownloadDestination? {
        val resolver = context.contentResolver
        val trimmedSubDir = subDir.trim('/')
        val relativePathWithoutSlash = if (trimmedSubDir.isBlank()) {
            Environment.DIRECTORY_DOWNLOADS
        } else {
            "${Environment.DIRECTORY_DOWNLOADS}/$trimmedSubDir"
        }
        // Android 10+ MediaProvider 落库时统一带尾斜杠：查询必须匹配带尾斜杠，否则永远查不到已有记录
        val relativePath = "$relativePathWithoutSlash/"
        val scopeKey = "mediastore:${relativePath.lowercase(Locale.ROOT)}"
        return DownloadPathPolicy.withReservationLock {
            val publicNamesLower = listPublicDownloadNamesLower(trimmedSubDir)
            for (candidate in DownloadPathPolicy.candidateSequence(fileName)) {
                var token: String? = null
                try {
                    val lower = candidate.lowercase(Locale.ROOT)
                    if (lower in publicNamesLower) continue
                    if (mediaStoreNameExists(resolver, candidate, relativePath, relativePathWithoutSlash)) continue
                    token = DownloadPathPolicy.tryReserveLocked(scopeKey, candidate) ?: continue

                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, candidate)
                        put(MediaStore.Downloads.MIME_TYPE, storageCreationMimeOf(candidate))
                        put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri == null) {
                        DownloadPathPolicy.releaseToken(token)
                        continue
                    }
                    val insertedName = queryUriDisplayName(context, resolver, uri) ?: candidate
                    if (insertedName != candidate && isMalformedProviderRename(candidate, insertedName)) {
                        runCatching { resolver.delete(uri, null, null) }
                        DownloadPathPolicy.releaseToken(token)
                        continue
                    }
                    if (!insertedName.equals(candidate, ignoreCase = true)) {
                        val actualToken = DownloadPathPolicy.tryReserveLocked(scopeKey, insertedName)
                        if (actualToken != null) {
                            DownloadPathPolicy.releaseToken(token)
                            token = actualToken
                        }
                    }
                    return@withReservationLock DownloadDestination(
                        path = uri.toString(),
                        initialFileName = insertedName,
                        relativeDirectory = subDir,
                        openStream = { resolver.openOutputStream(uri) },
                        onCommit = {
                            resolver.update(
                                uri,
                                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                                null, null
                            )
                            queryUriDisplayName(context, resolver, uri)
                        },
                        onAbort = { resolver.delete(uri, null, null) },
                        reservationToken = token
                    )
                } catch (e: Exception) {
                    DownloadPathPolicy.releaseToken(token)
                    Log.e(TAG, "MediaStore 目标创建异常（$candidate）: ${e.message}")
                }
            }
            null
        }
    }

    /** 传统文件路径目标（Android 9-）：进程内预占锁 + createNewFile 原子占位 */
    private fun legacyDestination(fileName: String, subDir: String): DownloadDestination? = runCatching {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        val destDir = (if (subDir.isBlank()) dir else File(dir, subDir)).canonicalFile
        if (destDir != dir && !DownloadPathPolicy.isContained(dir, destDir)) {
            throw SecurityException(AppStrings.get(R.string.ed_path_out_of_bounds))
        }
        val (dest, token) = createLegacyFileWithReservation(dir, destDir, fileName) ?: return@runCatching null
        DownloadDestination(
            path = dest.absolutePath,
            initialFileName = dest.name,
            relativeDirectory = subDir,
            openStream = { FileOutputStream(dest) },
            onCommit = { dest.name },
            onAbort = { dest.delete() },
            reservationToken = token
        )
    }.onFailure { Log.e(TAG, "传统路径目标创建异常（$fileName）: ${it.message}") }.getOrNull()

    internal fun createLegacyFileWithReservation(
        baseDir: File,
        destDir: File,
        fileName: String,
        scopeKey: String = "legacy:${destDir.canonicalPath}"
    ): Pair<File, String>? {
        val baseCanonical = baseDir.canonicalFile
        val destDirCanonical = destDir.canonicalFile
        if (!destDirCanonical.exists()) destDirCanonical.mkdirs()
        return DownloadPathPolicy.withReservationLock {
            val existingLower = destDirCanonical.list()?.mapTo(HashSet()) { it.lowercase(Locale.ROOT) } ?: emptySet()
            for (candidate in DownloadPathPolicy.candidateSequence(fileName)) {
                if (candidate.lowercase(Locale.ROOT) in existingLower) continue
                val dest = File(destDirCanonical, candidate).canonicalFile
                if (!DownloadPathPolicy.isContained(baseCanonical, dest) || dest.exists()) continue
                val token = DownloadPathPolicy.tryReserveLocked(scopeKey, candidate) ?: continue
                try {
                    if (!dest.createNewFile()) {
                        DownloadPathPolicy.releaseToken(token)
                        continue
                    }
                    return@withReservationLock dest to token
                } catch (t: Throwable) {
                    DownloadPathPolicy.releaseToken(token)
                    throw t
                }
            }
            null
        }
    }

    /** 同路径同名对象（含 IS_PENDING 半成品与大小写变体）存在时换下一个序号名，绝不删除既有内容。 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreNameExists(
        resolver: ContentResolver,
        fileName: String,
        relativePathWithSlash: String,
        relativePathWithoutSlash: String
    ): Boolean = runCatching {
        val selection = "${MediaStore.Downloads.DISPLAY_NAME}=? COLLATE NOCASE AND " +
            "(${MediaStore.Downloads.RELATIVE_PATH}=? OR ${MediaStore.Downloads.RELATIVE_PATH}=?)"
        val args = arrayOf(fileName, relativePathWithSlash, relativePathWithoutSlash)
        val projection = arrayOf(MediaStore.Downloads._ID)
        val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val queryArgs = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, queryArgs, null)
        } else {
            @Suppress("DEPRECATION")
            val pendingUri = MediaStore.setIncludePending(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            resolver.query(pendingUri, projection, selection, args, null)
        }
        cursor?.use { it.moveToFirst() } ?: false
    }.onFailure { Log.w(TAG, "查询 MediaStore 同名记录失败（降级交由 insert 判重）: ${it.message}") }
        .getOrDefault(false)

    private fun listPublicDownloadNamesLower(trimmedSubDir: String): Set<String> = runCatching {
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = if (trimmedSubDir.isBlank()) root else File(root, trimmedSubDir)
        val names = dir.list() ?: return@runCatching emptySet()
        buildSet(names.size) {
            for (raw in names) {
                add(raw.lowercase(Locale.ROOT))
                // MediaStore IS_PENDING 临时磁盘前缀 `.pending-<ts>-<displayName>`
                if (raw.startsWith(".pending-")) {
                    val afterPrefix = raw.removePrefix(".pending-").substringAfter('-', "")
                    if (afterPrefix.isNotEmpty()) add(afterPrefix.lowercase(Locale.ROOT))
                }
            }
        }
    }.getOrDefault(emptySet())

    private fun querySafChildNamesLower(resolver: ContentResolver, childrenUri: Uri): Set<String> = runCatching {
        val set = HashSet<String>()
        resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { set.add(it.lowercase(Locale.ROOT)) }
            }
        }
        set
    }.getOrDefault(emptySet())

    internal fun queryUriDisplayName(context: Context, resolver: ContentResolver, uri: Uri): String? = runCatching {
        val col = if (DocumentsContract.isDocumentUri(context, uri) || uri.authority?.contains("documents") == true) {
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        } else {
            MediaStore.MediaColumns.DISPLAY_NAME
        }
        resolver.query(uri, arrayOf(col), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

    private fun isMalformedProviderRename(requested: String, actual: String): Boolean {
        if (DownloadFileNames.normalize(actual) != actual) return true
        val reqExt = DownloadPathPolicy.splitStemAndExtension(requested).second.lowercase(Locale.ROOT)
        val actExt = DownloadPathPolicy.splitStemAndExtension(actual).second.lowercase(Locale.ROOT)
        return reqExt.isNotEmpty() && reqExt != actExt
    }

    /**
     * 清理本应用遗留的「未完成 MediaStore 记录」（IS_PENDING=1）。
     *
     * 历史版本在保存失败（如 ENOSPC）时不删半成品，还会计时器式换名重写整文件，
     * 于是留下一批在文件管理器和「下载」里都**不可见**、却真实占空间的记录，
     * 把设备剩余空间吃到 0，导致之后任何下载都必然 ENOSPC。
     * 只删本应用自己的记录（分区存储保证跨应用不可见/不可删），且只删 1 小时前的，
     * 不会碰到本次运行中正在写入的目标。
     *
     * @return 实际删除的记录数
     */
    fun purgeOwnPendingFiles(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val resolver = context.contentResolver
        val cutoffSec = System.currentTimeMillis() / 1000 - PENDING_PURGE_AGE_SEC
        return runCatching {
            val targets = mutableListOf<Uri>()
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.IS_PENDING}=1 AND ${MediaStore.Downloads.DATE_ADDED}<?",
                arrayOf(cutoffSec.toString()),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    targets.add(
                        ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            cursor.getLong(0)
                        )
                    )
                }
            }
            var deleted = 0
            targets.forEach { uri ->
                deleted += runCatching { resolver.delete(uri, null, null) }.getOrDefault(0)
            }
            if (deleted > 0) Log.d(TAG, "清理未完成的下载残留记录 $deleted 条")
            deleted
        }.onFailure { Log.e(TAG, "清理未完成下载记录失败: ${it.message}") }.getOrDefault(0)
    }

    /**
     * 删除已保存的本地文件（配合任务删除）。
     * @param savePath 保存时返回的 MediaStore uri 字符串 / SAF 文档 uri / 文件绝对路径
     * @return 是否删除成功（false 表示未找到或删除失败）
     */
    fun delete(context: Context, savePath: String): Boolean {
        if (savePath.isBlank()) return false
        return runCatching {
            if (savePath.startsWith("content://")) {
                val uri = Uri.parse(savePath)
                if (DocumentsContract.isDocumentUri(context, uri)) {
                    deleteSafDocument(context, uri)
                } else {
                    context.contentResolver.delete(uri, null, null) > 0
                }
            } else {
                val file = File(savePath)
                // 目录分支：磁力/多文件种子落盘是**目录**（<下载目录>/<种子名>/...），
                // File.delete() 对非空目录必然返回 false ⇒ 用户勾了「同时删除本地文件」却什么都没删掉
                if (file.isDirectory) file.deleteRecursively() else file.delete()
            }
        }.onFailure {
            Log.e(TAG, "删除本地文件失败: ${it.message}")
        }.getOrDefault(false)
    }

    /**
     * SAF 文档删除：多级 fallback，兼容国产 ROM 对 tree 授权子文档删除的权限/实现差异。
     * ① resolver.delete（标准） → ② deleteDocument（重试） → ③ 还原 tree Uri 逐级查找删除。
     */
    private fun deleteSafDocument(context: Context, docUri: Uri): Boolean {
        // ① 标准删除
        if (runCatching { context.contentResolver.delete(docUri, null, null) > 0 }.getOrDefault(false)) {
            return true
        }
        // ② DocumentsContract.deleteDocument 重试
        if (runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }.getOrDefault(false)) {
            return true
        }
        // ③ 还原 tree Uri（持久授权域），沿相对路径逐级 findFile 后删除
        return runCatching {
            val segments = docUri.pathSegments
            val treeIdx = segments.indexOf("tree")
            if (treeIdx < 0 || segments.size < treeIdx + 2) return@runCatching false
            // docUri: /tree/{treeId}/document/{fileDocId} → treeUri: /tree/{treeId}
            val treeUri = docUri.buildUpon().path("/" + segments.subList(0, treeIdx + 2).joinToString("/")).build()
            val treeDocId = Uri.decode(segments[treeIdx + 1])
            val fileDocId = DocumentsContract.getDocumentId(docUri)
            if (!fileDocId.startsWith(treeDocId)) return@runCatching false
            val relParts = fileDocId.removePrefix(treeDocId).trimStart('/').split('/').filter { it.isNotBlank() }
            if (relParts.isEmpty()) return@runCatching false
            val resolver = context.contentResolver
            var parentDocId = treeDocId
            for ((i, part) in relParts.withIndex()) {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
                var foundId: String? = null
                resolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                    ),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        if (c.getString(1) == part) {
                            foundId = c.getString(0)
                            break
                        }
                    }
                } ?: return@runCatching false
                val id = foundId ?: return@runCatching false
                if (i == relParts.lastIndex) {
                    // 最后一层即目标文件：基于 tree 构造文档 uri 删除
                    val target = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    return@runCatching runCatching { resolver.delete(target, null, null) > 0 }
                        .getOrElse { DocumentsContract.deleteDocument(resolver, target) }
                }
                parentDocId = id
            }
            false
        }.getOrDefault(false)
    }

    internal fun mimeOf(fileName: String): String {
        val core = DownloadPathPolicy.mimeOfCore(fileName)
        if (core != "application/octet-stream") return core
        val ext = DownloadPathPolicy.lastExtensionLower(fileName)
        if (ext.isEmpty()) return "application/octet-stream"
        return runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"
    }

    /**
     * 用于 MediaStore.insert / DocumentsContract.createDocument 的创建 MIME：
     * 优先取系统 MimeTypeMap 与末尾后缀匹配的精确 MIME，未登记后缀走 application/octet-stream，
     * 避免 MediaProvider/ExternalStorageProvider 在原后缀后二次拼接（如 `.md.txt` 或 `.jpg`）。
     */
    private fun storageCreationMimeOf(fileName: String): String {
        val ext = DownloadPathPolicy.lastExtensionLower(fileName)
        if (ext.isEmpty()) return "application/octet-stream"
        val sys = runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (sys != null) return sys
        return "application/octet-stream"
    }
}
