package com.deniscerri.ytdl.work

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.widget.Toast
import androidx.preference.PreferenceManager
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.afollestad.materialdialogs.utils.MDUtil.getStringArray
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.models.LogItem
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.repository.LogRepository
import com.deniscerri.ytdl.database.repository.ResultRepository
import com.deniscerri.ytdl.util.LocaleUtil
import com.deniscerri.ytdl.util.AlarmScheduler
import com.deniscerri.ytdl.util.Extensions.fixYtdlpPath
import com.deniscerri.ytdl.util.Extensions.getMediaDuration
import com.deniscerri.ytdl.util.Extensions.toStringDuration
import com.deniscerri.ytdl.util.FileNameCollisionPolicy
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.SponsorBlockFallback
import com.deniscerri.ytdl.util.WorkerEventBus
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.collections.addAll
import kotlin.random.Random

class DownloadWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : YTDLPCoroutineWorker(context, workerParams) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val workNotif = NotificationUtil(App.Companion.instance).createDefaultWorkerNotification()

        return ForegroundInfo(
            1000000000,
            workNotif,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }



    @OptIn(ExperimentalStdlibApi::class)
    @SuppressLint("RestrictedApi")
    override suspend fun runWork(): Result {
        val workManager = WorkManager.Companion.getInstance(context)
        if (workManager.isRunning("download") || isStopped) return Result.Failure()

        setForegroundSafely()

        val parentContext = currentCoroutineContext()
        val workerScope = CoroutineScope(
            parentContext + Dispatchers.IO + SupervisorJob(parentContext[Job.Key])
        )

        val notificationUtil = NotificationUtil(App.Companion.instance)
        val dbManager = DBManager.Companion.getInstance(context)
        val dao = dbManager.downloadDao
        val historyDao = dbManager.historyDao
        val commandTemplateDao = dbManager.commandTemplateDao
        val logRepo = LogRepository(dbManager.logDao)
        val resultRepo = ResultRepository(dbManager.resultDao, commandTemplateDao, context)
        val ytdlpUtil = YTDLPUtil(context, commandTemplateDao)
        val handler = Handler(Looper.getMainLooper())
        val alarmScheduler = AlarmScheduler(context)
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val time = System.currentTimeMillis() + 6000
        val priorityItemIDs = (inputData.getLongArray("priority_item_ids") ?: longArrayOf()).toMutableList()
        val continueAfterPriorityIds = inputData.getBoolean("continue_after_priority_ids", true)
        val queuedItems = if (priorityItemIDs.isEmpty()) {
            dao.getQueuedScheduledDownloadsUntil(time)
        }else {
            dao.getQueuedScheduledDownloadsUntilWithPriority(time, priorityItemIDs)
        }

        // this is needed for observe sources call, so it wont create result items
        // [removed]
        //val createResultItem = inputData.getBoolean("createResultItem", true)

        val confTmp = Configuration(context.resources.configuration)
        confTmp.setLocale(LocaleUtil.currentLocale())
        val metrics = DisplayMetrics()
        val resources = Resources(context.assets, metrics, confTmp)

        val openQueueIntent = Intent(context, MainActivity::class.java)
        openQueueIntent.setAction(Intent.ACTION_VIEW)
        openQueueIntent.putExtra("destination", "Queue")
        val openDownloadQueue = PendingIntent.getActivity(
            context,
            1000000000,
            openQueueIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val downloadDelay = sharedPreferences.getString("download_delay", "0-0")!!
        val minDelay = downloadDelay.split("-")[0].toFloat()
        val maxDelay = downloadDelay.split("-")[1].toFloat()
        val hasDownloadDelay = minDelay > 0 || maxDelay > 0

        queuedItems.collectLatest { items ->
            if (this@DownloadWorker.isStopped) return@collectLatest

            runningYTDLInstances.clear()
            val activeDownloads = dao.getActiveDownloadsList()
            activeDownloads.forEach {
                runningYTDLInstances.add(it.id)
            }

            val running = ArrayList(runningYTDLInstances)
            val useScheduler = sharedPreferences.getBoolean("use_scheduler", false)
            if (items.isEmpty() && running.isEmpty()) {
                WorkManager.Companion.getInstance(context).cancelWorkById(this@DownloadWorker.id)
                return@collectLatest
            }

            if (useScheduler){
                if (items.none{it.downloadStartTime > 0L} && running.isEmpty() && !alarmScheduler.isDuringTheScheduledTime()) {
                    WorkManager.Companion.getInstance(context).cancelWorkById(this@DownloadWorker.id)
                    return@collectLatest
                }
            }

            // a priority item cancelled/removed before it started would stay first forever and block every other download.
            // Priority items sort first in the LIMIT 10 query, so one missing from a short or mixed result is no longer queued
            if (items.size < 10 || items.any { it.id !in priorityItemIDs }) {
                priorityItemIDs.retainAll { id -> items.any { it.id == id } }
            }

            if (priorityItemIDs.isEmpty() && !continueAfterPriorityIds) {
                WorkManager.Companion.getInstance(context).cancelWorkById(this@DownloadWorker.id)
                return@collectLatest
            }

            var concurrentDownloads = sharedPreferences.getInt("concurrent_downloads", 1) - running.size
            if (hasDownloadDelay) {
                concurrentDownloads = 1 - running.size
            }

            val eligibleDownloads = if (priorityItemIDs.isNotEmpty()) {
                val tmp = priorityItemIDs.take(concurrentDownloads)
                items.filter { it.id !in running && tmp.contains(it.id) }
            }else{
                items.take(concurrentDownloads).filter {  it.id !in running }
            }

            eligibleDownloads.forEach{downloadItem ->
                priorityItemIDs.remove(downloadItem.id)

                val notification = notificationUtil.createDownloadServiceNotification(openDownloadQueue, downloadItem.title.ifEmpty { downloadItem.url })
                notificationUtil.notify(downloadItem.id.toInt(), notification)

                workerScope.launch {
                    val processDownloadBlock : suspend () -> Unit = {

                        downloadItem.status = DownloadRepository.Status.Active.toString()
                        dao.update(downloadItem)

                        if (hasDownloadDelay) {
                            val delaySec = if (minDelay >= maxDelay) minDelay else Random.Default.nextFloat() * (maxDelay - minDelay) + minDelay
                            if (delaySec > 0) {

                                workerScope.launch {
                                    delay(1000L)
                                    WorkerEventBus.post(
                                        WorkerProgress(
                                            0,
                                            context.getString(R.string.waiting_download_delay, "%.2f".format(delaySec)),
                                            downloadItem.id,
                                            downloadItem.logID
                                        )
                                    )
                                }

                                delay((delaySec * 1000).toLong())
                            }
                        }

                        val targetDir = File(FileUtil.formatPath(downloadItem.downloadPath))
                        val cacheDownloads = sharedPreferences.getBoolean("cache_downloads", true)
                        val writtenPath = downloadItem.type == DownloadType.command && downloadItem.format.format_note.contains("-P ")
                        val writeDirectly = writtenPath || (!cacheDownloads && targetDir.canWrite())

                        val cacheDir = FileUtil.getCacheDownloadsPath(context)
                        val tempFileDir = File(cacheDir, downloadItem.id.toString())
                        var activeWorkspace: SponsorBlockFallback.ExclusiveAttemptWorkspace? = if (writeDirectly) {
                            SponsorBlockFallback.createExclusiveAttemptWorkspace(tempFileDir)
                        } else {
                            SponsorBlockFallback.cleanAttemptTempDir(tempFileDir)
                            null
                        }

                        val request = ytdlpUtil.buildYTDLRequest(
                            downloadItem = downloadItem,
                            enableSponsorBlock = true,
                            isolatedDirectStageDir = if (writeDirectly && !writtenPath) activeWorkspace?.attemptDir else null,
                            isolatedTempDir = if (writeDirectly && writtenPath) activeWorkspace?.attemptDir else null
                        )

                        // DISABLED BECAUSE YT_DLP CONSIDERS DOWNLOAD FAILURE IF -U PART FAILS, ytdlnis #1043
    //                    val updateYTDLP = sharedPreferences.getBoolean("update_ytdlp_while_downloading", false)
    //                    if (updateYTDLP) {
    //                        request.addOption("-U")
    //                    }

                        downloadItem.status = DownloadRepository.Status.Active.toString()
                        CoroutineScope(Dispatchers.IO).launch {
                            delay(1500)
                            //update item if its incomplete
                            resultRepo.updateDownloadItem(downloadItem)?.apply {
                                val status = dao.checkStatus(this.id)
                                if (status == DownloadRepository.Status.Active) {
                                    dao.updateWithoutUpsert(this)
                                }
                            }
                        }

                        val downloadLocation = downloadItem.downloadPath
                        val keepCache = sharedPreferences.getBoolean("keep_cache", false)
                        val logDownloads = sharedPreferences.getBoolean(
                            "log_downloads",
                            false
                        ) && !downloadItem.incognito


                        val commandString = ytdlpUtil.parseYTDLRequestString(request)
                        val initialLogDetails = "Downloading:\n" +
                                "Title: ${downloadItem.title}\n" +
                                "URL: ${downloadItem.url}\n" +
                                "Type: ${downloadItem.type}\n" +
                                "Command:\n$commandString \n\n"
                        val logPersistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                        val logItem = LogItem(
                            0,
                            downloadItem.title.ifBlank { downloadItem.playlistTitle.ifEmpty { downloadItem.url } },
                            initialLogDetails,
                            downloadItem.format,
                            downloadItem.type,
                            System.currentTimeMillis(),
                        )


                        runBlocking {
                            if (logDownloads) logItem.id = logRepo.insert(logItem)
                            downloadItem.logID = logItem.id
                            dao.update(downloadItem)
                        }

                        val logSink = SponsorBlockFallback.OrderedDownloadLogSink(
                            initialHeader = initialLogDetails,
                            scope = logPersistScope,
                            persistEnabled = logDownloads
                        ) { chunk ->
                            logRepo.update(chunk, logItem.id)
                        }

                        var activeRequest = request
                        var activeCommandString = commandString
                        var activeLogHeader = initialLogDetails

                        val executionOutcome = SponsorBlockFallback.executeWithOptionalFallback(
                            primaryRequest = request,
                            primaryHasSponsorBlock = SponsorBlockFallback.containsSponsorBlockOptions(commandString),
                            isCancelled = { err ->
                                this@DownloadWorker.isStopped || err is RuntimeManager.CanceledException
                            },
                            logOutputProvider = { logSink.snapshot() },
                            cleanupFailedAttempt = { failedReq ->
                                notificationUtil.clearNotificationThrottleState(downloadItem.id.toInt())
                                FileUtil.deleteConfigFiles(failedReq)
                                if (writeDirectly) {
                                    SponsorBlockFallback.cleanExclusiveWorkspace(activeWorkspace)
                                } else {
                                    SponsorBlockFallback.cleanAttemptTempDir(tempFileDir)
                                }
                            },
                            buildFallbackRequest = {
                                if (writeDirectly) {
                                    activeWorkspace = SponsorBlockFallback.createExclusiveAttemptWorkspace(tempFileDir)
                                }
                                ytdlpUtil.buildYTDLRequest(
                                    downloadItem = downloadItem,
                                    enableSponsorBlock = false,
                                    isolatedDirectStageDir = if (writeDirectly && !writtenPath) activeWorkspace?.attemptDir else null,
                                    isolatedTempDir = if (writeDirectly && writtenPath) activeWorkspace?.attemptDir else null
                                )
                            },
                            onFallbackTriggered = { fallbackReq ->
                                activeRequest = fallbackReq
                                activeCommandString = ytdlpUtil.parseYTDLRequestString(fallbackReq)
                                val skippedNotice = resources.getString(R.string.studio_sponsorblock_skipped_notice)
                                val fallbackHeader = "\n$skippedNotice\nRetry Command:\n$activeCommandString \n\n"
                                activeLogHeader += fallbackHeader
                                logSink.appendRaw(fallbackHeader)
                                WorkerEventBus.post(
                                    WorkerProgress(
                                        0,
                                        skippedNotice,
                                        downloadItem.id,
                                        downloadItem.logID
                                    )
                                )
                            },
                            executeAttempt = { currentReq, _ ->
                                RuntimeManager.getInstance().destroyProcessById(downloadItem.id.toString())
                                RuntimeManager.getInstance().execute(
                                    request = currentReq,
                                    processId = downloadItem.id.toString(),
                                    redirectErrorStream = true,
                                    usingCacheDir = true
                                ) { progress, _, line ->
                                    WorkerEventBus.post(
                                        WorkerProgress(
                                            progress.toInt(),
                                            line,
                                            downloadItem.id,
                                            downloadItem.logID
                                        )
                                    )
                                    val title: String = downloadItem.title.ifEmpty { downloadItem.url }
                                    notificationUtil.updateDownloadNotification(
                                        downloadItem.id.toInt(),
                                        line, progress.toInt(), 0, title,
                                        NotificationUtil.Companion.DOWNLOAD_SERVICE_CHANNEL_ID
                                    )
                                    logSink.appendLine(line)
                                }
                            }
                        )
                        val sponsorBlockSkipped = executionOutcome.sponsorBlockSkipped

                        executionOutcome.result.onSuccess {
                            logSink.flushAndClose()
                            logPersistScope.cancel()
                            notificationUtil.clearNotificationThrottleState(downloadItem.id.toInt())
                            resultRepo.updateDownloadItem(downloadItem)?.apply {
                                dao.updateWithoutUpsert(this)
                            }
                            //val wasQuickDownloaded = resultDao.getCountInt() == 0
                            runBlocking {
                                var finalPaths = mutableListOf<String>()

                                //after move paths
                                WorkerEventBus.post(
                                    WorkerProgress(
                                        100,
                                        "Scanning Files",
                                        downloadItem.id,
                                        downloadItem.logID
                                    )
                                )
                                val outputSequence = it.out.split("\n")

                                if (writtenPath) {
                                    val fromAfterMove = outputSequence.asSequence()
                                        .filter { o -> o.startsWith("'/storage") }
                                    val fromSplitChapters = outputSequence.asSequence()
                                        .filter { o -> o.startsWith("[SplitChapters]") && o.contains("Destination: ") }
                                        .map { o -> o.substringAfter("Destination: ") }

                                    val moveFilesRegex = Regex("""^\[MoveFiles]\s+Moving file ".*" to "(.*)"\s*$""")
                                    val fromMoveFiles = outputSequence.asSequence()
                                        .mapNotNull { moveFilesRegex.find(it)?.groupValues?.get(1) }

                                    finalPaths = (fromAfterMove + fromSplitChapters + fromMoveFiles)
                                        .map { o -> o.trim().removeSurrounding("'").removeSurrounding("\"") }
                                        .map { o -> o.fixYtdlpPath() }
                                        .filter { o -> o.isNotBlank() }
                                        .distinct()
                                        .toMutableList()
                                }

                                //move files manually if external provider
                                var moveError: Exception? = null
                                val stageSourceDir = if (writeDirectly && !writtenPath) {
                                    activeWorkspace?.attemptDir ?: tempFileDir
                                } else {
                                    tempFileDir
                                }
                                try {
                                    val otherPaths = if (writtenPath) {
                                        if (!keepCache) {
                                            SponsorBlockFallback.cleanExclusiveWorkspace(activeWorkspace)
                                            if (tempFileDir.listFiles().isNullOrEmpty()) tempFileDir.delete()
                                        }
                                        mutableListOf()
                                    } else {
                                        withContext(Dispatchers.IO) {
                                            FileUtil.moveFile(
                                                stageSourceDir.absoluteFile,
                                                context,
                                                downloadLocation,
                                                keepCache
                                            ) { p ->
                                                WorkerEventBus.post(
                                                    WorkerProgress(
                                                        p,
                                                        "Moving file to ${
                                                            FileUtil.formatPath(downloadLocation)
                                                        }",
                                                        downloadItem.id,
                                                        downloadItem.logID
                                                    )
                                                )
                                            }
                                        }.filterNot { p ->
                                            FileNameCollisionPolicy.lastExtensionLower(
                                                FileUtil.displayNameOf(context, p)
                                            ) == "description"
                                        }.toMutableList()
                                    }

                                    if (otherPaths.isNotEmpty()) {
                                        WorkerEventBus.post(
                                            WorkerProgress(
                                                100,
                                                "Moved file to ${
                                                    FileUtil.formatPath(
                                                        downloadLocation
                                                    )
                                                }",
                                                downloadItem.id,
                                                downloadItem.logID
                                            )
                                        )
                                    }

                                    finalPaths.addAll(otherPaths)

                                } catch (e: Exception) {
                                    e.printStackTrace()
                                    moveError = e
                                    if (e.message?.isNotBlank() == true) {
                                        handler.postDelayed({
                                            Toast.makeText(
                                                context,
                                                e.message,
                                                Toast.LENGTH_SHORT
                                            )
                                                .show()
                                        }, 1000)
                                    }

                                }

                                val nonMediaExtensions = buildSet {
                                    context.getStringArray(R.array.thumbnail_containers_values)
                                        .filter { it.isNotBlank() }
                                        .forEach { add(it.lowercase(Locale.ROOT)) }
                                    context.getStringArray(R.array.sub_formats_values)
                                        .filter { it.isNotBlank() }
                                        .forEach { add(it.lowercase(Locale.ROOT)) }
                                    add("description")
                                    add("txt")
                                }
                                val distinctPaths = finalPaths.distinct()
                                val primaryPaths = distinctPaths.filterNot { path ->
                                    FileNameCollisionPolicy.lastExtensionLower(
                                        FileUtil.displayNameOf(context, path)
                                    ) in nonMediaExtensions
                                }
                                // Keep primary media paths when present, but preserve standalone images/subtitles/docs
                                // when they are the sole downloaded deliverables.
                                finalPaths = (if (primaryPaths.isNotEmpty()) primaryPaths else distinctPaths)
                                    .sortedBy { p -> if (p.startsWith("content://")) 0L else File(p).lastModified() }
                                    .toMutableList()

                                // media still sitting in the cache with nothing at the destination means the move failed
                                // (missing folder, lost permission). Keep it as errored instead of reporting a finished download with no file
                                val moveFailed = finalPaths.isEmpty() && stageSourceDir.walk().any { f ->
                                    f.isFile && f.length() > 0 &&
                                        !f.name.matches("(^config.*.\\.txt\$)|(rList)|(.*.part-Frag.*)|(.*.live_chat)|(.*.ytdl)".toRegex()) &&
                                        nonMediaExtensions.none { ext -> f.name.endsWith(ext) }
                                }
                                if (moveFailed) {
                                    val message = "Could not move the downloaded file to ${FileUtil.formatPath(downloadLocation)}. It was kept in the app cache.\n${moveError?.message ?: ""}".trim()
                                    Log.e(TAG, message, moveError)
                                    if (logDownloads) {
                                        logRepo.update(message, logItem.id)
                                    } else {
                                        logSink.appendLine(message)
                                        logItem.content = logSink.snapshot()
                                        downloadItem.logID = logRepo.insert(logItem)
                                    }
                                    FileUtil.deleteConfigFiles(activeRequest)
                                    downloadItem.status = DownloadRepository.Status.Error.toString()
                                    dao.update(downloadItem)
                                    withContext(Dispatchers.Main) {
                                        notificationUtil.cancelDownloadNotification(downloadItem.id.toInt())
                                    }
                                    notificationUtil.createDownloadErrored(
                                        downloadItem.id,
                                        downloadItem.title.ifEmpty { downloadItem.url },
                                        message,
                                        downloadItem.logID,
                                        resources
                                    )
                                    WorkerEventBus.post(WorkerProgress(100, message, downloadItem.id, downloadItem.logID))
                                    return@runBlocking
                                }

                                FileUtil.scanMedia(finalPaths, context)

                                FileUtil.deleteConfigFiles(activeRequest)
                                if (writeDirectly && !keepCache) {
                                    SponsorBlockFallback.cleanExclusiveWorkspace(activeWorkspace)
                                    if (tempFileDir.listFiles().isNullOrEmpty()) tempFileDir.delete()
                                }

                                //put download in history
                                if (!downloadItem.incognito) {
                                    if (activeRequest.hasOption("--download-archive") && finalPaths.isEmpty()) {
                                        handler.postDelayed({
                                            Toast.makeText(
                                                context,
                                                resources.getString(R.string.download_already_exists),
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }, 100)
                                    } else {
                                        if (finalPaths.isNotEmpty()) {
                                            val unixTime = System.currentTimeMillis() / 1000
                                            finalPaths.first().apply {
                                                val resolvedSize = FileUtil.fileSizeOf(context, this)
                                                val resolvedName = FileUtil.displayNameOf(context, this)
                                                var duration = downloadItem.duration
                                                if (!this.startsWith("content://")) {
                                                    val d = File(this).getMediaDuration(context)
                                                    if (d > 0) duration = d.toStringDuration(Locale.US)
                                                }

                                                downloadItem.format.filesize = resolvedSize
                                                val resolvedExt = FileNameCollisionPolicy.displayExtension(resolvedName)
                                                if (resolvedExt.isNotBlank()) {
                                                    downloadItem.format.container = resolvedExt
                                                }
                                                downloadItem.duration = duration
                                            }

                                            val resolvedTitle = downloadItem.title.ifBlank {
                                                FileNameCollisionPolicy.splitStemAndExtension(
                                                    FileUtil.displayNameOf(context, finalPaths.first())
                                                ).first.ifBlank { downloadItem.url }
                                            }
                                            val historyItem = HistoryItem(
                                                0,
                                                downloadItem.url,
                                                resolvedTitle,
                                                downloadItem.author,
                                                downloadItem.duration,
                                                downloadItem.thumb,
                                                downloadItem.type,
                                                unixTime,
                                                finalPaths,
                                                downloadItem.website,
                                                downloadItem.format,
                                                downloadItem.format.filesize,
                                                downloadItem.id,
                                                activeCommandString
                                            )
                                            historyDao.insert(historyItem)
                                        }
                                    }
                                }

                                val skippedNotice = if (sponsorBlockSkipped) {
                                    resources.getString(R.string.studio_sponsorblock_skipped_notice)
                                } else {
                                    null
                                }
                                val notifyTitle = downloadItem.title.ifBlank {
                                    finalPaths.firstOrNull()?.let {
                                        FileNameCollisionPolicy.splitStemAndExtension(
                                            FileUtil.displayNameOf(context, it)
                                        ).first
                                    }.orEmpty()
                                }.ifBlank { downloadItem.url }
                                withContext(Dispatchers.Main) {
                                    if (!skippedNotice.isNullOrBlank()) {
                                        Toast.makeText(context, skippedNotice, Toast.LENGTH_LONG).show()
                                    }
                                    notificationUtil.cancelDownloadNotification(downloadItem.id.toInt())
                                    notificationUtil.createDownloadFinished(
                                        downloadItem.id,
                                        notifyTitle,
                                        downloadItem.type,
                                        if (finalPaths.isEmpty()) null else finalPaths,
                                        resources,
                                        note = skippedNotice
                                    )
                                }

                                //                            if (wasQuickDownloaded && createResultItem){
                                //                                runCatching {
                                //                                    eventBus.post(WorkerProgress(100, "Creating Result Items", downloadItem.id))
                                //                                    runBlocking {
                                //                                        infoUtil.getFromYTDL(downloadItem.url).forEach { res ->
                                //                                            if (res != null) {
                                //                                                resultDao.insert(res)
                                //                                            }
                                //                                        }
                                //                                    }
                                //                                }
                                //                            }

                                dao.delete(downloadItem.id)

                                if (logDownloads) {
                                    logRepo.update(activeLogHeader + it.out, logItem.id, true)
                                }
                            }

                        }.onFailure {
                            val finalLogSnapshot = logSink.flushAndClose()
                            logPersistScope.cancel()
                            notificationUtil.clearNotificationThrottleState(downloadItem.id.toInt())
                            FileUtil.deleteConfigFiles(activeRequest)
                            withContext(Dispatchers.Main) {
                                notificationUtil.cancelDownloadNotification(downloadItem.id.toInt())
                            }
                            if (this@DownloadWorker.isStopped || it is RuntimeManager.CanceledException) {
                                if (writeDirectly) {
                                    SponsorBlockFallback.cleanExclusiveWorkspace(activeWorkspace)
                                    if (tempFileDir.listFiles().isNullOrEmpty()) tempFileDir.delete()
                                }
                                return@onFailure
                            }
                            if (it.message?.contains("JSONDecodeError") == true) {
                                val cachePath = FileUtil.getInfoJsonPath(context)
                                val infoJsonName = MessageDigest.getInstance("MD5")
                                    .digest(downloadItem.url.toByteArray()).toHexString()
                                FileUtil.deleteFile("${cachePath}/${infoJsonName}.info.json")
                            }

                            val failureTail = it.message ?: it.stackTraceToString()
                            if (logDownloads) {
                                val combinedLog = if (failureTail.isNotBlank() && !finalLogSnapshot.contains(failureTail)) {
                                    finalLogSnapshot + failureTail + "\n"
                                } else {
                                    finalLogSnapshot
                                }
                                logRepo.update(combinedLog, logItem.id, true)
                            } else {
                                logItem.content = finalLogSnapshot + failureTail + "\n"
                                val logID = logRepo.insert(logItem)
                                downloadItem.logID = logID
                            }


                            if (writeDirectly) {
                                SponsorBlockFallback.cleanExclusiveWorkspace(activeWorkspace)
                                if (tempFileDir.listFiles().isNullOrEmpty()) tempFileDir.delete()
                            } else {
                                SponsorBlockFallback.cleanAttemptTempDir(tempFileDir)
                                tempFileDir.delete()
                            }

                            Log.e(TAG, context.getString(R.string.failed_download), it)
                            notificationUtil.cancelDownloadNotification(downloadItem.id.toInt())

                            downloadItem.status = DownloadRepository.Status.Error.toString()
                            runBlocking {
                                dao.update(downloadItem)
                            }

                            notificationUtil.createDownloadErrored(
                                downloadItem.id,
                                downloadItem.title.ifEmpty { downloadItem.url },
                                it.message,
                                downloadItem.logID,
                                resources
                            )

                            WorkerEventBus.post(
                                WorkerProgress(
                                    100,
                                    it.toString(),
                                    downloadItem.id,
                                    downloadItem.logID
                                )
                            )
                        }
                    }

                    try {
                        if (hasDownloadDelay) {
                            downloadLock.withLock {
                                processDownloadBlock()
                            }
                        } else {
                            processDownloadBlock()
                        }
                    } finally {
                        // finished, failed, cancelled or paused: drop the cached progress
                        WorkerEventBus.clear(downloadItem.id)
                    }
                }

            }

            if (eligibleDownloads.isNotEmpty()){
                eligibleDownloads.forEach {
                    it.status = DownloadRepository.Status.Active.toString()
                    priorityItemIDs.remove(it.id)
                }
                dao.updateMultiple(eligibleDownloads)
            }
        }

        return Result.success()
    }



    companion object {
        val runningYTDLInstances: MutableList<Long> = mutableListOf()
        const val TAG = "DownloadWorker"
        private val downloadLock = Mutex()
    }

    class WorkerProgress(
        val progress: Int,
        val output: String,
        val downloadItemID: Long,
        val logItemID: Long?
    )

}