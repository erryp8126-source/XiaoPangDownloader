package com.deniscerri.ytdl.util

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.models.YTDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow


object FileUtil {

    fun deleteFile(path: String){
        runCatching {
            if (!File(path).delete()){
                DocumentFile.fromSingleUri(App.instance, Uri.parse(path))?.delete()
            }
            deleteFileFromMediaStore(path)
        }
    }

    private fun deleteFileFromMediaStore(path: String) {
        val contentResolver = App.instance.contentResolver
        val file = File(path)
        val uri = MediaStore.Files.getContentUri("external")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Query by DATA first to find the exact MediaStore row ID, then delete by ID
            val projection = arrayOf(MediaStore.MediaColumns._ID)
            val selection = MediaStore.MediaColumns.DATA + " =?"
            val selectionArgs = arrayOf(file.absolutePath)

            val rowUri = contentResolver.query(uri, projection, selection, selectionArgs, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
                        ContentUris.withAppendedId(uri, id)
                    } else null
                }

            if (rowUri != null) {
                contentResolver.delete(rowUri, null, null)
            }
        } else {
            // Pre-Q: DATA column is reliable
            val selection = MediaStore.MediaColumns.DATA + " =?"
            val selectionArgs = arrayOf(file.absolutePath)
            contentResolver.delete(uri, selection, selectionArgs)
        }
    }

    suspend fun checkExists(path: String): Boolean = withContext(Dispatchers.IO) {
        exists(path)
    }

    fun exists(path: String) : Boolean {
        if (path.isEmpty()) return false
        if (path.startsWith("content://"))
            return runCatching { DocumentFile.fromSingleUri(App.instance, path.toUri())?.exists() == true }.getOrDefault(false)
        return File(path).exists()
    }

    private const val RECENT_DOWNLOAD_PATHS = "recent_download_paths"
    private const val RECENT_DOWNLOAD_PATHS_MAX = 5

    fun addRecentDownloadPaths(context: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val current = prefs.getString(RECENT_DOWNLOAD_PATHS, "")!!.split("\n")
        val updated = (paths + current).filter { it.isNotBlank() }.distinct().take(RECENT_DOWNLOAD_PATHS_MAX)
        prefs.edit().putString(RECENT_DOWNLOAD_PATHS, updated.joinToString("\n")).apply()
    }

    // only paths the app can still write to, a folder's uri permission can be revoked at any time
    fun getRecentDownloadPaths(context: Context): List<String> {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val granted = context.contentResolver.persistedUriPermissions.filter { it.isWritePermission }.map { it.uri }
        return prefs.getString(RECENT_DOWNLOAD_PATHS, "")!!.split("\n").filter { it.isNotBlank() }.filter {
            if (it.startsWith("content://")) it.toUri() in granted else File(formatPath(it)).canWrite()
        }
    }

    fun formatPath(path: String) : String {
        var dataValue = path
        if (dataValue.startsWith("/storage/")) return dataValue
        dataValue = dataValue.replace("content://com.android.externalstorage.documents/tree/", "")
        dataValue = dataValue.replace("raw:/storage/", "")
        dataValue = dataValue.replace("^/document/".toRegex(), "")
        dataValue = dataValue.replace("^primary:".toRegex(), "primary/")
        dataValue = dataValue.replace("%3A".toRegex(), "/")
        try {
            dataValue = URLDecoder.decode(dataValue, StandardCharsets.UTF_8.name())
        } catch (ignored: Exception) {
        }
        val pieces = dataValue.split("/").toTypedArray()
        val formattedPath = StringBuilder("/storage/")
        if (pieces[0] == "primary"){
            formattedPath.append("emulated/${android.os.Binder.getCallingUserHandle().hashCode()}/")
        }else{
            formattedPath.append(pieces[0]).append("/")
        }
        pieces.forEachIndexed { i, it ->
            if (i > 0 && it.isNotEmpty()){
                formattedPath.append(it).append("/")
            }
        }
        return formattedPath.toString()
    }


    private val SKIP_REGEX = "(^config.*.\\.txt$)|(rList)|(.*.part-Frag.*)|(.*.live_chat)|(.*.ytdl)".toRegex()
    fun isForeignProvider(destDir: String): Boolean {
        if (!destDir.startsWith("content://")) return false
        return destDir.toUri().authority != "com.android.externalstorage.documents"
    }

    fun displayNameOf(context: Context, path: String): String {
        if (path.isBlank()) return ""
        if (!path.startsWith("content://")) {
            return File(path).name
        }
        val uri = path.toUri()
        runCatching {
            DocumentFile.fromSingleUri(context, uri)?.name?.takeIf { it.isNotBlank() }
        }.getOrNull()?.let { return it }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
                }
        }.getOrNull()?.let { return it }
        return URLDecoder.decode(uri.lastPathSegment ?: path, StandardCharsets.UTF_8.name())
            .substringAfterLast('/')
            .substringAfterLast(':')
    }

    fun fileSizeOf(context: Context, path: String): Long {
        if (path.isBlank()) return 0L
        if (!path.startsWith("content://")) {
            return File(path).let { if (it.exists()) it.length() else 0L }
        }
        val uri = path.toUri()
        runCatching {
            DocumentFile.fromSingleUri(context, uri)?.length()?.takeIf { it > 0L }
        }.getOrNull()?.let { return it }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it > 0L } else null
                }
        }.getOrNull()?.let { return it }
        return 0L
    }

    fun resolveMimeType(context: Context, path: String, uri: Uri? = null): String {
        if (uri != null && path.startsWith("content://")) {
            val providerMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                ?.takeIf { it.isNotBlank() && it != "*/*" && it != "application/octet-stream" }
            if (providerMime != null) return providerMime
        }
        val name = displayNameOf(context, path)
        val core = FileNameCollisionPolicy.mimeOfCore(name)
        if (core != "application/octet-stream") return core
        val ext = FileNameCollisionPolicy.lastExtensionLower(name)
        if (ext.isNotEmpty()) {
            runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return "application/octet-stream"
    }

    private fun safCreationMimeOf(fileName: String): String {
        val ext = FileNameCollisionPolicy.lastExtensionLower(fileName)
        if (ext.isEmpty()) return "application/octet-stream"
        return runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"
    }

    private suspend fun moveToProvider(
        originDir: File, context: Context, destDir: String,
        keepCache: Boolean, progress: (p: Int) -> Unit
    ): List<String> = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, destDir.toUri())
            ?: throw IOException("Cannot open destination folder")

        val files = originDir.walkTopDown()
            .filter { it.isFile && it.length() > 0L && !it.name.matches(SKIP_REGEX) }
            .toList()
        val total = files.sumOf { it.length() }.coerceAtLeast(1L)
        var done = 0L
        var lastPct = -1
        val results = mutableListOf<String>()

        for (f in files) {
            // Recreate subfolders + atomically reserve unique filename under SAF lock
            val (target, _) = FileNameCollisionPolicy.withSafLock {
                var parent = root
                f.parentFile!!.relativeTo(originDir).path
                    .split(File.separatorChar).filter { it.isNotEmpty() && it != "." }
                    .forEach { folderName ->
                        parent = parent.findFile(folderName)?.takeIf { it.isDirectory }
                            ?: parent.createDirectory(folderName)
                            ?: throw IOException("Cannot create folder $folderName")
                    }

                val existingNames = parent.listFiles().mapNotNull { it.name }
                val name = FileNameCollisionPolicy.resolveAvailableName(f.name, existingNames)
                val mime = safCreationMimeOf(name)
                val created = parent.createFile(mime, name)
                    ?: throw IOException("Cannot create $name on destination")
                created to name
            }

            try {
                context.contentResolver.openOutputStream(target.uri, "w")!!.use { out ->
                    f.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var n: Int
                        while (input.read(buf).also { n = it } >= 0) {
                            out.write(buf, 0, n)
                            done += n
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; progress(pct) }
                        }
                    }
                    out.flush()
                }
            } catch (e: Exception) {
                target.delete()          // don't leave a partial file
                throw e
            }

            if (!keepCache) {
                f.delete()
            }
            results.add(target.uri.toString())
        }

        // nothing moved means the destination failed, keep the download in the cache instead of losing it
        if (!keepCache && results.isNotEmpty()) originDir.deleteRecursively()
        results
    }

    @Throws(Exception::class)
    suspend fun moveFile(originDir: File, context: Context, destDir: String, keepCache: Boolean, progress: (p: Int) -> Unit) : List<String> {
        if (isForeignProvider(destDir)) {
            return moveToProvider(originDir, context, destDir, keepCache, progress)
        }
        return withContext(Dispatchers.IO) {
            val fileList = mutableListOf<String>()
            val dir = File(formatPath(destDir))
            if (!dir.exists()) dir.mkdirs()

            val sourceFiles = originDir.walkTopDown()
                .filter { it.isFile && it.length() > 0L && !it.name.matches(SKIP_REGEX) }
                .toList()
            if (sourceFiles.isEmpty()) return@withContext emptyList()

            var cachedSafRoot: DocumentFile? = null
            var safRootResolved = false
            fun resolveSafRootOrNull(): DocumentFile? {
                if (!safRootResolved) {
                    safRootResolved = true
                    cachedSafRoot = if (destDir.startsWith("content://")) {
                        runCatching { DocumentFile.fromTreeUri(context, destDir.toUri()) }.getOrNull()
                    } else {
                        null
                    }
                }
                return cachedSafRoot
            }

            fun moveSingleViaSaf(ff: File, dstRoot: DocumentFile): String? {
                val relParts = ff.parentFile?.relativeTo(originDir)?.path.orEmpty()
                    .split(File.separatorChar)
                    .filter { it.isNotEmpty() && it != "." }
                val destUri = moveFileInputStream(ff, context, dstRoot, relParts, keepCache) ?: return null
                val savedPath = resolveUriSavedPath(context, destUri)
                if (!keepCache) {
                    ff.delete()
                }
                return savedPath
            }

            val totalBytes = sourceFiles.sumOf { it.length() }.coerceAtLeast(1L)
            var movedBytes = 0L

            if (dir.canWrite()) {
                for (ff in sourceFiles) {
                    val relParent = ff.parentFile?.relativeTo(originDir)?.path.orEmpty()
                    val targetParent = if (relParent.isBlank() || relParent == ".") dir else File(dir, relParent)
                    val srcLen = ff.length()
                    try {
                        val moved = FileNameCollisionPolicy.moveFileAtomically(
                            src = ff,
                            destDir = targetParent,
                            desiredName = ff.name,
                            keepCache = keepCache
                        )
                        fileList.add(moved.absolutePath)
                        movedBytes += moved.length()
                        progress(((movedBytes * 100) / totalBytes).toInt().coerceIn(0, 100))
                    } catch (ioe: IOException) {
                        val dstRoot = resolveSafRootOrNull() ?: throw ioe
                        val savedPath = moveSingleViaSaf(ff, dstRoot) ?: throw ioe
                        fileList.add(savedPath)
                        movedBytes += srcLen
                        progress(((movedBytes * 100) / totalBytes).toInt().coerceIn(0, 100))
                    }
                }
            } else {
                val dstRoot = resolveSafRootOrNull()
                    ?: throw IOException("Cannot write to destination $destDir")
                for (ff in sourceFiles) {
                    val srcLen = ff.length()
                    val savedPath = moveSingleViaSaf(ff, dstRoot)
                    if (savedPath != null) {
                        fileList.add(savedPath)
                        movedBytes += srcLen
                        progress(((movedBytes * 100) / totalBytes).toInt().coerceIn(0, 100))
                    }
                }
            }

            // nothing moved (or partial failure) means keep remaining cache files instead of losing them
            if (!keepCache && fileList.size == sourceFiles.size) {
                originDir.deleteRecursively()
            }
            return@withContext scanMedia(fileList, context)
        }
    }

    private fun resolveUriSavedPath(context: Context, uri: Uri): String {
        val doc = DocumentFile.fromSingleUri(context, uri)
        if (uri.authority == "com.android.externalstorage.documents" && doc != null) {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            if (!docId.isNullOrBlank() && docId.startsWith("primary:")) {
                val candidate = File("/storage/emulated/0/" + docId.removePrefix("primary:"))
                if (candidate.exists()) return candidate.absolutePath
            }
        }
        return uri.toString()
    }

    private fun moveFileInputStream(
        src: File,
        context: Context,
        dstRoot: DocumentFile,
        subDirParts: List<String> = emptyList(),
        keepCache: Boolean = false
    ): Uri? {
        val destUri = FileNameCollisionPolicy.withSafLock {
            var parent = dstRoot
            for (part in subDirParts) {
                parent = parent.findFile(part)?.takeIf { it.isDirectory }
                    ?: parent.createDirectory(part)
                    ?: return@withSafLock null
            }
            val existingNames = parent.listFiles().mapNotNull { it.name }
            val resolvedName = FileNameCollisionPolicy.resolveAvailableName(src.name, existingNames)
            val mimeType = safCreationMimeOf(resolvedName)
            runCatching {
                DocumentsContract.createDocument(
                    context.contentResolver,
                    parent.uri,
                    mimeType,
                    resolvedName
                )
            }.getOrNull() ?: parent.createFile(mimeType, resolvedName)?.uri
        } ?: return null

        return try {
            val outputStream = context.contentResolver.openOutputStream(destUri, "w")
                ?: throw IOException("Cannot open SAF output stream for $destUri")
            outputStream.use { out ->
                src.inputStream().use { input ->
                    input.copyTo(out, 256 * 1024)
                }
                out.flush()
            }
            destUri
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, destUri) }
            Log.e("FileUtil", "SAF stream copy failed for ${src.name}: ${e.message}")
            null
        }
    }

    fun scanMedia(files: List<String>, context: Context) : List<String> {
        try {
            val paths = files.distinct()
            val localPaths = paths.filter { !it.startsWith("content://") }
            if (localPaths.isNotEmpty()) {
                runCatching {
                    MediaScannerConnection.scanFile(context, localPaths.toTypedArray(), null, null)
                }
            }
            return paths.sortedBy { p ->
                if (p.startsWith("content://")) 0L else File(p).lastModified()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return listOf()
    }

    fun getBackupPath(context: Context) : String {
        val preference = PreferenceManager.getDefaultSharedPreferences(context).getString("backup_path", "")
        val path = if (preference.isNullOrBlank()) {
            getDefaultApplicationPath() + "/Backups"
        }else {
            formatPath(preference)
        }
        return path
    }

    fun getCachePath(context: Context) : String {
        val preference = PreferenceManager.getDefaultSharedPreferences(context).getString("cache_path", "")
        if (!preference.isNullOrBlank()) {
            return formatPath(preference)
        }

        val externalPath = context.getExternalFilesDir(null)
        return if (externalPath == null){
            context.cacheDir.absolutePath + "/ytdlnis_cache/"
        }else{
            externalPath.absolutePath + "/ytdlnis_cache/"
        }
    }

    fun getCacheDownloadsPath(context: Context): String {
        return "${getCachePath(context)}dl"
    }

    fun getCacheYTDLPPath(context: Context) : String {
        return "${getCachePath(context)}yt-dlp"
    }

    fun getInfoJsonPath(context: Context) : String {
        return "${getCachePath(context)}infojsons"
    }

    fun deleteConfigFiles(request: YTDLRequest) {
        runCatching {
            request.getArguments("--config")?.forEach {
                if (it != null) File(it).delete()
            }
            request.getArguments("--config-locations")?.forEach {
                if (it != null) File(it).delete()
            }
            request.getArguments("-o")?.firstOrNull { it?.startsWith("infojson:") == true }?.apply {
                File(this.removePrefix("infojson:")).delete()
            }
        }
    }

    fun getDefaultAudioPath() : String{
        return "${getDefaultApplicationPath()}/Audio"
    }

    fun getDefaultVideoPath() : String{
        return "${getDefaultApplicationPath()}/Video"
    }

    fun getDefaultCommandPath() : String {
        return "${getDefaultApplicationPath()}/Command"
    }

    fun getDefaultApksPath() : String {
        return "${getDefaultApplicationPath()}/Apks"
    }

    fun getDefaultTerminalPath() : String {
        return "${getDefaultApplicationPath()}/Terminal"
    }

    fun getDefaultApplicationPath() : String {
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.absolutePath + File.separator + "YTDLnis"
    }

    fun getDownloadArchivePath(context: Context) : String {
        var folder = PreferenceManager.getDefaultSharedPreferences(context).getString("download_archive_path", "")!!
        if (folder == "") {
            val externalPath = context.getExternalFilesDir(null)
            folder =  if (externalPath == null){
                context.cacheDir.absolutePath + File.separator
            }else{
                externalPath.absolutePath + File.separator
            }
        }
        return "${formatPath(folder)}download_archive.txt"
    }

    fun getBundledYTDLPPluginsPath(context: Context) : String {
        return File(context.filesDir, "yt_dlp_plugins").absolutePath
    }

    fun getCookieFile(context : Context, ignoreIfExists: Boolean = false,  path: (path: String) -> Unit){
        val cookiesFile = File(context.cacheDir, "cookies.txt")
        if (ignoreIfExists || cookiesFile.exists()){
            path(cookiesFile.absolutePath)
        }
    }

    fun convertFileSize(s: Long): String{
        if (s <= 1) return "?"
        val units = arrayOf("B", "kB", "MB", "GB", "TB")
        val digitGroups = (log10(s.toDouble()) / log10(1024.0)).toInt()
        val symbols = DecimalFormatSymbols(Locale.US)
        return "${DecimalFormat("#,##0.#", symbols).format(s / 1024.0.pow(digitGroups.toDouble()))} ${units[digitGroups]}"
    }


    fun buildOpenIntent(context: Context, downloadPath: String): Intent? {
        if (downloadPath.isBlank()) return null
        val uri = if (downloadPath.startsWith("content://")) {
            val parsed = downloadPath.toUri()
            val exists = runCatching { DocumentFile.fromSingleUri(context, parsed)?.exists() == true }.getOrDefault(false)
            if (!exists) return null
            parsed
        } else {
            val file = File(downloadPath)
            if (!file.exists()) return null
            runCatching { FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file) }.getOrNull()
        } ?: return null

        val resolvedMime = resolveMimeType(context, downloadPath, uri)
            .let { if (it == "application/octet-stream") "*/*" else it }

        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, resolvedMime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    fun openFileIntent(context: Context, downloadPath: String) {
        val intent = buildOpenIntent(context, downloadPath)
        if (intent == null) {
            Toast.makeText(context, "Error opening file!", Toast.LENGTH_SHORT).show()
            return
        }
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, it.message ?: "Error opening file!", Toast.LENGTH_SHORT).show()
        }
    }

    fun buildShareIntent(context: Context, paths: List<String>): Intent? {
        val validUris = ArrayList<Uri>()
        val validPaths = ArrayList<String>()
        paths.forEach { path ->
            if (path.isBlank()) return@forEach
            val uri = if (path.startsWith("content://")) {
                val parsed = path.toUri()
                runCatching {
                    if (DocumentFile.fromSingleUri(context, parsed)?.exists() == true) parsed else null
                }.getOrNull()
            } else {
                val file = File(path)
                if (file.exists()) {
                    runCatching { FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file) }.getOrNull()
                } else null
            }
            if (uri != null) {
                validUris.add(uri)
                validPaths.add(path)
            }
        }
        if (validUris.isEmpty()) return null

        return Intent().apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (validUris.size == 1) {
                action = Intent.ACTION_SEND
                putExtra(Intent.EXTRA_STREAM, validUris[0])
                type = resolveMimeType(context, validPaths[0], validUris[0])
                    .let { if (it == "application/octet-stream") "*/*" else it }
            } else {
                action = Intent.ACTION_SEND_MULTIPLE
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, validUris)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        }
    }

    fun shareFileIntent(context: Context, paths: List<String>) {
        val shareIntent = buildShareIntent(context, paths)
        if (shareIntent == null) {
            Toast.makeText(context, "Error sharing files!", Toast.LENGTH_SHORT).show()
            return
        }
        if (context !is Activity) {
            shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            val chooser = Intent.createChooser(shareIntent, context.getString(R.string.share))
            if (context !is Activity) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }.onFailure {
            Toast.makeText(context, it.message ?: "Error sharing files!", Toast.LENGTH_SHORT).show()
        }
    }

    fun hasAllFilesAccess() : Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        return Environment.isExternalStorageManager()
    }

}