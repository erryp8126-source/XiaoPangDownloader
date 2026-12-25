package com.deniscerri.ytdl.util

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fetches X pure-photo metadata via FxTwitter -> VxTwitter (using Studio's configured proxy via
 * default ProxySelector) and saves selected original photos into Pictures/XiaoPangDownloader with
 * collision-safe extension-preserving names.
 */
object XPhotoFallbackClient {

    private const val USER_AGENT = "XiaoPangDownloader/1.9.1.32"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val FOLDER_SUBDIR = "XiaoPangDownloader"

    data class SavePhotosResult(
        val savedCount: Int,
        val totalCount: Int,
        val savedNames: List<String>,
        val savedUris: List<Uri> = emptyList(),
        val folderDisplay: String = "Pictures/$FOLDER_SUBDIR",
    )

    suspend fun fetch(statusId: String): XPhotoFallbackParser.XPhotoPost? = withContext(Dispatchers.IO) {
        val fxUrl = XPhotoFallbackParser.buildFxTwitterUrl(statusId)
        val fxPost = runCatching {
            val body = getStringWithSingleTransientRetry(fxUrl)
            XPhotoFallbackParser.parseFxTwitterJson(statusId, body)
        }.getOrNull()
        if (fxPost != null && fxPost.photos.isNotEmpty()) {
            return@withContext fxPost
        }

        val vxUrl = XPhotoFallbackParser.buildVxTwitterUrl(statusId)
        runCatching {
            val body = getStringWithSingleTransientRetry(vxUrl)
            XPhotoFallbackParser.parseVxTwitterJson(statusId, body)
        }.getOrNull()?.takeIf { it.photos.isNotEmpty() }
    }

    suspend fun savePhotos(
        context: Context,
        post: XPhotoFallbackParser.XPhotoPost,
        selected: List<XPhotoFallbackParser.XPhotoItem>,
    ): SavePhotosResult = withContext(Dispatchers.IO) {
        val savedNames = mutableListOf<String>()
        val savedUris = mutableListOf<Uri>()
        for (photo in selected) {
            val desiredName = XPhotoFallbackParser.buildSuggestedFileName(post, photo)
            val saved = runCatching {
                val bytes = downloadBytesWithSingleTransientRetry(photo.url)
                saveImageBytes(context, desiredName, bytes)
            }.getOrNull()
            if (saved != null) {
                savedNames.add(saved.first)
                savedUris.add(saved.second)
            }
        }
        SavePhotosResult(
            savedCount = savedNames.size,
            totalCount = selected.size,
            savedNames = savedNames,
            savedUris = savedUris,
        )
    }

    private fun getStringWithSingleTransientRetry(targetUrl: String): String {
        var lastError: Exception? = null
        for (attempt in 0..1) {
            val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw HttpStatusException(code)
                }
                return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } catch (e: HttpStatusException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) Thread.sleep(300)
            } finally {
                conn.disconnect()
            }
        }
        throw lastError ?: IOException("Failed to fetch X photo metadata")
    }

    private fun downloadBytesWithSingleTransientRetry(targetUrl: String): ByteArray {
        var lastError: Exception? = null
        for (attempt in 0..1) {
            val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw HttpStatusException(code)
                }
                return conn.inputStream.use { it.readBytes() }
            } catch (e: HttpStatusException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) Thread.sleep(300)
            } finally {
                conn.disconnect()
            }
        }
        throw lastError ?: IOException("Failed to download X photo")
    }

    private fun saveImageBytes(context: Context, desiredName: String, bytes: ByteArray): Pair<String, Uri> {
        val mime = FileNameCollisionPolicy.mimeOfCore(desiredName).ifBlank { "image/jpeg" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relPath = "${Environment.DIRECTORY_PICTURES}/$FOLDER_SUBDIR/"
            val existingNames = queryExistingMediaStoreNames(context, relPath)
            val finalName = FileNameCollisionPolicy.resolveAvailableName(desiredName, existingNames)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, finalName)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, relPath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore insert returned null")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: throw IOException("Unable to open MediaStore output stream")
                val publish = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, publish, null, null)
                return finalName to uri
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                FOLDER_SUBDIR
            )
            if (!dir.exists() && !dir.mkdirs()) {
                throw IOException("Cannot create target directory")
            }
            val existing = dir.list()?.toList().orEmpty()
            val finalName = FileNameCollisionPolicy.resolveAvailableName(desiredName, existing)
            val target = File(dir, finalName)
            FileOutputStream(target).use { out ->
                out.write(bytes)
                out.flush()
            }
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
            val uri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
            }.getOrElse { Uri.fromFile(target) }
            return finalName to uri
        }
    }

    private fun queryExistingMediaStoreNames(context: Context, relativePath: String): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val names = mutableListOf<String>()
        val projection = arrayOf(MediaStore.Images.Media.DISPLAY_NAME)
        val relNoSlash = relativePath.trimEnd('/')
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} = ? OR ${MediaStore.Images.Media.RELATIVE_PATH} = ?"
        val args = arrayOf(relativePath, relNoSlash)
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            null
        )?.use { cursor ->
            val idx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            if (idx >= 0) {
                while (cursor.moveToNext()) {
                    cursor.getString(idx)?.let { names.add(it) }
                }
            }
        }
        return names
    }

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")
}
