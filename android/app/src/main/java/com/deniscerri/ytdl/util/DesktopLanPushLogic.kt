package com.deniscerri.ytdl.util

import com.google.gson.JsonObject
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Pure-JVM validation, formatting, and HTTP protocol helpers for pushing links from Android
 * directly to the Windows Desktop LAN receiver (`LanLinkReceiverService`).
 */
object DesktopLanPushLogic {

    data class LanEndpoint(
        val host: String,
        val port: Int,
        val token: String,
    )

    enum class ParseError {
        EMPTY,
        INVALID_URL,
        UNSUPPORTED_SCHEME,
        PUBLIC_HOST_REJECTED,
        INVALID_PORT,
        MISSING_OR_WEAK_TOKEN,
    }

    sealed interface ParseResult {
        data class Ok(val endpoint: LanEndpoint) : ParseResult
        data class Error(val error: ParseError) : ParseResult
    }

    enum class PushStatus {
        SENT,
        TOKEN_INVALID,
        BAD_LINK,
        SERVER_ERROR,
        NETWORK_ERROR,
    }

    private val urlRegex = Regex("""https?://[^\s<>"'\]）】」』]+""", RegexOption.IGNORE_CASE)
    private val tokenRegex = Regex("""^[A-Za-z0-9_-]{16,128}$""")
    private val ipv4Regex = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    fun isValidToken(rawToken: String?): Boolean =
        !rawToken.isNullOrBlank() && tokenRegex.matches(rawToken.trim())

    /**
     * Strictly permits only RFC1918 private LAN IPv4 addresses and loopback so pairing tokens
     * are never transmitted over cleartext HTTP to public internet hosts or link-local metadata IPs.
     */
    fun isAllowedLanHost(rawHost: String?): Boolean {
        val host = rawHost?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "127.0.0.1") return true
        val match = ipv4Regex.matchEntire(host) ?: return false
        for (i in 1..4) {
            val seg = match.groupValues[i]
            if (seg.length > 1 && seg.startsWith('0')) return false
        }
        val a = match.groupValues[1].toIntOrNull() ?: return false
        val b = match.groupValues[2].toIntOrNull() ?: return false
        val c = match.groupValues[3].toIntOrNull() ?: return false
        val d = match.groupValues[4].toIntOrNull() ?: return false
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        if (a == 10) return true
        if (a == 172 && b in 16..31) return true
        if (a == 192 && b == 168) return true
        return false
    }

    fun parsePairingInput(raw: String?): ParseResult {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ParseResult.Error(ParseError.EMPTY)

        val candidate = urlRegex.find(text)?.value?.trimEnd('.', ',', ';', ')', ']') ?: text
        val uri = runCatching { URI(candidate) }.getOrNull()
            ?: return ParseResult.Error(ParseError.INVALID_URL)

        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http") {
            return ParseResult.Error(ParseError.UNSUPPORTED_SCHEME)
        }

        val host = uri.host?.trim().orEmpty()
        if (!isAllowedLanHost(host)) {
            return ParseResult.Error(ParseError.PUBLIC_HOST_REJECTED)
        }

        val port = uri.port
        if (port !in 1025..65535) {
            return ParseResult.Error(ParseError.INVALID_PORT)
        }

        val token = extractQueryParam(uri.rawQuery, "token").orEmpty().trim()
        if (!tokenRegex.matches(token)) {
            return ParseResult.Error(ParseError.MISSING_OR_WEAK_TOKEN)
        }

        return ParseResult.Ok(LanEndpoint(host = host, port = port, token = token))
    }

    fun extractMediaUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val candidate = urlRegex.find(raw)?.value?.trimEnd('.', ',', ';', ')', ']', '!') ?: return null
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        if (candidate.contains('\r') || candidate.contains('\n')) return null
        return candidate
    }

    fun buildPayloadJson(mediaUrl: String): String {
        val obj = JsonObject()
        obj.addProperty("url", mediaUrl)
        return obj.toString()
    }

    fun buildRawHttpRequest(endpoint: LanEndpoint, mediaUrl: String): ByteArray {
        require(isAllowedLanHost(endpoint.host)) { "Refusing non-LAN host" }
        require(endpoint.port in 1025..65535) { "Invalid LAN port" }
        require(tokenRegex.matches(endpoint.token)) { "Invalid pairing token" }
        val bodyBytes = buildPayloadJson(mediaUrl).toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("POST /api/send HTTP/1.1\r\n")
            append("Host: ").append(endpoint.host).append(':').append(endpoint.port).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("X-XiaoPang-Token: ").append(endpoint.token).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        return headers + bodyBytes
    }

    fun parseHttpStatusCode(statusLine: String?): Int? {
        if (statusLine.isNullOrBlank()) return null
        val parts = statusLine.trim().split(' ')
        if (parts.size < 2 || !parts[0].startsWith("HTTP/", ignoreCase = true)) return null
        return parts[1].toIntOrNull()
    }

    fun classifyResponse(statusCode: Int?): PushStatus = when (statusCode) {
        in 200..299 -> PushStatus.SENT
        401, 403 -> PushStatus.TOKEN_INVALID
        400, 422 -> PushStatus.BAD_LINK
        in 500..599 -> PushStatus.SERVER_ERROR
        else -> PushStatus.NETWORK_ERROR
    }

    fun maskEndpoint(endpoint: LanEndpoint): String {
        val prefix = endpoint.token.take(6)
        return "${endpoint.host}:${endpoint.port} · ${prefix}…"
    }

    private fun extractQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq)
            if (k == key) {
                return runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrNull()
            }
        }
        return null
    }
}
