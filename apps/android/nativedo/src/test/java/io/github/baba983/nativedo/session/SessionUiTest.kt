package io.github.baba983.nativedo.session

import io.github.baba983.nativedo.core.network.DiscourseRefusalException
import io.github.baba983.nativedo.core.network.SessionRecoveryRequiredException
import io.github.baba983.nativedo.core.network.WebLoginRequiredException
import io.github.baba983.nativedo.core.session.AppSessionState
import io.github.baba983.nativedo.core.session.SessionExpiredReason
import io.github.baba983.nativedo.core.session.SessionFreshness
import io.github.baba983.nativedo.core.session.SessionLoggedOutException
import io.github.baba983.nativedo.core.session.SessionSnapshot
import io.github.baba983.nativedo.sessionui.SessionUi
import io.github.baba983.nativedo.sessionui.SessionUiAction
import io.github.baba983.nativedo.sessionui.SessionUiState
import org.junit.Assert.*
import org.junit.Test

class SessionUiTest {
    @Test
    fun aRefusalAnOutageAndAChallengeAreNotLogouts() {
        val forbidden = DiscourseRefusalException(403, "forbidden")
        for ((error, state, action) in listOf(
            Triple(forbidden, SessionUiState.Forbidden, SessionUiAction.Retry),
            Triple(java.io.IOException(), SessionUiState.Retry, SessionUiAction.Retry),
            Triple(DiscourseRefusalException(429, "slow"), SessionUiState.Retry, SessionUiAction.Retry),
            Triple(SessionRecoveryRequiredException(challenge = true), SessionUiState.Challenge, SessionUiAction.OpenVerification),
            Triple(WebLoginRequiredException(forbidden), SessionUiState.WebLogin, SessionUiAction.OpenLogin),
            Triple(SessionLoggedOutException(), SessionUiState.Expired, SessionUiAction.OpenLogin),
        )) {
            assertEquals(state, SessionUi.stateForLoadFailure(error))
            assertEquals(action, SessionUi.action(state))
        }
    }

    @Test
    fun privateRowsFollowTheReaderAcrossVerificationButNotExpiryOrAccountChange() {
        val snapshot = SessionSnapshot("baba", "Baba", "", 1L)
        val cached = AppSessionState.Authenticated(snapshot, SessionFreshness.Cached)
        val verified = cached.copy(freshness = SessionFreshness.Verified)
        assertNull(SessionUi.stateFor(verified))
        assertEquals(SessionUi.identity(cached), SessionUi.identity(verified))
        assertNotEquals(SessionUi.identity(cached), SessionUi.identity(verified.copy(snapshot = snapshot.copy(username = "carol"))))
        assertFalse(SessionUi.hasAction(SessionUi.stateFor(AppSessionState.Restoring(snapshot))!!))
        for ((reason, expected) in mapOf(
            SessionExpiredReason.ChallengeRequired to SessionUiState.Challenge,
            SessionExpiredReason.RecoveryFailed to SessionUiState.Retry,
            SessionExpiredReason.CookieMissing to SessionUiState.Expired,
            SessionExpiredReason.ServerLoggedOut to SessionUiState.Expired,
        )) {
            val expired = AppSessionState.Expired(reason, snapshot)
            assertNotEquals(SessionUi.identity(cached), SessionUi.identity(expired))
            assertEquals(expected, SessionUi.stateFor(expired))
            assertTrue(SessionUi.hasAction(expected))
        }
    }
}
