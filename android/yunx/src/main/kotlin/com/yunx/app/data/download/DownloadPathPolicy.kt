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

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/** Pure path validation & duplicate-safe naming shared by Android storage backends and unit tests. */
internal object DownloadPathPolicy {

    data class SafePath(val fileName: String, val relativeDirectory: String)

    private val COMPOUND_EXTENSIONS = listOf(
        ".tar.gz",
        ".tar.bz2",
        ".tar.xz",
        ".tar.zst",
        ".tar.lz",
        ".tar.lz4",
        ".tar.lzma",
        ".tar.br",
        ".user.js"
    )

    private val TRAILING_COUNTER_REGEX = Regex("""^(.+?)\s*\((\d{1,3})\)$""")

    private const val MAX_UTF8_FILENAME_BYTES = 255
    private const val MAX_NUMBERED_CANDIDATES = 999

    private val reservationLock = Any()
    private val reservedKeys = HashSet<String>()
    private val engineTaskReservations = HashMap<Long, String>()

    fun sanitize(relativePath: String, fallbackName: String): SafePath? {
        val normalized = relativePath.replace('\\', '/')
        if (normalized.startsWith('/')) return null

        val rawParts = normalized.split('/')
        if (rawParts.any { it == "." || it == ".." }) return null

        val parts = rawParts.filter { it.isNotBlank() }
        // ★ 以 '/' 结尾 = 只给了目录、没给文件名（批量下载拼出 "文件夹A/" 就是这种形态）。
        //   此时最后一段是**目录名**，不能当文件名用：否则文件会平铺到下载目录根、还顶着文件夹的名字，
        //   表现为「整个文件夹下载后只有一个文件进了文件夹，其余散落在下载目录」。
        //   名字用 fallback，目录照旧保留。
        val nameMissing = normalized.endsWith('/')
        val rawName = if (nameMissing) "" else parts.lastOrNull().orEmpty()
        val safeName = sanitizeName(rawName).ifBlank { fallbackName }
        val dirParts = if (nameMissing) parts else parts.dropLast(1)
        val safeDirectory = dirParts.joinToString("/") { sanitizeName(it) }
        return SafePath(safeName, safeDirectory)
    }

    fun isContained(base: File, candidate: File): Boolean {
        val basePath = base.canonicalFile.path.trimEnd(File.separatorChar)
        val candidatePath = candidate.canonicalFile.path
        return candidatePath != basePath && candidatePath.startsWith(basePath + File.separator)
    }

    fun sanitizeName(name: String): String {
        var cleaned = name
            .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f\\x7f]"), "_")
            .trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == ".." || cleaned.all { it == '.' }) {
            return ""
        }
        if (cleaned.length > 120) {
            val (stem, ext) = splitStemAndExtension(cleaned)
            cleaned = if (ext.isNotEmpty() && ext.length <= 16) {
                val keepStem = stem.take((120 - ext.length).coerceAtLeast(16)).trimEnd()
                "$keepStem$ext"
            } else {
                cleaned.take(120)
            }
        }
        return cleaned
    }

    /**
     * 将文件名拆分为 `(主干, 扩展名)`，保留原始大小写：
     * - 支持 `.tar.gz` / `.tar.bz2` / `.tar.xz` / `.tar.zst` 等复合扩展名；
     * - `.gitignore` 等仅前导点的隐藏文件视为无扩展名，`.config.json` 拆为 `(".config", ".json")`；
     * - 无扩展名或 `"01. 第一章 绪论"`（点号后含空格）保留整串为 stem。
     */
    fun splitStemAndExtension(fileName: String): Pair<String, String> {
        if (fileName.isEmpty()) return "" to ""
        val lower = fileName.lowercase(Locale.ROOT)
        for (compound in COMPOUND_EXTENSIONS) {
            if (lower.endsWith(compound) && fileName.length > compound.length) {
                val splitAt = fileName.length - compound.length
                if (splitAt > 0) {
                    return fileName.substring(0, splitAt) to fileName.substring(splitAt)
                }
            }
        }
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.length - 1) {
            return fileName to ""
        }
        val extToken = fileName.substring(dot + 1)
        if (extToken.length > 20 || extToken.any { it.isWhitespace() || it == '/' || it == '\\' }) {
            return fileName to ""
        }
        return fileName.substring(0, dot) to fileName.substring(dot)
    }

    fun lastExtensionLower(fileName: String): String {
        val ext = splitStemAndExtension(fileName).second
        if (ext.isEmpty()) return ""
        return ext.substringAfterLast('.').lowercase(Locale.ROOT)
    }

    /**
     * 生成按 `文件.ext` → `文件 (1).ext` → `文件 (2).ext` 递增的候选文件名序列：
     * - 首个候选永远是原始 [fileName]（所以 `文件 (1).docx` 本身未占用时保留原名）；
     * - 冲突时若主干末尾已带 `(1)..(999)`，从 `n + 1` 起顺延，不叠加 ` (1) (1)`；
     * - 四位数年份如 `(2026)` 不当作序号，追加为 `Movie (2026) (1).mp4`。
     */
    fun candidateSequence(
        fileName: String,
        maxIndex: Int = MAX_NUMBERED_CANDIDATES,
        fallbackNowMs: Long = System.currentTimeMillis()
    ): Sequence<String> = sequence {
        yield(trimToUtf8Limit(fileName, MAX_UTF8_FILENAME_BYTES))
        val (stem, ext) = splitStemAndExtension(fileName)
        val counterMatch = TRAILING_COUNTER_REGEX.matchEntire(stem)
        val baseStem: String
        val startIndex: Int
        if (counterMatch != null && counterMatch.groupValues[1].isNotBlank()) {
            baseStem = counterMatch.groupValues[1].trimEnd()
            startIndex = (counterMatch.groupValues[2].toIntOrNull() ?: 0) + 1
        } else {
            baseStem = stem
            startIndex = 1
        }
        val limit = maxIndex.coerceAtLeast(1)
        for (i in 0 until limit) {
            val number = startIndex + i
            yield(formatWithSuffix(baseStem, " ($number)", ext))
        }
        yield(formatWithSuffix(baseStem, "_${fallbackNowMs}", ext))
        yield(formatWithSuffix(baseStem, "_${fallbackNowMs}_${UUID.randomUUID().toString().take(8)}", ext))
    }

    fun mimeOfCore(fileName: String): String {
        val ext = lastExtensionLower(fileName)
        return when (ext) {
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "doc" -> "application/msword"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "xls" -> "application/vnd.ms-excel"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            "rtf" -> "application/rtf"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "ts" -> "video/mp2t"
            "flv" -> "video/x-flv"
            "3gp" -> "video/3gpp"
            "mp3" -> "audio/mpeg"
            "m4a", "m4s" -> "audio/mp4"
            "aac" -> "audio/aac"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "tar" -> "application/x-tar"
            "gz", "tgz" -> "application/gzip"
            "bz2" -> "application/x-bzip2"
            "xz" -> "application/x-xz"
            "zst" -> "application/zstd"
            "apk" -> "application/vnd.android.package-archive"
            "txt", "md", "log", "ini", "conf", "cfg" -> "text/plain"
            "js" -> "application/javascript"
            "csv" -> "text/csv"
            "json" -> "application/json"
            "xml" -> "application/xml"
            "html", "htm" -> "text/html"
            "srt" -> "application/x-subrip"
            "vtt" -> "text/vtt"
            else -> "application/octet-stream"
        }
    }

    internal fun <T> withReservationLock(block: () -> T): T = synchronized(reservationLock) { block() }

    internal fun reservationKey(scopeKey: String, candidate: String): String =
        "$scopeKey\u0000${candidate.lowercase(Locale.ROOT)}"

    internal fun tryReserveLocked(scopeKey: String, candidate: String): String? {
        val key = reservationKey(scopeKey, candidate)
        return if (reservedKeys.add(key)) key else null
    }

    internal fun isReservedLocked(scopeKey: String, candidate: String): Boolean =
        reservationKey(scopeKey, candidate) in reservedKeys

    internal fun releaseToken(token: String?) {
        if (token.isNullOrEmpty()) return
        synchronized(reservationLock) {
            reservedKeys.remove(token)
        }
    }

    internal fun releaseTaskReservation(taskId: Long) {
        synchronized(reservationLock) {
            engineTaskReservations.remove(taskId)?.let { reservedKeys.remove(it) }
        }
    }

    /**
     * 在已校验位于 [baseRoot] 内的目标目录 [destDir] 中解析不冲突且不会越界的安全文件名；
     * 若同名文件已存在，生成 `base (1).ext` / `base (2).ext` 候选名，绝不覆盖已有文件。
     */
    fun resolveNonCollidingFileName(
        destDir: File,
        baseRoot: File,
        fileName: String,
        nowMs: Long = System.currentTimeMillis()
    ): String = chooseFileNameInDir(
        taskId = null,
        destDir = destDir,
        baseRoot = baseRoot,
        fileName = fileName,
        nowMs = nowMs,
        holdReservation = false
    )

    /**
     * 原子挑选并预占同一目录内的非冲突文件名（供并发下载任务与引擎任务在落盘前占位）。
     */
    fun reserveNonCollidingFileName(
        taskId: Long?,
        destDir: File,
        baseRoot: File,
        fileName: String,
        nowMs: Long = System.currentTimeMillis()
    ): String = chooseFileNameInDir(
        taskId = taskId,
        destDir = destDir,
        baseRoot = baseRoot,
        fileName = fileName,
        nowMs = nowMs,
        holdReservation = true
    )

    private fun chooseFileNameInDir(
        taskId: Long?,
        destDir: File,
        baseRoot: File,
        fileName: String,
        nowMs: Long,
        holdReservation: Boolean
    ): String {
        val cleanName = sanitizeName(fileName).ifBlank { "download_$nowMs" }
        val baseCanonical = baseRoot.canonicalFile
        val dirCanonical = destDir.canonicalFile
        if (dirCanonical != baseCanonical && !isContained(baseCanonical, dirCanonical)) {
            throw SecurityException("Destination directory escapes base root")
        }
        val scopeKey = "dir:${dirCanonical.path}"
        return synchronized(reservationLock) {
            if (taskId != null) {
                engineTaskReservations.remove(taskId)?.let { reservedKeys.remove(it) }
            }
            val existingLower = dirCanonical.list()
                ?.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
                ?: emptySet()
            for (candidate in candidateSequence(cleanName, fallbackNowMs = nowMs)) {
                val target = File(dirCanonical, candidate).canonicalFile
                if (!isContained(baseCanonical, target)) continue
                if (candidate.lowercase(Locale.ROOT) in existingLower || target.exists()) continue
                if (isReservedLocked(scopeKey, candidate)) continue
                if (holdReservation) {
                    val token = reservationKey(scopeKey, candidate)
                    reservedKeys.add(token)
                    if (taskId != null) {
                        engineTaskReservations[taskId] = token
                    }
                }
                return@synchronized candidate
            }
            val fallback = "${cleanName.take(40)}_${nowMs}_${UUID.randomUUID().toString().take(8)}"
            if (holdReservation) {
                val token = reservationKey(scopeKey, fallback)
                reservedKeys.add(token)
                if (taskId != null) engineTaskReservations[taskId] = token
            }
            fallback
        }
    }

    private fun formatWithSuffix(stem: String, suffix: String, ext: String): String {
        val tail = "$suffix$ext"
        val tailBytes = tail.toByteArray(StandardCharsets.UTF_8).size
        val maxStemBytes = (MAX_UTF8_FILENAME_BYTES - tailBytes).coerceAtLeast(1)
        val trimmedStem = trimToUtf8Limit(stem, maxStemBytes)
        return "$trimmedStem$tail"
    }

    private fun trimToUtf8Limit(value: String, maxBytes: Int): String {
        if (value.toByteArray(StandardCharsets.UTF_8).size <= maxBytes) return value
        val sb = StringBuilder(value.length)
        var bytes = 0
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            val charStr = String(Character.toChars(cp))
            val cpBytes = charStr.toByteArray(StandardCharsets.UTF_8).size
            if (bytes + cpBytes > maxBytes) break
            sb.append(charStr)
            bytes += cpBytes
            i += Character.charCount(cp)
        }
        return sb.toString()
    }
}
