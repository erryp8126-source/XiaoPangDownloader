package com.deniscerri.ytdl.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SponsorBlockFallbackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun degradesAndRetriesOnceWithoutDuplicateFilesWhenSponsorBlockApiCommunicationFails() = runBlocking {
        val itemTempDir = tempFolder.newFolder("dl_item_42")
        val notices = mutableListOf<String>()
        val executedRequests = mutableListOf<String>()

        val primaryCmd = "--newline --proxy http://127.0.0.1:7890 --sponsorblock-remove sponsor,selfpromo --sponsorblock-mark all"
        val outcome = SponsorBlockFallback.executeWithOptionalFallback(
            primaryRequest = primaryCmd,
            primaryHasSponsorBlock = SponsorBlockFallback.containsSponsorBlockOptions(primaryCmd),
            logOutputProvider = {
                "[youtube] jNQXAC9IVRw: Downloading webpage\n" +
                    "[SponsorBlock] Fetching SponsorBlock segments\n" +
                    "ERROR: [SponsorBlock] Unable to communicate with SponsorBlock API: " +
                    "Unable to download JSON metadata: Tunnel connection failed: 403 Forbidden"
            },
            cleanupFailedAttempt = {
                SponsorBlockFallback.cleanAttemptTempDir(itemTempDir)
            },
            buildFallbackRequest = {
                SponsorBlockFallback.stripSponsorBlockOptions(primaryCmd)
            },
            onFallbackTriggered = { fallbackCmd ->
                notices += "SponsorBlock skipped -> $fallbackCmd"
            },
            executeAttempt = { cmd, isFallback ->
                executedRequests += cmd
                if (!isFallback) {
                    // 模拟首轮预处理留下零散中间文件后抛错
                    File(itemTempDir, "Me_at_the_zoo.info.json").writeText("{}")
                    File(itemTempDir, "Me_at_the_zoo.mp4.part").writeText("partial")
                    throw RuntimeException(
                        "Preprocessing: ERROR: [SponsorBlock] Unable to communicate with SponsorBlock API: " +
                            "Tunnel connection failed: 403 Forbidden (sponsor.ajay.app)"
                    )
                }
                assertFalse("Fallback command must not contain SponsorBlock flags", SponsorBlockFallback.containsSponsorBlockOptions(cmd))
                assertTrue("Leftover partial files must be cleaned before retry", itemTempDir.listFiles().orEmpty().isEmpty())
                val finalFile = File(itemTempDir, "Me_at_the_zoo.mp4")
                finalFile.writeText("complete-video-bytes")
                finalFile.absolutePath
            }
        )

        assertTrue(outcome.result.isSuccess)
        assertTrue(outcome.sponsorBlockSkipped)
        assertEquals(2, outcome.attempts)
        assertEquals(1, notices.size)
        // 目录中只有唯一一份最终文件，没有残留重复文件
        val files = itemTempDir.listFiles().orEmpty().toList()
        assertEquals(1, files.size)
        assertEquals("Me_at_the_zoo.mp4", files.single().name)
    }

    @Test
    fun neverRelaxesVideoSite403LoginStorageOrNonSponsorBlockErrors() = runBlocking {
        val strictErrors = listOf(
            "ERROR: unable to download video data: HTTP Error 403: Forbidden",
            "ERROR: [youtube] jNQXAC9IVRw: Sign in to confirm you're not a bot. Use --cookies-from-browser or --cookies.",
            "ERROR: unable to write data: [Errno 28] No space left on device",
            "ERROR: unable to open for writing: [Errno 13] Permission denied",
            "Could not move the downloaded file to Download/YTDLnis",
            "ERROR: [youtube] Video unavailable",
            "ERROR: [youtube] jNQXAC9IVRw: Unable to download webpage: ('Unable to connect to proxy', ConnectionRefusedError)"
        )

        for (strictError in strictErrors) {
            var attempts = 0
            val outcome = SponsorBlockFallback.executeWithOptionalFallback(
                primaryRequest = "--sponsorblock-mark all",
                primaryHasSponsorBlock = true,
                logOutputProvider = { strictError },
                cleanupFailedAttempt = {},
                buildFallbackRequest = { "" },
                executeAttempt = { _, _ ->
                    attempts++
                    throw RuntimeException(strictError)
                }
            )
            assertTrue("Must remain failed for: $strictError", outcome.result.isFailure)
            assertFalse("Must not mark SponsorBlock skipped for: $strictError", outcome.sponsorBlockSkipped)
            assertEquals("Must not retry non-SponsorBlock error: $strictError", 1, attempts)
        }
    }

    @Test
    fun doesNotRetryWhenSponsorBlockWasNotActiveOrWhenTaskWasCancelled() = runBlocking {
        var attemptsNoSb = 0
        val noSbOutcome = SponsorBlockFallback.executeWithOptionalFallback(
            primaryRequest = "--newline -f bv+ba",
            primaryHasSponsorBlock = false,
            cleanupFailedAttempt = {},
            buildFallbackRequest = { "" },
            executeAttempt = { _, _ ->
                attemptsNoSb++
                throw RuntimeException("Unable to communicate with SponsorBlock API")
            }
        )
        assertEquals(1, attemptsNoSb)
        assertFalse(noSbOutcome.sponsorBlockSkipped)

        var attemptsCancelled = 0
        val cancelledOutcome = SponsorBlockFallback.executeWithOptionalFallback(
            primaryRequest = "--sponsorblock-remove sponsor",
            primaryHasSponsorBlock = true,
            isCancelled = { it.message == "canceled" },
            cleanupFailedAttempt = {},
            buildFallbackRequest = { "" },
            executeAttempt = { _, _ ->
                attemptsCancelled++
                throw RuntimeException("canceled")
            }
        )
        assertEquals(1, attemptsCancelled)
        assertFalse(cancelledOutcome.sponsorBlockSkipped)
    }

    @Test
    fun orderedLogSinkSynchronouslyCapturesTrailingErrorAndPersistsInOrder() = runBlocking {
        val logScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val persistedChunks = mutableListOf<String>()
            val sink = SponsorBlockFallback.OrderedDownloadLogSink(
                initialHeader = "Command: yt-dlp ...\n",
                scope = logScope,
                persistEnabled = true,
                dispatcher = Dispatchers.IO
            ) { chunk ->
                synchronized(persistedChunks) {
                    persistedChunks += chunk
                }
            }

            // 模拟多行高并发输出后进程立刻退出，最后一行 SponsorBlock ERROR 必须同步可见
            sink.appendLine("[youtube] jNQXAC9IVRw: Downloading webpage")
            sink.appendLine("[SponsorBlock] Fetching segments")
            val finalErr = "ERROR: [SponsorBlock] Unable to communicate with SponsorBlock API: Tunnel connection failed: 403 Forbidden"
            sink.appendLine(finalErr)

            // 未等待 flushAndClose 前，snapshot() 也已同步包含最后一行 ERROR
            val immediateSnapshot = sink.snapshot()
            assertTrue(immediateSnapshot.contains(finalErr))
            assertTrue(
                SponsorBlockFallback.shouldFallbackWithoutSponsorBlock(
                    sponsorBlockEnabledOnRequest = true,
                    errorMessage = "exit code 1",
                    logOutput = immediateSnapshot
                )
            )

            sink.flushAndClose()
            assertEquals(
                listOf(
                    "[youtube] jNQXAC9IVRw: Downloading webpage",
                    "[SponsorBlock] Fetching segments",
                    finalErr
                ),
                persistedChunks
            )
        } finally {
            logScope.cancel()
        }
    }

    @Test
    fun warningFromSponsorBlockFollowedByVideoSite403MustNotTriggerFallback() {
        val mixedLog = """
            [youtube] jNQXAC9IVRw: Downloading webpage
            [SponsorBlock] Fetching SponsorBlock segments
            WARNING: [SponsorBlock] Unable to communicate with SponsorBlock API: HTTP Error 503
            ERROR: [youtube] jNQXAC9IVRw: HTTP Error 403: Forbidden
        """.trimIndent()

        assertFalse(
            SponsorBlockFallback.shouldFallbackWithoutSponsorBlock(
                sponsorBlockEnabledOnRequest = true,
                errorMessage = "ERROR: [youtube] jNQXAC9IVRw: HTTP Error 403: Forbidden",
                logOutput = mixedLog
            )
        )
    }

    @Test
    fun stripSponsorBlockOptionsHandlesEscapedQuotesCleanly() {
        val raw = """--newline --sponsorblock-chapter-title "[SponsorBlock]: \"%(category_names)l\"" --sponsorblock-remove sponsor -f bv+ba"""
        val stripped = SponsorBlockFallback.stripSponsorBlockOptions(raw)
        assertEquals("--newline -f bv+ba", stripped)
        assertFalse(SponsorBlockFallback.containsSponsorBlockOptions(stripped))
    }

    @Test
    fun exclusiveWorkspaceRetryNeverDeletesOrModifiesPreexistingTargetFiles() = runBlocking {
        val cacheRoot = tempFolder.newFolder("cache_item_99")
        val userTargetDir = tempFolder.newFolder("user_target_downloads")

        val keepDoc = File(userTargetDir, "重要资料.mp4").apply { writeText("existing-user-video") }
        val keepPartLookalike = File(userTargetDir, "Me at the zoo_old.part").apply { writeText("user-part-file") }
        val keepDocModifiedBefore = keepDoc.lastModified()

        var activeWorkspace = SponsorBlockFallback.createExclusiveAttemptWorkspace(cacheRoot)
        val attempt1Dir = activeWorkspace.attemptDir
        val primaryCmd = "--newline -P \"${userTargetDir.absolutePath}\" -P \"temp:${attempt1Dir.absolutePath}\" --sponsorblock-remove sponsor"

        val outcome = SponsorBlockFallback.executeWithOptionalFallback(
            primaryRequest = primaryCmd,
            primaryHasSponsorBlock = true,
            logOutputProvider = { "ERROR: Unable to communicate with SponsorBlock API" },
            cleanupFailedAttempt = {
                SponsorBlockFallback.cleanExclusiveWorkspace(activeWorkspace)
            },
            buildFallbackRequest = {
                activeWorkspace = SponsorBlockFallback.createExclusiveAttemptWorkspace(cacheRoot)
                "--newline -P \"${userTargetDir.absolutePath}\" -P \"temp:${activeWorkspace.attemptDir.absolutePath}\""
            },
            executeAttempt = { _, isFallback ->
                if (!isFallback) {
                    File(activeWorkspace.attemptDir, "temp.part").writeText("dirty-part")
                    File(activeWorkspace.attemptDir, "thumb.jpg").writeText("dirty-thumb")
                    throw RuntimeException("ERROR: Unable to communicate with SponsorBlock API")
                }
                assertFalse("Attempt 1 workspace must be cleaned on retry", attempt1Dir.exists())
                assertTrue("Attempt 2 gets a distinct exclusive workspace", activeWorkspace.attemptDir.exists())
                val finalOut = File(userTargetDir, "Me at the zoo.mp4")
                finalOut.writeText("fresh-download")
                finalOut.absolutePath
            }
        )

        assertTrue(outcome.result.isSuccess)
        assertTrue(outcome.sponsorBlockSkipped)
        assertEquals("existing-user-video", keepDoc.readText())
        assertEquals("user-part-file", keepPartLookalike.readText())
        assertEquals(keepDocModifiedBefore, keepDoc.lastModified())
        assertTrue(File(userTargetDir, "Me at the zoo.mp4").exists())

        // cleanExclusiveWorkspace 也绝不误删不在 cacheItemRoot 内的路径
        val forgedOutside = SponsorBlockFallback.ExclusiveAttemptWorkspace(
            attemptDir = userTargetDir,
            cacheItemRoot = cacheRoot,
            createdByThisAttempt = true
        )
        SponsorBlockFallback.cleanExclusiveWorkspace(forgedOutside)
        assertTrue(userTargetDir.exists())
        assertTrue(keepDoc.exists())
    }
}
