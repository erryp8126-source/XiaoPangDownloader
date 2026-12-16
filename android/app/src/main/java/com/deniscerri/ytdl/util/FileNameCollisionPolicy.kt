package com.deniscerri.ytdl.util

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Pure-JVM collision naming, MIME mapping, and atomic move policy for Studio (`yt-dlp`) downloads.
 * Matches YunX's `DownloadPathPolicy` rules (`文件.ext` → `文件 (1).ext` → `文件 (2).ext`).
 */
object FileNameCollisionPolicy {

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

    private val moveLock = Any()
    private val safLock = Any()

    fun <T> withSafLock(block: () -> T): T = synchronized(safLock) { block() }

    /**
     * Splits [fileName] into `(stem, extensionWithLeadingDot)`, preserving original case,
     * compound extensions (e.g. `.tar.gz`), single-dot hidden files (`.gitignore`), and extensionless names.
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

    fun displayExtension(fileName: String): String =
        splitStemAndExtension(fileName).second.removePrefix(".")

    fun lastExtensionLower(fileName: String): String {
        val ext = splitStemAndExtension(fileName).second
        if (ext.isEmpty()) return ""
        return ext.substringAfterLast('.').lowercase(Locale.ROOT)
    }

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

    fun resolveAvailableName(
        desiredName: String,
        existingNames: Collection<String>,
        fallbackNowMs: Long = System.currentTimeMillis()
    ): String {
        val existingLower = existingNames.mapTo(HashSet(existingNames.size)) { it.lowercase(Locale.ROOT) }
        for (candidate in candidateSequence(desiredName, fallbackNowMs = fallbackNowMs)) {
            if (candidate.lowercase(Locale.ROOT) !in existingLower) {
                return candidate
            }
        }
        val (stem, ext) = splitStemAndExtension(desiredName)
        return formatWithSuffix(stem, "_${fallbackNowMs}_${UUID.randomUUID().toString().take(8)}", ext)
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

    /**
     * Atomically moves (or copies when [keepCache] is true) [src] into [destDir] under [desiredName]
     * using exclusive file creation (`createNewFile`) without ever overwriting existing files or
     * rewriting parent directory segments. Compatible with API 24+ and JVM tests.
     */
    fun moveFileAtomically(
        src: File,
        destDir: File,
        desiredName: String = src.name,
        keepCache: Boolean = false
    ): File = synchronized(moveLock) {
        if (!destDir.exists() && !destDir.mkdirs() && !destDir.exists()) {
            throw IOException("Cannot create destination directory: $destDir")
        }
        if (!destDir.isDirectory) {
            throw IOException("Destination is not a directory: $destDir")
        }
        val existingLower = destDir.list()?.mapTo(HashSet()) { it.lowercase(Locale.ROOT) } ?: HashSet()
        for (candidate in candidateSequence(desiredName)) {
            val lower = candidate.lowercase(Locale.ROOT)
            if (lower in existingLower) continue
            val targetFile = File(destDir, candidate)
            if (targetFile.exists()) {
                existingLower.add(lower)
                continue
            }
            if (!targetFile.createNewFile()) {
                existingLower.add(lower)
                continue
            }
            try {
                FileOutputStream(targetFile).use { out ->
                    src.inputStream().use { input ->
                        input.copyTo(out, 256 * 1024)
                    }
                    out.flush()
                }
            } catch (e: Exception) {
                runCatching { targetFile.delete() }
                throw e
            }
            if (!keepCache) {
                src.delete()
            }
            return@synchronized targetFile
        }
        throw IOException("Unable to allocate unique filename for $desiredName in $destDir")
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
