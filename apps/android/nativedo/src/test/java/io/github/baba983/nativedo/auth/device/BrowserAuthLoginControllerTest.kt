package io.github.baba983.nativedo.auth.device

import android.net.Uri
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.util.Base64
import javax.crypto.Cipher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The browser-authorization return path: a callback sealed for this attempt's nonce is
 * redeemed for a cookie session and the minted key is burned; a callback for another (or a
 * consumed) attempt is stale and must never finalize a login or revoke anything.
 */
@RunWith(RobolectricTestRunner::class)
class BrowserAuthLoginControllerTest {

    private class FakeApi : DeviceAuthApi {
        var csrfToken: String? = "csrf-token"
        var redeemResult = true
        var probeIdentity: CookieIdentity? =
            CookieIdentity("example_user", "Example User", "/user_avatar/example_user/{size}.png")
        var redeemedOtp: String? = null
        var redeemedCsrf: String? = null
        val revokedKeys = mutableListOf<String>()

        override suspend fun create(request: DeviceCreateRequest): DeviceCreateResponse =
            error("unused")

        override suspend fun poll(deviceCode: String): DevicePollOutcome = error("unused")

        override suspend fun probeSession(key: String, clientId: String): KeyProbeResult =
            KeyProbeResult(200, "example_user", null)

        override suspend fun revoke(key: String): Int {
            revokedKeys += key
            return 200
        }

        override suspend fun fetchCsrfToken(): String? = csrfToken

        override suspend fun redeemOtp(otp: String, csrfToken: String): Boolean {
            redeemedOtp = otp
            redeemedCsrf = csrfToken
            return redeemResult
        }

        override suspend fun probeCookieIdentity(): CookieIdentity? = probeIdentity
    }

    private fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun sealPkcs1(publicKey: PublicKey, plaintext: String): String {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        return Base64.getMimeEncoder().encodeToString(cipher.doFinal(plaintext.toByteArray()))
    }

    private fun redirectUri(payload: String, otp: String?): Uri {
        val otpPart = otp?.let { "&oneTimePassword=${Uri.encode(it)}" } ?: ""
        return Uri.parse("discourse://auth_redirect?payload=${Uri.encode(payload)}$otpPart")
    }

    private fun payloadJson(key: String, nonce: String): String =
        """{"key":"$key","nonce":"$nonce","api":1}"""

    @Test
    fun aSealedReturnRedeemsTheOtpFinalizesAndBurnsTheKey() = runBlocking {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi()
        val finalized = mutableListOf<Triple<String, String?, String?>>()
        val controller = BrowserAuthLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            baseUrl = "https://linux.do/",
            finalizeLogin = { username, displayName, avatarTemplate ->
                finalized += Triple(username, displayName, avatarTemplate)
            },
        )

        val authorizeUrl = controller.buildAuthorizeUrl()
        assertTrue(authorizeUrl.contains("scopes=one_time_password"))
        assertTrue(authorizeUrl.contains("auth_redirect="))
        val nonce = store.loadPendingBrowserNonce()
        assertTrue(!nonce.isNullOrBlank())

        val payload = sealPkcs1(keyPair.public, payloadJson("API-KEY-1", nonce!!))
        val otp = sealPkcs1(keyPair.public, "deadbeefcafe")
        val result = controller.handleRedirect(redirectUri(payload, otp))

        assertEquals(BrowserAuthLoginController.Result.Success("example_user"), result)
        assertEquals(
            listOf(Triple("example_user", "Example User", "/user_avatar/example_user/{size}.png")),
            finalized,
        )
        assertEquals("deadbeefcafe", api.redeemedOtp)
        assertEquals("csrf-token", api.redeemedCsrf)
        assertEquals("the minted key is burned after the login lands", listOf("API-KEY-1"), api.revokedKeys)
        assertNull("the nonce is consumed", store.loadPendingBrowserNonce())
    }

    @Test
    fun aReturnForAnotherAttemptIsStaleAndTouchesNothing() = runBlocking {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi()
        val finalized = mutableListOf<Triple<String, String?, String?>>()
        val controller = BrowserAuthLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            baseUrl = "https://linux.do/",
            finalizeLogin = { username, displayName, avatarTemplate ->
                finalized += Triple(username, displayName, avatarTemplate)
            },
        )
        controller.buildAuthorizeUrl()
        val pendingNonce = store.loadPendingBrowserNonce()

        val payload = sealPkcs1(keyPair.public, payloadJson("API-KEY-1", "another-nonce"))
        val otp = sealPkcs1(keyPair.public, "deadbeefcafe")
        val result = controller.handleRedirect(redirectUri(payload, otp))

        assertEquals(BrowserAuthLoginController.Result.Stale, result)
        assertTrue(finalized.isEmpty())
        assertTrue(api.revokedKeys.isEmpty())
        assertNull(api.redeemedOtp)
        assertEquals("the pending attempt is still the live one", pendingNonce, store.loadPendingBrowserNonce())
    }

    @Test
    fun aRejectedRedemptionFailsAndStillBurnsTheKey() = runBlocking {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi().apply { redeemResult = false }
        val finalized = mutableListOf<Triple<String, String?, String?>>()
        val controller = BrowserAuthLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            baseUrl = "https://linux.do/",
            finalizeLogin = { username, displayName, avatarTemplate ->
                finalized += Triple(username, displayName, avatarTemplate)
            },
        )
        controller.buildAuthorizeUrl()
        val nonce = store.loadPendingBrowserNonce()!!

        val payload = sealPkcs1(keyPair.public, payloadJson("API-KEY-9", nonce))
        val otp = sealPkcs1(keyPair.public, "deadbeefcafe")
        val result = controller.handleRedirect(redirectUri(payload, otp))

        assertEquals(BrowserAuthLoginController.Result.Failed, result)
        assertTrue(finalized.isEmpty())
        assertEquals(listOf("API-KEY-9"), api.revokedKeys)
        assertNull(store.loadPendingBrowserNonce())
    }

    @Test
    fun withoutACsrfTokenTheOtpIsNotSpentAndTheKeyIsStillBurned() = runBlocking {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi().apply { csrfToken = null }
        val controller = BrowserAuthLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            baseUrl = "https://linux.do/",
            finalizeLogin = { _, _, _ -> throw AssertionError("no login without a redemption") },
        )
        controller.buildAuthorizeUrl()
        val payload = sealPkcs1(keyPair.public, payloadJson("API-KEY-3", store.loadPendingBrowserNonce()!!))

        val result = controller.handleRedirect(redirectUri(payload, sealPkcs1(keyPair.public, "deadbeefcafe")))

        assertEquals(BrowserAuthLoginController.Result.Failed, result)
        assertNull(api.redeemedOtp)
        assertEquals(listOf("API-KEY-3"), api.revokedKeys)
    }
}
