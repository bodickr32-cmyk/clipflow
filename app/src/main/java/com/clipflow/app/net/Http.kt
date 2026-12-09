package com.clipflow.app.net

import com.clipflow.app.data.ProxySettings
import com.clipflow.app.data.ProxyType
import com.clipflow.app.data.Store
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * One HTTP client for the whole app. When the proxy is enabled in settings,
 * every request (login, upload, status) goes through it.
 */
class Http(private val store: Store) {
    @Volatile private var cached: Pair<ProxySettings, OkHttpClient>? = null

    val client: OkHttpClient
        get() {
            val p = store.current.proxy
            cached?.let { (settings, c) -> if (settings == p) return c }
            return build(p).also { cached = p to it }
        }

    fun build(p: ProxySettings): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(300, TimeUnit.SECONDS)
        if (p.enabled && p.host.isNotBlank()) {
            val type = if (p.type == ProxyType.SOCKS) Proxy.Type.SOCKS else Proxy.Type.HTTP
            b.proxy(Proxy(type, InetSocketAddress.createUnresolved(p.host.trim(), p.port)))
            if (p.username.isNotBlank()) {
                if (p.type == ProxyType.HTTP) {
                    b.proxyAuthenticator { _, response ->
                        response.request.newBuilder()
                            .header("Proxy-Authorization", Credentials.basic(p.username, p.password))
                            .build()
                    }
                } else {
                    // SOCKS5 auth goes through the JVM-wide authenticator.
                    Authenticator.setDefault(object : Authenticator() {
                        override fun getPasswordAuthentication() =
                            PasswordAuthentication(p.username, p.password.toCharArray())
                    })
                }
            }
        }
        return b.build()
    }

    /** Returns round-trip time in ms, or throws with the reason. */
    fun test(p: ProxySettings): Long {
        val started = System.currentTimeMillis()
        build(p).newCall(Request.Builder().url("https://open.tiktokapis.com/").head().build()).execute().use { }
        return System.currentTimeMillis() - started
    }
}
