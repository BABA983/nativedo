package io.github.baba983.nativedo.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.notifications.SystemNotifications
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
import io.github.baba983.nativedo.hooks.NativeDoHooks
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import org.telegram.messenger.ApplicationLoader

/**
 * The app's own topic links: where they resolve, and how a cold start and a warm delivery route
 * through the session gate without opening private content early or stacking the topic twice.
 *
 * <p>The app is not a Telegram client, so no activity of this package may claim a Telegram entry
 * route (`tg`, `tgb`, `tonsite`, `telegram.me`, `telegram.dog`, `t.me`); that is checked through
 * the {@code PackageManager} against the merged manifest, not by reading the XML.</p>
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
internal class DeeplinkRoutingTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serveBootstrap()
        site.serve(1L, "topic-detail.json")
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        resetShellCount()
        NativeDoHooks.resetBrowserHosts()
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        resetShellCount()
        NativeDoHooks.resetBrowserHosts()
        site.stop()
    }

    // ------------------------------------------------------------------ the manifest's routes

    /**
     * No activity of this package claims a Telegram entry route. This is the merged manifest read
     * through the platform resolver: if the removal overrides ever stop applying, the upstream
     * LaunchActivity/ShareActivity filters come back and this goes red.
     */
    @Test
    fun noActivityInThisPackageClaimsATelegramEntryRoute() {
        val telegramRoutes = listOf(
            "tg://resolve?domain=telegram",
            "tgb://open",
            "tonsite://open",
            "https://t.me/telegram",
            "https://telegram.me/telegram",
            "https://telegram.dog/telegram",
        )
        for (url in telegramRoutes) {
            val claimers = claimersInThisPackage(url)
            println("deeplink: $url -> $claimers")
            assertTrue("no activity of this package may claim $url: $claimers", claimers.isEmpty())
        }
    }

    /** The app's own routes resolve to the shell: the site URL and both custom-scheme aliases. */
    @Test
    fun theAppOwnedRoutesResolveToTheShell() {
        val appRoutes = listOf(
            "https://linux.do/t/welcome-to-linux-do/123",
            "https://linux.do/t/123/4",
            "https://linux.do/c/develop/4",
            "https://linux.do/tag/15-tag/15",
            "https://linux.do/tags/c/develop/4/15-tag/15",
            "https://linux.do/chat/c/-/71/9001",
            "nativedo://topic/123",
            "nativedo://topic/123/4",
            "linuxdo://topic/123",
            "linuxdo://topic/123/4",
            "nativedo://linux.do/t/123/4",
        )
        for (url in appRoutes) {
            val names = claimersInThisPackage(url)
            println("deeplink: $url -> $names")
            assertTrue(
                "$url should resolve to the shell, got $names",
                names.any { it.endsWith("NativeDoActivity") },
            )
        }
    }

    // ------------------------------------------------------------------ navigation

    /** A cold start by custom-scheme link opens the topic once the gate has answered. */
    @Test
    fun aColdStartCustomSchemeLinkOpensTheTopicAfterTheGate() {
        val shell = harness.bootApp(viewIntent("nativedo://topic/1/3"))
        harness.await("the linked topic") {
            harness.topFragment()?.javaClass?.simpleName == "TopicFragment"
        }
        harness.layoutApp()
        assertEquals("the cold-start link opened its topic", 1L, topicIdOf(shell))
        assertEquals("on the floor it named", 3, topicFloorOf(shell))
        assertTrue(
            "the tab shell is behind it, so back returns to the feed",
            harness.fragmentStack().any { it.javaClass.simpleName == "NativeDoMainTabsActivity" },
        )
        harness.assertNoTelegramSideEffects()
    }

    /** A cold start by a category's address opens that category over the feed. */
    @Test
    fun aColdStartCategoryLinkOpensTheCategoryOverTheFeed() {
        site.serveFixture("categories.json", "categories.json")
        site.serveFixture("c/domestic-lv1/99/l/latest.json", "category-latest.json")
        harness.bootApp(viewIntent(site.url("c/domestic/domestic-lv1/99")))
        harness.await("the linked category") {
            harness.topFragment()?.javaClass?.simpleName == "TopicListFragment" &&
                harness.topFragment()!!.actionBar.title == "一号水区"
        }
        assertTrue(
            "the tab shell is behind it, so back returns to the feed",
            harness.fragmentStack().any { it.javaClass.simpleName == "NativeDoMainTabsActivity" },
        )
        harness.assertNoTelegramSideEffects()
    }

    /** A link that arrives while signed out stays pending: it opens only after login completes. */
    @Test
    fun aColdStartLinkWhileSignedOutWaitsForLogin() {
        NativeDo.setContainerFactory { context -> AppContainer(context, site.baseUrl, null, null) }
        harness.bootApp(viewIntent("nativedo://topic/1/3"))
        harness.await("the login gate") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        assertFalse(
            "the link did not open private content before the gate let it through",
            harness.fragmentStack().any { it.javaClass.simpleName == "TopicFragment" },
        )

        completeLoginWithTheSite()
        harness.await("the topic the link held") {
            harness.topFragment()?.javaClass?.simpleName == "TopicFragment"
        }
        harness.layoutApp()
        assertEquals("the waiting link opens its topic", 1L, topicIdOf(harness.activity as NativeDoActivity))
        assertEquals("and the floor it named", 3, topicFloorOf(harness.activity as NativeDoActivity))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun onlyTheLastNotificationTappedDuringLoginOpensAfterAuthentication() {
        NativeDo.setContainerFactory { context -> AppContainer(context, site.baseUrl, null, null) }
        val shell = harness.bootApp(tap("chat/c/-/71/9002"))
        harness.await("login before a channel") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        controllerOf(shell).newIntent(tap("t/1/3"))
        recreateShell(shell)
        harness.await("still waiting for login") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        assertTrue(site.requestPaths.none { it.startsWith("chat/") || it.startsWith("t/") })
        completeLoginWithTheSite()
        val restored = harness.activity as NativeDoActivity
        harness.await("last floor after login") { topicIdOf(restored) == 1L && topicFloorOf(restored) == 3 }
        harness.idleClock(500)
        assertEquals(1, harness.fragmentStack().count { it.javaClass.simpleName == "TopicFragment" })
        assertTrue(site.requestPaths.none { it.startsWith("chat/api/channels/71") })
        harness.assertNoTelegramSideEffects()
    }

    private fun tap(path: String, reader: String = "baba") = Intent(SystemNotifications.ACTION_OPEN, Uri.parse(site.url(path)))
        .putExtra(SystemNotifications.EXTRA_READER, reader)

    @Test
    fun aRestoredNotificationKeepsItsNonTopicAddress() {
        site.serveFixture("categories.json", "categories.json")
        site.serveFixture("c/domestic-lv1/99/l/latest.json", "category-latest.json")
        NativeDo.setContainerFactory { context -> AppContainer(context, site.baseUrl, null, null) }
        val shell = harness.bootApp(tap("c/domestic/domestic-lv1/99"))
        harness.await("login") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        recreateShell(shell)
        harness.await("login after recreation") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        assertTrue(site.requestPaths.none { it.startsWith("c/") })
        completeLoginWithTheSite()
        harness.await("the linked category") { harness.topFragment()?.actionBar?.title == "一号水区" }
    }

    @Test
    fun aRestoredNotificationForAnotherReaderDropsItsTarget() {
        NativeDo.setContainerFactory { context -> AppContainer(context, site.baseUrl, null, null) }
        val shell = harness.bootApp(tap("t/1/3", "someone_else"))
        harness.await("login") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        recreateShell(shell)
        harness.await("login after recreation") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        completeLoginWithTheSite()
        harness.await("current reader's notifications") { harness.visibleFragmentName() == "NotificationsFragment" }
        assertTrue(site.requestPaths.none { it.startsWith("t/1") })
    }

    /** A recreation after a cold-start link comes back to exactly one copy of the topic. */
    @Test
    fun aRecreationAfterAColdStartLinkOpensTheTopicOnce() {
        val shell = harness.bootApp(viewIntent("nativedo://topic/1/3"))
        harness.await("the linked topic") {
            harness.topFragment()?.javaClass?.simpleName == "TopicFragment"
        }

        recreateShell(shell)
        harness.await("the restored topic") {
            harness.topFragment()?.javaClass?.simpleName == "TopicFragment"
        }
        harness.layoutApp()
        val topics = harness.fragmentStack().filter { it.javaClass.simpleName == "TopicFragment" }
        assertEquals("the topic is restored exactly once", 1, topics.size)
        assertEquals("and it is the linked topic", 1L, topicIdOf(harness.activity as NativeDoActivity))
        harness.assertNoTelegramSideEffects()
    }

    // ------------------------------------------------------------------ the system's share menu

    /** One entry in the share menu, ours: Telegram's own closes without an account. */
    @Test
    fun onlyTheShellTakesWhatOtherAppsShare() {
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            for (type in listOf("text/plain", "image/png", "video/mp4", "application/pdf")) {
                val names = harness.context.packageManager
                    .queryIntentActivities(Intent(action).setType(type), 0)
                    .filter { it.activityInfo.packageName == harness.context.packageName }
                    .map { it.activityInfo.name.substringAfterLast('.') }
                assertEquals("$action $type", listOf("NativeDoActivity"), names)
            }
        }
    }

    /**
     * A page shared from a browser and a picture beside it land in the form the reader picks, after
     * the draft it already held. The failures: the draft replaced, the title lost, the picture not
     * uploaded, and a file of this app's own, named by the other app, uploaded with the rest.
     */
    @Test
    fun whatAnotherAppSharesIsAddedToTheFormTheReaderPicks() {
        val shell = harness.bootApp()
        harness.await("the topic list") { harness.visibleFragmentName() == "TopicListFragment" }
        val picture = Uri.parse("content://com.example.gallery/shot.png")
        val own = Uri.parse("content://${shell.packageName}.provider/private.png")
        for (uri in listOf(picture, own)) {
            shadowOf(shell.contentResolver).registerInputStream(uri, png().inputStream())
        }
        site.serveJson("uploads.json", """{"id":9,"url":"/uploads/default/original/1X/shot.png",""" +
            """"short_url":"upload://shot.png","original_filename":"shot.png","width":2,"height":2}""")

        fun share(form: String, intent: Intent): io.github.baba983.nativedo.topic.NewTopicFragment {
            controllerOf(shell).newIntent(intent)
            fun choice() = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            harness.await("the choice of forms") { choice()?.isShowing == true }
            val dialog = choice()
            harness.renderComposite(".amp/in/artifacts/nativedo/share-choice.png")
            views(dialog.window!!.decorView).first { v -> io.github.baba983.nativedo.harness.textsOf(v) == listOf(form) && v.hasOnClickListeners() }
                .performClick()
            harness.await(form) { harness.visibleFragmentName() == "NewTopicFragment" }
            return harness.visibleFragment() as io.github.baba983.nativedo.topic.NewTopicFragment
        }
        fun body() = views(shell.window.decorView)
            .filterIsInstance<org.telegram.ui.Components.ChatActivityEnterView>().last().fieldText?.toString().orEmpty()

        val page = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "A page").putExtra(Intent.EXTRA_TEXT, "https://example.com/a")
        share("发新帖", page)
        assertEquals("https://example.com/a", body())
        assertTrue("the page's title is the topic's", "A page" in io.github.baba983.nativedo.harness.textsOf(shell.window.decorView))
        harness.visibleFragment()!!.finishFragment()
        harness.await("the feed again") { harness.visibleFragmentName() == "TopicListFragment" }

        share("发新帖", Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(own, picture)))
        harness.await("the picture's own markup") { "upload://shot.png" in body() }
        assertTrue("the draft is still there, before it: ${body()}", body().startsWith("https://example.com/a"))
        assertEquals("only the other app's file was uploaded", 1, site.requestPaths.count { it == "uploads.json" })
        harness.idleClock(400)
        harness.renderApp("share-new-topic")
        harness.visibleFragment()!!.finishFragment()
        harness.await("the feed again") { harness.visibleFragmentName() == "TopicListFragment" }

        share("写私信", page)
        assertEquals("the message is a form of its own", "https://example.com/a", body())
        harness.assertNoTelegramSideEffects()
    }

    // ------------------------------------------------------------------ helpers

    private fun views(view: android.view.View): List<android.view.View> = listOf(view) +
        ((view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }
            ?: emptyList())

    private fun png(): ByteArray = java.io.ByteArrayOutputStream().also { out ->
        android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
            .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
    }.toByteArray()

    /** The activities of this package the platform resolver reports for [url]. */
    private fun claimersInThisPackage(url: String): List<String> {
        val intent = viewIntent(url)
        return harness.context.packageManager.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName == harness.context.packageName }
            .map { it.activityInfo.name }
    }

    private fun viewIntent(url: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    private fun topicIdOf(shell: NativeDoActivity): Long =
        harness.topFragment()!!.arguments?.getLong("topic_id", 0L) ?: 0L

    private fun topicFloorOf(shell: NativeDoActivity): Int =
        harness.topFragment()!!.arguments?.getInt("floor", 0) ?: 0

    /** Drives the login WebView the way the site's own page does (see ShellRecreationTest). */
    private fun completeLoginWithTheSite() {
        val fragment = harness.visibleFragment() as io.github.baba983.nativedo.auth.LoginWebViewFragment
        val web = io.github.baba983.nativedo.auth.LoginWebViewFragment::class.java
            .getDeclaredField("webView").apply { isAccessible = true }.get(fragment) as android.webkit.WebView
        harness.await("the login page to load") { shadowOf(web).lastLoadedUrl != null }
        CookieManager.getInstance().setCookie(site.baseUrl, "_t=new-login; Path=/")
        CookieManager.getInstance().flush()
        web.loadUrl(site.baseUrl)
        val shadow = shadowOf(web)
        shadow.webViewClient.onPageStarted(web, site.baseUrl, null)
        shadow.webViewClient.onPageFinished(web, site.baseUrl)
        shadow.lastEvaluatedJavascriptCallback!!.onReceiveValue(
            org.json.JSONObject.quote("""{"username":"baba","name":"Baba"}"""),
        )
    }

    private fun recreateShell(shell: NativeDoActivity) {
        val controller = controllerOf(shell)
        val state = Bundle()
        controller.saveInstanceState(state)
        controller.pause().stop().destroy()
        val recreated = withFrameClockHeld {
            Robolectric.buildActivity(NativeDoActivity::class.java).setup(state)
        }
        harness.idle()
        // The replacement window finishes its restore on delayed passes, like the first boot:
        // without them the restored page's transition still counts as in progress.
        recreated.visible()
        harness.idleClock(300)
        harness.activity = recreated.get()
    }

    private fun <T> withFrameClockHeld(block: () -> T): T {
        val paused = org.robolectric.shadows.ShadowChoreographer.isPaused()
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        return try {
            block()
        } finally {
            org.robolectric.shadows.ShadowChoreographer.setPaused(paused)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun controllerOf(activity: Activity): ActivityController<NativeDoActivity> {
        val shadow = shadowOf(activity)
        val field = shadow.javaClass.getDeclaredField("controller").apply { isAccessible = true }
        return field.get(shadow) as ActivityController<NativeDoActivity>
    }

    private fun resetShellCount() {
        runCatching {
            NativeDoActivity::class.java.getDeclaredField("activeInstanceCount")
                .apply { isAccessible = true }.setInt(null, 0)
        }
    }
}
