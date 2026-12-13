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

    private val systemResult = listOf(InetAddress.getByName("198.51.100.1"))
    private val dohResult = listOf(InetAddress.getByName("203.0.113.1"))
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

        assertEquals(listOf("linux.do", "cdn.ldstatic.com"), doh.lookups)
        assertTrue("the system resolver was not consulted", system.lookups.isEmpty())
        assertEquals("one delegate for the chosen provider", listOf("dnspod"), builtFor)
    }

    @Test
    fun aProviderThatCannotAnswerFallsBackToTheSystemResolver() {
        DohSettings.setEnabled(context, true)
        dohDelegate = brokenDoh

        assertEquals(systemResult, dns.lookup("linux.do"))
        assertEquals(listOf("linux.do"), brokenDoh.lookups)
        assertEquals(listOf("linux.do"), system.lookups)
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
        val pinned = InetAddress.getByName("203.0.113.9")
        val pinningDns = DoHDns(
            context = context,
            systemDns = system,
            dohFactory = { _, _ -> dohDelegate },
            pinnedIp = { host -> if (host == "linux.do") pinned else null },
        )

        assertEquals(listOf(pinned) + systemResult, pinningDns.lookup("linux.do"))
        assertTrue("the provider was not consulted for the pinned host", doh.lookups.isEmpty())
        assertEquals(
            "system answers ride behind the winner as connection-level fallback",
            listOf("linux.do"),
            system.lookups,
        )

        // A host with no pin still takes the provider path.
        assertEquals(dohResult, pinningDns.lookup("cdn.ldstatic.com"))
        assertEquals(listOf("cdn.ldstatic.com"), doh.lookups)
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
