package io.github.baba983.nativedo.core.network

import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.session.AppSessionState
import io.github.baba983.nativedo.core.session.SessionExpiredReason
import io.github.baba983.nativedo.core.session.SessionLoggedOutException
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The CSRF token around a write, over the real client. The failures pinned here: a token kept from
 * an earlier write, a write that goes out without one, a refused token that logs the reader out, a
 * logout that does not, a write that goes out as the next reader, and above all a write the client
 * sends a second time by itself, which posts the reader's words twice.
 */
@RunWith(RobolectricTestRunner::class)
internal class WriteTokenTest {

    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        site.start()
        container = site.authenticatedContainer(RuntimeEnvironment.getApplication())
        serveReader("baba")
        site.serveFixture("posts.json", "new-topic-post.json")
        runBlocking { container.sessionCoordinator.start() }
    }

    @After
    fun tearDown() = site.stop()

    @Test
    fun everyWriteAsksForItsOwnToken() {
        serveNumberedTokens()

        assertNull(reply().exceptionOrNull())
        assertEquals("token-1", site.csrfHeaderFor("posts.json"))
        assertNull(reply().exceptionOrNull())
        assertEquals("token-2", site.csrfHeaderFor("posts.json"))
    }

    @Test
    fun aRefusedTokenIsTheReadersToRetryAndNotALogout() {
        serveNumberedTokens()
        site.serveResponse("posts.json") { MockResponse().setResponseCode(403).setBody("""["BAD CSRF"]""") }

        val refusal = reply().exceptionOrNull()

        assertEquals("$refusal", 403, (refusal as? DiscourseRefusalException)?.status)
        assertTrue("the reader is told to try again: $refusal", refusal!!.message!!.contains("请重试"))
        assertEquals("the client does not send the words again by itself", 1, writes())
        assertSignedIn()

        site.serveResponse("posts.json") { json("""{"action":"enqueued"}""") }
        assertNull(reply().exceptionOrNull())
        assertEquals("the reader's own retry takes a new token", "token-2", site.csrfHeaderFor("posts.json"))
    }

    @Test
    fun withoutATokenNothingIsWritten() {
        val answers = mapOf(
            "an outage" to MockResponse().setResponseCode(503),
            "a body that is not JSON" to MockResponse().setBody("<html></html>"),
            "an answer without the token" to MockResponse().setBody("{}"),
            "a challenge" to challenge(),
        )
        for ((answer, response) in answers) {
            site.serveResponse("session/csrf") { response.clone() }
            assertNotNull("$answer fails the write", reply().exceptionOrNull())
            assertEquals("$answer: nothing went out", 0, writes())
            assertSignedIn(answer)
        }
    }

    @Test
    fun aLogoutSaidToTheTokenRequestEndsTheSessionBeforeTheWrite() {
        site.serveResponse("session/csrf") {
            MockResponse().setResponseCode(403).setBody("""{"error_type":"not_logged_in"}""")
        }

        val failure = reply().exceptionOrNull()

        assertTrue("$failure", failure is SessionLoggedOutException)
        assertEquals(0, writes())
        assertServerLoggedOut()
    }

    /** Asking for a token changes nothing on the site, so that request may be repeated. */
    @Test
    fun aChallengedTokenIsAskedForAgainOnceTheChallengeIsSolved() {
        container.discourseApiClient.setChallengeRecovery { true }
        var asked = 0
        site.serveResponse("session/csrf") {
            if (++asked == 1) challenge() else token("after-clearance")
        }

        assertNull(reply().exceptionOrNull())

        assertEquals("after-clearance", site.csrfHeaderFor("posts.json"))
        assertEquals("the write still went out once", 1, writes())
    }

    /** The site may have taken a write whose answer was a challenge: solving it must not send it again. */
    @Test
    fun aChallengedWriteIsNeverSentAgain() {
        var solved = 0
        container.discourseApiClient.setChallengeRecovery { solved++; true }
        site.serveResponse("posts.json") { challenge() }

        val failure = reply().exceptionOrNull()

        assertTrue("$failure", failure is SessionRecoveryRequiredException && failure.challenge)
        assertEquals("the challenge was solved", 1, solved)
        assertEquals("and the write was left to the reader", 1, writes())
        assertSignedIn()
    }

    @Test
    fun aWriteDoesNotGoOutAsTheReaderWhoSignedInMeanwhile() {
        site.serveResponse("session/csrf") {
            signInAsCarol()
            token("babas-token")
        }

        val failure = reply().exceptionOrNull()

        assertTrue("$failure", failure is SessionChangedException)
        assertEquals("baba's words are not carol's", 0, writes())
        assertSignedIn("the new login")
    }

    @Test
    fun aWriteDoesNotGoOutAsTheReaderWhoSignedInDuringTheChallenge() {
        container.discourseApiClient.setChallengeRecovery { signInAsCarol(); true }
        var asked = 0
        site.serveResponse("session/csrf") { if (++asked == 1) challenge() else token("carols-token") }

        val failure = reply().exceptionOrNull()

        assertTrue("$failure", failure is SessionChangedException)
        assertEquals("baba's words are not carol's", 0, writes())
    }

    /** A web login writes its cookie a moment before the app hears who it is. */
    @Test
    fun aWriteDoesNotGoOutUnderALoginTheAppHasNotConfirmed() {
        site.serveResponse("session/csrf") {
            webPageSignsInAsCarol()
            token("babas-token")
        }

        val during = reply().exceptionOrNull()

        assertTrue("$during", during is SessionChangedException)
        assertEquals("the login landed while the token was fetched", 0, writes())

        container = site.authenticatedContainer(RuntimeEnvironment.getApplication())
        serveReader("baba")
        runBlocking { container.sessionCoordinator.start() }
        webPageSignsInAsCarol()
        site.serveResponse("session/csrf") { token("carols-token") }

        val after = reply().exceptionOrNull()

        assertTrue("$after", after is SessionChangedException)
        assertEquals("the login landed before the write began", 0, writes())
        val deadline = System.nanoTime() + 5_000_000_000L
        while (signedInAs() != "carol" && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals("the app moves on to the reader the site names", "carol", signedInAs())
    }

    /** The browser login's own client fetches the next reader's cookie; that is no rotation. */
    @Test
    fun aWriteDoesNotGoOutUnderACookieTheBrowserLoginJustFetched() {
        site.serveResponse("session/otp/deadbeef") {
            serveReader("carol")
            json("{}").setHeader("Set-Cookie", "_t=carol-token; Path=/; HttpOnly")
        }
        assertTrue(runBlocking { container.deviceAuthApi.redeemOtp("deadbeef", "the-token") })

        val failure = reply().exceptionOrNull()

        assertTrue("$failure", failure is SessionChangedException)
        assertEquals(0, writes())
    }

    /** The last moment: the site still said baba, and the cookie changed before the write left. */
    @Test
    fun aWriteChecksTheCookieItActuallyCarries() {
        site.seedSharedJarCookie("_t=rotated-by-a-page; Path=/; HttpOnly")
        site.serveResponse("session/current.json") {
            site.seedSharedJarCookie("_t=carol-token; Path=/; HttpOnly")
            json("""{"current_user":{"id":7,"username":"baba"}}""")
        }

        val failure = reply().exceptionOrNull()

        assertTrue("$failure", failure is SessionChangedException)
        assertEquals(0, writes())
    }

    /** The site replaces the login cookie every few minutes; that is not another reader. */
    @Test
    fun aRotatedCookieIsStillTheSameReader() {
        val asked = { site.recordedRequests.count { it == "GET /session/current.json" } }
        val before = asked()
        site.serveResponse("session/csrf") {
            token("a-token").setHeader("Set-Cookie", "_t=rotated-by-the-site; Path=/; HttpOnly")
        }
        assertNull(reply().exceptionOrNull())
        assertEquals("the app saw this one happen", before, asked())

        site.serveResponse("session/csrf") { token("a-token") }
        site.seedSharedJarCookie("_t=rotated-by-a-page; Path=/; HttpOnly")
        assertNull(reply().exceptionOrNull())
        assertNull(reply().exceptionOrNull())
        assertEquals("a page's cookie is asked about once", before + 1, asked())
        assertEquals(3, writes())
    }

    /** The site says so beside a sentence of its own, which must not pass for an ordinary refusal. */
    @Test
    fun aLogoutSaidToTheWriteEndsTheSession() {
        site.serveResponse("posts.json") {
            MockResponse().setResponseCode(403)
                .setBody("""{"errors":["您需要登录才能执行此操作。"],"error_type":"not_logged_in"}""")
        }

        val failure = reply().exceptionOrNull()

        assertTrue("$failure", failure is SessionLoggedOutException)
        assertEquals(1, writes())
        assertServerLoggedOut()
    }

    /** The same sentence without the logout is a refusal, and stays in the site's words. */
    @Test
    fun aRefusedWriteKeepsTheSitesWordsAndTheSession() {
        site.serveResponse("posts.json") {
            MockResponse().setResponseCode(403).setBody("""{"errors":["话题已关闭"],"error_type":"invalid_access"}""")
        }

        assertEquals("话题已关闭", reply().exceptionOrNull()?.message)
        assertSignedIn()
    }

    @Test
    fun keyModeAsksForNoToken() {
        container.deviceKeyStore.setKeyModeEnabled(true)

        reply()

        assertEquals("the write itself went out", 1, writes())
        assertFalse(site.requestPaths.contains("session/csrf"))
    }

    /** The browser login has its own small client; the cookie it is handed is what says it worked. */
    @Test
    fun theOneTimePasswordIsRedeemedWithTheToken() {
        val api = container.deviceAuthApi
        assertEquals("csrf-token-demo", runBlocking { api.fetchCsrfToken() })
        site.serveResponse("session/otp/deadbeef") {
            token("unused").setHeader("Set-Cookie", "_t=redeemed; Path=/; HttpOnly")
        }

        assertTrue(runBlocking { api.redeemOtp("deadbeef", "the-token") })
        assertEquals("the-token", site.csrfHeaderFor("session/otp/deadbeef"))

        val unusable = listOf(MockResponse().setResponseCode(503), token(""), MockResponse().setBody("not json"))
        for (answer in unusable) {
            site.serveResponse("session/csrf") { answer.clone() }
            assertNull("no token is not an empty token", runBlocking { api.fetchCsrfToken() })
        }
    }

    private fun reply(): Result<Any?> = runCatching {
        runBlocking { container.discourseApiClient.createPost(101, "hello", null) }
    }

    private fun writes(): Int = site.recordedRequests.count { it == "POST /posts.json" }

    private fun serveNumberedTokens() {
        var next = 0
        site.serveResponse("session/csrf") { token("token-${++next}") }
    }

    private fun token(value: String) = json("""{"csrf":"$value"}""")

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun challenge() = MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge")

    private fun serveReader(username: String) =
        site.serveJson("session/current.json", """{"current_user":{"id":7,"username":"$username"}}""")

    private fun signedInAs(): String? =
        (container.sessionCoordinator.sessionState.value as? AppSessionState.Authenticated)?.snapshot?.username

    private fun webPageSignsInAsCarol() {
        site.seedSharedJarCookie("_t=carol-token; Path=/; HttpOnly")
        serveReader("carol")
    }

    private fun signInAsCarol() {
        site.seedSharedJarCookie("_t=carol-token; Path=/; HttpOnly")
        runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged("carol") }
    }

    private fun assertServerLoggedOut() {
        assertEquals(
            SessionExpiredReason.ServerLoggedOut,
            (container.sessionCoordinator.sessionState.value as? AppSessionState.Expired)?.reason,
        )
        assertFalse(container.cookieJar.hasAuthenticatedCookies())
    }

    private fun assertSignedIn(after: String = "") {
        val state = container.sessionCoordinator.sessionState.value
        assertTrue("$after keeps the session: $state", state is AppSessionState.Authenticated)
        assertTrue("$after keeps the cookies", container.cookieJar.hasAuthenticatedCookies())
    }
}
