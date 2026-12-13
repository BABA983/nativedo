package io.github.baba983.nativedo.core.network

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.baba983.nativedo.core.session.SessionDiagnostics
import io.github.baba983.nativedo.core.session.SessionDiagnostics.Stage
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

/** One routing policy and connection pool, independent of the credentials on each client. */
class NetworkRoutes(private val context: Context?) {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val dns: DoHDns = DoHDns(context, pinnedIps = ::pins)
    private val platform = OkHttpClient()
    private val tls = SiteTls(platform.sslSocketFactory, platform.x509TrustManager!!, dns)
    val selector: EdgeNodeSelector = EdgeNodeSelector(context, publicDohFactory = dns::providerDns, probeSocketFactory = tls, onWinnerChanged = {
        val current = generation
        main.post { if (current == generation) refreshConnections() }
    })

    private fun pins(host: String): List<InetAddress> {
        if (!DohSettings.isCoveredHost(host)) return emptyList()
        val winner = selector.winner ?: return emptyList()
        return listOf(winner.ip) + winner.backups
    }

    private fun failed(host: String, address: InetAddress) {
        if (selector.winnerIp() == address) selector.noteConnectionFailure(host)
    }

    @Volatile private var generation = 0L
    @Volatile private var nativeIp = ""
    @Volatile private var webIp = ""
    private var tunnel: WebViewTunnelProxy? = null
    private var webStatus = ""
    private var action = ""

    private var busy = false

    val transport: OkHttpClient = platform.newBuilder().sslSocketFactory(tls, platform.x509TrustManager!!)
        .dns(dns).eventListenerFactory { requestCall ->
        val started = generation
        val site = requestCall.request().url.host == "linux.do"
        object : EventListener() {
            private var stage = Stage.START
            private var family = 0

            override fun callStart(call: Call) {
                if (site) SessionDiagnostics.record(if (call.request().method == "HEAD") "site_probe" else "site_start", 0)
            }

            override fun dnsStart(call: Call, domainName: String) {
                stage = Stage.DNS
                family = 0
            }

            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                stage = Stage.TCP
                family = when (inetSocketAddress.address) {
                    is java.net.Inet4Address -> 4
                    is java.net.Inet6Address -> 6
                    else -> 0
                }
            }

            override fun secureConnectStart(call: Call) {
                stage = Stage.TLS
            }

            override fun responseHeadersEnd(call: Call, response: okhttp3.Response) {
                if (site) SessionDiagnostics.record("site_http", 0, response.code, response.isSuccessful)
            }

            override fun callFailed(call: Call, ioe: IOException) {
                if (site) SessionDiagnostics.siteFailure(stage, family, ioe, call.isCanceled(), attempt = false)
            }

            override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy,
                                       protocol: Protocol?, ioe: IOException) {
                if (site) SessionDiagnostics.siteFailure(stage, family, ioe, call.isCanceled(), attempt = true)
                if (started == generation && !call.isCanceled() && proxy == Proxy.NO_PROXY) {
                    inetSocketAddress.address?.let { failed(call.request().url.host, it) }
                }
            }

            override fun connectionAcquired(call: Call, connection: Connection) {
                stage = Stage.HTTP
                val route = connection.route()
                if (started == generation && route.address.url.host == "linux.do") {
                    nativeIp = if (route.proxy == Proxy.NO_PROXY) route.socketAddress.address.hostAddress.orEmpty()
                        else "系统代理"
                }
            }

            override fun connectionReleased(call: Call, connection: Connection) {
                if (started != generation) evictIdle()
            }
        }
    }.build()

    init {
        if (DohSettings.edgeEnabled(context)) selector.verifyPersistedAsync()
        if (DohSettings.isEnabled(context)) refreshConnections()
        selector.startWatching()
    }

    fun applySettings() {
        selector.reset()
        refreshConnections()
    }

    // Closing even an idle TLS socket can write close_notify on Android.
    private fun evictIdle() {
        transport.dispatcher.executorService.execute { transport.connectionPool.evictAll() }
    }

    private fun refreshConnections() {
        val current = ++generation
        dns.resetStatus()
        nativeIp = ""
        webIp = ""
        action = ""
        busy = false
        evictIdle()
        val old = tunnel
        val enabled = DohSettings.isEnabled(context)
        webStatus = "正在应用"
        val next = if (enabled) WebViewTunnelProxy(
            resolve = dns::lookup,
            onFailure = { host, ip -> if (current == generation) failed(host, ip) },
            onConnected = { host, ip ->
                if (current == generation && host == "linux.do") webIp = ip.hostAddress.orEmpty()
            },
        ) else null
        val io = transport.dispatcher.executorService
        io.execute {
            val port = runCatching { next?.start() }.getOrNull() ?: -1
            main.post {
                if (current != generation) {
                    next?.stop()
                    return@post
                }
                tunnel = next
                WebViewTunnelProxy.applyToAllWebViews(context, port, port > 0) { applied ->
                    io.execute {
                        old?.stop()
                        if (!applied || port < 0) next?.stop()
                    }
                    if (current == generation) {
                        webStatus = if (applied && port > 0) "站点代理已应用" else "未使用站点代理"
                    }
                }
            }
        }
    }

    /** A fresh connection, without credentials or redirects. HTTP errors still prove TLS connected. */
    fun checkSite() {
        if (busy) return
        busy = true
        val current = generation
        action = "正在测试…"
        val probe = transport.newBuilder().connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .followRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()
        val request = Request.Builder().url("https://linux.do/").head().build()
        transport.dispatcher.executorService.execute {
            val result = try {
                probe.newCall(request).execute().use { "主站响应 HTTP ${it.code}" }
            } catch (_: IOException) {
                "连接失败"
            }
            main.post {
                if (current == generation) {
                    action = result
                    busy = false
                }
            }
        }
    }

    fun clearCache() {
        if (busy) return
        busy = true
        val current = generation
        action = "正在清除…"
        transport.dispatcher.executorService.execute {
            val cleared = runCatching { dns.clearCache() }.isSuccess
            main.post {
                if (current == generation) {
                    if (cleared) applySettings()
                    busy = false
                    action = if (cleared) "已清除 DoH 缓存" else "清除失败"
                }
            }
        }
    }

    fun status(): String = buildList {
        add("主站解析：" + dns.lastLookup.ifEmpty { "等待新查询" })
        if (nativeIp.isNotEmpty()) add("最近连接：$nativeIp")
        add("WebView：" + webIp.ifEmpty { webStatus })
        if (action.isNotEmpty()) add(action)
    }.joinToString("\n")
}
