package com.deniscerri.ytdl.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Isolated decision and single-task retry helper for optional SponsorBlock API communication failures.
 *
 * Rules:
 * 1. Only triggers when the request actually enabled SponsorBlock options AND yt-dlp failed with an
 *    explicit SponsorBlock API communication/network failure (e.g. `Unable to communicate with SponsorBlock API`).
 * 2. Video-site HTTP 403, login/cookie checks, storage/filesystem errors, and all non-SponsorBlock failures
 *    are NEVER downgraded or retried here.
 * 3. Retries at most once within the same download task after cleaning first-attempt temp/config files,
 *    without modifying the user's global `use_sponsorblock` setting and without creating duplicate tasks or files.
 */
internal object SponsorBlockFallback {

    private val sponsorBlockOptionRegex = Regex(
        """--sponsorblock-(?:remove|mark|api|chapter-title)\b""",
        RegexOption.IGNORE_CASE
    )

    private val stripSponsorBlockArgWithValueRegex = Regex(
        """--sponsorblock-(?:remove|mark|api|chapter-title)(?:=|\s+)(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\S+)""",
        RegexOption.IGNORE_CASE
    )

    private val forceKeyframesRegex = Regex(
        """--force-keyframes-at-cuts\b""",
        RegexOption.IGNORE_CASE
    )

    private val explicitCommFailureRegex = Regex(
        """unable to communicate with sponsorblock api|""" +
            """\[sponsorblock][^\n]*(?:unable to (?:communicate|download|connect)|timed? out|timeout|proxyerror|tunnel connection failed|connection refused|name resolution|network is unreachable|http error (?:403|407|408|429|5\d\d))|""" +
            """sponsor\.ajay\.app[^\n]*(?:unable to connect|timed? out|connection refused|tunnel connection failed|403|5\d\d)""",
        RegexOption.IGNORE_CASE
    )

    private val nonSponsorBlockFatalRegex = Regex(
        """no space left on device|enospc|permission denied|eacces|read-only file system|""" +
            """could not move the downloaded file|sign in to confirm|private video|""" +
            """not available in your country|video unavailable""",
        RegexOption.IGNORE_CASE
    )

    fun containsSponsorBlockOptions(commandOrConfig: String?): Boolean {
        val text = commandOrConfig.orEmpty()
        return text.isNotBlank() && sponsorBlockOptionRegex.containsMatchIn(text)
    }

    /** Strips SponsorBlock CLI options from extra custom flags for a single fallback retry. */
    fun stripSponsorBlockOptions(extraCommands: String): String {
        if (extraCommands.isBlank()) return extraCommands
        return extraCommands
            .replace(stripSponsorBlockArgWithValueRegex, "")
            .replace(forceKeyframesRegex, "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
    }

    private val errorLineRegex = Regex(
        """(?:^|\s)ERROR:\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val sponsorBlockErrorHintRegex = Regex(
        """\[sponsorblock]|sponsorblock\s+api|sponsor\.ajay\.app""",
        RegexOption.IGNORE_CASE
    )

    private val nonSponsorBlockDownloadLineRegex = Regex(
        """unable to download (?:video data|webpage)|http error (?:401|403|404|410|429|5\d\d)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Thread-safe, synchronous in-memory buffer paired with a strictly sequential DB persistence queue.
     * Ensures the last output/error line is immediately visible to [snapshot] when execution ends,
     * and prevents out-of-order/lost `logRepo.update` writes from fire-and-forget coroutines.
     */
    internal class OrderedDownloadLogSink(
        initialHeader: String,
        scope: CoroutineScope,
        private val persistEnabled: Boolean,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        private val persistLine: suspend (String) -> Unit
    ) {
        private val lock = Any()
        private val buffer = StringBuilder(initialHeader)
        private val pendingLines = Channel<String>(Channel.UNLIMITED)
        private val consumerJob: Job? = if (persistEnabled) {
            scope.launch(dispatcher) {
                for (chunk in pendingLines) {
                    runCatching { persistLine(chunk) }
                }
            }
        } else {
            null
        }

        fun appendLine(line: String) {
            synchronized(lock) {
                buffer.append(line).append('\n')
            }
            if (persistEnabled) {
                pendingLines.trySend(line)
            }
        }

        fun appendRaw(text: String) {
            if (text.isEmpty()) return
            synchronized(lock) {
                buffer.append(text)
            }
            if (persistEnabled) {
                pendingLines.trySend(text)
            }
        }

        fun snapshot(): String = synchronized(lock) { buffer.toString() }

        suspend fun flushAndClose(): String {
            pendingLines.close()
            consumerJob?.join()
            return snapshot()
        }
    }

    internal data class ExclusiveAttemptWorkspace(
        val attemptDir: File,
        val cacheItemRoot: File,
        val createdByThisAttempt: Boolean
    )

    fun createExclusiveAttemptWorkspace(
        cacheItemRoot: File,
        prefix: String = "attempt"
    ): ExclusiveAttemptWorkspace {
        if (!cacheItemRoot.exists()) {
            cacheItemRoot.mkdirs()
        }
        val canonicalRoot = cacheItemRoot.canonicalFile
        repeat(8) {
            val candidate = File(canonicalRoot, "${prefix}_${UUID.randomUUID()}")
            if (!candidate.exists() && candidate.mkdir()) {
                return ExclusiveAttemptWorkspace(
                    attemptDir = candidate,
                    cacheItemRoot = canonicalRoot,
                    createdByThisAttempt = true
                )
            }
        }
        throw IllegalStateException("Could not allocate exclusive attempt workspace under ${canonicalRoot.absolutePath}")
    }

    /**
     * Cleans ONLY an exclusive directory newly created by this attempt inside [workspace.cacheItemRoot].
     * Never deletes user destination directories, never uses log-parsed paths, and never globs targetDir.
     */
    fun cleanExclusiveWorkspace(workspace: ExclusiveAttemptWorkspace?) {
        if (workspace == null || !workspace.createdByThisAttempt) return
        val canonicalRootPath = runCatching { workspace.cacheItemRoot.canonicalPath }.getOrNull() ?: return
        val canonicalAttempt = runCatching { workspace.attemptDir.canonicalFile }.getOrNull() ?: return
        val expectedPrefix = if (canonicalRootPath.endsWith(File.separator)) {
            canonicalRootPath
        } else {
            canonicalRootPath + File.separator
        }
        if (!canonicalAttempt.path.startsWith(expectedPrefix) || canonicalAttempt.path == canonicalRootPath) {
            return
        }
        if (canonicalAttempt.exists()) {
            canonicalAttempt.deleteRecursively()
        }
    }

    /**
     * Returns true ONLY when the failure text explicitly attributes the error to communicating with
     * the SponsorBlock API (and no underlying storage/auth/unavailable/non-SponsorBlock fatal error occurred).
     */
    fun isExplicitSponsorBlockNetworkFailure(errorOrLog: String?): Boolean {
        val text = errorOrLog.orEmpty()
        if (text.isBlank()) return false
        if (nonSponsorBlockFatalRegex.containsMatchIn(text)) return false
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val fatalLines = lines.mapNotNull { line -> errorLineRegex.find(line)?.groupValues?.getOrNull(1) }
        if (fatalLines.any { payload -> !sponsorBlockErrorHintRegex.containsMatchIn(payload) }) {
            return false
        }
        if (lines.any { line ->
                nonSponsorBlockDownloadLineRegex.containsMatchIn(line) &&
                    !sponsorBlockErrorHintRegex.containsMatchIn(line)
            }
        ) {
            return false
        }
        return explicitCommFailureRegex.containsMatchIn(text)
    }

    fun shouldFallbackWithoutSponsorBlock(
        sponsorBlockEnabledOnRequest: Boolean,
        errorMessage: String?,
        logOutput: String? = null
    ): Boolean {
        if (!sponsorBlockEnabledOnRequest) return false
        val combined = buildString {
            if (!errorMessage.isNullOrBlank()) append(errorMessage)
            if (!logOutput.isNullOrBlank()) {
                if (isNotEmpty()) append('\n')
                // Inspect only actual runtime output lines, ignoring initial `Command:` preamble
                val relevantLog = logOutput.lineSequence()
                    .filterNot { it.trimStart().startsWith("--sponsorblock", ignoreCase = true) }
                    .joinToString("\n")
                append(relevantLog)
            }
        }
        return isExplicitSponsorBlockNetworkFailure(combined)
    }

    /** Cleans partial/intermediate files in the per-item cache directory before retrying in-place. */
    fun cleanAttemptTempDir(tempFileDir: File) {
        if (!tempFileDir.exists()) {
            tempFileDir.mkdirs()
            return
        }
        tempFileDir.listFiles()?.forEach { child ->
            child.deleteRecursively()
        }
    }

    data class ExecutionOutcome<T>(
        val result: kotlin.Result<T>,
        val sponsorBlockSkipped: Boolean,
        val attempts: Int
    )

    /**
     * Executes the primary request, and if (and only if) it fails due to an explicit SponsorBlock
     * network/API communication error while SponsorBlock was active, cleans up the first attempt and
     * runs a single fallback attempt without SponsorBlock in the same task.
     */
    suspend fun <R, T> executeWithOptionalFallback(
        primaryRequest: R,
        primaryHasSponsorBlock: Boolean,
        isCancelled: (Throwable) -> Boolean = { false },
        logOutputProvider: () -> String = { "" },
        cleanupFailedAttempt: suspend (R) -> Unit,
        buildFallbackRequest: suspend () -> R,
        onFallbackTriggered: suspend (R) -> Unit = {},
        executeAttempt: suspend (request: R, isFallbackAttempt: Boolean) -> T
    ): ExecutionOutcome<T> {
        val first = runCatching { executeAttempt(primaryRequest, false) }
        val err = first.exceptionOrNull()
        if (err == null) {
            return ExecutionOutcome(result = first, sponsorBlockSkipped = false, attempts = 1)
        }
        if (isCancelled(err) ||
            !shouldFallbackWithoutSponsorBlock(
                sponsorBlockEnabledOnRequest = primaryHasSponsorBlock,
                errorMessage = err.message ?: err.toString(),
                logOutput = logOutputProvider()
            )
        ) {
            return ExecutionOutcome(result = first, sponsorBlockSkipped = false, attempts = 1)
        }

        cleanupFailedAttempt(primaryRequest)
        val fallbackRequest = buildFallbackRequest()
        onFallbackTriggered(fallbackRequest)
        val second = runCatching { executeAttempt(fallbackRequest, true) }
        return ExecutionOutcome(
            result = second,
            sponsorBlockSkipped = second.isSuccess,
            attempts = 2
        )
    }
}
