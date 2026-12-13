package io.github.baba983.nativedo.core.session

import io.github.baba983.nativedo.core.network.ParsedBootstrap
import io.github.baba983.nativedo.core.storage.SessionStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Key-mode restore: with a device key live, startup verifies the key instead of the cookie
 * jar (which is empty on a fresh install that never did a WebView login). The failures
 * pinned here: a valid key not becoming an authenticated session, and a dead key being
 * reported as anything but expired. The cookie bootstrap client must never be consulted.
 */
@RunWith(RobolectricTestRunner::class)
internal class SessionCoordinatorKeyTest {

    private val cookieBootstrap = object : SessionBootstrapClient {
        override suspend fun fetchBootstrap(): ParsedBootstrap =
            throw AssertionError("cookie bootstrap must not run in key mode")

        override suspend fun fetchCurrentUser(): SessionUserSummary? =
            throw AssertionError("cookie verify must not run in key mode")

        override suspend fun fetchCurrentUsername(): String? =
            throw AssertionError("cookie verify must not run in key mode")
    }

    private fun coordinator(
        keyMode: Boolean,
        probe: suspend () -> KeyIdentity?,
    ): SessionCoordinator = SessionCoordinator(
        sessionStore = SessionStore(),
        cookieJar = SharedCookieJar("https://linux.do/"),
        apiClient = cookieBootstrap,
        keyModeActive = { keyMode },
        keyIdentityProbe = probe,
    )

    @Test
    fun aValidKeyRestoresAnAuthenticatedSessionWithNoCookies() = runBlocking {
        val coordinator = coordinator(
            keyMode = true,
            probe = { KeyIdentity("baba", "Baba", "/user_avatar/baba/{size}.png") },
        )

        coordinator.start()

        val state = coordinator.sessionState.value
        assertTrue("expected Authenticated, was $state", state is AppSessionState.Authenticated)
        assertEquals("baba", (state as AppSessionState.Authenticated).username)
        assertEquals("Baba", (state as AppSessionState.Authenticated).snapshot.displayName)
        assertEquals(
            "/user_avatar/baba/{size}.png",
            (state as AppSessionState.Authenticated).snapshot.avatarTemplate,
        )
    }

    @Test
    fun aDeadKeyRestoresAsExpiredNotAuthenticated() = runBlocking {
        val coordinator = coordinator(keyMode = true, probe = { null })

        coordinator.start()

        val state = coordinator.sessionState.value
        assertTrue("expected Expired, was $state", state is AppSessionState.Expired)
    }

    @Test
    fun withKeyModeOffTheProbeNeverRuns() = runBlocking {
        var probed = false
        val coordinator = coordinator(
            keyMode = false,
            probe = {
                probed = true
                KeyIdentity("baba")
            },
        )

        coordinator.start()

        assertTrue("the key probe stayed out of the cookie path", !probed)
        assertEquals(AppSessionState.Anonymous, coordinator.sessionState.value)
    }
}
