package io.github.baba983.nativedo.core.network

import android.content.Context
import android.os.Build
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * A loopback tunnel for WebView traffic. The native DNS delegate supplies all addresses
 * in preference order, including any pinned winner and fallback addresses. Bytes pass
 * through untouched — no MITM, no certificate of ours ever stands between the WebView and
 * the site; this buys egress consistency, not TLS inspection.
 *
 * Installed process-wide through `ProxyController` with a reverse bypass list, so only
 * linux.do, ldstatic.com and their subdomains take the tunnel and other origins keep their direct path
 * (and its own DNS) exactly as before.
 */
class WebViewTunnelProxy(
    private val resolve: (String) -> List<InetAddress>,
    private val onFailure: (String, InetAddress) -> Unit = { _, _ -> },
    private val onConnected: (String, InetAddress) -> Unit = { _, _ -> },
) {

    private var server: ServerSocket? = null
    // Guarded by this, including the gap between accepting a client and dialing upstream.
    private val tunnels = mutableMapOf<Socket, Socket?>()

    @Volatile
    var port: Int = -1
        private set

    private val workers = Executors.newCachedThreadPool { task ->
        Thread(task, "NativeDo-webview-tunnel").apply { isDaemon = true }
    }

    /** Binds the loopback listener once; subsequent calls return the same port. */
    @Synchronized
    fun start(): Int {
        check(!workers.isShutdown) { "A stopped tunnel cannot be restarted" }
        server?.let { return port }
        val listener = ServerSocket()
        listener.reuseAddress = true
        // Bind IPv4 loopback explicitly: getLoopbackAddress() returns ::1 on IPv6-capable
        // Android, while the proxy rule names 127.0.0.1 — the WebView then connects to an
        // address nobody listens on and fails with ERR_PROXY_CONNECTION_FAILED.
        listener.bind(InetSocketAddress(IPV4_LOOPBACK, 0))
        server = listener
        port = listener.localPort
        Thread({ acceptLoop(listener) }, "NativeDo-webview-tunnel-accept").apply { isDaemon = true }.start()
        return port
    }

    /** Terminal: a new configuration gets a new instance. */
    @Synchronized
    fun stop() {
        workers.shutdown()
        runCatching { server?.close() }
        server = null
        port = -1
        for ((client, upstream) in tunnels) {
            runCatching { client.close() }
            runCatching { upstream?.close() }
        }
        tunnels.clear()
    }

    private fun acceptLoop(listener: ServerSocket) {
        while (!listener.isClosed) {
            val client = try {
                listener.accept()
            } catch (error: IOException) {
                if (listener.isClosed) return
                continue
            }
            synchronized(this) {
                if (workers.isShutdown) {
                    client.close()
                    return
                }
                tunnels[client] = null
                workers.submit {
                    try {
                        handle(client)
                    } finally {
                        synchronized(this) { tunnels.remove(client) }
                    }
                }
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { socket ->
            val input = socket.getInputStream()
            val headerBytes = readHeaderBlock(input) ?: return
            val headerText = String(headerBytes, Charsets.ISO_8859_1)
            val requestLine = headerText.lineSequence().firstOrNull().orEmpty()
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                return
            }
            if (parts[0] == "CONNECT") {
                val target = parts[1]
                val host = target.substringBeforeLast(':')
                val targetPort = target.substringAfterLast(':').toIntOrNull() ?: 443
                val upstream = dial(socket, host, targetPort) ?: run {
                    writeAscii(socket, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
                    return
                }
                upstream.use { up ->
                    writeAscii(socket, "HTTP/1.1 200 Connection Established\r\n\r\n")
                    pipeBothWays(socket, up)
                }
            } else if (parts[0] in PLAIN_METHODS && parts[1].startsWith("http://")) {
                // Absolute-form: dial the origin, rewrite to origin-form, forward the rest verbatim.
                val urlText = parts[1]
                val afterScheme = urlText.removePrefix("http://")
                val hostPort = afterScheme.substringBefore('/')
                val path = "/" + afterScheme.substringAfter('/', "")
                val host = hostPort.substringBefore(':')
                val targetPort = hostPort.substringAfter(':', "80").toIntOrNull() ?: 80
                val upstream = dial(socket, host, targetPort) ?: run {
                    writeAscii(socket, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
                    return
                }
                upstream.use { up ->
                    val rewritten = buildString {
                        append(parts[0]).append(' ').append(path)
                        if (parts.size > 2) {
                            append(' ').append(parts[2])
                        }
                        append("\r\n")
                        append(headerText.substringAfter('\n'))
                    }
                    up.getOutputStream().write(rewritten.toByteArray(Charsets.ISO_8859_1))
                    up.getOutputStream().flush()
                    pipeBothWays(socket, up)
                }
            } else {
                writeAscii(socket, "HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n")
            }
        }
    }

    private fun dial(client: Socket, host: String, targetPort: Int): Socket? {
        val resolved = runCatching { resolve(host) }.getOrDefault(emptyList())
        for (address in resolved.distinct()) {
            val socket = synchronized(this) {
                if (workers.isShutdown) return null
                Socket().also { tunnels[client] = it }
            }
            try {
                socket.connect(InetSocketAddress(address, targetPort), DIAL_TIMEOUT_MS)
            } catch (error: IOException) {
                runCatching { socket.close() }
                if (workers.isShutdown) return null
                runCatching { onFailure(host, address) }
                continue
            }
            if (!workers.isShutdown) runCatching { onConnected(host, socket.inetAddress) }
            return socket
        }
        return null
    }

    private fun pipeBothWays(client: Socket, upstream: Socket) {
        val clientToUpstream = Thread {
            runCatching { copy(client.getInputStream(), upstream.getOutputStream()) }
            runCatching { upstream.shutdownOutput() }
        }.apply { isDaemon = true; start() }
        runCatching { copy(upstream.getInputStream(), client.getOutputStream()) }
        runCatching { client.shutdownOutput() }
        clientToUpstream.join(1_000)
    }

    private fun copy(source: InputStream, target: OutputStream) {
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = source.read(buffer)
            if (read < 0) {
                return
            }
            target.write(buffer, 0, read)
            target.flush()
        }
    }

    /** Reads one request header block (through the blank line); null on EOF-before-header. */
    private fun readHeaderBlock(input: InputStream): ByteArray? {
        val collected = mutableListOf<Byte>()
        var state = 0
        while (collected.size < MAX_HEADER_BYTES) {
            val byte = input.read()
            if (byte < 0) {
                return if (collected.isEmpty()) null else collected.toByteArray()
            }
            collected += byte.toByte()
            state = when {
                byte == '\r'.code && (state == 0 || state == 2) -> state + 1
                byte == '\n'.code && (state == 1 || state == 3) -> state + 1
                else -> 0
            }
            if (state == 4) {
                return collected.toByteArray()
            }
        }
        return collected.toByteArray()
    }

    private fun writeAscii(socket: Socket, text: String) {
        socket.getOutputStream().write(text.toByteArray(Charsets.US_ASCII))
        socket.getOutputStream().flush()
    }

    companion object {
        /** The address the proxy rule names; kept in step with `applyToAllWebViews`. */
        private val IPV4_LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        private const val DIAL_TIMEOUT_MS = 3_000
        private const val MAX_HEADER_BYTES = 16 * 1024
        private val PLAIN_METHODS = setOf("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH", "OPTIONS")

        /**
         * Points every WebView in the process at the loopback tunnel for the site's hosts only,
         * or clears the override when DoH is off. Success means WebView finished the change.
         */
        fun applyToAllWebViews(context: Context?, port: Int, enabled: Boolean, onResult: (Boolean) -> Unit) {
            if (context == null || Build.VERSION.SDK_INT < 28) {
                java.util.concurrent.ForkJoinPool.commonPool().execute { onResult(false) }
                return
            }
            val executor = context.mainExecutor
            runCatching {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) ||
                    (enabled && !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS))
                ) {
                    executor.execute { onResult(false) }
                    return
                }
                val controller = ProxyController.getInstance()
                if (!enabled) {
                    controller.clearProxyOverride(executor) { onResult(true) }
                    return
                }
                val config = ProxyConfig.Builder()
                    .addProxyRule("127.0.0.1:$port")
                    .setReverseBypassEnabled(true)
                    .addBypassRule("linux.do")
                    .addBypassRule("*.linux.do")
                    .addBypassRule("ldstatic.com")
                    .addBypassRule("*.ldstatic.com")
                    .build()
                controller.setProxyOverride(config, executor) { onResult(true) }
            }.onFailure { executor.execute { onResult(false) } }
        }
    }
}
