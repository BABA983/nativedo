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
 * A loopback tunnel for WebView traffic: CONNECTs are dialed to the pinned winner for the
 * site's hosts (the same address the native stack uses, so the egress is one and the same),
 * everything else resolves through the same DNS delegate the native stack uses. Bytes pass
 * through untouched — no MITM, no certificate of ours ever stands between the WebView and
 * the site; this buys egress consistency, not TLS inspection.
 *
 * Installed process-wide through `ProxyController` with a reverse bypass list, so only
 * linux.do and its subdomains take the tunnel and every other origin keeps its direct path
 * (and its own DNS) exactly as before.
 */
class WebViewTunnelProxy(
    private val resolve: (String) -> List<InetAddress>,
    private val pinnedIp: (String) -> InetAddress?,
) {

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    var port: Int = -1
        private set

    private val workers = Executors.newCachedThreadPool { task ->
        Thread(task, "NativeDo-webview-tunnel").apply { isDaemon = true }
    }

    /** Binds the loopback listener once; subsequent calls return the same port. */
    @Synchronized
    fun start(): Int {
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

    private fun acceptLoop(listener: ServerSocket) {
        while (!listener.isClosed) {
            val client = try {
                listener.accept()
            } catch (error: IOException) {
                if (listener.isClosed) return
                continue
            }
            workers.submit { handle(client) }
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
                val upstream = dial(host, targetPort) ?: run {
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
                val upstream = dial(host, targetPort) ?: run {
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

    /**
     * The pinned winner first for covered hosts, then the delegate's own resolution: a dead
     * winner must degrade to ordinary resolution, never blackhole the WebView into a 502.
     */
    private fun dial(host: String, targetPort: Int): Socket? {
        val resolved = runCatching { resolve(host) }.getOrDefault(emptyList())
        val candidates = (listOfNotNull(pinnedIp(host)) + resolved).distinct()
        for (address in candidates) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, targetPort), DIAL_TIMEOUT_MS)
                return socket
            } catch (error: IOException) {
                runCatching { socket.close() }
            }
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
         * or clears the override when DoH is off. No-ops below the API level that supports it.
         */
        fun applyToAllWebViews(context: Context?, port: Int, enabled: Boolean) {
            if (context == null || Build.VERSION.SDK_INT < 28) {
                return
            }
            runCatching {
                val controller = ProxyController.getInstance()
                val directExecutor = java.util.concurrent.Executor { task -> task.run() }
                if (!enabled) {
                    controller.clearProxyOverride(directExecutor) {}
                    return
                }
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                    return
                }
                val builder = ProxyConfig.Builder()
                    .addProxyRule("127.0.0.1:$port")
                if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)) {
                    builder
                        .setReverseBypassEnabled(true)
                        .addBypassRule("linux.do")
                        .addBypassRule("*.linux.do")
                }
                controller.setProxyOverride(builder.build(), directExecutor) {}
            }
        }
    }
}
