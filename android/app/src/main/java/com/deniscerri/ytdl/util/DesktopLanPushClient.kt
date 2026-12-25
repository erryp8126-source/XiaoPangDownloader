package com.deniscerri.ytdl.util

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Direct-socket LAN push client for sending links to Windows Desktop `LanLinkReceiverService`.
 * Uses `Socket(Proxy.NO_PROXY)` exclusively to validated RFC1918/loopback hosts so:
 *  1) Clash HTTP proxy in StudioNetwork never hijacks LAN IP traffic.
 *  2) `network_security_config.xml` stays strictly HTTPS-only for all standard web clients.
 *  3) Pairing tokens are stored in private SharedPreferences and never logged.
 */
object DesktopLanPushClient {

    private const val PREFS_NAME = "studio_lan_push_prefs"
    private const val KEY_HOST = "lan_host"
    private const val KEY_PORT = "lan_port"
    private const val KEY_TOKEN = "lan_token"
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 6_000

    fun loadPairedEndpoint(context: Context): DesktopLanPushLogic.LanEndpoint? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val host = prefs.getString(KEY_HOST, null)?.trim().orEmpty()
        val port = prefs.getInt(KEY_PORT, -1)
        val token = prefs.getString(KEY_TOKEN, null)?.trim().orEmpty()
        if (!DesktopLanPushLogic.isAllowedLanHost(host) || port !in 1025..65535 || token.length < 16) {
            return null
        }
        return DesktopLanPushLogic.LanEndpoint(host = host, port = port, token = token)
    }

    fun savePairedEndpoint(context: Context, endpoint: DesktopLanPushLogic.LanEndpoint) {
        require(DesktopLanPushLogic.isAllowedLanHost(endpoint.host))
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HOST, endpoint.host)
            .putInt(KEY_PORT, endpoint.port)
            .putString(KEY_TOKEN, endpoint.token)
            .apply()
    }

    fun clearPairedEndpoint(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    suspend fun sendLink(
        endpoint: DesktopLanPushLogic.LanEndpoint,
        mediaUrl: String,
    ): DesktopLanPushLogic.PushStatus = withContext(Dispatchers.IO) {
        if (!DesktopLanPushLogic.isAllowedLanHost(endpoint.host)) {
            return@withContext DesktopLanPushLogic.PushStatus.NETWORK_ERROR
        }
        val requestBytes = runCatching {
            DesktopLanPushLogic.buildRawHttpRequest(endpoint, mediaUrl)
        }.getOrElse {
            return@withContext DesktopLanPushLogic.PushStatus.BAD_LINK
        }

        val socket = Socket(Proxy.NO_PROXY)
        try {
            socket.soTimeout = READ_TIMEOUT_MS
            socket.connect(InetSocketAddress(endpoint.host, endpoint.port), CONNECT_TIMEOUT_MS)
            socket.getOutputStream().apply {
                write(requestBytes)
                flush()
            }
            val statusLine = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
                .readLine()
            val code = DesktopLanPushLogic.parseHttpStatusCode(statusLine)
            DesktopLanPushLogic.classifyResponse(code)
        } catch (_: Exception) {
            DesktopLanPushLogic.PushStatus.NETWORK_ERROR
        } finally {
            runCatching { socket.close() }
        }
    }
}
