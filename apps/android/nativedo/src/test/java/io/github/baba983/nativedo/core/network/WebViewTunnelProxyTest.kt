package io.github.baba983.nativedo.core.network

import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The loopback tunnel WebViews are pointed at while DoH is on. The failures pinned here are
 * the tunnel silently not carrying bytes, and a plain-HTTP request going upstream in
 * absolute-form (which the origin would reject) instead of origin-form.
 *
 * Plain JUnit, not Robolectric: the tunnel is `java.net` only, and the sandbox's paused
 * main looper makes blocking socket reads on the test thread unreliable.
 */
internal class WebViewTunnelProxyTest {

    private val loopback: InetAddress = InetAddress.getLoopbackAddress()

    /** The proxy rule names this literal; the listener must answer on IPv4 loopback. */
    private val ipv4Loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    private var active: WebViewTunnelProxy? = null

    private fun proxy(tunnel: WebViewTunnelProxy = WebViewTunnelProxy(resolve = { listOf(loopback) })) =
        tunnel.also { active = it; it.start() }

    @After
    fun stopTunnel() {
        active?.stop()
    }

    @Test
    fun reportsFailedCandidateOnceAndActualConnectionBeforeStopClosesBothEnds() {
        val unavailable = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2))
        val events = CopyOnWriteArrayList<Triple<String, String, InetAddress>>()
        val tunnel = proxy(
            WebViewTunnelProxy(
                resolve = { listOf(unavailable, unavailable, ipv4Loopback) },
                onFailure = { host, ip -> events.add(Triple("failed", host, ip)) },
                onConnected = { host, ip -> events.add(Triple("connected", host, ip)) },
            ),
        )
        val port = tunnel.port
        ServerSocket(0, 1, ipv4Loopback).use { origin ->
            origin.soTimeout = 5_000
            Socket(ipv4Loopback, port).use { client ->
                client.soTimeout = 5_000
                client.getOutputStream().write("CONNECT linux.do:${origin.localPort} HTTP/1.1\r\n\r\n".toByteArray())
                assertTrue(readHeader(client).startsWith("HTTP/1.1 200"))
                origin.accept().use { upstream ->
                    upstream.soTimeout = 5_000
                    tunnel.stop()
                    assertEquals(-1, client.getInputStream().read())
                    assertEquals(-1, upstream.getInputStream().read())
                    assertThrows(ConnectException::class.java) { Socket(ipv4Loopback, port).close() }
                }
            }
        }
        assertEquals(
            listOf(Triple("failed", "linux.do", unavailable), Triple("connected", "linux.do", ipv4Loopback)),
            events,
        )
    }

    @Test
    fun connectTunnelsBytesBothWays() {
        val echo = ServerSocket().apply { bind(InetSocketAddress(loopback, 0)) }
        val echoDone = CountDownLatch(1)
        val threads = Executors.newCachedThreadPool()
        threads.submit {
            echo.accept().use { socket ->
                val input = socket.getInputStream()
                val buffer = ByteArray(64)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    socket.getOutputStream().write(buffer, 0, read)
                    socket.getOutputStream().flush()
                }
            }
            echoDone.countDown()
        }
        val tunnel = proxy()
        Socket().use { client ->
            client.connect(InetSocketAddress(ipv4Loopback, tunnel.port), 3_000)
            client.soTimeout = 5_000
            client.getOutputStream().write(
                "CONNECT example.test:${echo.localPort} HTTP/1.1\r\nHost: example.test\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII),
            )
            client.getOutputStream().flush()
            val greeting = readHeader(client)
            assertTrue("the tunnel answered 200: $greeting", greeting.startsWith("HTTP/1.1 200"))
            client.getOutputStream().write("hello tunnel".toByteArray(Charsets.US_ASCII))
            client.getOutputStream().flush()
            val echoed = ByteArray("hello tunnel".length)
            readFully(client, echoed)
            assertEquals("hello tunnel", echoed.decodeToString())
        }
        assertTrue(echoDone.await(5, TimeUnit.SECONDS))
        echo.close()
        threads.shutdownNow()
    }

    @Test
    fun absoluteFormRequestsAreRewrittenToOriginForm() {
        val seenRequestLine = AtomicReference<String>()
        val origin = ServerSocket().apply { bind(InetSocketAddress(loopback, 0)) }
        val threads = Executors.newCachedThreadPool()
        threads.submit {
            origin.accept().use { socket ->
                val input = socket.getInputStream()
                val header = StringBuilder()
                while (true) {
                    val byte = input.read()
                    if (byte < 0) break
                    header.append(byte.toChar())
                    if (header.endsWith("\r\n\r\n")) break
                }
                seenRequestLine.set(header.lineSequence().first())
                socket.getOutputStream().write(
                    "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray(Charsets.US_ASCII),
                )
                socket.getOutputStream().flush()
            }
        }
        val tunnel = proxy()
        Socket().use { client ->
            client.connect(InetSocketAddress(ipv4Loopback, tunnel.port), 3_000)
            client.soTimeout = 5_000
            client.getOutputStream().write(
                (
                    "GET http://example.test:${origin.localPort}/some/path?q=1 HTTP/1.1\r\n" +
                        "Host: example.test\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII),
            )
            client.getOutputStream().flush()
            val response = readHeader(client)
            assertTrue("the origin's answer came back: $response", response.startsWith("HTTP/1.1 200"))
            assertEquals("ok", readBody(client, 2).decodeToString())
        }
        assertEquals("GET /some/path?q=1 HTTP/1.1", seenRequestLine.get())
        origin.close()
        threads.shutdownNow()
    }

    private fun readHeader(socket: Socket): String {
        val input = socket.getInputStream()
        val text = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte < 0) {
                break
            }
            text.append(byte.toChar())
            if (text.endsWith("\r\n\r\n")) {
                break
            }
        }
        return text.toString()
    }

    private fun readFully(socket: Socket, into: ByteArray) {
        var offset = 0
        val input = socket.getInputStream()
        while (offset < into.size) {
            val read = input.read(into, offset, into.size - offset)
            if (read < 0) break
            offset += read
        }
    }

    private fun readBody(socket: Socket, length: Int): ByteArray {
        val body = ByteArray(length)
        readFully(socket, body)
        return body
    }
}
