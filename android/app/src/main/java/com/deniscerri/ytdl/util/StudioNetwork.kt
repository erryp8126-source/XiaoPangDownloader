package com.deniscerri.ytdl.util

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/** Media workers and their HTTP clients use Clash's loopback HTTP/mixed listener. */
object StudioNetwork {
    const val DEFAULT_PORT = 7890

    fun port(context: Context): Int {
        val settings = PreferenceManager.getDefaultSharedPreferences(context)
        val previous = settings.getString("proxy", null)
        return runCatching { URI(previous.orEmpty()).port }.getOrDefault(-1)
            .takeIf { it in 1..65535 } ?: DEFAULT_PORT
    }

    fun url(context: Context) = "http://127.0.0.1:" + port(context)

    fun setPort(context: Context, port: Int) {
        require(port in 1..65535)
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString("proxy", "http://127.0.0.1:$port").apply()
        configureWebView(context, domestic = false)
    }

    fun configureWebView(context: Context, domestic: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val rules = ProxyConfig.Builder()
        if (domestic) rules.addDirect() else rules.addProxyRule(url(context))
        ProxyController.getInstance().setProxyOverride(rules.build(), { it.run() }, {})
    }

    fun install(context: Context, domestic: Boolean) {
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> {
                if (domestic || uri.scheme !in setOf("http", "https") ||
                    uri.host in setOf("localhost", "127.0.0.1", "[::1]", "::1")) return listOf(Proxy.NO_PROXY)
                return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port(context))))
            }
            override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) = Unit
        })
    }
}
