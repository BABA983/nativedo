package io.github.baba983.nativedo.core.network

import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The DoH delegate's routing rules, with the transports faked because a live resolver is
 * neither reachable nor deterministic from the host harness. The failures pinned here are the
 * ones a render cannot show:
 *  * with DoH off, lookups never leave the system resolver (the shipped default);
 *  * with DoH on, the answer is the provider's and each provider delegate is built once;
 *  * a provider that cannot answer (blocked, down, malformed) falls back to the system
 *    resolver for that lookup instead of failing it;
 *  * switching provider reroutes the next lookup live, with no client rebuild.
 */
@RunWith(RobolectricTestRunner::class)
internal class DoHDnsTest {

    private val context = RuntimeEnvironment.getApplication()

    private class RecordingDns(
        private val result: List<InetAddress>,
        private val failure: Exception? = null,
        private val delayMs: Long = 0,
    ) : Dns {
        val lookups = mutableListOf<String>()

        override fun lookup(hostname: String): List<InetAddress> {
            lookups += hostname
            if (delayMs > 0) {
                Thread.sleep(delayMs)
            }
            failure?.let { throw it }
            return result
        }
    }

    private val systemResult = listOf(InetAddress.getByName("198.18.0.41"))
    private val dohResult = listOf(InetAddress.getByName("104.18.10.118"))
    private val system = RecordingDns(systemResult)
    private val doh = RecordingDns(dohResult)
    private val brokenDoh = RecordingDns(dohResult, UnknownHostException("resolver blocked"))
    private val builtFor = mutableListOf<String>()
    private var dohDelegate: Dns = doh

    private val dns = DoHDns(
        context = context,
        systemDns = system,
        dohFactory = { _, provider ->
            builtFor += provider.id
            dohDelegate
        },
    )

    @Before
    fun setUp() {
        DohSettings.setEnabled(context, false)
        DohSettings.setProvider(context, DohSettings.PROVIDERS.first())
    }

    @After
    fun tearDown() {
        DohSettings.setEnabled(context, false)
        DohSettings.setProvider(context, DohSettings.PROVIDERS.first())
    }

    @Test
    fun whileDisabledEveryLookupStaysOnTheSystemResolver() {
        assertEquals(systemResult, dns.lookup("linux.do"))
        assertEquals(listOf("linux.do"), system.lookups)
        assertTrue("no DoH delegate was even built", builtFor.isEmpty())
        assertTrue("no DoH lookup happened", doh.lookups.isEmpty())
    }

    @Test
    fun whileEnabledTheProviderAnswersAndIsBuiltOnce() {
        DohSettings.setEnabled(context, true)

        assertEquals(dohResult, dns.lookup("linux.do"))
        assertEquals(dohResult, dns.lookup("cdn.ldstatic.com"))

        assertEquals(listOf("cloudflare-ech.com", "cloudflare-ech.com"), doh.lookups)
        assertTrue("the system resolver was not consulted", system.lookups.isEmpty())
        assertEquals("one delegate for the chosen provider", listOf("dnspod"), builtFor)
    }

    @Test
    fun aProviderThatCannotAnswerFallsBackToTheSystemResolver() {
        DohSettings.setEnabled(context, true)
        dohDelegate = brokenDoh

        assertEquals(systemResult, dns.lookup("linux.do"))
        assertEquals(listOf("cloudflare-ech.com"), brokenDoh.lookups)
        assertEquals(listOf("linux.do"), system.lookups)
    }

    @Test
    fun onlySiteAndAssetDomainsUseTheSharedEntrance() {
        DohSettings.setEnabled(context, true)
        val others = listOf("notlinux.do", "linux.do.example.com", "otherldstatic.com")
        dohDelegate = RecordingDns(listOf(InetAddress.getByName("203.0.113.1")))
        others.forEach { assertEquals("203.0.113.1", dns.lookup(it).single().hostAddress) }
        assertTrue(system.lookups.isEmpty())
        assertEquals(others, (dohDelegate as RecordingDns).lookups)
        DohSettings.setProvider(context, DohSettings.PROVIDERS.last())
        dohDelegate = doh
        dns.lookup("Connect.LINUX.DO.")
        dns.lookup("ldstatic.com")
        assertEquals(listOf("cloudflare-ech.com", "cloudflare-ech.com"), doh.lookups)
    }

    @Test
    fun mixedAnswersNeverSupplyOffNetworkBackupAddresses() {
        DohSettings.setEnabled(context, true)
        val wrong = InetAddress.getByName("31.13.85.2")
        dohDelegate = RecordingDns(listOf(wrong) + dohResult + systemResult)
        assertEquals(dohResult, dns.lookup("linux.do"))
        assertTrue(system.lookups.isEmpty())
        DohSettings.setProvider(context, DohSettings.PROVIDERS.last())
        dohDelegate = RecordingDns(listOf(wrong))
        assertEquals(systemResult, dns.lookup("linux.do"))
        assertTrue(dns.lastLookup.contains("回落"))
        assertTrue(dns.lastLookup.contains("Fake-IP"))
    }

    @Test
    fun systemFallbackRejectsUnrelatedAddressesButKeepsProxyPools() {
        DohSettings.setEnabled(context, true)
        val wrong = listOf("198.20.0.1", "2001:2:1::1", "199.59.149.136", "2a03:2880::1")
            .map(InetAddress::getByName)
        val proxy = listOf("198.19.255.255", "2001:2::1").map(InetAddress::getByName)
        fun resolver(answers: List<InetAddress>) = DoHDns(context, RecordingDns(answers), { _, _ -> brokenDoh })
        assertEquals(proxy, resolver(wrong + proxy).lookup("linux.do"))
        assertEquals(dohResult, resolver(wrong + dohResult).lookup("linux.do"))
        val blocked = resolver(wrong)
        assertTrue(runCatching { blocked.lookup("linux.do") }.exceptionOrNull() is UnknownHostException)
        assertTrue(blocked.lastLookup.contains("无可用地址"))
        DohSettings.setEnabled(context, false)
        assertEquals(wrong, blocked.lookup("linux.do"))
    }

    @Test
    fun aSlowProviderTimesOutIntoTheSystemResolver() {
        DohSettings.setEnabled(context, true)
        dohDelegate = RecordingDns(dohResult, delayMs = 10_000)
        val slowDns = DoHDns(
            context = context,
            systemDns = system,
            dohFactory = { _, _ -> dohDelegate },
        )

        val started = System.nanoTime()
        assertEquals(systemResult, slowDns.lookup("linux.do"))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(
            "the lookup gave up near its deadline instead of riding the provider's timeout: ${elapsedMs}ms",
            elapsedMs < 6_000,
        )
        assertEquals(listOf("linux.do"), system.lookups)
    }

    @Test
    fun aPinnedWinnerAnswersCoveredHostsWithoutAnyResolver() {
        DohSettings.setEnabled(context, true)
        DohSettings.setEdgeEnabled(context, true)
        val pinned = InetAddress.getByName("127.0.0.2")
        val backup = InetAddress.getByName("127.0.0.1")
        val pinningDns = DoHDns(
            context = context,
            systemDns = system,
            dohFactory = { _, _ -> dohDelegate },
            pinnedIps = { host -> if (host == "linux.do") listOf(pinned, backup) else emptyList() },
        )

        assertEquals(listOf(pinned, backup), pinningDns.lookup("linux.do"))
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.start(backup, 0)
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("backup"))
            val client = okhttp3.OkHttpClient.Builder().dns(pinningDns).proxy(java.net.Proxy.NO_PROXY).build()
            val request = okhttp3.Request.Builder().url("http://linux.do:${server.port}/").build()
            client.newCall(request).execute().use { assertEquals("backup", it.body!!.string()) }
            assertEquals(1, server.requestCount)
        }
        assertTrue("the provider was not consulted for the pinned host", doh.lookups.isEmpty())
        assertTrue(system.lookups.isEmpty())

        // A host with no pin still takes the provider path.
        assertEquals(dohResult, pinningDns.lookup("cdn.ldstatic.com"))
        assertEquals(listOf("cloudflare-ech.com"), doh.lookups)
        DohSettings.setEdgeEnabled(context, false)
        assertEquals(dohResult, pinningDns.lookup("linux.do"))
    }

    @Test
    fun familyPreferenceKeepsTheOtherFamilyAsBackupAndEmptyAnswersFallBack() {
        val v6 = InetAddress.getByName("2606:4700::9")
        DohSettings.setEnabled(context, true)
        DohSettings.setFamily(context, DohSettings.FAMILY_V6)
        dohDelegate = RecordingDns(dohResult + v6)
        assertEquals(listOf(v6) + dohResult, dns.lookup("linux.do"))
        DohSettings.setProvider(context, DohSettings.PROVIDERS.last())
        dohDelegate = RecordingDns(emptyList())
        assertEquals(systemResult, dns.lookup("linux.do"))
        assertTrue(dns.lastLookup.contains("回落"))
    }

    @Test
    fun switchingProviderReroutesTheNextLookup() {
        DohSettings.setEnabled(context, true)
        dns.lookup("linux.do")

        DohSettings.setProvider(context, DohSettings.PROVIDERS.first { it.id == "cloudflare" })
        dns.lookup("linux.do")

        assertEquals(listOf("dnspod", "cloudflare"), builtFor)
    }
}
