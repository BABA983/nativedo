package io.github.baba983.nativedo.auth

import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.ShellFixture
import io.github.baba983.nativedo.auth.device.DeviceLoginFragment
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.session.AppSessionState
import io.github.baba983.nativedo.core.session.SessionExpiredReason
import io.github.baba983.nativedo.core.session.SessionSnapshot
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.telegram.ui.Stories.recorder.ButtonWithCounterView

internal class SessionGateTest : ShellFixture() {
    @Test
    fun aPausedDeviceGrantExpiresWithoutRestartingPollingOrLeavingCopyEnabled() {
        containerWithNoSession()
        val create = "user-api-key/device.json"
        val poll = "user-api-key/device/poll.json"
        site.serveJson(create, """{"device_code":"fake","user_code":"TEST-ONLY","verification_uri":"https://linux.do/login/device","expires_in":65,"interval":60}""")
        site.serveJson(poll, """{"status":"access_denied"}""")
        launch()
        await("login") { page is LoginWebViewFragment }
        var now = 100_000L
        val fragment = DeviceLoginFragment { now }
        scenario.onActivity { it.present(fragment) }
        fun actions() = views(fragment.fragmentView).filterIsInstance<ButtonWithCounterView>()
            .filter { it.isShown }.associateBy { it.contentDescription.toString() }
        await("grant") { page === fragment && "复制授权码" in actions() }
        scenario.onActivity {
            val copy = actions().getValue("复制授权码")
            val clipboard = it.getSystemService(android.content.ClipboardManager::class.java)!!
            copy.performClick()
            val clip = clipboard.primaryClip!!
            assertTrue(clip.description.extras!!.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE))
            assertTrue(clip.getItemAt(0).text.toString() == "TEST-ONLY")
            clipboard.clearPrimaryClip()
            fragment.onPause()
            now += 65_000
            fragment.onResume()
            assertEquals(setOf("重新申请授权码"), actions().keys)
            copy.performClick()
            assertNull(clipboard.primaryClip)
            actions().getValue("重新申请授权码").performClick()
        }
        await("replacement grant") { site.requestPaths.count { it == create } == 2 && "复制授权码" in actions() }
        assertTrue(poll !in site.requestPaths)
        assertTrue(!container.deviceKeyStore.hasKey())
    }

    @Test
    fun coldBrowserReturnFinishesBeforeAnonymousStartupCanClearItsPendingAttempt() {
        val container = containerWithNoSession()
        runBlocking { container.browserAuthLoginController.buildAuthorizeUrl() }
        val nonce = checkNotNull(container.deviceKeyStore.loadPendingBrowserNonce())
        fun seal(value: String): String {
            val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, container.deviceLoginKey.publicKey)
            return java.util.Base64.getEncoder().encodeToString(cipher.doFinal(value.toByteArray()))
        }
        val uri = android.net.Uri.parse("discourse://auth_redirect").buildUpon()
            .appendQueryParameter("payload", seal("""{"nonce":"$nonce","key":"test"}"""))
            .appendQueryParameter("oneTimePassword", seal("abc123"))
            .build()
        site.serveJson("session/csrf", """{"csrf":"test"}""")
        site.serveResponse("session/otp/abc123") {
            MockResponse().setResponseCode(302).setHeader("Set-Cookie", "_t=test; Path=/")
        }
        site.serveJson("session/current.json", """{"current_user":{"username":"baba"}}""")
        site.serveJson("user-api-key/revoke", "{}")

        launch(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
        await("browser login to open feed") { page is io.github.baba983.nativedo.topic.TopicListFragment }
        assertEquals("baba", container.sessionStore.snapshot()?.username)
        assertNull(container.deviceKeyStore.loadPendingBrowserNonce())
    }

    @Test
    fun staleColdBrowserReturnStillRunsTheGate() {
        containerWithNoSession()
        val uri = android.net.Uri.parse("discourse://auth_redirect?payload=stale")
        launch(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
        await("normal login gate") { page is LoginWebViewFragment }
    }

    @Test
    fun aWebLoginSupersedesTheRestoredKey() {
        containerWithDeviceKey()
        launch()
        await("key reader") { "latest.json" in site.requestPaths && container.sessionStore.snapshot()?.username == "baba" }
        assertTrue(container.deviceKeyStore.isKeyModeEnabled())
        assertNull(site.cookieHeaderFor("latest.json"))
        site.seedSharedJarCookie("_t=new-login; Path=/")
        runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged("carol") }
        assertEquals("carol", container.sessionStore.snapshot()?.username)
        assertTrue(!container.deviceKeyStore.isKeyModeEnabled())
    }

    @Test
    fun inconclusiveKeyResponsesKeepTheKeyUntilExplicitLogout() = runBlocking {
        val container = containerWithDeviceKey()
        var response = MockResponse().setResponseCode(503)
        site.serveResponse("session/current.json") { response }
        suspend fun expect(reason: SessionExpiredReason) {
            container.sessionCoordinator.start()
            assertEquals(reason, (container.sessionCoordinator.sessionState.value as AppSessionState.Expired).reason)
        }
        expect(SessionExpiredReason.RecoveryFailed)
        response = MockResponse().setBody("{}")
        expect(SessionExpiredReason.RecoveryFailed)
        response = MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge")
        expect(SessionExpiredReason.ChallengeRequired)
        assertTrue(container.deviceKeyStore.isKeyModeEnabled())
        container.sessionStore.save(SessionSnapshot("old", "Old", "", 1L))
        response = MockResponse().setResponseCode(403).setBody("""{"error_type":"not_logged_in"}""")
        expect(SessionExpiredReason.ServerLoggedOut)
        assertNull(container.sessionStore.snapshot())
        assertTrue(!container.deviceKeyStore.hasKey())
    }

    private fun containerWithDeviceKey(): AppContainer {
        val keyStore = io.github.baba983.nativedo.auth.device.DeviceKeyStore(prefs = null)
        assertTrue(
            "the key stores",
            keyStore.save("KEY-123", "client-1", listOf("session_info"), null, 0),
        )
        NativeDo.setContainerFactory { context ->
            AppContainer(context, site.baseUrl, null, scope, keyStore)
        }
        val container = NativeDo.container(context)
        container.deviceKeyStore.setKeyModeEnabled(true)
        assertTrue(
            "no cookies are present to pre-present the root with",
            !container.cookieJar.hasAuthenticatedCookies(),
        )
        return container
    }

    private fun containerWithNoSession(): AppContainer {
        NativeDo.setContainerFactory { AppContainer(it, site.baseUrl, null, scope) }
        return container
    }
}
