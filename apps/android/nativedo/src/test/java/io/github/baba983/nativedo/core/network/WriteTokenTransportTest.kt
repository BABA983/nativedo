package io.github.baba983.nativedo.core.network

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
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
