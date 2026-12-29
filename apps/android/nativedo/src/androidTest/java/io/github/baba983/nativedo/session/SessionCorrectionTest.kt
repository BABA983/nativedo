package io.github.baba983.nativedo.session

import io.github.baba983.nativedo.R
import io.github.baba983.nativedo.app.ShellFixture
import io.github.baba983.nativedo.auth.LoginWebViewFragment
import io.github.baba983.nativedo.core.session.AppSessionState
import io.github.baba983.nativedo.core.session.SessionExpiredReason
import io.github.baba983.nativedo.notifications.NotificationsFragment
import io.github.baba983.nativedo.topic.TopicListFragment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test
import org.telegram.ui.Components.EmptyTextProgressView
import org.telegram.ui.Components.RecyclerListView

internal class SessionCorrectionTest : ShellFixture() {
    private val inbox = NotificationsFragment()
    private val reads get() = site.queriesFor("notifications.json").count { "before_id" !in it }
    private val rows get() = views(inbox.fragmentView).filterIsInstance<RecyclerListView>().first().adapter!!.itemCount
    private val state get() = views(inbox.fragmentView).filterIsInstance<EmptyTextProgressView>().firstOrNull { it.isShown }

    private fun openInbox() {
        launch()
        await("authenticated home") { page is TopicListFragment && "latest.json" in site.requestPaths }
        scenario.onActivity { it.present(inbox) }
        await("notifications request") { page === inbox && reads > 0 }
    }

    @Test
    fun challengeIsNotLogoutAndCancellingDoesNotResolveIt() {
        site.serveResponse("notifications.json") {
            MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge")
                .setHeader("Content-Type", "text/html").setBody("<html>challenge-platform</html>")
        }
        site.serveResponse("challenge") { MockResponse().setHeader("Content-Type", "text/html").setBody("<html></html>") }
        openInbox()
        await("verification action") { state != null }
        val before = reads
        scenario.onActivity { state!!.performClick() }
        await("challenge page") { page is LoginWebViewFragment && page.actionBar.title == getString(R.string.verification_webview_title) }
        scenario.onActivity { it.onBackPressed() }
        await("challenge still visible") { page === inbox && state != null }
        assertTrue(container.cookieJar.hasAuthenticatedCookies())
        assertEquals("baba", container.sessionStore.snapshot()?.username)
        assertEquals(before, reads)
        assertFalse("login" in site.requestPaths)
    }

    @Test
    fun provenLogoutClearsCookiesAndOffersLogin() {
        site.serveResponse("notifications.json") {
            MockResponse().setResponseCode(401).setHeader("Content-Type", "application/json")
                .setBody("""{"error_type":"not_logged_in"}""")
        }
        openInbox()
        await("expired inbox") { state != null && container.sessionCoordinator.sessionState.value is AppSessionState.Expired }
        assertFalse(container.cookieJar.hasAuthenticatedCookies())
        assertNull(container.sessionStore.snapshot())
        scenario.onActivity { state!!.performClick() }
        await("login page") { page is LoginWebViewFragment && page.actionBar.title == getString(R.string.login_webview_title) }
    }

    @Test
    fun aLateOldAccountResponseCannotRepopulateTheList() {
        val release = CountDownLatch(1)
        val answered = CountDownLatch(1)
        val body = instrumentation.context.assets.open("discourse/notifications.json").bufferedReader().use { it.readText() }
        site.serveResponse("notifications.json") {
            release.await(20, TimeUnit.SECONDS)
            answered.countDown()
            MockResponse().setHeader("Content-Type", "application/json").setBody(body)
        }
        try {
            openInbox()
            runBlocking { container.sessionCoordinator.markExpired(SessionExpiredReason.ServerLoggedOut) }
            await("old rows cleared") { state != null && rows == 0 }
        } finally {
            release.countDown()
        }
        assertTrue(answered.await(5, TimeUnit.SECONDS))
        await("late response delivered") {
            container.okHttpClient.dispatcher.runningCalls().none { it.request().url.encodedPath == "/notifications.json" }
        }
        scenario.onActivity { assertEquals(0, rows) }
    }

    @Test
    fun anOpenInboxDropsOldRowsThenReloadsForTheNewAccount() {
        openInbox()
        await("first reader's rows") { rows == 4 }
        val before = reads
        runBlocking { container.sessionCoordinator.markExpired(SessionExpiredReason.ChallengeRequired) }
        await("recovery instead of rows") { state != null && rows == 0 }
        site.seedSharedJarCookie("_t=changed; Path=/")
        runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged("carol") }
        await("new reader's rows") { rows == 4 && reads > before }
        assertEquals(before + 1, reads)
        assertTrue(site.queriesFor("notifications.json").any { "username=carol" in it })
        assertTrue(site.recordedRequests.none { it.startsWith("PUT ") || it.startsWith("POST /posts") })
    }

    @Test
    fun theOpenProfileFollowsTheNewReader() {
        site.serveJson("u/carol.json", """{"user":{"id":8,"username":"carol","name":"Carol","avatar_template":""}}""")
        launch()
        await("home") { "latest.json" in site.requestPaths }
        tapTab(3)
        await("old profile") { "u/baba.json" in site.requestPaths }
        runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged("carol") }
        await("replacement profile") { "u/carol.json" in site.requestPaths && page?.javaClass?.simpleName == "ProfileFragment" }
    }
}
