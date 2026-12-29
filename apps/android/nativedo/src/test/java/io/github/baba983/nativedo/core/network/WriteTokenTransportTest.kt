package io.github.baba983.nativedo.core.network

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

internal class WriteTokenTransportTest {
    @get:Rule val site = MockWebServer()
    private val api by lazy { site.discourseClient() }

    @Test
    fun everyWriteAsksForItsOwnToken() {
        for (token in listOf("token-1", "token-2")) {
            replyWithToken(token, tokenReads = 1)
        }
    }

    @Test
    fun aChallengedTokenIsAskedForAgainOnceTheChallengeIsSolved() {
        api.setChallengeRecovery { true }
        site.enqueue(MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge"))
        replyWithToken("after-clearance", tokenReads = 2)
    }

    @Test
    fun aChallengedPostIsNotReplayedAfterRecovery() {
        var solved = 0
        api.setChallengeRecovery { solved++; true }
        site.enqueue(MockResponse().setBody("""{"csrf":"first"}"""))
        site.enqueue(MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge"))
        val failure = runCatching { runBlocking { api.createPost(101, "hello", null) } }.exceptionOrNull()
        assertTrue(failure is SessionRecoveryRequiredException && failure.challenge)
        assertEquals(1, solved)
        assertEquals(2, site.requestCount)
        assertEquals("/session/csrf", site.takeRequest().path)
        assertEquals("POST", site.takeRequest().method)
    }

    @Test
    fun aRateLimitedTokenStopsTheWriteAndReportsTheWait() {
        site.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "61"))
        val failure = runCatching { runBlocking { api.createPost(101, "hello", null) } }.exceptionOrNull()
        assertEquals(429, (failure as? DiscourseRefusalException)?.status)
        assertTrue(failure!!.message!!.contains("2 分钟"))
        assertEquals(1, site.requestCount)
        assertEquals("/session/csrf", site.takeRequest().path)
    }

    private fun replyWithToken(token: String, tokenReads: Int) {
        val before = site.requestCount
        site.enqueue(MockResponse().setBody("""{"csrf":"$token"}"""))
        site.enqueueFixture("new-topic-post.json")
        runBlocking { api.createPost(101, "hello", null) }
        assertEquals("only one write", tokenReads + 1, site.requestCount - before)
        repeat(tokenReads) {
            val request = site.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/session/csrf", request.path)
        }
        val request = site.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/posts.json", request.path)
        assertEquals(token, request.getHeader("X-CSRF-Token"))
    }
}
