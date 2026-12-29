package io.github.baba983.nativedo.core.session

import androidx.test.platform.app.InstrumentationRegistry
import android.content.Context
import android.webkit.CookieManager
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.network.SessionRecoveryRequiredException
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The one shared jar, pinned by the failure modes the two-jar design produced.
 *
 * <p>Every test here drives the real `DiscourseApiClient` over a mock site against the real
 * CookieManager, because the defects live in the interactions between them: a token written by
 * the browser must be the token the next native request sends, a rotation made while a request
 * is in flight must not be overwritten by that request's stale response, and a logout answer must
 * clear exactly the site's own cookies.</p>
 */
internal class SharedCookieJarTest {

    @get:org.junit.Rule val session = FreshSession()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
    }

    @After
    fun tearDown() {
        site.stop()
    }

    /**
     * The device state this design must recover: the owner logged in through the in-app browser
     * (fresh `_t` in the shared jar), the app's native identity store is empty. A cold start must
     * verify that token and come up signed in, not logged out.
     */
    @Test
    fun aColdStartRecoversTheSessionTheBrowserLeftInTheSharedJar() {
        val container = container()
        jarCookie("_t=browser-token; Path=/; HttpOnly")
        assertNull("the native identity store starts empty", container.sessionStore.snapshot())
        site.serveJson("session/current.json", currentUser("baba", "Baba"))

        runBlocking { container.sessionCoordinator.start() }

        val state = container.sessionCoordinator.sessionState.value
        assertTrue("a browser-owned session is the app's session: $state", state is AppSessionState.Authenticated)
        assertEquals("baba", (state as AppSessionState.Authenticated).snapshot.username)
        assertEquals(SessionFreshness.Verified, state.freshness)
        assertEquals("the verified identity is persisted", "baba", container.sessionStore.snapshot()?.username)
        assertTrue(
            "the first native call carried the browser's own token",
            site.lastRequestCookieHeader?.contains("_t=browser-token") == true,
        )
    }

    /**
     * A rotation another participant performs while a native request is in flight: the response
     * was produced from the older token, so its `Set-Cookie` is not the newest rotation and must
     * not replace the one the jar already holds. The request's payload is still good.
     */
    @Test
    fun aStaleInFlightResponseDoesNotOverwriteTheRotationAnotherParticipantWrote() {
        val container = container()
        jarCookie("_t=first; Path=/; HttpOnly")
        jarCookie("_forum_session=live; Path=/; HttpOnly")
        site.serveJson("session/current.json", currentUser("baba", "Baba"))
        runBlocking { container.sessionCoordinator.start() }
        site.serveResponse("session/current.json") {
            // The browser (or a parallel response) rotated `_t` after this request went out.
            CookieManager.getInstance().setCookie(site.baseUrl, "_t=second; Path=/; HttpOnly")
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setHeader("Set-Cookie", "_t=older-rotation; Path=/; HttpOnly")
                .addHeader("Set-Cookie", "_forum_session=older; Path=/; HttpOnly")
                .setBody(currentUser("baba", "Baba"))
        }

        val user = runBlocking { container.discourseApiClient.fetchCurrentUser() }

        assertNotNull("the read itself still answers", user)
        assertEquals("baba", user!!.username)
        assertEquals(
            "the newer rotation survives the stale response",
            "second",
            container.cookieJar.authToken(),
        )
        assertEquals(
            "the forum session is fenced with the token it belongs to",
            "live",
            container.cookieJar.currentCookieValue("_forum_session"),
        )
    }

    /**
     * The same in-flight rotation, but the stale token now draws logout evidence. That answer
     * belongs to a token the jar no longer holds, so it must fail this one request (retryable
     * IOException) instead of ending a live session - the exact shape of the earlier
     * `expired_ServerLoggedOut`.
     */
    @Test
    fun aStaleLogoutAnswerFailsTheRequestInsteadOfEndingTheSession() {
        val container = container()
        jarCookie("_t=first; Path=/; HttpOnly")
        site.serveJson("session/current.json", currentUser("baba", "Baba"))
        runBlocking { container.sessionCoordinator.start() }
        site.serveResponse("latest.json") {
            CookieManager.getInstance().setCookie(site.baseUrl, "_t=second; Path=/; HttpOnly")
            MockResponse()
                .setResponseCode(403)
                .setHeader("discourse-logged-out", "true")
                .setHeader("Set-Cookie", "_t=; Path=/; Max-Age=0")
                .setBody("{\"error_type\":\"not_logged_in\"}")
        }

        val failure = runCatching { runBlocking { container.discourseApiClient.fetchLatestPage(0) } }
            .exceptionOrNull()

        assertTrue("a fenced logout answer is a retryable failure: $failure", failure is IOException)
        assertTrue(
            "the session is alive",
            container.sessionCoordinator.sessionState.value is AppSessionState.Authenticated,
        )
        assertEquals(
            "the stale deletion was dropped too",
            "second",
            container.cookieJar.authToken(),
        )
    }

    /**
     * A real logout: the token the jar itself holds was rejected, so the server's answer is the
     * last word. The site's cookies go, the stored identity goes, and another site's cookies the
     * in-app browser accumulated stay untouched.
     */
    @Test
    fun aRealLogoutClearsTheSitesCookiesAndLeavesOtherHostsAlone() {
        CookieManager.getInstance().setCookie("https://m.stripe.com/", "m=kept; Path=/")
        val container = container()
        jarCookie("_t=dead; Path=/; HttpOnly")
        container.sessionStore.save(SessionSnapshot("baba", "Baba", "", 1L))
        site.serveResponse("session/current.json") {
            MockResponse()
                .setResponseCode(403)
                .setHeader("discourse-logged-out", "true")
                .setBody("{\"error_type\":\"not_logged_in\"}")
        }

        runBlocking { container.sessionCoordinator.start() }

        val state = container.sessionCoordinator.sessionState.value
        assertTrue(
            "the server's own rejection ends the session: $state",
            state is AppSessionState.Expired && state.reason == SessionExpiredReason.ServerLoggedOut,
        )
        assertNull("the signed-out identity is not remembered", container.sessionStore.snapshot())
        assertFalse("the dead token cannot be sent again", container.cookieJar.hasAuthenticatedCookies())
        assertEquals(
            "another site's cookies are not this client's to clear",
            "kept",
            SharedCookieJar.cookieValue(
                CookieManager.getInstance().getCookie("https://m.stripe.com/"),
                "m",
            ),
        )
    }

    /** The identity route failing is not an answer about the session: the homepage still names the reader. */
    @Test
    fun aFailedIdentityReadFallsBackToTheHomepage() {
        val container = container()
        jarCookie("_t=live; Path=/; HttpOnly")
        site.serveResponse("session/current.json") { MockResponse().setResponseCode(503) }
        serveHomepage("""<meta name="current-username" content="baba">""")

        runBlocking { container.sessionCoordinator.start() }

        val state = container.sessionCoordinator.sessionState.value
        assertTrue("the homepage proves the session: $state", state is AppSessionState.Authenticated)
        assertEquals("baba", (state as AppSessionState.Authenticated).snapshot.username)
        assertEquals(SessionFreshness.Verified, state.freshness)
        assertEquals("live", container.cookieJar.authToken())
    }

    /** The site saying "nobody" is a logout, and no other page may argue the reader back in. */
    @Test
    fun anExplicitNullUserEndsTheSession() {
        val container = container()
        jarCookie("_t=dead; Path=/; HttpOnly")
        container.sessionStore.save(CACHED)
        site.serveJson("session/current.json", """{"current_user":null}""")
        serveHomepage("""<meta name="current-username" content="baba">""")

        runBlocking { container.sessionCoordinator.start() }

        assertEquals(
            SessionExpiredReason.ServerLoggedOut,
            (container.sessionCoordinator.sessionState.value as? AppSessionState.Expired)?.reason,
        )
        assertFalse("the dead token is gone", container.cookieJar.hasAuthenticatedCookies())
        assertNull("so is the identity", container.sessionStore.snapshot())
    }

    /** An outage, or an answer that names nobody without saying so, proves nothing: nothing is dropped. */
    @Test
    fun anInconclusiveIdentityAnswerKeepsTheCookiesAndTheReader() {
        val answers = mapOf(
            "an empty object" to MockResponse().setBody("{}"),
            "a user with no name" to MockResponse().setBody("""{"current_user":{"id":7}}"""),
            "an outage" to MockResponse().setResponseCode(500),
        )
        serveHomepage("")
        for ((answer, response) in answers) {
            site.serveResponse("session/current.json") {
                response.clone().setHeader("Content-Type", "application/json")
            }
            for (cached in listOf(null, CACHED)) {
                val container = container()
                jarCookie("_t=live; Path=/; HttpOnly")
                container.sessionStore.clear()
                cached?.let(container.sessionStore::save)

                runBlocking { container.sessionCoordinator.start() }

                val state = container.sessionCoordinator.sessionState.value
                if (cached == null) {
                    assertTrue(
                        "$answer with no known reader asks for recovery: $state",
                        state is AppSessionState.Expired && state.reason != SessionExpiredReason.ServerLoggedOut,
                    )
                } else {
                    assertEquals(
                        "$answer keeps the known reader, unverified",
                        AppSessionState.Authenticated(cached, SessionFreshness.Cached),
                        state,
                    )
                }
                assertEquals("$answer keeps the token", "live", container.cookieJar.authToken())
                assertEquals("$answer keeps the identity", cached, container.sessionStore.snapshot())
            }
        }
    }

    /** A challenge is the proxy talking, not the site: it may set its own cookies, never the session's. */
    @Test
    fun aChallengeResponseCannotWriteOrDeleteTheSessionCookies() {
        val container = signedInContainer()
        container.discourseApiClient.setChallengeRecovery { false }
        site.serveResponse("latest.json") {
            MockResponse()
                .setResponseCode(403)
                .setHeader("cf-mitigated", "challenge")
                .setHeader("Set-Cookie", "_t=; Path=/; Max-Age=0")
                .addHeader("Set-Cookie", "_forum_session=proxy; Path=/")
                .addHeader("Set-Cookie", "__cf_bm=edge; Path=/")
        }

        val failure = runCatching { runBlocking { container.discourseApiClient.fetchLatestPage(0) } }
            .exceptionOrNull()

        assertTrue("$failure", failure is SessionRecoveryRequiredException && failure.challenge)
        assertEquals("live", container.cookieJar.authToken())
        assertEquals("live", container.cookieJar.currentCookieValue("_forum_session"))
        assertEquals("the edge's own cookie applies", "edge", container.cookieJar.currentCookieValue("__cf_bm"))
        assertTrue(container.sessionCoordinator.sessionState.value is AppSessionState.Authenticated)
    }

    /**
     * The token is unchanged here, so the cookie fence cannot catch this one: only the generation the
     * request started under says the rejection belongs to the login before this one.
     */
    @Test
    fun aRejectionFromBeforeANewerLoginCannotExpireIt() {
        val container = signedInContainer()
        site.serveResponse("latest.json") {
            runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged("carol", "Carol") }
            MockResponse().setResponseCode(401)
        }

        val failure = runCatching { runBlocking { container.discourseApiClient.fetchLatestPage(0) } }
            .exceptionOrNull()

        assertTrue("the old request itself fails: $failure", failure is SessionLoggedOutException)
        val state = container.sessionCoordinator.sessionState.value
        assertEquals("carol", (state as? AppSessionState.Authenticated)?.snapshot?.username)
        assertEquals("carol", container.sessionStore.snapshot()?.username)
        assertEquals("live", container.cookieJar.authToken())
    }

    /** The browser logged out: a read that needs the session must not go out anonymous. */
    @Test
    fun anAuthenticatedReadWithoutATokenAsksForLoginInsteadOfGoingOut() {
        val container = signedInContainer()
        jarCookie("_t=; Path=/; Max-Age=0")
        val events = mutableListOf<SessionEvent>()

        val failure = runBlocking {
            val collecting = launch(start = CoroutineStart.UNDISPATCHED) {
                container.sessionCoordinator.events.toList(events)
            }
            val result = runCatching { container.discourseApiClient.fetchNewPage(0) }.exceptionOrNull()
            kotlinx.coroutines.yield()
            collecting.cancel()
            result
        }

        assertTrue("$failure", failure is LoginRequiredException)
        assertFalse("nothing was sent", site.requestPaths.contains("new.json"))
        assertEquals(
            SessionExpiredReason.CookieMissing,
            (container.sessionCoordinator.sessionState.value as? AppSessionState.Expired)?.reason,
        )
        assertTrue("login is requested: $events", SessionEvent.LoginRequired in events)
        assertEquals("the reader is remembered for it", "baba", container.sessionStore.snapshot()?.username)
    }

    @Test
    fun aDeadKeyRestoresAsExpiredNotAuthenticated() = runBlocking {
        val container = container()
        container.sessionStore.save(CACHED)
        container.deviceKeyStore.setKeyModeEnabled(true)
        val coordinator = container.sessionCoordinator
        coordinator.start()
        assertEquals(AppSessionState.Expired(SessionExpiredReason.ServerLoggedOut, CACHED), coordinator.sessionState.value)
        assertNull(container.sessionStore.snapshot())
        assertTrue(site.recordedRequests.isEmpty())
    }

    @Test
    fun withKeyModeOffTheProbeNeverRuns() = runBlocking {
        val container = container()
        var probed = false
        val coordinator = SessionCoordinator(
            container.sessionStore, container.cookieJar, container.discourseApiClient,
            keyModeActive = { false },
            keyIdentityProbe = { probed = true; KeyIdentity("baba") },
        )
        coordinator.start()
        assertFalse(probed)
        assertEquals(AppSessionState.Anonymous, coordinator.sessionState.value)
        assertTrue(site.recordedRequests.isEmpty())
    }

    /** Two live credentials would compete, so a browser login retires the device key's mode. */
    @Test
    fun aBrowserLoginSupersedesKeyMode() {
        val container = container()
        container.deviceKeyStore.setKeyModeEnabled(true)
        jarCookie("_t=live; Path=/; HttpOnly")

        runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged("baba", "Baba") }

        assertFalse(container.deviceKeyStore.isKeyModeEnabled())
    }

    /**
     * The retired native snapshot is a one-time import source. It may fill an empty jar; it must
     * never overwrite cookies the browser already wrote (its `_t` is the newer copy), and it is
     * deleted either way.
     */
    @Test
    fun theRetiredNativeSnapshotIsImportedIntoAnEmptyJarAndThenDeleted() {
        legacySnapshot("_t=legacy-token; Path=/")

        val container = container()

        assertEquals(
            "the legacy token was imported into the shared jar",
            "legacy-token",
            container.cookieJar.authToken(),
        )
        assertNull(
            "the retired snapshot is deleted after its single read",
            legacyPreferences().getString("cookie_snapshot", null),
        )
    }

    @Test
    fun theRetiredNativeSnapshotNeverOverwritesAJarTheBrowserAlreadyFilled() {
        jarCookie("_t=fresh-browser-token; Path=/; HttpOnly")
        legacySnapshot("_t=stale-legacy-token; Path=/")

        val container = container()

        assertEquals(
            "the browser's token wins",
            "fresh-browser-token",
            container.cookieJar.authToken(),
        )
        assertNull(
            "the retired snapshot is deleted without being imported",
            legacyPreferences().getString("cookie_snapshot", null),
        )
    }

    /** A linux.do cookie must never be read for, or written under, another host. */
    @Test
    fun theJarNeverReadsOrWritesAnotherSitesCookies() {
        val jar = SharedCookieJar("https://linux.do/")
        CookieManager.getInstance().setCookie("https://example.com/", "_t=other-site; Path=/")

        assertEquals("", jar.requestCookieHeader("https://example.com/".toHttpUrl()))
        assertFalse(jar.saveSetCookie("https://example.com/".toHttpUrl(), "_t=written; Path=/"))
        assertFalse(jar.hasAuthenticatedCookies("https://example.com/".toHttpUrl()))
        assertEquals(
            "the other site's cookie is untouched",
            "other-site",
            SharedCookieJar.cookieValue(
                CookieManager.getInstance().getCookie("https://example.com/"),
                "_t",
            ),
        )
    }

    /**
     * The retired login autofill store must not survive an upgrade: a previous build saved the
     * WebView form's username and password there, and the container clears it before any screen
     * runs.
     */
    @Test
    fun aRetiredLoginAutofillStoreIsClearedWhenTheContainerIsBuilt() {
        val retired = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("nativedo.credentials", Context.MODE_PRIVATE)
        retired.edit()
            .putString("username", "reader")
            .putString("password", "v1:sealed")
            .commit()

        container()

        assertTrue("the retired login autofill store is empty", retired.all.isEmpty())
    }

    // ------------------------------------------------------------------ fixtures

    /**
     * Key mode on the wire: session cookies stay home (the API key is the credential), but
     * the edge pass still rides — without it every anonymous read in key mode is challenged
     * as a bot and the reader is sent through a verification that can never complete as a
     * cookie login.
     */
    @Test
    fun inKeyModeOnlyTheClearanceCookieRidesTheRequest() {
        val container = container()
        jarCookie("_t=browser-token; Path=/; HttpOnly")
        jarCookie("_forum_session=forum-session; Path=/")
        jarCookie("cf_clearance=clearance-value; Path=/")
        container.deviceKeyStore.setKeyModeEnabled(true)
        site.serveJson("latest.json", "{}")

        container.okHttpClient.newCall(
            Request.Builder().url(site.baseUrl + "latest.json").build(),
        ).execute().close()

        val header = site.lastRequestCookieHeader
        assertTrue(
            "cf_clearance rides in key mode: $header",
            header != null && header.contains("cf_clearance=clearance-value"),
        )
        assertTrue(
            "no session cookie rides in key mode: $header",
            header != null && !header.contains("_t=") && !header.contains("_forum_session="),
        )
    }

    private fun container(): AppContainer =
        AppContainer(InstrumentationRegistry.getInstrumentation().targetContext, site.baseUrl, null, null)

    /** A verified session whose auth cookies are both `live`. */
    private fun signedInContainer(): AppContainer {
        val container = container()
        jarCookie("_t=live; Path=/; HttpOnly")
        jarCookie("_forum_session=live; Path=/; HttpOnly")
        site.serveJson("session/current.json", currentUser("baba", "Baba"))
        runBlocking { container.sessionCoordinator.start() }
        return container
    }

    private fun serveHomepage(head: String) {
        site.serveResponse("") {
            MockResponse()
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html><head>$head</head><body></body></html>")
        }
    }

    private fun jarCookie(setCookieHeader: String) {
        CookieManager.getInstance().setCookie(site.baseUrl, setCookieHeader)
    }

    private fun currentUser(username: String, name: String): String =
        "{\"current_user\":{\"username\":\"$username\",\"name\":\"$name\",\"avatar_template\":\"\"}}"

    private fun legacySnapshot(snapshotCookie: String) {
        val host = site.baseUrl.toHttpUrl().host
        legacyPreferences().edit()
            .putString("cookie_snapshot", "{\"cookies\":{\"$host\":[\"$snapshotCookie\"]}}")
            .commit()
    }

    private fun legacyPreferences() = InstrumentationRegistry.getInstrumentation().targetContext
        .getSharedPreferences("nativedo.cookie_store", Context.MODE_PRIVATE)

    private companion object {
        val CACHED = SessionSnapshot("baba", "Baba", "", 1L)
    }
}
