package io.github.baba983.nativedo.auth

import org.junit.Assert.*
import org.junit.Test

class LoginNavigationPolicyTest {
    @Test
    fun onlySuccessfulSameOriginPagesCanFinishOneLogin() {
        val origin = "https://linux.do/"
        fun eligible(url: String) = shouldAttemptLoginSessionRestore(url, origin, false, false)
        assertTrue(eligible("https://linux.do:443/t/9"))
        for (url in listOf("https://linux.do:444/", "http://linux.do/", "https://linux.do.example.org/",
            "https://linux.do@example.org/", "https://linux.do/login", "https://linux.do/login/oauth")) {
            assertFalse(url, eligible(url))
        }
        assertFalse(shouldAttemptLoginSessionRestore(origin, origin, true, false))
        assertFalse(shouldAttemptLoginSessionRestore(origin, origin, false, true))
        assertFalse(loginWebCanCompleteNavigation(7, 7))
        assertTrue(loginWebCanCompleteNavigation(8, 7))
        assertTrue(loginWebIsChallengeResponse(mapOf("Cf-Mitigated" to "Challenge")))
        assertFalse(loginWebIsChallengeResponse(mapOf("Content-Type" to "text/html")))
        assertFalse(loginWebShouldShowMainFrameError(false, 503))
        assertTrue(loginWebShouldShowMainFrameError(true, 503))
    }

    @Test
    fun backPrefersLoginCompletionToRewindingOAuthHistory() {
        assertEquals(LoginWebBackAction.CONSUME_RESTORE, loginWebBackAction(true, true, true))
        assertEquals(LoginWebBackAction.COMPLETE_SESSION, loginWebBackAction(false, true, true))
        assertEquals(LoginWebBackAction.GO_WEB_HISTORY, loginWebBackAction(false, true, false))
        assertEquals(LoginWebBackAction.POP_FRAGMENT, loginWebBackAction(false, false, false))
    }
}
