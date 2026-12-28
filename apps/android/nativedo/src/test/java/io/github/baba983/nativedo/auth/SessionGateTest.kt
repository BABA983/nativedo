package io.github.baba983.nativedo.auth

import android.view.ViewGroup
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.session.AppSessionState
import io.github.baba983.nativedo.core.session.SessionExpiredReason
import io.github.baba983.nativedo.core.session.SessionSnapshot
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.shadows.ShadowAnimatedFileNative
import io.github.baba983.nativedo.harness.shadows.ShadowConnectionsManager
import io.github.baba983.nativedo.harness.shadows.ShadowIntro
import io.github.baba983.nativedo.harness.shadows.ShadowMediaController
import io.github.baba983.nativedo.harness.shadows.ShadowMrzRecognizer
import io.github.baba983.nativedo.harness.shadows.ShadowNativeByteBuffer
import io.github.baba983.nativedo.harness.shadows.ShadowRLottieNative
import io.github.baba983.nativedo.harness.shadows.ShadowSQLiteCursor
import io.github.baba983.nativedo.harness.shadows.ShadowSQLiteDatabase
import io.github.baba983.nativedo.harness.shadows.ShadowSQLitePreparedStatement
import io.github.baba983.nativedo.harness.shadows.ShadowUtilities
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.DialogCell
import org.telegram.ui.Components.RecyclerListView

/**
 * The session gate and what the session does to the network: with no cookies the app opens the
 * login WebView, and once the session cookies are in the store every request carries them.
 *
 * <p>The cookies are seeded directly rather than by driving a real WebView: Robolectric's WebView
 * is a stub, and the requirement under test is that the app's *requests* carry `_t`,
 * `_forum_session` and `cf_clearance`, not that the site's own login page works.</p>
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = ApplicationLoader::class,
    instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowConnectionsManager::class,
        ShadowNativeByteBuffer::class,
        ShadowUtilities::class,
        ShadowMediaController::class,
        ShadowIntro::class,
        ShadowMrzRecognizer::class,
        ShadowRLottieNative::class,
        ShadowAnimatedFileNative::class,
        ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class,
        ShadowSQLitePreparedStatement::class,
    ],
)
internal class SessionGateTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        baseUrl = site.start()
        site.serve(TOPIC_ID, "topic-detail.json")
    }

    @After
    fun tearDown() {
        site.stop()
        NativeDo.setContainerFactory { context -> AppContainer(context) }
    }

    /** No cookies: the gate must hand over to the login WebView, not to the topic list. */
    @Test
    fun withoutASessionTheGateOpensTheLoginScreen() {
        containerWithNoSession()

        harness.bootApp()
        harness.await("the gate to resolve") { currentFragmentName() != null }

        println("gate: fragment = " + currentFragmentName())
        assertEquals("LoginWebViewFragment", currentFragmentName())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun deviceCountdownUsesTheGrantDeadlineAndNeverRestartsPollingOnResume() {
        containerWithNoSession()
        val create = "user-api-key/device.json"
        val poll = "user-api-key/device/poll.json"
        site.serveJson(create, """{"device_code":"fake","user_code":"TEST-ONLY","verification_uri":"https://linux.do/login/device","expires_in":65,"interval":10}""")
        site.serveJson(poll, """{"status":"access_denied"}""")
        harness.bootApp()
        harness.await("the login gate") { currentFragmentName() == "LoginWebViewFragment" }
        var now = 100_000L
        val fragment = io.github.baba983.nativedo.auth.device.DeviceLoginFragment { now }
        harness.present(fragment)
        fun actions() = viewsUnder(fragment.fragmentView)
            .filterIsInstance<org.telegram.ui.Stories.recorder.ButtonWithCounterView>().filter { it.isShown }
            .associateBy { it.contentDescription.toString() }
        val open = "在系统浏览器中打开授权页"
        val retry = "重新申请授权码"
        harness.await("the grant") { open in actions() }
        val browser = actions().getValue(open)
        val copy = actions().getValue("复制授权码")
        val count = org.robolectric.util.ReflectionHelpers.getField<org.telegram.ui.Components.AnimatedTextView.AnimatedTextDrawable>(browser, "countText")
        assertEquals("1:05", count.text.toString())
        now += 1_000
        harness.idleClock(1050)
        assertEquals("1:04", count.text.toString())
        fragment.onPause()
        now += 60_500
        harness.idleClock(1050)
        assertEquals("1:04", count.text.toString())
        fragment.onResume()
        assertEquals("0:04", count.text.toString())
        harness.renderApp("device-login-countdown-resumed")
        copy.performClick()
        val clipboard = harness.activity.getSystemService(android.content.ClipboardManager::class.java)!!
        val clip = clipboard.primaryClip!!
        assertTrue(clip.description.extras!!.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE))
        assertTrue(clip.getItemAt(0).text.toString() == "TEST-ONLY")
        assertNull(org.telegram.ui.Components.Bulletin.getVisibleBulletin())
        assertTrue(org.robolectric.shadows.ShadowLog.getLogsForTag("NativeDoDeviceLogin").none { "TEST-ONLY" in it.msg })
        clipboard.clearPrimaryClip()
        fragment.onPause()
        now += 3500
        fragment.onResume()
        assertEquals(setOf(retry), actions().keys)
        assertTrue(count.text.isNullOrEmpty())
        copy.performClick()
        browser.performClick()
        assertNull(clipboard.primaryClip)
        assertNull(org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity)
        assertEquals(1, site.queriesFor(create).size)
        assertTrue(site.queriesFor(poll).isEmpty())

        actions().getValue(retry).performClick()
        harness.await("a foreground grant") { open in actions() }
        now += 65_000
        harness.idleClock(1050)
        assertEquals(setOf(retry), actions().keys)
        assertTrue(site.queriesFor(poll).isEmpty())

        actions().getValue(retry).performClick()
        harness.await("the next grant") { open in actions() }
        org.robolectric.Shadows.shadowOf(harness.activity).removeSystemService(android.content.Context.CLIPBOARD_SERVICE)
        copy.performClick()
        harness.awaitNote("无法复制授权码")
        harness.idleClock(350)
        harness.renderApp("device-login-copy-failed")
        harness.idleClock(10_100)
        harness.await("denial removes both grant actions") { actions().keys == setOf(retry) }
        assertTrue(count.text.isNullOrEmpty())
        assertEquals(1, site.queriesFor(poll).size)
        harness.renderApp("device-login-denied")

        actions().getValue(retry).performClick()
        harness.await("a grant to abandon") { open in actions() }
        fragment.finishFragment(false)
        now += 70_000
        harness.idleClock(10_100)
        assertEquals("1:05", count.text.toString())
        assertEquals(1, site.queriesFor(poll).size)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun deviceCodeRetryReplacesTheBrowserActionsWithoutSwitchingCredentials() {
        NativeDo.setContainerFactory { context ->
            AppContainer(context, baseUrl, null, null, io.github.baba983.nativedo.auth.device.DeviceKeyStore(prefs = null))
        }
        val container = NativeDo.container(harness.context)
        val create = "user-api-key/device.json"
        val poll = "user-api-key/device/poll.json"
        val url = "https://linux.do/user-api-key/device"
        site.serveJson(create, """{"device_code":"fake","user_code":"ABCD-EFGH","verification_uri":"$url"}""")
        site.serveJson(poll, """{"status":"expired_token"}""")
        harness.bootApp()
        harness.await("the login gate") { currentFragmentName() == "LoginWebViewFragment" }
        harness.idleClock(600)
        val gate = viewsUnder((currentFragment() as LoginWebViewFragment).fragmentView)
        assertTrue(gate.any { it.isShown && it.isClickable && it.contentDescription == "浏览器授权登录" })
        harness.renderApp("login-alternatives")
        gate.single { it.contentDescription == "使用设备码登录" }.performClick()
        harness.await("the device screen") { currentFragmentName() == "DeviceLoginFragment" }
        val fragment = currentFragment() as io.github.baba983.nativedo.auth.device.DeviceLoginFragment
        fun actions() = viewsUnder(fragment.fragmentView)
            .filterIsInstance<org.telegram.ui.Stories.recorder.ButtonWithCounterView>().filter { it.isShown }
            .associateBy { it.contentDescription.toString() }
        val open = "在系统浏览器中打开授权页"
        val retry = "重新申请授权码"
        harness.await("the approval code") { open in actions() }
        assertEquals(setOf(open, "复制授权码"), actions().keys)
        val text = viewsUnder(fragment.fragmentView).filterIsInstance<android.widget.TextView>().joinToString { it.text }
        assertTrue("ABCD-EFGH" in text && "系统浏览器" in text && "站内浏览器" !in text)
        harness.renderApp("device-login-waiting")
        assertTrue(fragment.onBackPressed(false))
        actions().getValue(open).performClick()
        assertEquals(url, org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity?.dataString)
        harness.idleClock(5100)
        harness.await("the expired grant") { actions().keys == setOf(retry) }
        harness.renderApp("device-login-expired")

        actions().getValue(retry).performClick()
        harness.await("the replacement code") { open in actions() }
        val nonce = org.json.JSONObject(site.requestBodyFor(create)!!).getString("nonce")
        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, container.deviceLoginKey.publicKey)
        val payload = java.util.Base64.getEncoder().encodeToString(
            cipher.doFinal("""{"nonce":"$nonce","key":"test"}""".toByteArray()),
        )
        site.serveJson(poll, """{"status":"authorized","payload":"$payload"}""")
        site.serveJson("session/current.json", """{"current_user":{"username":"reader"}}""")
        harness.idleClock(5100)
        harness.await("the explicit choice to enter") { "使用此登录进入应用" in actions() }
        assertEquals(setOf(retry, "使用此登录进入应用", "撤销本机保存的设备密钥"), actions().keys)
        assertTrue(!container.deviceKeyStore.isKeyModeEnabled())
        harness.renderApp("device-login-authorized")

        val path = "user-api-key/revoke"
        val revoke = actions().getValue("撤销本机保存的设备密钥")
        val enter = actions().getValue("使用此登录进入应用")
        fun prompt(): org.telegram.ui.ActionBar.AlertDialog {
            revoke.performClick()
            harness.idleClock(350)
            return fragment.visibleDialog as org.telegram.ui.ActionBar.AlertDialog
        }
        val dialog = prompt()
        harness.renderComposite(".amp/in/artifacts/nativedo/device-login-revoke-confirm.png")
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        harness.idleClock(350)
        assertTrue(site.queriesFor(path).isEmpty() && container.deviceKeyStore.hasKey())

        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponse(path) {
            release.await(15, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse().setResponseCode(403)
        }
        try {
            val confirm = prompt().getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            confirm.performClick()
            confirm.performClick()
            revoke.performClick()
            enter.performClick()
            harness.await("one confirmed revoke") { site.queriesFor(path).size == 1 }
            assertTrue(revoke.isLoading && !revoke.isEnabled && !enter.isEnabled)
            assertTrue(!container.deviceKeyStore.isKeyModeEnabled())
            harness.idleClock(350)
            harness.renderApp("device-login-revoking")
        } finally {
            release.countDown()
        }
        harness.awaitNote("撤销失败")
        assertTrue(container.deviceKeyStore.hasKey() && enter.isEnabled && revoke.isEnabled && !revoke.isLoading)
        assertEquals(1, site.queriesFor(path).size)
        harness.idleClock(350)
        harness.renderApp("device-login-revoke-failed")

        site.serveResponse(path) { MockResponse().setResponseCode(204) }
        prompt().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.awaitNote("设备密钥已撤销")
        harness.await("only reauthorization remains") { actions().keys == setOf(retry) }
        assertEquals(2, site.queriesFor(path).size)
        enter.performClick()
        assertTrue(!container.deviceKeyStore.hasKey() && !container.deviceKeyStore.isKeyModeEnabled())
        harness.idleClock(350)
        harness.renderApp("device-login-revoked")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun browserPreparationIsSingleFlightAndAMissingBrowserAllowsRetry() {
        val container = containerWithNoSession()
        harness.bootApp()
        harness.await("the login gate") { currentFragmentName() == "LoginWebViewFragment" }
        val login = currentFragment() as LoginWebViewFragment
        val button = viewsUnder(login.fragmentView).filterIsInstance<org.telegram.ui.Stories.recorder.ButtonWithCounterView>()
            .single { it.contentDescription == "浏览器授权登录" }
        val app = org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
        app.checkActivities(true)
        try {
            button.performClick()
            assertTrue(button.isLoading)
            harness.awaitNote("无法打开浏览器授权页，请重试")
            assertTrue(!button.isLoading)
            assertNull(container.deviceKeyStore.loadPendingBrowserNonce())
            repeat(12) {
                harness.drawApp()
                harness.idleClock(32)
            }
            harness.renderApp("login-browser-unavailable")
        } finally {
            app.checkActivities(false)
        }
        repeat(2) { button.performClick() }
        assertTrue(button.isLoading)
        harness.await("browser preparation finishes") { !button.isLoading }
        val shell = org.robolectric.Shadows.shadowOf(harness.activity)
        val uri = checkNotNull(shell.nextStartedActivity?.data)
        assertEquals("/user-api-key/new", uri.path)
        assertTrue(uri.getQueryParameter("nonce") == checkNotNull(container.deviceKeyStore.loadPendingBrowserNonce()))
        assertNull(shell.nextStartedActivity)

        button.performClick()
        assertTrue(button.isLoading)
        (login.fragmentView.parent as ViewGroup).removeView(login.fragmentView)
        harness.await("the detached gate releases preparation") { !button.isLoading }
        assertNull(shell.nextStartedActivity)
        harness.assertNoTelegramSideEffects()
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

        harness.bootApp(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
        harness.await("browser login to open feed") { currentFragmentName() == "TopicListFragment" }
        assertEquals("baba", container.sessionStore.snapshot()?.username)
        assertNull(container.deviceKeyStore.loadPendingBrowserNonce())
    }

    @Test
    fun staleColdBrowserReturnStillRunsTheGate() {
        containerWithNoSession()
        val uri = android.net.Uri.parse("discourse://auth_redirect?payload=stale")
        harness.bootApp(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
        harness.await("normal login gate") { currentFragmentName() == "LoginWebViewFragment" }
    }

    /** With session cookies the gate opens the topic list, and the request carries the cookies. */
    @Test
    fun withASessionTheGateOpensTheTopicListAndRequestsCarryTheCookies() {
        val container = containerWithSession()

        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }

        println("gate: fragment = " + currentFragmentName())
        println("gate: cookie header = " + site.lastRequestCookieHeader)
        assertEquals("TopicListFragment", currentFragmentName())

        val cookieHeader = site.lastRequestCookieHeader
        assertNotNull("the request must carry the session cookies", cookieHeader)
        assertTrue("_t must be sent", cookieHeader!!.contains("_t="))
        assertTrue("_forum_session must be sent", cookieHeader.contains("_forum_session="))
        assertTrue("cf_clearance must be sent", cookieHeader.contains("cf_clearance="))

        // The store is the source of truth for the API client, so it must have kept them too.
        assertTrue("the shared jar kept the session", container.cookieJar.hasAuthenticatedCookies())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun probingLoginBackNeitherRewindsHistoryNorStartsSessionCompletion() {
        containerWithNoSession()
        harness.bootApp()
        harness.await("login") { currentFragmentName() == "LoginWebViewFragment" }
        harness.idleClock(600)
        val fragment = currentFragment() as LoginWebViewFragment
        val web = loginWebView()
        val shadow = org.robolectric.Shadows.shadowOf(web)
        shadow.setCanGoBack(true)
        assertTrue(!fragment.onBackPressed(false))
        assertEquals(0, shadow.goBackInvocations)
        fragment.actionBar.backButton.performClick()
        assertEquals(1, shadow.goBackInvocations)
        web.loadUrl(baseUrl)
        android.webkit.CookieManager.getInstance().setCookie(baseUrl, "_t=new-login; Path=/")
        assertTrue(!fragment.onBackPressed(false))
        harness.idleClock(350)
        assertNull(shadow.lastEvaluatedJavascriptCallback)
        fragment.actionBar.backButton.performClick()
        harness.await("only a committed Back asks for identity") { shadow.lastEvaluatedJavascriptCallback != null }
        assertEquals(1, shadow.goBackInvocations)
        harness.assertNoTelegramSideEffects()
    }

    /** Recovery's explicit finish must not disable normal first-login automatic completion. */
    @Test
    fun firstLoginStillCompletesAutomaticallyOnTheSitePage() {
        val container = containerWithNoSession()
        harness.bootApp()
        harness.await("login") { currentFragmentName() == "LoginWebViewFragment" }
        val fragment = currentFragment() as LoginWebViewFragment
        val web = LoginWebViewFragment::class.java.getDeclaredField("webView")
            .apply { isAccessible = true }.get(fragment) as android.webkit.WebView
        harness.await("login navigation") { org.robolectric.Shadows.shadowOf(web).lastLoadedUrl != null }
        assertEquals("first login still opens the login form", baseUrl.trimEnd('/') + "/login",
            org.robolectric.Shadows.shadowOf(web).lastLoadedUrl)
        android.webkit.CookieManager.getInstance().setCookie(baseUrl, "_t=new-login; Path=/")
        web.loadUrl(baseUrl)
        val shadow = org.robolectric.Shadows.shadowOf(web)
        shadow.webViewClient.onPageStarted(web, baseUrl, null)
        shadow.webViewClient.onPageFinished(web, baseUrl)
        shadow.lastEvaluatedJavascriptCallback!!.onReceiveValue(
            org.json.JSONObject.quote("""{"username":"baba","name":"Baba"}"""))
        harness.await("normal login to open the feed") { currentFragmentName() == "TopicListFragment" }
        assertTrue(container.cookieJar.hasAuthenticatedCookies())
        assertEquals("baba", container.sessionStore.snapshot()?.username)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A login can finish while its page is still sliding in, and the layout refuses a new screen
     * for that long. The failures: nothing at all on the screen, for good; the held link lost.
     */
    @Test
    fun aLoginThatFinishesWhileItsPageIsStillOpeningShowsTheApp() {
        containerWithSession()
        val app = harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        fun signInDuringTheAnimation() {
            app.signedOut()
            assertTrue("the login page is still opening",
                harness.topFragment()!!.parentLayout.isTransitionAnimationInProgress)
            assertTrue(app.completeExternalLoginIfGated())
            harness.idleClock(2_000)
            harness.layoutApp()
        }

        signInDuringTheAnimation()
        harness.await("the home list") { currentFragmentName() == "TopicListFragment" && rowCount() == 2 }
        val list = contentListOf(app)!!
        assertTrue("the list is on the screen", list.isShown && list.width > 0)
        var view: Any? = list
        while (view is android.view.View) {
            assertEquals("nothing above the list stays faded: $view", 1f, view.alpha)
            assertEquals("or moved aside: $view", 0f, view.translationX)
            view = view.parent
        }
        harness.renderApp("login-during-its-animation")

        app.signedOut()
        android.app.Activity::class.java.getDeclaredMethod("onNewIntent", android.content.Intent::class.java)
            .apply { isAccessible = true }.invoke(app, android.content.Intent(
                android.content.Intent.ACTION_VIEW, android.net.Uri.parse("nativedo://topic/$TOPIC_ID/1")))
        assertTrue(app.completeExternalLoginIfGated())
        harness.await("the held topic over the home") {
            harness.fragmentStack().map { it.javaClass.simpleName } ==
                listOf("NativeDoMainTabsActivity", "TopicFragment")
        }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Key mode cold start: no cookies in the jar at all, but a stored device key whose probe
     * answers the reader. The gate must still put the root up — the pre-presented root used
     * to key off cookie presence alone, leaving an empty stack (permanent blank screen)
     * behind it. The avatar of failure: probe verifies, gate does nothing, nothing renders.
     */
    @Test
    fun withADeviceKeyTheGateOpensTheTopicListWithoutCookies() {
        val container = containerWithDeviceKey()
        site.serveJson(
            "session/current.json",
            """{"current_user":{"username":"baba","name":"Baba","avatar_template":""}}""",
        )

        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }

        assertEquals("TopicListFragment", currentFragmentName())
        assertEquals("baba", container.sessionStore.snapshot()?.username)
        assertTrue(
            "key mode survives the restore",
            container.deviceKeyStore.isKeyModeEnabled(),
        )
        harness.assertNoTelegramSideEffects()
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

    /**
     * A device key opens only a few routes; everywhere else the site answers it as a guest. The
     * failures: that answer taken for a logout, which throws the key away; a page that does not say
     * what would open it; a web login that a leftover clearance ends before there is an account.
     */
    @Test
    fun aKeyOutlivesAPageItCannotOpenAndAWebLoginTakesOver() {
        val container = containerWithDeviceKey()
        site.serveJson("session/current.json",
            """{"current_user":{"username":"baba","name":"Baba","avatar_template":""}}""")
        var signedIn = false
        site.serveResponse("topics/private-messages/baba.json") {
            if (signedIn) MockResponse().setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("private-messages.json"))
            else MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
                .setBody("""{"errors":["您需要登录才能执行此操作。"],"error_type":"not_logged_in"}""")
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(io.github.baba983.nativedo.messages.PrivateMessagesFragment())
        harness.await("the page to say what opens it") { "网页登录" in rowText() }
        harness.idleClock(600)
        harness.renderApp("device-key-private-messages")
        assertTrue("the key is not the site's to refuse here", container.deviceKeyStore.isKeyModeEnabled())
        assertTrue("and the reader is still signed in",
            container.sessionCoordinator.sessionState.value is AppSessionState.Authenticated)

        val list = contentListOf(harness.activity)!!
        list.clickItem(list.getChildAt(0), list.getChildAdapterPosition(list.getChildAt(0)))
        harness.await("the login page") { currentFragmentName() == "LoginWebViewFragment" }
        val web = loginWebView()
        val cookies = android.webkit.CookieManager.getInstance()
        cookies.setCookie(baseUrl, "cf_clearance=earlier; Path=/")
        finishPage(web, baseUrl)
        harness.idleClock(200)
        assertEquals("a clearance is not an account", "LoginWebViewFragment", currentFragmentName())

        signedIn = true
        cookies.setCookie(baseUrl, "_t=new-login; Path=/")
        // Signing in loads the site again, and that load is what asks the page who it is.
        finishPage(web, baseUrl)
        org.robolectric.Shadows.shadowOf(web).lastEvaluatedJavascriptCallback!!.onReceiveValue(
            org.json.JSONObject.quote("""{"username":"baba","name":"Baba"}"""))
        harness.await("the page the reader came from") { currentFragmentName() == "PrivateMessagesFragment" }
        assertTrue("the web session replaces the key", !container.deviceKeyStore.isKeyModeEnabled())
        harness.await("the messages it could not open before") { "网页登录" !in rowText() && rowCount() > 0 }
        harness.assertNoTelegramSideEffects()
    }

    /** A login page that cannot load is the whole app, so the way to mend it has to be on it. */
    @Test
    fun theLoginPageLeadsToTheNetworkSettingsAndLoadsAgainAfterThem() {
        containerWithNoSession()
        harness.bootApp()
        harness.await("login") { currentFragmentName() == "LoginWebViewFragment" }
        val web = loginWebView()
        val shadow = org.robolectric.Shadows.shadowOf(web)
        harness.await("login navigation") { shadow.lastLoadedUrl != null }
        val login = shadow.lastLoadedUrl
        shadow.webViewClient.onPageStarted(web, login, null)
        shadow.webViewClient.onReceivedHttpError(web, mainFrame(login),
            android.webkit.WebResourceResponse("text/html", "utf-8", 502, "Bad Gateway", emptyMap(), null))
        harness.idleClock(400)
        harness.layoutApp()
        harness.renderApp("login-failed")
        val said = viewsUnder(harness.activity.window.decorView)
            .filterIsInstance<android.widget.TextView>().filter { it.isShown }.map { it.text.toString() }
        assertTrue("the failure is told in the app's language: $said",
            "打不开网页" in said && "网站返回错误 502" in said)
        val panel = viewsUnder(harness.activity.window.decorView)
            .filterIsInstance<org.telegram.ui.ArticleViewer.ErrorContainer>().single()
        val labels = viewsUnder(panel.layout).filterIsInstance<android.widget.TextView>()
        assertTrue(labels.size >= 3 && labels.all { it.currentTextColor == android.graphics.Color.BLACK && it.alpha >= .75f })
        org.telegram.ui.ActionBar.Theme.switchThemeWithReveal(org.telegram.ui.ActionBar.Theme.getTheme("Night"), true, -1, panel)
        harness.idleClock(800)
        assertTrue(labels.all { it.currentTextColor == android.graphics.Color.WHITE })
        shadow.webViewClient.onPageStarted(web, login, null)
        shadow.webViewClient.onReceivedHttpError(web, mainFrame(login),
            android.webkit.WebResourceResponse("text/html", "utf-8", 502, "Bad Gateway", emptyMap(), null))
        harness.idleClock(400)
        harness.renderApp("login-failed-dark")
        assertTrue(labels.all { it.currentTextColor == android.graphics.Color.WHITE })
        panel.buttonView.performClick()
        harness.idleClock(400)
        assertTrue(!panel.isShown)
        web.loadUrl("about:blank")

        val item = viewsUnder(harness.activity.window.decorView)
            .single { it.contentDescription == "网络设置" && it.isShown }
        item.performClick()
        harness.await("the network settings") { currentFragmentName() == "SettingsFragment" }
        harness.idleClock(600)
        harness.layoutApp()
        harness.renderApp("login-network-settings")
        assertTrue(harness.topFragment()!!.onBackPressed(false))
        assertTrue(harness.topFragment()!!.onBackPressed(true))
        val shown = viewsUnder(contentListOf(harness.activity)!!)
            .filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        assertTrue("the network rows: $shown", shown.any { "DoH 解析" in it })
        assertTrue("and nothing that needs a reader: $shown", shown.none { "主题" in it || "退出登录" in it })

        harness.topFragment()!!.finishFragment(false)
        harness.await("the login page to load again") { shadow.lastLoadedUrl == login }
        harness.assertNoTelegramSideEffects()
    }

    private fun loginWebView(): android.webkit.WebView =
        LoginWebViewFragment::class.java.getDeclaredField("webView")
            .apply { isAccessible = true }.get(currentFragment()) as android.webkit.WebView

    private fun finishPage(web: android.webkit.WebView, url: String) {
        web.loadUrl(url)
        val client = org.robolectric.Shadows.shadowOf(web).webViewClient
        client.onPageStarted(web, url, null)
        client.onPageFinished(web, url)
        harness.idleClock(1_000)
    }

    private fun mainFrame(url: String) = object : android.webkit.WebResourceRequest {
        override fun getUrl() = android.net.Uri.parse(url)
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    private fun rowText(): String = contentListOf(harness.activity)?.let { list ->
        viewsUnder(list).filterIsInstance<android.widget.TextView>().joinToString { it.text }
    }.orEmpty()

    private fun viewsUnder(root: android.view.View): List<android.view.View> = listOf(root) +
        ((root as? android.view.ViewGroup)?.let { group ->
            (0 until group.childCount).flatMap { viewsUnder(group.getChildAt(it)) }
        } ?: emptyList())

    // ------------------------------------------------------------------ fixtures

    private fun containerWithDeviceKey(): AppContainer {
        // A prefs-less store keeps the key in memory: the host sandbox has no AndroidKeyStore
        // to seal with, and the gate behavior under test does not depend on the sealing.
        val keyStore = io.github.baba983.nativedo.auth.device.DeviceKeyStore(prefs = null)
        assertTrue(
            "the key stores",
            keyStore.save("KEY-123", "client-1", listOf("session_info"), null, 0),
        )
        NativeDo.setContainerFactory { context ->
            AppContainer(context, baseUrl, null, null, keyStore)
        }
        val container = NativeDo.container(harness.context)
        container.deviceKeyStore.setKeyModeEnabled(true)
        assertTrue(
            "no cookies are present to pre-present the root with",
            !container.cookieJar.hasAuthenticatedCookies(),
        )
        return container
    }

    private fun containerWithNoSession(): AppContainer {
        NativeDo.setContainerFactory { context -> AppContainer(context, baseUrl, null, null) }
        return NativeDo.container(harness.context)
    }

    private fun containerWithSession(): AppContainer {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        return NativeDo.container(harness.context)
    }

    // ------------------------------------------------------------------ shell traversal

    private fun currentFragment(): Any? = harness.visibleFragment()

    private fun currentFragmentName(): String? = harness.visibleFragmentName()

    private fun rowCount(): Int =
        contentListOf(harness.activity)?.adapter?.itemCount ?: 0

    private companion object {
        const val TOPIC_ID = 101L
    }
}
