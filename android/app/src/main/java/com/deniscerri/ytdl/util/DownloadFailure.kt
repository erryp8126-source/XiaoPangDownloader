package com.deniscerri.ytdl.util

/** Classifies upstream text without modifying it or performing an action. */
internal object DownloadFailure {
    enum class Source { YT_DLP, YUNX }
    enum class Type {
        CONNECTION, TIMEOUT, LINK_REJECTED, RATE_LIMITED, SERVER, LOGIN,
        NO_SPACE, NO_WRITE_PERMISSION, STORAGE, UNAVAILABLE, PRIVATE, REGION, OTHER
    }
    enum class Action { PROXY_SETTINGS, CHECK_PROXY, RETRY, REPARSE, COOKIES, YUNX_ACCOUNT, STORAGE_SETTINGS }
    data class Result(val type: Type, val actions: List<Action> = emptyList())

    private fun pattern(expression: String) = Regex(expression, RegexOption.IGNORE_CASE)
    private val httpStatus = pattern("""\bhttp(?:s)?(?:\s+(?:error|status(?:\s+code)?|response))?\s*[:=]?\s*\(?([45]\d\d)\b""")
    private val noSpace = pattern("no space left on device|enospc|not enough (?:disk )?space|disk (?:is )?full|空间不足|空間不足|磁盘已满")
    private val noWrite = pattern("eacces|read-only file system|permission denied|无法写入|没有写入权限|无写入权限|寫入權限|无权写入|未授予存储权限")
    private val storage = pattern("could not move the downloaded file|(?:failed|unable) to (?:save|write|create) (?:the )?(?:file|directory|folder)|保存(?:到下载目录)?失败|写入失败|无法(?:创建|打开)下载目标")
    private val login = pattern(
        "sign in to confirm|sign in to (?:watch|view)|log in to (?:watch|view)|" +
            "login required|authentication required|cookies? (?:are |is )?(?:required|expired|invalid)|" +
            "invalid cookies?|--cookies(?:-from-browser)?|captcha|需要(?:登录|驗證|验证|cookie)|" +
            "请(?:先|重新)?登录|登录(?:态)?(?:已)?(?:失效|过期)|未登录|账号(?:已)?(?:失效|过期)|token (?:has )?expired|鉴权失败"
    )
    private val privateVideo = pattern("private video|video is private|私密视频|视频为私密|视频是私密")
    private val region = pattern("geo[ -]?restrict|not (?:made (?:this|the) video )?available in (?:your|this) (?:country|region)|地区限制|地區限制|所在地区不可用")
    private val unavailable = pattern("video unavailable|video (?:is |has been )?(?:removed|deleted|not available)|视频不可用|影片無法播放|视频已删除")
    private val expired = pattern("link (?:has )?expired|expired (?:link|url)|url (?:has )?expired|access denied|forbidden|链接(?:已)?(?:过期|失效)|直链(?:已)?(?:过期|失效)|站点拒绝")
    private val timeouts = pattern("timed? out|timeout|超时|逾時")
    private val rate = pattern("too many requests|rate.limit(?:ed|ing)?|请求过多|限流")
    private val connection = pattern("failed to connect|unable to connect|network connection (?:failed|error)|dns (?:lookup|resolution) failed|网络连接失败|连接被拒绝|域名解析失败|代理连接失败")
    private val proxy = pattern("proxy(?:error| error| authentication)|unable to connect to proxy")

    private val urlQueryRegex = Regex("""(https?://[^\s"'<>?]+)\?[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val secretHeaderRegex = Regex("""(?i)(cookie|authorization|x-csrf-token|proxy-authorization)\s*[:=]\s*[^\r\n]+""")
    private val secretParamRegex = Regex("""(?i)(token|sig|signature|auth|passwd|password|secret|key)\s*=\s*[^\s&;,"']+""")

    fun sanitizeDetail(raw: String?): String {
        val text = raw.orEmpty().trim()
        if (text.isEmpty()) return ""
        return text
            .replace(urlQueryRegex, "$1?<redacted>")
            .replace(secretHeaderRegex, "$1: <redacted>")
            .replace(secretParamRegex, "$1=<redacted>")
    }

    fun isExplicitProxyFailure(text: String): Boolean = proxy.containsMatchIn(text) ||
        text.contains("代理连接失败") || text.contains("HTTP Error 407", ignoreCase = true)

    fun classify(error: String?, source: Source, proxyConfigured: Boolean = true): Result {
        val text = error.orEmpty()
        val http = httpStatus.findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.lastOrNull()
        val ytDlp = source == Source.YT_DLP
        val allowProxyHint = ytDlp && proxyConfigured
        return when {
            noSpace.containsMatchIn(text) -> Result(Type.NO_SPACE, listOf(Action.STORAGE_SETTINGS))
            noWrite.containsMatchIn(text) -> Result(Type.NO_WRITE_PERMISSION, listOf(Action.STORAGE_SETTINGS))
            storage.containsMatchIn(text) -> Result(Type.STORAGE, listOf(Action.STORAGE_SETTINGS))
            SponsorBlockFallback.isExplicitSponsorBlockNetworkFailure(text) ->
                if (timeouts.containsMatchIn(text)) {
                    Result(Type.TIMEOUT, if (allowProxyHint) listOf(Action.RETRY, Action.CHECK_PROXY) else listOf(Action.RETRY))
                } else {
                    connectionResult(ytDlp, allowProxyHint)
                }
            http == 407 -> connectionResult(ytDlp, allowProxyHint)
            http == 429 || rate.containsMatchIn(text) -> Result(Type.RATE_LIMITED)
            http != null && http in 500..599 -> Result(Type.SERVER, listOf(Action.RETRY))
            privateVideo.containsMatchIn(text) -> Result(Type.PRIVATE)
            region.containsMatchIn(text) -> Result(Type.REGION)
            http == 401 || login.containsMatchIn(text) -> Result(Type.LOGIN, listOf(
                if (ytDlp) Action.COOKIES else Action.YUNX_ACCOUNT
            ))
            unavailable.containsMatchIn(text) -> Result(Type.UNAVAILABLE)
            http == 403 || expired.containsMatchIn(text) -> Result(Type.LINK_REJECTED, listOf(Action.REPARSE))
            timeouts.containsMatchIn(text) -> Result(Type.TIMEOUT,
                if (allowProxyHint) listOf(Action.RETRY, Action.CHECK_PROXY) else listOf(Action.RETRY))
            isExplicitProxyFailure(text) || connection.containsMatchIn(text) ||
                StudioNetworkFailure.isConnectionError(text) -> connectionResult(ytDlp, allowProxyHint)
            else -> Result(Type.OTHER)
        }
    }

    private fun connectionResult(ytDlp: Boolean, allowProxyHint: Boolean) = when {
        allowProxyHint -> Result(Type.CONNECTION, listOf(Action.PROXY_SETTINGS))
        ytDlp -> Result(Type.CONNECTION, listOf(Action.RETRY))
        else -> Result(Type.CONNECTION, emptyList())
    }

    /** Download logs may contain a command, warnings and several progress/retry lines. */
    fun logError(content: String): String? {
        val lines = content.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val last = lines.lastOrNull() ?: return null
        val error = lines.indexOfLast { it.startsWith("ERROR:", ignoreCase = true) }
        if (error >= 0) return lines.drop(error).joinToString("\n")
        val moveError = lines.indexOfLast { it.startsWith("Could not move the downloaded file") }
        if (moveError >= 0) return lines.drop(moveError).joinToString("\n")
        val exception = lines.indexOfLast { it.contains("Exception:") && !it.startsWith("at ") }
        if (exception >= 0) return lines.drop(exception).joinToString("\n")
        if (last.startsWith("[") || last.startsWith("--") || last.startsWith("Type:") ||
            last.startsWith("Command:") || last.startsWith("WARNING:")) return null
        return last
    }
}
