package io.github.baba983.nativedo.core.web

/** The inputs required before proactive Cloudflare renewal may create a WebView. */
internal data class ClearanceRenewalState(
    val nowMillis: Long,
    val foreground: Boolean,
    val authenticated: Boolean,
    val hasClearance: Boolean,
    val sitekey: String?,
    val webViewRunning: Boolean,
    val lastAttemptMillis: Long,
    val lastSuccessMillis: Long,
    val failureStreak: Int,
)

internal enum class ClearanceRenewalDecision { START, WAIT }

/**
 * Pure lifecycle/retry rules for proactive `cf_clearance` renewal.
 *
 * <p>The WebView remains an Android implementation detail. These decisions are kept separate so the
 * no-session, no-cookie, background, concurrency and backoff contracts can be tested without a real
 * Cloudflare challenge.</p>
 */
internal object ClearanceRenewalPolicy {
    const val POLL_INTERVAL_MILLIS = 2 * 60_000L
    const val STALE_AFTER_MILLIS = 8 * 60_000L
    const val INITIAL_TIMEOUT_MILLIS = 45_000L
    const val SUCCESS_QUIET_MILLIS = 60_000L
    const val MAX_STALE_RELOADS = 2

    private val sitekeyPattern = Regex(
        """data-sitekey\s*=\s*["']([0-9A-Za-z_-]+)["']""",
        RegexOption.IGNORE_CASE,
    )

    fun decision(state: ClearanceRenewalState): ClearanceRenewalDecision = when {
        !state.foreground -> ClearanceRenewalDecision.WAIT
        !state.authenticated -> ClearanceRenewalDecision.WAIT
        !state.hasClearance -> ClearanceRenewalDecision.WAIT
        state.sitekey.isNullOrBlank() -> ClearanceRenewalDecision.WAIT
        state.webViewRunning -> ClearanceRenewalDecision.WAIT
        state.lastSuccessMillis != 0L &&
            state.nowMillis - state.lastSuccessMillis < SUCCESS_QUIET_MILLIS -> ClearanceRenewalDecision.WAIT
        state.lastAttemptMillis != 0L &&
            state.nowMillis - state.lastAttemptMillis < retryDelayMillis(state.failureStreak) ->
            ClearanceRenewalDecision.WAIT
        else -> ClearanceRenewalDecision.START
    }

    /** 15s, 30s, 60s, 2m, 4m, then 5m. A broken widget must not spin forever. */
    fun retryDelayMillis(failureStreak: Int): Long {
        if (failureStreak <= 0) return 0L
        val shift = (failureStreak - 1).coerceIn(0, 5)
        return (15_000L shl shift).coerceAtMost(300_000L)
    }

    fun isStale(nowMillis: Long, lastAdvanceMillis: Long): Boolean =
        lastAdvanceMillis == 0L || nowMillis - lastAdvanceMillis >= STALE_AFTER_MILLIS

    fun extractSitekey(html: String?): String? =
        html?.let(sitekeyPattern::find)?.groupValues?.get(1)?.takeIf(String::isNotBlank)
}
