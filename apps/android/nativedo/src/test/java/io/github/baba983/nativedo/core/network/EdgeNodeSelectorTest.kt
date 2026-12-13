package io.github.baba983.nativedo.core.network

import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

/**
 * Node selection's safety rules. The failures pinned here:
 *  * an answer outside Cloudflare's published ranges (a poisoned resolver handing back some
 *    other network's addresses for a vendor domain) is discarded whole, never probed;
 *  * a custom entry outside those ranges is dropped the same way;
 *  * sampled candidates always land inside the ranges;
 *  * a probe passes only a 200 whose trace body declares `h=linux.do` — a reachable CDN
 *    address that answers for another zone must not win.
 */
@RunWith(RobolectricTestRunner::class)
internal class EdgeNodeSelectorTest {

    private class StaticDns(
        private val answers: Map<String, List<InetAddress>>,
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> = answers[hostname] ?: emptyList()
    }

    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() {
        servers.forEach { it.shutdown() }
    }

    private fun selector(publicDns: Dns): EdgeNodeSelector = EdgeNodeSelector(
        context = null,
        publicDohFactory = { publicDns },
    )

    @Test
    fun rangesRecogniseCloudflareAndOnlyCloudflare() {
        assertTrue(CfRanges.isCloudflare(InetAddress.getByName("104.21.5.5")))
        assertTrue(CfRanges.isCloudflare(InetAddress.getByName("172.67.1.1")))
        assertTrue(CfRanges.isCloudflare(InetAddress.getByName("2606:4700:4700::1111")))
        assertTrue(!CfRanges.isCloudflare(InetAddress.getByName("8.8.8.8")))
        assertTrue(!CfRanges.isCloudflare(InetAddress.getByName("203.0.113.9")))
        assertTrue(
            "a mixed answer is poisoned as a whole",
            !CfRanges.allCloudflare(
                listOf(InetAddress.getByName("104.21.5.5"), InetAddress.getByName("8.8.8.8")),
            ),
        )
    }

    @Test
    fun sampledCandidatesStayInsideCloudflareRanges() {
        val v4 = CfRanges.sampleV4(24)
        assertEquals(24, v4.size)
        assertTrue(v4.all { CfRanges.isCloudflare(it) && it !is Inet6Address })
        assertEquals("one host per /24", v4.map { it.hostAddress!!.substringBeforeLast('.') }.distinct().size, v4.size)

        val v6 = CfRanges.sampleV6(16)
        assertEquals(16, v6.size)
        assertTrue(v6.all { it is Inet6Address && CfRanges.isCloudflare(it) })
    }

    @Test
    fun gatheringDropsPoisonedAnswersAndOutOfRangeCustoms() {
        val poisoned = InetAddress.getByName("8.8.8.8")
        val genuine = InetAddress.getByName("104.21.0.1")
        val dns = StaticDns(
            mapOf(
                "openai.com" to listOf(poisoned),
                "www.shopify.com" to listOf(genuine),
            ),
        )
        val customInRange = InetAddress.getByName("172.67.0.9")

        val (customs, pool) = selector(dns).gatherCandidates(listOf("8.8.4.4", customInRange.hostAddress))

        assertEquals(listOf(customInRange), customs)
        assertTrue("the poisoned answer never became a candidate", poisoned !in pool)
        assertTrue("the genuine vendor answer is in the pool", genuine in pool)
        assertTrue("every candidate is inside Cloudflare's ranges", pool.all { CfRanges.isCloudflare(it) })
        assertTrue("the pool is capped", pool.size <= 32)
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
    fun stalledFirstLookupDoesNotHideCompletedAnswersAtDeadline() {
        val blocked = CountDownLatch(1)
        val answer = InetAddress.getByName("104.21.0.8")
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (hostname == "slow.invalid") blocked.await(10, TimeUnit.SECONDS)
                return if (hostname == "fast.invalid") listOf(answer) else emptyList()
            }
        }
        try {
            val (custom, _) = selector(dns).gatherCandidates(listOf("slow.invalid", "fast.invalid"))
            assertEquals(listOf(answer), custom)
        } finally {
            blocked.countDown()
        }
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
