package io.github.baba983.nativedo.core.network

import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.session.FreshSession
import io.github.baba983.nativedo.core.session.SessionExpiredReason
import io.github.baba983.nativedo.core.session.SessionSnapshot
import io.github.baba983.nativedo.core.storage.DiscourseReadCache
import io.github.baba983.nativedo.core.storage.SharedPreferencesDiscourseReadCachePersistence
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The cache's identity rules, driven through the real client against a local site.
 *
 * <p>The failure modes pinned here, none of which a render could show:
 *  * the reader's own reads are served from the cache when the site cannot be reached;
 *  * the same reader's cache survives a session generation change (the key is the persisted
 *    identity, site + username + route, never the in-memory generation) - so it is there after a
 *    restart or a re-login;
 *  * a read whose session moved on *while it was in flight* is not answered from the cache: the
 *    generation is the per-flight fence;
 *  * another account is never served the first reader's cached reads;
 *  * an explicit logout drops the cached reads with the session.</p>
 */
internal class OfflineCacheIdentityTest {

    @get:org.junit.Rule val session = FreshSession()
    private val site = FakeDiscourseSite()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        site.start()
    }

    @After
    fun tearDown() {
        site.stop()
    }

    @Test
    fun theSameReadersCacheSurvivesASessionGenerationChange() {
        val container = site.authenticatedContainer(context)
        stageLogin(container)
        runBlocking { container.discourseApiClient.fetchFeed(null, null, 0) }

        // The session moves on (a re-login as the same reader bumps the generation). The key does
        // not carry the generation, so the read is still this reader's and stays reusable.
        stageLogin(container)
        site.serveResponse("latest.json") { disconnect() }

        val served = runBlocking { container.discourseApiClient.fetchFeed(null, null, 0) }
        assertTrue("the same reader reuses the persisted cache across a generation change", served.fromCache)
        assertEquals(2, served.topics.size)
    }

    @Test
    fun aReadWhoseSessionMovedOnMidFlightIsNotAnsweredFromTheCache() {
        val container = site.authenticatedContainer(context)
        stageLogin(container)
        runBlocking { container.discourseApiClient.fetchFeed(null, null, 0) }

        // The site is reached, but the session is bumped while the request is still out: the cached
        // answer belongs to the generation the read started under, so the fence refuses it and the
        // outage is what surfaces.
        site.serveResponse("latest.json") {
            runBlocking { container.sessionCoordinator.markExpired(SessionExpiredReason.ChallengeRequired) }
            disconnect()
        }

        val failure = runCatching { runBlocking { container.discourseApiClient.fetchFeed(null, null, 0) } }
        assertTrue("a mid-flight session change keeps the outage", failure.isFailure)
    }

    @Test
    fun anotherReaderIsNotServedTheFirstReadersCachedFeed() {
        val baba = site.authenticatedContainer(context)
        stageLogin(baba)
        runBlocking { baba.discourseApiClient.fetchFeed(null, null, 0) }
        site.serveResponse("latest.json") { disconnect() }

        // A different reader on the same site and the same device: the persisted identity is alice's.
        val alice = site.authenticatedContainer(context)
        alice.sessionStore.save(
            SessionSnapshot(
                username = "alice",
                displayName = "Alice",
                avatarTemplate = "",
                lastValidatedAt = System.currentTimeMillis(),
            ),
        )
        stageLogin(alice, username = "alice")

        val failure = runCatching { runBlocking { alice.discourseApiClient.fetchFeed(null, null, 0) } }
        assertTrue("another reader gets no cache fallback", failure.isFailure)
        assertTrue(
            "the outage is what alice sees, not someone else's rows",
            failure.exceptionOrNull() is java.io.IOException,
        )
    }

    @Test
    fun anExplicitLogoutDropsTheCachedReads() {
        val container = site.authenticatedContainer(context)
        stageLogin(container)
        runBlocking { container.discourseApiClient.fetchFeed(null, null, 0) }

        runBlocking { container.sessionCoordinator.onLogout().join() }

        // The same reader signs back in. If the logout had not dropped the cache, this reader's own
        // read would still be reusable; the point is that it is gone.
        site.seedSharedJarCookie("_t=session-token; Path=/; HttpOnly")
        stageLogin(container)
        site.serveResponse("latest.json") { disconnect() }

        val failure = runCatching { runBlocking { container.discourseApiClient.fetchFeed(null, null, 0) } }
        assertTrue("a logged-out reader's cache does not come back with a new login", failure.isFailure)
    }

    /** A prepared write may reach the cache after logout cleared it; its ownership must be checked at commit. */
    @Test
    fun aPreparedReadCannotRepopulateThePersistentCacheAfterLogout() {
        val preferences = context.getSharedPreferences("cache-logout-race", android.content.Context.MODE_PRIVATE)
        val persistence = SharedPreferencesDiscourseReadCachePersistence(preferences)
        val cache = DiscourseReadCache(persistence)
        var session = 1
        val preparedSession = session
        cache.write("reader|latest", "previous answer") { session == preparedSession }

        // The response has already been prepared by the old request when logout changes ownership
        // and clears the store. The late commit must not recreate data on disk for a later login.
        session = 2
        cache.clear()
        cache.write("reader|latest", "late old answer") { session == preparedSession }

        assertEquals("logout stays cleared after a restart", null, DiscourseReadCache(persistence).read("reader|latest"))
    }

    /** Chinese content exceeds a byte cap sooner than ASCII; counting characters permits oversized payloads. */
    @Test
    fun thePersistedPayloadBoundCountsUtf8BytesInsteadOfCharacters() {
        val preferences = context.getSharedPreferences("cache-size-bound", android.content.Context.MODE_PRIVATE)
        val persistence = SharedPreferencesDiscourseReadCachePersistence(preferences)
        val cache = DiscourseReadCache(persistence, maxBytes = 6)
        cache.write("older", "abc") { true }
        cache.write("newer", "中文") { true }

        val restarted = DiscourseReadCache(persistence, maxBytes = 6)
        assertEquals("the eldest payload is evicted, not left above the cap", null, restarted.read("older"))
        assertEquals("the most recent payload fits exactly", "中文", restarted.read("newer"))
    }

    @Test
    fun theCachedReadsSurviveARecreatedContainer() {
        val first = site.authenticatedContainer(context)
        stageLogin(first)
        runBlocking { first.discourseApiClient.fetchFeed(null, null, 0) }

        // The container is rebuilt (a restart): a fresh cache store over the same persisted file.
        val restarted = site.authenticatedContainer(context)
        stageLogin(restarted)
        site.serveResponse("latest.json") { disconnect() }

        val served = runBlocking { restarted.discourseApiClient.fetchFeed(null, null, 0) }
        assertTrue("the persisted read is there after the container is recreated", served.fromCache)
        assertEquals(2, served.topics.size)
    }

    /** Puts the container into an authenticated state, the way a completed login would. */
    private fun stageLogin(container: AppContainer, username: String = "baba") {
        runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged(username) }
    }

    /**
     * A real transport drop: the site reads the request and closes the connection before writing a
     * response, so the client sees a transport [java.io.IOException] with no answer - the outage the
     * cache exists for.
     *
     * <p>[SocketPolicy.DISCONNECT_AT_START] is deliberately not used: a custom dispatcher never
     * returns it from `peek()`, so the accept loop serves the connection and the response written is
     * the default empty 200 - a site that answered, which is not an outage at all.</p>
     */
    private fun disconnect(): MockResponse =
        MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
}
