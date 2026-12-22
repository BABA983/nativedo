package io.github.baba983.nativedo.core.network

import io.github.baba983.nativedo.auth.device.DeviceKeyStore
import io.github.baba983.nativedo.core.session.CredentialCipher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Key mode on the wire: with a stored device key live, requests carry the User API Key
 * headers and no Cookie header; with key mode off (the shipped default) neither appears.
 * Plain JUnit over a loopback server — the interceptor is transport-only.
 */
internal class KeyAuthInterceptorTest {

    private val server = MockWebServer()
    private val identityCipher = object : CredentialCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String = ciphertext
    }
    private val store = DeviceKeyStore(prefs = null, cipher = identityCipher)

    @Before
    fun setUp() {
        server.start()
        store.save("KEY-123", "client-1", listOf("read"), null, 0)
    }

    @After
    fun tearDown() {
        server.shutdown()
        store.clear()
    }

    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(KeyAuthInterceptor(store, server.url("/").toString()))
        .build()

    @Test
    fun keyModeSendsTheStoredKeyAndNoCookie() {
        store.setKeyModeEnabled(true)
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        client().newCall(
            Request.Builder()
                .url(server.url("/session/current.json"))
                .header("Cookie", "_t=stale-cookie")
                .build(),
        ).execute().close()

        val sent = server.takeRequest()
        assertEquals("KEY-123", sent.getHeader("User-Api-Key"))
        assertEquals("client-1", sent.getHeader("User-Api-Client-Id"))
        assertNull(sent.getHeader("Cookie"))
    }

    @Test
    fun keyModeSendsTheKeyOnlyToRoutesItsScopesCanAnswer() {
        store.setKeyModeEnabled(true)
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val client = client()
        client.newCall(
            Request.Builder().url(server.url("/latest.json")).build(),
        ).execute().close()
        client.newCall(
            Request.Builder().url(server.url("/notifications.json?offset=0")).build(),
        ).execute().close()

        val ordinary = server.takeRequest()
        assertNull(
            "a topic read carries no key its scopes would refuse wholesale",
            ordinary.getHeader("User-Api-Key"),
        )
        val notifications = server.takeRequest()
        assertEquals("KEY-123", notifications.getHeader("User-Api-Key"))
        assertEquals("client-1", notifications.getHeader("User-Api-Client-Id"))
    }

    /** A post names a picture on any host it likes, under a path the key would travel on here. */
    @Test
    fun theKeyNeverLeavesTheSite() {
        store.setKeyModeEnabled(true)
        val elsewhere = MockWebServer()
        elsewhere.start()
        try {
            elsewhere.enqueue(MockResponse().setBody("{}"))
            client().newCall(Request.Builder().url(elsewhere.url("/notifications/a.png")).build())
                .execute().close()
            val sent = elsewhere.takeRequest()
            assertNull(sent.getHeader("User-Api-Key"))
            assertNull(sent.getHeader("User-Api-Client-Id"))
        } finally {
            elsewhere.shutdown()
        }
    }

    @Test
    fun keyModeOffSendsNeitherKeyNorClientId() {
        store.setKeyModeEnabled(false)
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        client().newCall(
            Request.Builder().url(server.url("/latest.json")).build(),
        ).execute().close()

        val sent = server.takeRequest()
        assertNull(sent.getHeader("User-Api-Key"))
        assertNull(sent.getHeader("User-Api-Client-Id"))
    }
}
