package io.github.baba983.nativedo.core.network

import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
internal class EdgeNodeSelectorAndroidTest {
    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() {
        servers.forEach { it.shutdown() }
    }

    @Test
    fun customDomainsUseOnlySelectedProviderAndIpv6LiteralsNeverReachDns() {
        val context = RuntimeEnvironment.getApplication()
        val selected = DohSettings.PROVIDERS.last()
        DohSettings.setProvider(context, selected)
        val providers = ConcurrentLinkedQueue<DohProvider>()
        val queries = ConcurrentLinkedQueue<String>()
        val answer = InetAddress.getByName("104.21.0.9")
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                queries.add(hostname)
                return when (hostname) {
                    "edge.invalid" -> listOf(answer)
                    "mixed.invalid" -> listOf(InetAddress.getByName("104.21.0.6"), InetAddress.getByName("8.8.8.8"))
                    else -> emptyList()
                }
            }
        }
        val selector = EdgeNodeSelector(context, publicDohFactory = { providers.add(it); dns })
        val (custom, _) = selector.gatherCandidates(
            listOf("edge.invalid:443", "mixed.invalid", "2606:4700::1", "[2606:4700::2]:443", "104.21.0.7:443"),
        )
        assertEquals(listOf(selected), providers.toList())
        assertTrue(queries.containsAll(listOf("edge.invalid", "mixed.invalid", "cloudflare-ech.com")))
        assertTrue("linux.do" !in queries)
        assertTrue(queries.none { ':' in it || it == "104.21.0.7" })
        assertEquals(
            setOf(answer, InetAddress.getByName("2606:4700::1"), InetAddress.getByName("2606:4700::2"),
                InetAddress.getByName("104.21.0.7")),
            custom.toSet(),
        )
    }

    @Test
    fun disabledSelectionCannotUseOrReverifyAPersistedWinner() {
        val context = RuntimeEnvironment.getApplication()
        DohSettings.setEnabled(context, true)
        DohSettings.setEdgeEnabled(context, false)
        val prefs = context.getSharedPreferences("nativedo_edge", 0)
        prefs.edit().putString("winner", """{"ip":"104.21.0.9"}""").apply()
        val selector = EdgeNodeSelector(context)
        assertNull(selector.winnerIp())
        selector.verifyPersistedAsync()
        selector.ensureSelectionAsync()
        assertTrue(!selector.reraceNow())
        selector.reset()
        assertTrue(!selector.isRacing())
        assertTrue(!prefs.contains("winner"))
    }

    @Test
    fun probePassesOnlyATraceAnswerForLinuxDo() {
        val certificate = HeldCertificate.Builder()
            .addSubjectAlternativeName("linux.do")
            .build()
        val serverCertificates = HandshakeCertificates.Builder()
            .heldCertificate(certificate)
            .build()
        val passing = MockWebServer().also { server ->
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("fl=1\nh=linux.do\nip=127.0.0.1\n")
            }
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.start()
            servers += server
        }
        val wrongZone = MockWebServer().also { server ->
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("fl=1\nh=example.com\n")
            }
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.start()
            servers += server
        }
        val trusting = HandshakeCertificates.Builder()
            .addTrustedCertificate(certificate.certificate)
            .build()
        val selector = EdgeNodeSelector(
            context = null,
            probeSocketFactory = trusting.sslSocketFactory(),
        )

        assertNotNull(
            "a 200 declaring h=linux.do passes",
            selector.probe(InetAddress.getByName("127.0.0.1"), passing.port),
        )
        assertNull(
            "a 200 for another zone does not pass",
            selector.probe(InetAddress.getByName("127.0.0.1"), wrongZone.port),
        )
    }
}
