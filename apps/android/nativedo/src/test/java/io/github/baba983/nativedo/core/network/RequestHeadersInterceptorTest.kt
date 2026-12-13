package io.github.baba983.nativedo.core.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The fetch metadata a Chromium page's own XHR carries. Their absence is itself a
 * fingerprint tell; a minted clearance replayed without them reads as a non-browser.
 * Plain JUnit over a loopback server: the interceptor is transport-only.
 */
internal class RequestHeadersInterceptorTest {

    private val server = MockWebServer()

    private val chromeMobileUa =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun client(baseUrl: String): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            RequestHeadersInterceptor(baseUrl = baseUrl, userAgent = chromeMobileUa),
        )
        .build()

    @Test
    fun siteXhrCarriesFetchMetadataAndClientHints() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        client(server.url("/").toString()).newCall(
            Request.Builder().url(server.url("/latest.json")).build(),
        ).execute().close()

        val sent = server.takeRequest()
        assertEquals("same-origin", sent.getHeader("Sec-Fetch-Site"))
        assertEquals("cors", sent.getHeader("Sec-Fetch-Mode"))
        assertEquals("empty", sent.getHeader("Sec-Fetch-Dest"))
        val hints = sent.getHeader("Sec-CH-UA")
        assertTrue("client hints name the UA's Chrome major: $hints", hints!!.contains("\"131\""))
        assertEquals("?1", sent.getHeader("Sec-CH-UA-Mobile"))
        assertEquals("\"Android\"", sent.getHeader("Sec-CH-UA-Platform"))
    }

    @Test
    fun offSiteRequestsCarryNoneOfIt() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        client("https://linux.do/").newCall(
            Request.Builder().url(server.url("/latest.json")).build(),
        ).execute().close()

        val sent = server.takeRequest()
        assertNull(sent.getHeader("Sec-Fetch-Site"))
        assertNull(sent.getHeader("Sec-CH-UA"))
    }
}
