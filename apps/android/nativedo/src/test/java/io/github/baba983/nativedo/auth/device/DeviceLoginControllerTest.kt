package io.github.baba983.nativedo.auth.device

import java.security.KeyPairGenerator
import java.security.PublicKey
import java.util.Base64
import javax.crypto.Cipher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three ways the polling loop can lose without the device pass being able to show it:
 * a payload that was not produced for this grant's nonce must never become a stored key, and
 * a denial or an expiry must be terminal (no second poll, no key).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceLoginControllerTest {

    private class FakeApi(
        var pollOutcome: DevicePollOutcome = DevicePollOutcome.Pending,
    ) : DeviceAuthApi {
        var pollCalls = 0
        var lastCreateNonce: String? = null
        val createdScopes = mutableListOf<String>()
        var createRejectionsRemaining = 0
        val rateLimitedOnce = mutableSetOf<String>()
        val probeUsernames = mutableListOf<String?>()

        override suspend fun create(request: DeviceCreateRequest): DeviceCreateResponse {
            assertEquals("nativedo-test", request.clientId)
            createdScopes += request.scopes
            if (rateLimitedOnce.remove(request.scopes)) {
                throw DeviceAuthHttpException(429, "rate_limited", "too many requests", 7)
            }
            if (createRejectionsRemaining > 0) {
                createRejectionsRemaining--
                throw DeviceAuthHttpException(403, "invalid_access", "scope not allowed", null)
            }
            lastCreateNonce = request.nonce
            return DeviceCreateResponse(
                deviceCode = "d".repeat(64),
                userCode = "ABCD-2345",
                verificationUri = "https://linux.do/login/device",
                verificationUriWithRequest = "https://linux.do/login/device?request=TESTTEST",
                expiresInSeconds = 600,
                interval = 5,
            )
        }

        override suspend fun poll(deviceCode: String): DevicePollOutcome {
            pollCalls++
            return pollOutcome
        }

        override suspend fun probeSession(key: String, clientId: String): KeyProbeResult {
            probeUsernames += key
            return KeyProbeResult(
                status = 200,
                username = "example_user",
                errorType = null,
                displayName = "Example User",
                avatarTemplate = "/user_avatar/example_user/{size}.png",
            )
        }

        override suspend fun revoke(key: String): Int = 200

        override suspend fun fetchCsrfToken(): String? = "csrf-token"

        override suspend fun redeemOtp(otp: String, csrfToken: String): Boolean = true

        override suspend fun probeCookieIdentity(): CookieIdentity? =
            CookieIdentity("example_user", "Example User", "/user_avatar/example_user/{size}.png")
    }

    private fun newKeyPair() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun seal(publicKey: PublicKey, json: String): String {
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        return Base64.getEncoder().encodeToString(cipher.doFinal(json.toByteArray()))
    }

    private fun sealedPayload(
        keyPair: java.security.KeyPair,
        nonce: String,
    ): String = seal(
        keyPair.public,
        """{"key":"PAYLOAD-KEY","nonce":"$nonce","push":false,"api":4}""",
    )

    @Test
    fun `a payload sealed for another nonce is rejected and stores nothing`() = runTest {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi()
        val controller = DeviceLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            now = { testScheduler.currentTime },
            scope = backgroundScope,
        )

        controller.startLogin()
        runCurrent()
        assertTrue(controller.state.value is DeviceLoginController.State.Waiting)

        api.pollOutcome = DevicePollOutcome.Authorized(sealedPayload(keyPair, "another-grant"))
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(
            DeviceLoginController.State.Failed("授权载荷校验失败：nonce_mismatch"),
            controller.state.value,
        )
        assertFalse(store.hasKey())
        assertTrue(api.probeUsernames.isEmpty())
    }

    @Test
    fun `a granted payload with the right nonce is stored once and probed`() = runTest {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi()
        val controller = DeviceLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            now = { testScheduler.currentTime },
            scope = backgroundScope,
        )

        controller.startLogin()
        runCurrent()
        val nonce = api.lastCreateNonce ?: error("no nonce in the create request")
        api.pollOutcome = DevicePollOutcome.Authorized(sealedPayload(keyPair, nonce))
        advanceTimeBy(5_000)
        runCurrent()

        assertTrue(controller.state.value is DeviceLoginController.State.Authorized)
        assertTrue(store.hasKey())
        assertEquals(listOf("PAYLOAD-KEY"), api.probeUsernames)
    }

    @Test
    fun `a refused broad scope set falls back to the narrower login set`() = runTest {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi()
        api.createRejectionsRemaining = 1
        val controller = DeviceLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            now = { testScheduler.currentTime },
            scope = backgroundScope,
        )

        controller.startLogin()
        runCurrent()

        assertEquals(
            listOf(
                DeviceLoginController.DEFAULT_LOGIN_SCOPES.joinToString(","),
                DeviceLoginController.LOGIN_SCOPE_FALLBACKS.first().joinToString(","),
            ),
            api.createdScopes,
        )
        assertTrue(controller.state.value is DeviceLoginController.State.Waiting)

        val nonce = api.lastCreateNonce ?: error("no nonce in the accepted create request")
        api.pollOutcome = DevicePollOutcome.Authorized(sealedPayload(keyPair, nonce))
        advanceTimeBy(5_000)
        runCurrent()

        val authorized = controller.state.value as DeviceLoginController.State.Authorized
        assertEquals("/user_avatar/example_user/{size}.png", authorized.avatarTemplate)
        assertEquals(DeviceLoginController.LOGIN_SCOPE_FALLBACKS.first(), authorized.scopes)
        assertTrue(store.hasKey())
    }

    @Test
    fun `the scope audit retries a rate-limited create instead of recording it as refused`() = runTest {
        val keyPair = newKeyPair()
        val api = FakeApi()
        api.rateLimitedOnce += "notifications"
        val controller = DeviceLoginController(
            api = api,
            keyStore = DeviceKeyStore(),
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            now = { testScheduler.currentTime },
            scope = backgroundScope,
        )

        controller.probeScopes()
        advanceTimeBy(180_000)
        runCurrent()

        val results = controller.scopeAudit.value
        assertEquals(
            DeviceLoginController.SCOPE_AUDIT_SETS.size,
            results.size,
        )
        val notifications = results.first { it.scopes == "notifications" }
        assertEquals(
            "a 429 waited out its Retry-After and then answered",
            200,
            notifications.status,
        )
    }

    @Test
    fun `a denial is terminal, stores nothing and stops polling`() = runTest {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi(pollOutcome = DevicePollOutcome.Denied)
        val controller = DeviceLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            now = { testScheduler.currentTime },
            scope = backgroundScope,
        )

        controller.startLogin()
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(DeviceLoginController.State.Denied, controller.state.value)
        assertEquals(1, api.pollCalls)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(1, api.pollCalls)
        assertFalse(store.hasKey())
    }

    @Test
    fun `an expired grant is terminal and stops polling`() = runTest {
        val keyPair = newKeyPair()
        val store = DeviceKeyStore()
        val api = FakeApi(pollOutcome = DevicePollOutcome.Expired)
        val controller = DeviceLoginController(
            api = api,
            keyStore = store,
            loginKey = DeviceLoginKeys.softwareForTest(keyPair),
            clientId = "nativedo-test",
            now = { testScheduler.currentTime },
            scope = backgroundScope,
        )

        controller.startLogin()
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(DeviceLoginController.State.Expired, controller.state.value)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(1, api.pollCalls)
        assertFalse(store.hasKey())
    }
}
