package io.github.baba983.nativedo.core.network

import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Node selection's safety rules. The failures pinned here:
 *  * an answer outside Cloudflare's published ranges (a poisoned resolver handing back some
 *    other network's addresses for a vendor domain) is discarded whole, never probed;
 *  * a custom entry outside those ranges is dropped the same way;
 *  * sampled candidates always land inside the ranges.
 */
internal class EdgeNodeSelectorTest {

    private class StaticDns(
        private val answers: Map<String, List<InetAddress>>,
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> = answers[hostname] ?: emptyList()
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
}
