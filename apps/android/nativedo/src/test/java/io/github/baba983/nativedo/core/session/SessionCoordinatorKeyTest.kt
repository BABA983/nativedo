package io.github.baba983.nativedo.core.session

import io.github.baba983.nativedo.core.network.ParsedBootstrap
import io.github.baba983.nativedo.core.network.SessionRecoveryRequiredException
import io.github.baba983.nativedo.core.storage.SessionStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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

    private val store = SessionStore()
    private val cached = SessionSnapshot("old", "Old", "", 1L)

    private fun coordinator(
        keyMode: Boolean,
        probe: suspend () -> KeyIdentity?,
    ): SessionCoordinator = SessionCoordinator(
        sessionStore = store,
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
        store.save(cached)
        val coordinator = coordinator(keyMode = true, probe = { null })

        coordinator.start()

        assertEquals(AppSessionState.Expired(SessionExpiredReason.ServerLoggedOut, cached), coordinator.sessionState.value)
        assertEquals(null, store.snapshot())
    }

    @Test
    fun timeoutKeepsTheCachedReaderAndRetriesNextStart() = runTest {
        store.save(cached)
        var retry = false
        val coordinator = coordinator(true) { if (retry) KeyIdentity("new") else awaitCancellation() }
        coordinator.start()
        assertEquals(AppSessionState.Authenticated(cached, SessionFreshness.Cached), coordinator.sessionState.value)
        assertEquals(cached, store.snapshot())
        retry = true
        coordinator.start()
        assertEquals("new", store.snapshot()?.username)
    }

    @Test
    fun challengeOffersRecoveryEvenWithACachedReader() = runBlocking {
        store.save(cached)
        val coordinator = coordinator(true) { throw SessionRecoveryRequiredException(challenge = true) }
        coordinator.start()
        assertEquals(AppSessionState.Expired(SessionExpiredReason.ChallengeRequired, cached), coordinator.sessionState.value)
        assertEquals(cached, store.snapshot())
    }

    @Test
    fun lateRejectionCannotExpireANewerLogin() = runBlocking {
        val answer = CompletableDeferred<KeyIdentity?>()
        val coordinator = coordinator(true) { answer.await() }
        val startup = launch(start = CoroutineStart.UNDISPATCHED) { coordinator.start() }
        coordinator.completeLoginFromDeviceKey("new")
        answer.complete(null)
        startup.join()
        assertEquals("new", (coordinator.sessionState.value as AppSessionState.Authenticated).username)
        assertEquals("new", store.snapshot()?.username)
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
