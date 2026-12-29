package io.github.baba983.nativedo.core.session

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// A current rejection clears the WebView jar; disabling key mode reads it.
@RunWith(RobolectricTestRunner::class)
internal class SessionCoordinatorKeyCookieTest : KeySessionFixture() {
    @Test
    fun aDeadKeyRestoresAsExpiredNotAuthenticated() = runBlocking {
        store.save(cached)
        val coordinator = coordinator(keyMode = true, probe = { null })

        coordinator.start()

        assertEquals(AppSessionState.Expired(SessionExpiredReason.ServerLoggedOut, cached), coordinator.sessionState.value)
        assertEquals(null, store.snapshot())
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
