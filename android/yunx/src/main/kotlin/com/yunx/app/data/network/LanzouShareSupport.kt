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

package com.yunx.app.data.network

import com.yunx.linkparser.ShareLinkHostRules
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.URI

/** 蓝奏云分享解析与取链的结构化错误分类（严格区分提取码错误、分享失效、网络/证书异常）。 */
enum class LanzouErrorKind {
    PASSCODE_REQUIRED,
    PASSCODE_WRONG,
    EXPIRED,
    RATE_LIMITED,
    NETWORK,
    OTHER
}

class LanzouShareException(
    val kind: LanzouErrorKind,
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

data class LanzouDownprocessSpec(
    val fileId: String,
    val ajaxUrl: String,
    val fields: List<Pair<String, String>>
)

data class LanzouFolderAjaxSpec(
    val ajaxUrl: String,
    val baseFields: List<Pair<String, String>>
)

/**
 * 子文件落地页访问与密码策略结果：
 * - [effectiveUrl]：规范化后的成员页 URL；
 * - [passwordRequired]：成员落地页自身是否要求提取码；
 * - [effectivePwd]：实际传递给下载参数提取器的提取码（父目录提取码绝不透传给子项）。
 */
data class LanzouMemberDownloadPolicy(
    val effectiveUrl: String?,
    val passwordRequired: Boolean,
    val effectivePwd: String?
)

/** 蓝奏单次请求级挑战 Cookie 容器（严格隔离并发请求间的 `acw_sc__v2` / `down_ip`，绝不跨请求串味）。 */
internal class LanzouChallengeCookieStore {
    private val byHost = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, String>>()

    fun set(host: String, name: String, value: String) {
        if (host.isBlank() || name.isBlank()) return
        byHost.getOrPut(host) { java.util.concurrent.ConcurrentHashMap() }[name] = value
    }

    fun clearHost(host: String) {
        if (host.isBlank()) return
        byHost.remove(host)
    }

    fun headerFor(host: String): String {
        if (host.isBlank()) return ""
        return byHost[host]?.entries?.joinToString("; ") { "${it.key}=${it.value}" }.orEmpty()
    }

    fun mergedHeaderFor(host: String, extra: String?): String =
        listOfNotNull(
            headerFor(host).takeIf { it.isNotEmpty() },
            extra?.takeIf { it.isNotBlank() }
        ).joinToString("; ")
}

/**
 * 蓝奏云分享域名有界回退与页面参数/文件名提取器（纯 Kotlin，便于离线单测完整覆盖）：
 * 1. 仅在标准蓝奏云的受信同服务镜像域名内做有界 HTTPS 回退，绝不跨入蓝奏优享（`ilanzou`），
 *    绝不关闭 TLS 证书校验，且绝不向任何分享域或回退域转发登录凭据；
 * 2. 仅对网络传输/TLS 证书握手异常触发回退；提取码错误、需要提取码、分享取消/失效均立即原样返回；
 * 3. 先剥离 JS 注释并取最后一次非空变量赋值，修复 `var isngis = ''; var isngis = '…'` 与注释诱饵 `//data:{…}`，
 *    并在带提取码单文件解析阶段通过校验响应 `inf` 还原真实文件名，同时忽略无密码接口的数值型 `"inf": 0` 状态。
 */
object LanzouShareSupport {

    private val genericPlaceholders = setOf(
        "文件",
        "蓝奏云",
        "蓝奏分享",
        "蓝奏云分享",
        "请输入密码",
        "输入密码"
    )

    private val exactErrorInfPhrases = setOf(
        "密码",
        "提取码",
        "密码不正确",
        "提取码错误",
        "请输入密码",
        "输入密码",
        "文件不存在",
        "文件已取消",
        "分享不存在",
        "外链不存在",
        "已取消",
        "已失效",
        "已删除"
    )

    fun buildFolderMemberUrl(baseUrl: String, reference: String): String {
        val cleanRef = reference.trim()
        if (cleanRef.isEmpty()) return ""
        if (cleanRef.startsWith("http://") || cleanRef.startsWith("https://")) return cleanRef
        val cleanBase = baseUrl.trim().trimEnd('/')
        val cleanPath = cleanRef.trimStart('/')
        if (cleanBase.isEmpty()) return ""
        return "$cleanBase/$cleanPath"
    }

    fun isPagePasswordProtected(html: String, cleanJs: String = stripJsComments(html)): Boolean =
        html.contains("请输入密码") ||
            html.contains("id=\"pwbox\"") ||
            html.contains("id=\"pwdload\"") ||
            html.contains("input_password") ||
            html.contains("密码不正确") ||
            cleanJs.contains("function down_p(")

    fun resolveMemberPasscodePolicy(
        memberUrl: String?,
        parentNeedsPwd: Boolean,
        targetHtml: String,
        cleanJs: String = stripJsComments(targetHtml),
        providedPwd: String?,
        subItemPwd: String? = null
    ): LanzouMemberDownloadPolicy {
        val ownPasswordProtected = isPagePasswordProtected(targetHtml, cleanJs)
        if (memberUrl != null) {
            if (!ownPasswordProtected) {
                return LanzouMemberDownloadPolicy(
                    effectiveUrl = memberUrl,
                    passwordRequired = false,
                    effectivePwd = null
                )
            }
            // 只要进入文件夹子项落地页且子项自身需要密码，无论父文件夹是否加密，providedPwd 都属于上层输入，绝不透传给子项
            val candidatePwd = subItemPwd?.takeIf { it.isNotBlank() }
            return LanzouMemberDownloadPolicy(
                effectiveUrl = memberUrl,
                passwordRequired = true,
                effectivePwd = candidatePwd
            )
        }
        val passwordRequired = parentNeedsPwd || ownPasswordProtected
        return LanzouMemberDownloadPolicy(
            effectiveUrl = null,
            passwordRequired = passwordRequired,
            effectivePwd = providedPwd?.takeIf { it.isNotBlank() }
        )
    }

    /**
     * 识别分享页 HTML 是否真正失效：
     * - 若页面仍包含有效文件夹/下载脚本或密码表单，即便文件名本身包含“不存在”或“取消”，也不误判失效。
     */
    fun isExpiredShareHtml(html: String): Boolean {
        val cleanJs = stripJsComments(html)
        val hasValidShareStructure = cleanJs.contains("filemoreajax") ||
            Regex("""(?:ajaxm|ajaxfiles?)\.php\?file=\d+""").containsMatchIn(cleanJs) ||
            isPagePasswordProtected(html, cleanJs) ||
            Regex("""<iframe[^>]+src=["'][^"']+["']""").containsMatchIn(html) ||
            Regex("""id=["']filenajax["'][^>]*>[^<]+<""").containsMatchIn(html)
        if (hasValidShareStructure) return false
        return html.contains("文件已取消") ||
            html.contains("文件取消") ||
            html.contains("取消分享") ||
            html.contains("文件不存在") ||
            html.contains("外链不存在") ||
            html.contains("分享不存在") ||
            html.contains("class=\"off\"") ||
            html.contains("不存在")
    }

    fun isFallbackEligibleNetworkFailure(error: Throwable): Boolean = when (error) {
        is CancellationException -> false
        is LanzouShareException -> error.kind == LanzouErrorKind.NETWORK
        is IOException -> true
        else -> error.cause?.let { it !== error && isFallbackEligibleNetworkFailure(it) } ?: false
    }

    suspend fun <T> executeWithBoundedMirrorFallback(
        shareUrl: String,
        maxFallbacks: Int = ShareLinkHostRules.MAX_STANDARD_LANZOU_FALLBACKS,
        networkErrorMessage: () -> String,
        onBeforeFallbackHost: (host: String) -> Unit = {},
        attempt: suspend (candidateUrl: String, isFallback: Boolean) -> T
    ): T {
        val candidates = ShareLinkHostRules.buildStandardLanzouCandidateUrls(shareUrl, maxFallbacks)
        var lastNetworkError: Throwable? = null
        for ((index, candidateUrl) in candidates.withIndex()) {
            val isFallback = index > 0
            if (isFallback) {
                val host = runCatching { URI(candidateUrl).host.orEmpty() }.getOrDefault("")
                if (host.isNotBlank()) onBeforeFallbackHost(host)
            }
            try {
                return attempt(candidateUrl, isFallback)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (!isFallbackEligibleNetworkFailure(t)) {
                    throw t
                }
                lastNetworkError = t
            }
        }
        val cause = lastNetworkError
        if (cause is LanzouShareException && cause.kind == LanzouErrorKind.NETWORK) {
            throw cause
        }
        throw LanzouShareException(
            kind = LanzouErrorKind.NETWORK,
            message = networkErrorMessage().ifBlank { "蓝奏云网络连接或证书校验失败，请检查网络后重试" },
            cause = cause
        )
    }

    /** 剥离 JS 中的 `//` 行注释与 `/* ... */` 块注释，同时保留单双引号字面量内的 `https://` 等内容。 */
    fun stripJsComments(source: String): String {
        val sb = StringBuilder(source.length)
        var i = 0
        var quote: Char = '\u0000'
        while (i < source.length) {
            val ch = source[i]
            if (quote != '\u0000') {
                sb.append(ch)
                if (ch == '\\' && i + 1 < source.length) {
                    sb.append(source[i + 1])
                    i += 2
                    continue
                }
                if (ch == quote) {
                    quote = '\u0000'
                }
                i++
                continue
            }
            if (ch == '\'' || ch == '"') {
                quote = ch
                sb.append(ch)
                i++
                continue
            }
            if (ch == '/' && i + 1 < source.length) {
                val next = source[i + 1]
                if (next == '/') {
                    i += 2
                    while (i < source.length && source[i] != '\n' && source[i] != '\r') {
                        i++
                    }
                    continue
                }
                if (next == '*') {
                    i += 2
                    while (i + 1 < source.length && !(source[i] == '*' && source[i + 1] == '/')) {
                        if (source[i] == '\n' || source[i] == '\r') sb.append(source[i])
                        i++
                    }
                    i = (i + 2).coerceAtMost(source.length)
                    continue
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    /** 读取最后一次非空的字符串变量赋值（兼容 `var isngis = ''; var isngis = '真值';`）。 */
    fun findLastJsStringVar(cleanJs: String, name: String): String? {
        val matches = Regex("""(?:(?:var|let|const)\s+)?\b${Regex.escape(name)}\b\s*=\s*['"]([^'"]*)['"]""")
            .findAll(cleanJs)
            .map { it.groupValues[1] }
            .toList()
        if (matches.isEmpty()) return null
        return matches.lastOrNull { it.isNotBlank() } ?: matches.last()
    }

    /** 读取最后一次数字或无引号变量赋值（如 `var kdns = 1;`）。 */
    fun findLastJsScalarVar(cleanJs: String, name: String): String? {
        val matches = Regex("""(?:(?:var|let|const)\s+)?\b${Regex.escape(name)}\b\s*=\s*([0-9]+)""")
            .findAll(cleanJs)
            .map { it.groupValues[1] }
            .toList()
        return matches.lastOrNull()
    }

    fun extractDownprocessSpec(
        html: String,
        origin: String,
        fallbackFileId: String?,
        pwd: String?,
        needsPwd: Boolean
    ): LanzouDownprocessSpec? {
        val clean = stripJsComments(html)
        val fileId = fallbackFileId?.takeIf { it.isNotBlank() }
            ?: Regex("""(?:ajaxm|ajaxfiles?)\.php\?file=(\d+)""").find(clean)?.groupValues?.get(1)
            ?: Regex("""name=["']file["']\s+value=["'](\d+)["']""").find(html)?.groupValues?.get(1)
            ?: Regex("""file=(\d+)""").find(clean)?.groupValues?.get(1)
            ?: return null

        val passwordRequired = needsPwd || clean.contains("function down_p(")
        val withPwd = passwordRequired && !pwd.isNullOrBlank()
        val ajaxUrl = resolveAjaxUrl(clean, origin, fileId, withPwd)

        val downData = parseDataObjects(clean).lastOrNull {
            it["action"] == "downprocess" && !it["sign"].isNullOrBlank()
        }
        val sign = downData?.get("sign")
            ?: findLastJsStringVar(clean, "wp_sign")
            ?: findLastJsStringVar(clean, "sign")
            ?: findLastJsStringVar(clean, "isngis")
            ?: extractInputValue(html, "sign")
            ?: return null
        if (sign.isBlank()) return null

        val fields = mutableListOf<Pair<String, String>>()
        fields += "action" to "downprocess"
        fields += "sign" to sign
        if (withPwd) {
            fields += "p" to pwd.orEmpty()
            fields += "kd" to (downData?.get("kd")?.takeIf { it.isNotBlank() } ?: "1")
        } else {
            val ajaxData = findLastJsStringVar(clean, "ajaxdata") ?: downData?.get("signs").orEmpty()
            val key = downData?.get("websignkey")?.takeIf { it.isNotBlank() }
                ?: ajaxData.ifBlank {
                    findLastJsStringVar(clean, "websignkey")
                        ?: extractInputValue(html, "websignkey")
                        .orEmpty()
                }
            if (key.isBlank()) return null
            if (ajaxData.isNotBlank()) fields += "signs" to ajaxData
            fields += "websignkey" to key
            fields += "websign" to (downData?.get("websign") ?: findLastJsStringVar(clean, "websign").orEmpty())
            fields += "kd" to (downData?.get("kd")?.takeIf { it.isNotBlank() } ?: "1")
            fields += "ves" to (downData?.get("ves")?.takeIf { it.isNotBlank() } ?: "1")
        }
        return LanzouDownprocessSpec(fileId = fileId, ajaxUrl = ajaxUrl, fields = fields)
    }

    /** 从分享页 HTML 提取有意义的文件名/标题（过滤「文件」「蓝奏云」「请输入密码」等占位词）。 */
    fun extractMeaningfulTitle(html: String): String {
        val cleanJs = stripJsComments(html)
        val candidates = buildList {
            Regex("""id=["']filenajax["'][^>]*>([^<]+)<""").find(html)?.groupValues?.get(1)?.let(::add)
            Regex("""class=["']n_box_3fn["'][^>]*>([^<]+)<""").find(html)?.groupValues?.get(1)?.let(::add)
            Regex("""style=["'][^"']*font-size\s*:\s*30px[^"']*["'][^>]*>([^<]+)<""").find(html)?.groupValues?.get(1)?.let(::add)
            Regex("""class=["']n["']>([^<]+)<""").find(html)?.groupValues?.get(1)?.let(::add)
            Regex("""<div\s+class=["']b["'][^>]*>\s*<span>([^<]+)</span>""").find(html)?.groupValues?.get(1)?.let(::add)
            findLastJsStringVar(cleanJs, "filename")?.let(::add)
            Regex("""document\.title\s*=\s*([A-Za-z_$][\w$]*)""").findAll(cleanJs).forEach { m ->
                findLastJsStringVar(cleanJs, m.groupValues[1])?.let(::add)
            }
            Regex("""<title>([^<]*)</title>""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)?.let { raw ->
                add(raw.replace(" - 蓝奏云", "").replace("蓝奏云", "").trim())
            }
        }
        for (raw in candidates) {
            val cleaned = cleanCandidateName(raw)
            if (cleaned.isNotEmpty()) return cleaned
        }
        return ""
    }

    /** 提取单文件分享页中的上传日期（如 `<span class="n_file_infos">2025-01-08</span>`）。 */
    fun extractUploadDate(html: String): String =
        Regex("""<span\s+class=["']n_file_infos["']>\s*(\d{4}-\d{1,2}-\d{1,2}[^<]*|\d+\s*(?:秒|分钟|小时|天)前)\s*</span>""")
            .find(html)?.groupValues?.get(1)?.trim().orEmpty()

    /** 提取页面文件类型图标暗示的扩展名（如 `images/type/docx_max.gif` → `docx`）。 */
    fun extractIconTypeExtension(html: String): String =
        Regex("""/images/type/([A-Za-z0-9]{1,8})_max\.(?:gif|png)""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.lowercase().orEmpty()

    /**
     * 从 ajaxm/ajaxfile/ajaxfiles 响应的原始 `inf` 字段提取真实文件名：
     * - 忽略 JSON 数值（如无密码接口返回的 `"inf": 0`）、布尔值、空值；
     * - 无密码下载接口（[isPasswordVerifyEndpoint] == false）不返回文件名，忽略 `"0"` / `"1"` 等状态码；
     * - 带密码校验接口返回字符串文件名（含合法纯数字文件名如 `"12345"`、`"0.txt"`）时予以保留。
     */
    fun extractAjaxInfFileName(rawInf: Any?, isPasswordVerifyEndpoint: Boolean): String? {
        if (rawInf !is String) return null
        val trimmed = rawInf.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed in genericPlaceholders || trimmed in exactErrorInfPhrases) return null
        if (!isPasswordVerifyEndpoint && trimmed.all { it.isDigit() } && trimmed.length <= 2) {
            return null
        }
        return sanitizeSingleFileName(trimmed).ifEmpty { null }
    }

    /**
     * 综合密码校验返回的 `inf`、页面提取名、图标类型扩展名与 `shareId` 选出可信且安全的单段文件名：
     * - 密码校验成功且 [ajaxInf] 为有效文件名时，优先使用；若 [ajaxInf] 缺失扩展名而 [htmlTitle] 含真实扩展名，补全扩展名；
     * - 否则保留 HTML / 列表中的真实文件名（包含合法纯数字文件名如 `"0"`、`"12345"`、`"0.txt"`）及其后缀；
     * - 对任何来源的结果执行单段路径净化（拒绝 `.` / `..`、剔除 `/` / `\` 等路径分隔与控制字符），防止路径越界。
     */
    fun chooseSingleFileName(
        ajaxInf: String?,
        htmlTitle: String,
        iconExt: String,
        shareId: String,
        urlPathHint: String = ""
    ): String {
        val cleanInf = sanitizeSingleFileName(ajaxInf.orEmpty())
        val cleanHtml = sanitizeSingleFileName(cleanCandidateName(htmlTitle))
        val safeIconExt = sanitizeExtension(iconExt)
        if (cleanInf.isNotEmpty() &&
            cleanInf !in genericPlaceholders &&
            cleanInf !in exactErrorInfPhrases
        ) {
            if (!cleanInf.contains('.') && cleanHtml.contains('.')) {
                val htmlExt = sanitizeExtension(cleanHtml.substringAfterLast('.', ""))
                if (htmlExt.isNotEmpty() && cleanHtml.removeSuffix(".$htmlExt") == cleanInf) {
                    return "$cleanInf.$htmlExt"
                }
            }
            if (!cleanInf.contains('.') && safeIconExt.isNotEmpty()) {
                return "$cleanInf.$safeIconExt"
            }
            return cleanInf
        }
        if (cleanHtml.isNotEmpty()) {
            return if (safeIconExt.isNotEmpty() && !cleanHtml.contains('.')) "$cleanHtml.$safeIconExt" else cleanHtml
        }
        val safeUrlExt = extractUrlExtension(urlPathHint)
        val fallbackExt = safeIconExt.ifEmpty { safeUrlExt }
        val base = sanitizeSingleFileName(shareId).ifEmpty { "lanzou_file" }
        return if (fallbackExt.isNotEmpty() && !base.endsWith(".$fallbackExt", ignoreCase = true)) {
            "$base.$fallbackExt"
        } else {
            base
        }
    }

    internal fun sanitizeSingleFileName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.split('/', '\\').all { it.isEmpty() || it == "." || it == ".." }) {
            return ""
        }
        val cleaned = trimmed
            .replace(Regex("""[/\\:*?"<>|\x00-\x1f\x7f]"""), "_")
            .trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == ".." || cleaned.all { it == '.' }) {
            return ""
        }
        return cleaned
    }

    private fun sanitizeExtension(ext: String): String =
        ext.trim().lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,12}")) }.orEmpty()

    private fun extractUrlExtension(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val segment = path.substringAfterLast('/', "")
        val dot = segment.lastIndexOf('.')
        if (dot <= 0 || dot >= segment.length - 1) return ""
        return sanitizeExtension(segment.substring(dot + 1))
    }

    private fun cleanCandidateName(raw: String): String {
        val trimmed = raw
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed in genericPlaceholders) return ""
        if (trimmed in exactErrorInfPhrases) return ""
        return trimmed
    }

    /** 提取文件夹分享页（含混淆变量名 `t:ib2dg5, k:_h0phy` 与 `uid/puid`）的 `filemoreajax.php` 请求规格。 */
    fun extractFolderAjaxSpec(
        html: String,
        origin: String,
        fallbackFid: String
    ): LanzouFolderAjaxSpec? {
        val clean = stripJsComments(html)
        val rawUrl = Regex("""['"]?url['"]?\s*:\s*['"]((?:\./)?[^'"]*filemoreajax\.php[^'"]*)['"]""")
            .find(clean)?.groupValues?.get(1)
        val ajaxUrl = rawUrl?.takeIf { it.isNotBlank() }?.let { absolutize(origin, it) }
            ?: "$origin/filemoreajax.php"

        val folderData = parseDataObjects(clean).lastOrNull {
            !it["lx"].isNullOrBlank() && !it["t"].isNullOrBlank() && !it["k"].isNullOrBlank()
        }
        if (folderData != null) {
            val baseFields = mutableListOf<Pair<String, String>>()
            for ((k, v) in folderData) {
                if (k == "pg" || k == "pwd") continue
                baseFields += k to v
            }
            if (baseFields.none { it.first == "fid" } && fallbackFid.isNotBlank()) {
                baseFields += "fid" to fallbackFid
            }
            return LanzouFolderAjaxSpec(ajaxUrl = ajaxUrl, baseFields = baseFields)
        }

        val lx = findLastJsStringVar(clean, "lx") ?: findLastJsScalarVar(clean, "lx")
        val fid = findLastJsStringVar(clean, "fid") ?: findLastJsScalarVar(clean, "fid") ?: fallbackFid
        val t = findLastJsStringVar(clean, "t")
        val k = findLastJsStringVar(clean, "k")
        if (lx != null && t != null && k != null) {
            return LanzouFolderAjaxSpec(
                ajaxUrl = ajaxUrl,
                baseFields = listOf("lx" to lx, "fid" to fid, "t" to t, "k" to k)
            )
        }
        return null
    }

    private fun resolveAjaxUrl(cleanJs: String, origin: String, fileId: String, withPwd: Boolean): String {
        val fromScript = Regex(
            """['"]?url['"]?\s*:\s*['"]((?:\./)?[^'"]*ajax(?:m|files?)\.php\?file=\d+[^'"]*)['"]"""
        ).find(cleanJs)?.groupValues?.get(1)
        val candidate = fromScript?.takeIf { it.isNotBlank() }?.let { absolutize(origin, it) }
            ?: findLastJsStringVar(cleanJs, "domain1")?.takeIf { it.contains("/ajax") }
            ?: findLastJsStringVar(cleanJs, "domain2")?.takeIf { it.contains("/ajax") }
            ?: Regex("""https?://[^'"\s]+/(?:ajaxm|ajaxfiles?)\.php\?file=\d+""").find(cleanJs)?.value
        if (!candidate.isNullOrBlank()) return candidate
        return if (withPwd) "$origin/ajaxfile.php?file=$fileId" else "$origin/ajaxm.php?file=$fileId"
    }

    private fun parseDataObjects(cleanJs: String): List<Map<String, String>> =
        Regex("""\bdata\s*:\s*\{([^{}]*)\}""", RegexOption.DOT_MATCHES_ALL)
            .findAll(cleanJs)
            .map { parseJsProperties(it.groupValues[1], cleanJs) }
            .toList()

    private fun parseJsProperties(source: String, cleanPage: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        Regex(
            """(?:['"]([A-Za-z_][\w]*)['"]|([A-Za-z_][\w]*))\s*:\s*('(?:\\.|[^'\\])*'|"(?:\\.|[^"\\])*"|[A-Za-z_][\w]*|\d+)"""
        ).findAll(source).forEach { match ->
            val key = match.groupValues[1].ifBlank { match.groupValues[2] }
            val raw = match.groupValues[3]
            val value = when {
                raw.startsWith("'") || raw.startsWith("\"") -> raw.substring(1, raw.length - 1)
                raw.all { it.isDigit() } -> raw
                else -> findLastJsStringVar(cleanPage, raw)
                    ?: findLastJsScalarVar(cleanPage, raw)
                    ?: return@forEach
            }
            result[key] = value
        }
        return result
    }

    private fun extractInputValue(html: String, name: String): String? =
        Regex("""<input[^>]*name=["']${Regex.escape(name)}["'][^>]*value=["']([^"']*)["']""").find(html)?.groupValues?.get(1)
            ?: Regex("""<input[^>]*value=["']([^"']*)["'][^>]*name=["']${Regex.escape(name)}["']""").find(html)?.groupValues?.get(1)

    internal fun absolutize(base: String, target: String): String {
        if (target.startsWith("http://") || target.startsWith("https://")) return target
        val uri = runCatching { URI(base) }.getOrNull() ?: return target
        val root = "${uri.scheme}://${uri.host}"
        return when {
            target.startsWith("//") -> "${uri.scheme}:$target"
            target.startsWith("/") -> root + target
            target.startsWith("?") -> root + uri.path.orEmpty() + target
            else -> runCatching { URI("$root/").resolve(target).toString() }.getOrDefault("$root/$target")
        }
    }
}
