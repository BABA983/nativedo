package io.github.baba983.nativedo.core.network

import io.github.baba983.nativedo.core.network.SessionResponseEvidence.Challenge
import io.github.baba983.nativedo.core.network.SessionResponseEvidence.Csrf
import io.github.baba983.nativedo.core.network.SessionResponseEvidence.Forbidden
import io.github.baba983.nativedo.core.network.SessionResponseEvidence.LoggedOut
import io.github.baba983.nativedo.core.network.SessionResponseEvidence.Other
import io.github.baba983.nativedo.core.network.SessionResponseEvidence.RateLimited
import okhttp3.Headers.Companion.headersOf
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a response says about the session. `LoggedOut` deletes the reader's cookies, so the failure
 * modes are: one of the site's logout signals missed, because each arrives alone on some route, and
 * anything else, a Cloudflare challenge above all, taken for a logout.
 */
internal class SessionResponseEvidenceTest {

    @Test
    fun eachLogoutSignalIsEnoughAlone() {
        assertEvidence(LoggedOut, 401, "")
        assertEvidence(LoggedOut, 200, "{}", "discourse-logged-out", "true")
        assertEvidence(LoggedOut, 200, "{}", "discourse-logged-out", "1")
        for (field in listOf("error_type", "error")) for (value in listOf("not_logged_in", "logged_out")) {
            assertEvidence(LoggedOut, 403, """{"$field":"$value"}""")
        }
    }

    @Test
    fun aChallengeIsNeverALogout() {
        assertEvidence(Challenge, 403, "", "cf-mitigated", "challenge")
        assertEvidence(Challenge, 401, "", "cf-mitigated", "challenge")
        assertEvidence(Challenge, 403, "", "cf-mitigated", "challenge", "discourse-logged-out", "true")
    }

    @Test
    fun otherFailuresKeepTheSession() {
        assertEvidence(Csrf, 403, """["BAD CSRF"]""")
        assertEvidence(Forbidden, 403, """{"error_type":"invalid_access"}""")
        // Every answer of the site passes through Cloudflare; the server name alone says nothing.
        assertEvidence(Forbidden, 403, "", "server", "cloudflare")
        assertEvidence(RateLimited, 429, "")
        assertEvidence(Other, 404, """{"error_type":"not_found"}""")
        assertEvidence(Other, 502, "<html>Bad gateway</html>")
        assertEvidence(Other, 200, "not json", "discourse-logged-out", "false")
    }

    private fun assertEvidence(expected: SessionResponseEvidence, status: Int, body: String, vararg headers: String) =
        assertEquals("$status $body ${headers.toList()}", expected,
            SessionResponseEvidence.classify(status, headersOf(*headers), body))
}
