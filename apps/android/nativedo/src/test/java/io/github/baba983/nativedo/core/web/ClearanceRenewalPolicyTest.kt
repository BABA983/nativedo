package io.github.baba983.nativedo.core.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Race, retry and lifecycle rules the WebView stub cannot exercise end to end. */
internal class ClearanceRenewalPolicyTest {
    @Test
    fun renewalRequiresForegroundAuthenticatedSessionClearanceAndSitekey() {
        val eligible = state()

        assertTrue(ClearanceRenewalPolicy.decision(eligible) == ClearanceRenewalDecision.START)
        assertTrue(
            ClearanceRenewalPolicy.decision(eligible.copy(foreground = false)) == ClearanceRenewalDecision.WAIT,
        )
        assertTrue(
            ClearanceRenewalPolicy.decision(eligible.copy(authenticated = false)) == ClearanceRenewalDecision.WAIT,
        )
        assertTrue(
            ClearanceRenewalPolicy.decision(eligible.copy(hasClearance = false)) == ClearanceRenewalDecision.WAIT,
        )
        assertTrue(
            ClearanceRenewalPolicy.decision(eligible.copy(sitekey = null)) == ClearanceRenewalDecision.WAIT,
        )
        assertTrue(
            ClearanceRenewalPolicy.decision(eligible.copy(sitekey = " ")) == ClearanceRenewalDecision.WAIT,
        )
    }

    @Test
    fun renewalNeverStartsASecondWebViewOrImmediatelyRepeatsSuccess() {
        val eligible = state()

        assertTrue(
            ClearanceRenewalPolicy.decision(eligible.copy(webViewRunning = true)) == ClearanceRenewalDecision.WAIT,
        )
        assertTrue(
            ClearanceRenewalPolicy.decision(
                eligible.copy(lastSuccessMillis = eligible.nowMillis - 1_000L),
            ) == ClearanceRenewalDecision.WAIT,
        )
        assertTrue(
            ClearanceRenewalPolicy.decision(
                eligible.copy(
                    lastSuccessMillis = eligible.nowMillis - ClearanceRenewalPolicy.SUCCESS_QUIET_MILLIS,
                ),
            ) == ClearanceRenewalDecision.START,
        )
    }

    @Test
    fun failedRenewalBacksOffAndCapsInsteadOfSpinning() {
        assertEquals(15_000L, ClearanceRenewalPolicy.retryDelayMillis(1))
        assertEquals(30_000L, ClearanceRenewalPolicy.retryDelayMillis(2))
        assertEquals(60_000L, ClearanceRenewalPolicy.retryDelayMillis(3))
        assertEquals(300_000L, ClearanceRenewalPolicy.retryDelayMillis(20))

        val now = 1_000_000L
        val waiting = state(now = now).copy(
            lastAttemptMillis = now - 29_999L,
            failureStreak = 2,
        )
        assertTrue(ClearanceRenewalPolicy.decision(waiting) == ClearanceRenewalDecision.WAIT)
        assertTrue(
            ClearanceRenewalPolicy.decision(
                waiting.copy(lastAttemptMillis = now - 30_001L),
            ) == ClearanceRenewalDecision.START,
        )
    }

    @Test
    fun staleReloadRequiresAFullWindowAndSitekeyParsingRejectsUnrelatedMarkup() {
        val now = 1_000_000L
        assertFalse(ClearanceRenewalPolicy.isStale(now, now - ClearanceRenewalPolicy.STALE_AFTER_MILLIS + 1))
        assertTrue(ClearanceRenewalPolicy.isStale(now, now - ClearanceRenewalPolicy.STALE_AFTER_MILLIS))

        assertEquals(
            "0x4AAAAAAA",
            ClearanceRenewalPolicy.extractSitekey(
                """<div class="cf-turnstile" data-sitekey="0x4AAAAAAA"></div>""",
            ),
        )
        assertNull(ClearanceRenewalPolicy.extractSitekey("""<div data-sitekey=""></div>"""))
        assertNull(ClearanceRenewalPolicy.extractSitekey("no challenge widget"))
    }

    private fun state(now: Long = 100_000L) = ClearanceRenewalState(
        nowMillis = now,
        foreground = true,
        authenticated = true,
        hasClearance = true,
        sitekey = "0x4AAAAAAA",
        webViewRunning = false,
        lastAttemptMillis = 0L,
        lastSuccessMillis = 0L,
        failureStreak = 0,
    )
}
