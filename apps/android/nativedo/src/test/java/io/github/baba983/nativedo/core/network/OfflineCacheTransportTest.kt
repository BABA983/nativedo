package io.github.baba983.nativedo.core.network

import io.github.baba983.nativedo.core.session.SessionRequestAuth
import io.github.baba983.nativedo.core.session.SessionRequestContext
import io.github.baba983.nativedo.core.storage.DiscourseReadCache
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Only a transport outage may serve cached rows, and only for the requested page or window. */
internal class OfflineCacheTransportTest {
    @get:Rule val site = MockWebServer()
    private lateinit var api: DiscourseApiClient

    @Before
    fun setUp() {
        api = site.discourseClient()
        reader = ReadCacheScope(site.url("/").toString(), "baba")
        api.setReadCache(DiscourseReadCache()) { reader }
    }

    private lateinit var reader: ReadCacheScope

    @Test
    fun offlineReadsBelongToTheSiteAndReaderAcrossLogins() = runBlocking {
        val original = reader
        var session = SessionRequestContext(1, SessionRequestAuth.Authenticated)
        api.setSessionBoundary({ session }, { _, _ -> }, {})
        site.enqueueFixture("latest-topics.json")
        api.fetchFeed(null, null, 0)
        site.shutdown()

        session = session.copy(generation = 2)
        for (other in listOf(original.copy(username = "alice"), original.copy(site = "https://other.example/"))) {
            reader = other
            assertTrue(runCatching { api.fetchFeed(null, null, 0) }.exceptionOrNull() is IOException)
        }
        reader = original
        assertTrue(api.fetchFeed(null, null, 0).fromCache)
    }

    @Test
    fun theCacheKeyDistinguishesWindowAndPage() = runBlocking {
        site.enqueueFixture("latest-topics.json")
        site.enqueueFixture("topic-detail.json")
        api.fetchFeed(null, null, 0)
        api.fetchTopic(101, null)

        // Stay offline even if OkHttp retries a dropped connection.
        site.shutdown()
        assertTrue(runCatching { api.fetchFeed(null, null, 1) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { api.fetchTopic(101, 5) }.exceptionOrNull() is IOException)
        assertTrue("page zero falls back", api.fetchFeed(null, null, 0).fromCache)
        assertTrue("the head window falls back", api.fetchTopic(101, null).fromCache)
    }

    @Test
    fun aRefusalIsNotAnsweredFromTheCache() = runBlocking {
        site.enqueueFixture("latest-topics.json")
        api.fetchFeed(null, null, 0)
        site.enqueue(MockResponse().setResponseCode(403).setBody("""{"errors":["forbidden"]}"""))
        val failure = runCatching { api.fetchFeed(null, null, 0) }.exceptionOrNull()
        assertTrue("a refusal surfaces instead of cached rows", failure is DiscourseRefusalException)
    }

    @Test
    fun a200WhoseBodyCannotBeDecodedIsNeverAnsweredFromTheCache() = runBlocking {
        site.enqueueFixture("latest-topics.json")
        assertFalse("a live read is not a cached one", api.fetchFeed(null, null, 0).fromCache)
        for (body in listOf("", """{"topic_list":""")) {
            site.enqueue(MockResponse().setBody(body))
            val failure = runCatching { api.fetchFeed(null, null, 0) }.exceptionOrNull()
            assertTrue("a decode failure is not a transport outage", failure != null && failure !is IOException)
        }
    }

    @Test
    fun aWindowTheSiteAnswers404FallsBackToTheHeadRead() = runBlocking {
        site.enqueue(MockResponse().setResponseCode(404).setBody("""{"errors":["not found"]}"""))
        site.enqueueFixture("topic-detail.json")
        assertEquals(101L, api.fetchTopic(101, 5).id)
        assertEquals(2, site.requestCount)
        for (path in listOf("/t/101/5.json", "/t/101.json")) {
            val request = site.takeRequest()
            assertEquals("GET", request.method)
            assertEquals(path, request.path)
        }
    }
}
