package io.github.baba983.nativedo.topic

import android.text.style.URLSpan
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.web.DiscourseLinks
import io.github.baba983.nativedo.core.web.DiscourseTopicLink
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.clickMenuItem
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.contentRowCount
import io.github.baba983.nativedo.harness.latestItemOptionsMenu
import io.github.baba983.nativedo.harness.menuItemLabels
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
import io.github.baba983.nativedo.harness.textsOf
import io.github.baba983.nativedo.hooks.NativeDoHooks
import io.github.baba983.nativedo.settings.BrowserSettingsFragment
import io.github.baba983.nativedo.settings.LinkOpenSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController
import org.telegram.ui.ActionBar.ActionBarLayout
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.INavigationLayout
import org.telegram.ui.ArticleViewer
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.LaunchActivity
import org.telegram.ui.web.AddressBarList
import org.telegram.ui.web.BrowserHistory
import org.telegram.ui.web.HistoryFragment
import org.telegram.ui.web.WebActionBar
import org.telegram.ui.web.WebMetadataCache

// Robolectric has no Chromium geolocation database. Without this, Telegram catches
// UnsupportedOperationException before addView and leaves its WebView unattached.
@org.robolectric.annotation.Implements(android.webkit.GeolocationPermissions::class)
internal class ShadowBrowserLocations {
    companion object {
        @JvmStatic @org.robolectric.annotation.Implementation
        fun getInstance(): android.webkit.GeolocationPermissions =
            org.robolectric.shadow.api.Shadow.newInstanceOf(android.webkit.GeolocationPermissions::class.java)
    }

    @org.robolectric.annotation.Implementation
    fun clearAll() = Unit
}

/**
 * A link in a post, pressed while this shell hosts the app.
 *
 * <p>The failure this pins: upstream's `Browser.openUrl` finds its in-app browser through
 * `LaunchActivity`, and this client has none, so the link used to fall through to a custom tab or
 * the system browser - or, on a device without one, to nothing at all. The press has to land in
 * upstream's own `ArticleViewer` sheet on the screen the reader is on, and it must not make the
 * tgnet request (`messages.getWebPage`) upstream would wait on, because that request can never be
 * answered here.</p>
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = ApplicationLoader::class,
    instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowBrowserLocations::class,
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
internal class PostLinkBrowserTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        // The harness uses ApplicationLoader instead of NativeDoApplication.
        LinkOpenSettings.load(org.robolectric.RuntimeEnvironment.getApplication())
        site.start()
        // The post's id and its floor number are deliberately different, neither of them the floor
        // index: a shared floor address has to come from the number (`t/<topic>/<number>`), so a
        // link built from the id - or from the 1-based list position - is caught here.
        val base = org.json.JSONObject(harness.fixture("topic-detail.json"))
        val stream = base.getJSONObject("post_stream")
        val post = stream.getJSONArray("posts").getJSONObject(0)
        post.put("id", POST_ID)
        post.put("post_number", POST_NUMBER)
        post.put("cooked", "<p>Read <a href=\"$LINK\">the linked page</a> first.</p>")
        stream.put("stream", org.json.JSONArray().put(POST_ID))
        site.serveJson("t/$TOPIC_ID.json", base.toString())
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        // Browser transitions hold NotificationCenter.doOnIdle, including the next test's load.
        harness.idleClock(600)
        // A still-started shell would count as a second visible window in the next test.
        runCatching { harness.activity }.getOrNull()?.takeUnless { it.isDestroyed }?.let {
            android.app.Instrumentation().callActivityOnStop(it)
        }
        site.stop()
        // Upstream's browser history is process-wide; a page this test visited must not put the
        // History row in front of the next one. clearHistory is safe when nothing was loaded.
        runCatching { BrowserHistory.clearHistory() }
    }

    // A one-off external launch must not turn into an exception, a custom tab, or a way
    // to forward a site route, intent URI or credentials to another app.
    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun postMenuOpensOnlyExternalWebLinksOnce() {
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Link"))
        harness.await("topic") { rowCount() == 1 }
        harness.layoutApp()
        val cell = laidOutCells().first()
        val once = "在外部浏览器打开一次"
        fun menu(url: String): List<org.telegram.ui.ActionBar.ActionBarMenuSubItem> {
            cell.delegate.didPressUrl(cell, URLSpan(url), true)
            harness.idleClock(500)
            return latestItemOptionsMenu(harness.activity)
        }
        val activity = org.robolectric.Shadows.shadowOf(harness.activity)
        val exceptions = LinkOpenSettings.exceptions(harness.activity).toSet()
        for (target in listOf(LINK, "http://example.org/guide?q=1#part")) {
            val rows = menu(target)
            assertEquals(listOf("打开链接", once, "分享链接", "复制链接"), menuItemLabels(rows))
            if (target == LINK) harness.renderComposite(".amp/in/artifacts/nativedo/post-link-external-once.png")
            clickMenuItem(rows, once)
            harness.idleClock(500)
            val intent = activity.nextStartedActivity
            assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
            assertEquals(target, intent.dataString)
            assertFalse(intent.hasExtra(org.telegram.messenger.support.customtabs.CustomTabsIntent.EXTRA_SESSION))
            assertNull(activity.nextStartedActivity)
        }
        assertTrue(LinkOpenSettings.isInApp(harness.activity))
        assertEquals(exceptions, LinkOpenSettings.exceptions(harness.activity))
        for (target in listOf(site.url("t/123"), site.url("about"), "/t/123", "nativedo://topic/123",
            "intent://example.org", "javascript:void(0)", "https://user@example.org", "https:/example.org")) {
            val rows = menu(target)
            assertEquals(listOf("打开链接", "分享链接", "复制链接"), menuItemLabels(rows))
            clickMenuItem(rows, "复制链接")
            harness.idleClock(500)
        }
        assertNull(activity.nextStartedActivity)
        strictActivityResolution()
        cell.delegate.didPressUrl(cell, URLSpan(LINK), false)
        harness.idleClock(300)
        relaxActivityResolution()
        val layout = NativeDoHooks.getSafeLastFragment()?.parentLayout as? ActionBarLayout
        assertTrue(layout?.getSheetFragment(false)?.getLastSheet() is ArticleViewer.Sheet)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aPostLinkOpensInTheHostsInAppBrowserWithoutWakingTgnet() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        val topic = TopicFragment.forTopic(TOPIC_ID, "Link")
        harness.present(topic)
        harness.await("the topic to load") { rowCount() == 1 }

        val launchInstance = LaunchActivity::class.java.getDeclaredField("instance").apply {
            isAccessible = true
        }
        assertNull(
            "this test is about the case upstream does not handle",
            launchInstance.get(null),
        )

        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        val attemptsBefore = ShadowConnectionsManager.REQUEST_ATTEMPTS
        // Robolectric starts an unresolvable ACTION_VIEW without complaint by default, which would
        // make Browser.openUrl take the "external app" branch this device does not have; strict
        // checking is what a real device does when nothing can handle the link.
        strictActivityResolution()
        harness.drawApp()
        val block = cell.messageObject.richLayout.textBlocks.first { it.text.contains("the linked page") }
        val list = cell.parent as PostListView
        val x = cell.x + cell.textX + block.x + block.layout.getPrimaryHorizontal(block.text.indexOf("linked"))
        val y = cell.y + cell.textY + block.y + block.layout.getLineBottom(0) / 2f
        val down = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
        }
        harness.idleClock(200)

        // Upstream opens the browser on its layout's own sheet fragment, not on the screen behind
        // it; the sheet is what has to be there.
        val layout = NativeDoHooks.getSafeLastFragment()?.parentLayout as? ActionBarLayout
        val sheetFragment = layout?.getSheetFragment(false)
        val sheet = sheetFragment?.getLastSheet() as? ArticleViewer.Sheet
        println("browser: sheet=$sheet hostTabs=${NativeDoHooks.getBottomSheetTabs(harness.activity)}")
        assertTrue(
            "the link did not reach upstream's in-app browser on this screen",
            sheet != null,
        )
        assertTrue(
            "the browser sheet is not on the layout's sheet stack",
            sheetFragment?.sheetsStack?.contains(sheet) == true,
        )
        assertEquals(
            "the browser asked Telegram for the article although tgnet cannot answer",
            attemptsBefore,
            ShadowConnectionsManager.REQUEST_ATTEMPTS,
        )

        // A link pressed inside the browser goes through ArticleViewer.openWebpageUrl; with no
        // tgnet it must load the new page directly instead of waiting on messages.getWebPage.
        val attemptsBeforeNavigation = ShadowConnectionsManager.REQUEST_ATTEMPTS
        sheet!!.getArticleViewer().openWebpageUrl(SECOND_LINK, null, null)
        harness.idle()
        assertEquals(
            "a link pressed inside the browser asked Telegram for the page",
            attemptsBeforeNavigation,
            ShadowConnectionsManager.REQUEST_ATTEMPTS,
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The site's own addresses in a post, tapped as text and as a preview card, open the app's own
     * screens. The failures: a web page instead, a feed asked by a slug the site only knows as a
     * name, a subcategory that loses its tab when the site's categories land, or a title that shows
     * the address's `15-tag` for a name.
     */
    @Test
    fun addressesOfTheSiteOpenTheAppsOwnScreens() {
        site.serveFixture("categories.json", "categories.json")
        site.serveFixture("tags.json", "tags.json")
        site.serveFixture("c/domestic-lv1/99/l/latest.json", "category-latest.json")
        site.serveFixture("tag/15-tag/15/l/latest.json", "tag-latest.json")
        site.serveFixture("tag/%E5%8E%9F%E5%88%9B/l/latest.json", "tag-latest.json")
        site.serveFixture("chat/api/channels/71.json", "chat-channel.json")
        site.serveFixture("chat/api/channels/71/messages.json", "chat-messages.json")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Links"))
        harness.await("the topic to load") { rowCount() == 1 }

        fun opened(address: String, asCard: Boolean = false): org.telegram.ui.ActionBar.BaseFragment {
            val topic = harness.visibleFragment()
            val cell = laidOutCells().first()
            if (asCard) {
                cell.delegate.didPressWebPage(cell, null, site.url(address), false)
            } else {
                cell.delegate.didPressUrl(cell, URLSpan(site.url(address)), false)
            }
            harness.await("a screen for $address") { harness.visibleFragment() !== topic }
            return harness.visibleFragment()!!
        }
        fun back() {
            harness.visibleFragment()!!.finishFragment()
            harness.await("the topic again") { harness.visibleFragment() is TopicFragment }
        }

        val category = opened("c/domestic/domestic-lv1/99?order=views")
        harness.await("the category under its own name") { category.actionBar.title == "一号水区" }
        harness.await("its topics") { rowCount() == 3 }
        val strip = views(category.fragmentView).filterIsInstance<org.telegram.ui.Components.FilterTabsView>().single()
        assertEquals("the strip marks the category in front", 99, strip.currentTabId)
        harness.idleClock(400)
        harness.renderApp("link-category")
        back()

        val tag = opened("tag/15-tag/15", asCard = true)
        harness.await("the tag under its own name") { tag.actionBar.title == "#原创" }
        harness.await("its topics") { rowCount() == 1 }
        back()

        val named = opened("tag/原创")
        harness.await("the tag an older address names") { named.actionBar.title == "#原创" && rowCount() == 1 }
        back()

        val chat = opened("chat/c/-/71/9001")
        assertEquals("ChatChannelFragment", chat.javaClass.simpleName)
        harness.await("the channel read around the message") {
            site.queriesFor("chat/api/channels/71/messages.json").any { "target_message_id=9001" in it }
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun topicAndPostSharingUseSystemChooserWithCanonicalFloorLinks() {
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        val topic = TopicFragment.forTopic(TOPIC_ID, "Share")
        harness.present(topic)
        harness.await("post") { rowCount() == 1 }
        topic.actionBar.createMenu().getItem(1).performClick()
        harness.idle()
        io.github.baba983.nativedo.harness.clickMenuItem(
            io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity), "分享")
        fun sharedUrl(): String? {
            val chooser = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
            val send = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
            assertEquals(android.content.Intent.ACTION_SEND, send.action)
            assertEquals("text/plain", send.type)
            return send.getStringExtra(android.content.Intent.EXTRA_TEXT)
        }
        assertEquals(site.url("t/709"), sharedUrl())
        val cell = laidOutCells().first()
        cell.delegate.didLongPress(cell, 0f, 0f)
        io.github.baba983.nativedo.harness.clickMenuItem(
            io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity), "分享")
        assertEquals(site.url("t/709/$POST_NUMBER"), sharedUrl())
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The browser's own overflow - the action bar above the page - opens Settings and History and
     * returns, the way the reader does it: open, dismiss, reopen, and back through both.
     *
     * <p>The failure this pins: {@code ArticleViewer.openWebSettings} hands the sheet to upstream's
     * {@code BaseFragment.showAsSheet}, which unconditionally added the new sheet's layout to
     * {@code LaunchActivity.instance.sheetFragmentsStack} and removed it again on dismiss. This
     * client is hosted by {@code NativeDoActivity}, so that static instance is null and the tap
     * crashed with a NullPointerException instead of opening the screen. The sheet has to open on
     * the host's own per-activity stack and be removed again when it is dismissed, on a repeat, and
     * for History (the same {@code showAsSheet} call), without any Telegram network or database
     * activity.</p>
     */
    @Test
    fun theBrowserOverflowOpensSettingsAndHistoryAndReturns() {
        val actionBar = webActionBar(openBrowser())
        assertNull("this test is about the host that is not a LaunchActivity", launchInstance())

        // Settings: open, dismiss, reopen. The stack has to be empty after each dismissal, or the
        // host is leaking sheets the second open would then trip over.
        openOverflow(actionBar)
        clickMenuItem(latestItemOptionsMenu(harness.activity), LocaleController.getString(org.telegram.messenger.R.string.Settings))
        harness.idle()
        assertNotNull(
            "the Settings row did not open the browser settings sheet",
            hostedFragment(BrowserSettingsFragment::class.java),
        )
        dismissLatestSheet()
        assertTrue("the dismissed settings sheet was left on the host's stack", sheetStack().isEmpty())

        openOverflow(actionBar)
        clickMenuItem(latestItemOptionsMenu(harness.activity), LocaleController.getString(org.telegram.messenger.R.string.Settings))
        harness.idle()
        assertNotNull("the settings sheet did not reopen", hostedFragment(BrowserSettingsFragment::class.java))
        dismissLatestSheet()
        assertTrue(sheetStack().isEmpty())

        // History: a visited page is what puts the row there (upstream hides it with no history);
        // it opens through the very same showAsSheet call and must not crash either.
        BrowserHistory.pushHistory(historyEntry(LINK))
        openOverflow(actionBar)
        clickMenuItem(latestItemOptionsMenu(harness.activity), LocaleController.getString(org.telegram.messenger.R.string.WebHistory))
        harness.idle()
        assertNotNull("the History row did not open the history sheet", hostedFragment(HistoryFragment::class.java))
        dismissLatestSheet()
        assertTrue("the dismissed history sheet was left on the host's stack", sheetStack().isEmpty())

        harness.assertNoTelegramSideEffects()
    }

    private fun settingsHistory(sheet: ArticleViewer.Sheet): HistoryFragment {
        BrowserHistory.pushHistory(historyEntry(SECOND_LINK).apply {
            id = 321L
            meta.sitename = "Saved title"
        })
        openOverflow(webActionBar(sheet))
        clickMenuItem(latestItemOptionsMenu(harness.activity), LocaleController.getString(org.telegram.messenger.R.string.Settings))
        harness.idleClock(600)
        val settings = hostedFragment(BrowserSettingsFragment::class.java) as BrowserSettingsFragment
        val list = settings.listView
        val adapter = list.adapter as org.telegram.ui.Components.UniversalAdapter
        list.clickItem(list, (0 until adapter.itemCount).first { adapter.getItem(it).text == "查看浏览历史" })
        harness.idleClock(600)
        return hostedFragment(HistoryFragment::class.java) as HistoryFragment
    }

    private fun chooseHistory(history: HistoryFragment) {
        val list = history.listView
        val adapter = list.adapter as org.telegram.ui.Components.UniversalAdapter
        list.clickItem(list, (0 until adapter.itemCount).first {
            (adapter.getItem(it).object2 as? BrowserHistory.Entry)?.url == SECOND_LINK
        })
        harness.idleClock(700)
        assertTrue(sheetStack().isEmpty())
    }

    @Test fun settingsHistoryReturnsMetadataToTheSameWebViewAndClosesBothScreens() {
        val sheet = openBrowser()
        val web = checkNotNull(sheet.articleViewer.lastWebView)
        val before = ArticleViewer.activeSheets.toSet()
        chooseHistory(settingsHistory(sheet))
        assertEquals(before, ArticleViewer.activeSheets)
        assertSame(web, sheet.articleViewer.lastWebView)
        assertEquals(SECOND_LINK, web.url)
        assertEquals("Saved title", web.lastSiteName)
        harness.assertNoTelegramSideEffects()
    }

    @Test fun settingsHistoryCannotReopenAReleasedViewer() {
        val sheet = openBrowser()
        val history = settingsHistory(sheet)
        sheet.release()
        val before = ArticleViewer.activeSheets.toSet()
        chooseHistory(history)
        assertEquals(before, ArticleViewer.activeSheets)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The browser overflow's Share row goes to Android's own chooser, not Telegram's {@code
     * ShareAlert} (which would send the link as a Telegram message), and the saved-message rows are
     * not offered: their backing store is Telegram's Saved Messages and the server round trip
     * behind {@code ArticleViewer.addBookmark}, neither of which exists in this host.
     */
    @Test
    fun theBrowserOverflowSharesThroughTheSystemChooserAndHidesSavedMessages() {
        val actionBar = webActionBar(openBrowser())
        openOverflow(actionBar)
        val rows = latestItemOptionsMenu(harness.activity)
        val labels = menuItemLabels(rows)
        assertTrue("the browser overflow did not open", labels.isNotEmpty())
        assertFalse(
            "Telegram's bookmark-this-page entry is still offered",
            labels.contains(LocaleController.getString(org.telegram.messenger.R.string.WebBookmark)),
        )
        assertFalse(
            "Telegram's saved-messages list is still offered",
            labels.contains(LocaleController.getString(org.telegram.messenger.R.string.WebBookmarks)),
        )
        assertTrue(
            "the Settings row is still offered",
            labels.contains(LocaleController.getString(org.telegram.messenger.R.string.Settings)),
        )

        clickMenuItem(rows, LocaleController.getString(org.telegram.messenger.R.string.ShareFile))
        harness.idle()
        val chooser = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
        assertNotNull("the Share row did not reach the system chooser", chooser)
        assertEquals(android.content.Intent.ACTION_CHOOSER, chooser!!.action)
        val send = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals(android.content.Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertTrue(
            "the shared address is empty",
            !send.getStringExtra(android.content.Intent.EXTRA_TEXT).isNullOrEmpty(),
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The four addresses the site gives a topic - bare id, id with a floor, slug with an id, and
     * slug with an id and a floor - read the same way the site routes them, and a link that only
     * looks like the site's is refused rather than guessed at.
     */
    @Test
    fun theDiscourseLinkReadsEverySiteShapeAndRefusesAnotherOrigin() {
        val base = "https://linux.do/"
        assertEquals(DiscourseTopicLink(101L, 0), DiscourseLinks.topicLink("https://linux.do/t/101", base))
        assertEquals(DiscourseTopicLink(101L, 3), DiscourseLinks.topicLink("https://linux.do/t/101/3", base))
        assertEquals(
            DiscourseTopicLink(101L, 0),
            DiscourseLinks.topicLink("https://linux.do/t/welcome-to-linux-do/101", base),
        )
        assertEquals(
            DiscourseTopicLink(101L, 3),
            DiscourseLinks.topicLink("https://linux.do/t/welcome-to-linux-do/101/3", base),
        )
        assertNull(DiscourseLinks.topicLink("https://evil.example.com/t/101/3", base))
    }

    @Test
    fun onlyTheForegroundCustomTabOwnerReleasesItsBrowserConnection() {
        val browser = org.telegram.messenger.browser.Browser::class.java
        val provider = browser.getDeclaredField("customTabsPackageToBind").apply { isAccessible = true }
        val saved = provider.get(null)
        provider.set(null, "example.browser")
        val first = harness.bootApp()
        val app = org.robolectric.Shadows.shadowOf(first.application)
        fun bindings() = app.boundServiceConnections.filterIsInstance<org.telegram.messenger.support.customtabs.CustomTabsServiceConnection>()
        val instrumentation = android.app.Instrumentation()
        try {
            harness.await("feed") { rowCount() == 2 }
            val settings = BrowserSettingsFragment()
            harness.present(settings)
            assertTrue(bindings().isEmpty())
            tapSetting(settings, "自定义标签页")
            val pending = bindings().single()
            LinkOpenSettings.setMode(first, LinkOpenSettings.Mode.CUSTOM_TAB)
            assertSame(pending, bindings().single())
            tapSetting(settings, "外部浏览器")
            assertTrue(bindings().isEmpty())
            instrumentation.callActivityOnStop(first)
            LinkOpenSettings.setMode(first, LinkOpenSettings.Mode.CUSTOM_TAB)
            assertTrue(bindings().isEmpty())
            instrumentation.callActivityOnStart(first)
            val original = bindings().single()
            val second = org.robolectric.Robolectric.buildActivity(first.javaClass).create().start()
            try {
                val replacement = bindings().single()
                assertTrue(replacement !== original)
                instrumentation.callActivityOnStop(second.get())
                assertTrue("the first window is still visible", bindings().single() !== replacement)
                instrumentation.callActivityOnStart(second.get())
                LinkOpenSettings.setMode(first, LinkOpenSettings.Mode.IN_APP)
                assertTrue(bindings().isEmpty())
                LinkOpenSettings.setMode(first, LinkOpenSettings.Mode.CUSTOM_TAB)
                val current = bindings().single()
                instrumentation.callActivityOnStop(first)
                assertSame(current, bindings().single())
            } finally {
                second.stop().destroy()
            }
            assertTrue(bindings().isEmpty())
        } finally {
            provider.set(null, saved)
            LinkOpenSettings.setMode(first, LinkOpenSettings.Mode.IN_APP)
            instrumentation.callActivityOnStart(first)
        }
    }

    @Test
    fun browserPickerCompletesOnlyTheRequestingPage() {
        val web = checkNotNull(openBrowser().articleViewer.lastWebView)
        val client = org.robolectric.Shadows.shadowOf(web as android.webkit.WebView).webChromeClient
        val host = org.robolectric.Shadows.shadowOf(harness.activity)
        val picked = android.net.Uri.parse("content://example.com/photo")
        val replies = mutableListOf<List<android.net.Uri>?>()
        fun choose(): android.content.Intent {
            val params = object : android.webkit.WebChromeClient.FileChooserParams() {
                override fun getMode() = MODE_OPEN_MULTIPLE
                override fun getAcceptTypes() = arrayOf("image/*")
                override fun isCaptureEnabled() = false
                override fun getTitle() = null
                override fun getFilenameHint() = null
                override fun createIntent() = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT)
            }
            assertTrue(client.onShowFileChooser(web, { replies += it?.toList() }, params))
            return host.nextStartedActivityForResult.intent
        }
        val files = android.content.ClipData.newRawUri("images", picked)
        files.addItem(android.content.ClipData.Item(android.net.Uri.parse("content://example.com/second")))
        host.receiveResult(choose(), android.app.Activity.RESULT_OK, android.content.Intent().apply { clipData = files })
        assertEquals(listOf(picked, files.getItemAt(1).uri), replies.single())
        host.receiveResult(choose(), android.app.Activity.RESULT_CANCELED, null)
        val stale = choose()
        web.loadUrl(SECOND_LINK)
        host.receiveResult(stale, android.app.Activity.RESULT_OK, android.content.Intent().setData(picked))
        assertEquals(listOf(null, null), replies.drop(1))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun microphoneRequiresSameOriginAndBothApprovals() {
        val web: android.webkit.WebView = checkNotNull(openBrowser().articleViewer.lastWebView)
        val client = org.robolectric.Shadows.shadowOf(web).webChromeClient
        val host = org.robolectric.Shadows.shadowOf(harness.activity)
        val mic = android.Manifest.permission.RECORD_AUDIO
        org.robolectric.Shadows.shadowOf(harness.activity.application).denyPermissions(mic)
        val answers = mutableListOf<Boolean>()
        fun ask(origin: String = "https://example.com/") = object : android.webkit.PermissionRequest() {
            override fun getOrigin() = android.net.Uri.parse(origin)
            override fun getResources() = arrayOf(RESOURCE_AUDIO_CAPTURE)
            override fun grant(resources: Array<String>) { answers.add(true) }
            override fun deny() { answers.add(false) }
        }.also { client.onPermissionRequest(it) }
        fun approve() {
            val dialog = ShadowDialog.getLatestDialog() as org.telegram.ui.ActionBar.AlertDialog
            assertTrue(dialog.isShowing)
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            harness.idleClock(400)
        }
        fun system(result: Int) {
            assertEquals(listOf(mic), host.lastRequestedPermission.requestedPermissions.toList())
            // Dispatch through Activity: a direct callback leaves Android's permission dialog
            // marked as outstanding and the next request gets an immediate empty result.
            val data = android.content.Intent()
                .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES", arrayOf(mic))
                .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS", intArrayOf(result))
            android.app.Activity::class.java.getDeclaredMethod("dispatchRequestPermissionsResult",
                Integer.TYPE, android.content.Intent::class.java).apply { isAccessible = true }
                .invoke(harness.activity, host.lastRequestedPermission.requestCode, data)
        }
        ask("https://example.com:444/")
        assertEquals(listOf(false), answers)
        ask()
        approve()
        assertEquals(1, answers.size)
        system(android.content.pm.PackageManager.PERMISSION_DENIED)
        assertEquals(listOf(false, false), answers)
        ask()
        approve()
        system(android.content.pm.PackageManager.PERMISSION_GRANTED)
        assertEquals(listOf(false, false, true), answers)
        val cancelled = ask()
        approve()
        client.onPermissionRequestCanceled(cancelled)
        system(android.content.pm.PackageManager.PERMISSION_GRANTED)
        ask()
        approve()
        web.loadUrl(SECOND_LINK)
        system(android.content.pm.PackageManager.PERMISSION_GRANTED)
        assertEquals(listOf(false, false, true, false), answers)
        harness.assertNoTelegramSideEffects()
    }

    // A second shell owns the global fragment, not links or popups from the first shell.
    @Test
    fun linksAndPopupsStayInTheirOriginatingWindow() {
        val first = harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        val layout = NativeDoHooks.getSafeLastFragment().parentLayout as ActionBarLayout
        val second = org.robolectric.Robolectric.buildActivity(first.javaClass).setup().visible()
        try {
            harness.await("second shell") { NativeDoHooks.getSafeLastFragment()?.parentActivity === second.get() }
            val other = NativeDoHooks.getSafeLastFragment().parentLayout as ActionBarLayout
            assertTrue(org.telegram.messenger.browser.Browser.openInTelegramBrowser(first, LINK, null))
            harness.idleClock(800)
            val fragment = checkNotNull(layout.getSheetFragment(false))
            val sheet = fragment.sheetsStack.single() as ArticleViewer.Sheet
            val web: android.webkit.WebView = checkNotNull(sheet.articleViewer.lastWebView)
            val transport = web.WebViewTransport()
            val reply = android.os.Handler(android.os.Looper.getMainLooper()).obtainMessage(1, transport)
            assertTrue(org.robolectric.Shadows.shadowOf(web).webChromeClient.onCreateWindow(web, false, true, reply))
            val popup = fragment.sheetsStack.last() as ArticleViewer.Sheet
            assertTrue(popup !== sheet)
            assertSame(popup.articleViewer.lastWebView, transport.webView)
            assertTrue(other.getSheetFragment(false)?.sheetsStack.isNullOrEmpty())
            harness.idleClock(800)
        } finally {
            second.pause().stop().destroy()
        }
        assertEquals(2, layout.getSheetFragment(false).sheetsStack.size)
    }

    @Test
    fun destroyingTheWindowReleasesItsIndependentSheetAndWebView() {
        val sheet = openBrowser()
        val viewer = sheet.articleViewer
        val web: android.webkit.WebView = checkNotNull(viewer.lastWebView)
        harness.activity.onConfigurationChanged(android.content.res.Configuration(harness.activity.resources.configuration).apply {
            orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE
        })
        assertFalse(org.robolectric.Shadows.shadowOf(web).wasDestroyCalled())
        val loader = checkNotNull(viewer.pages[0].loadInstant())
        assertTrue(viewer in ArticleViewer.activeSheets)
        destroyWindow()
        assertFalse(viewer in ArticleViewer.activeSheets)
        assertTrue(viewer.pagesStack.isEmpty())
        assertTrue(org.robolectric.Shadows.shadowOf(web).wasDestroyCalled())
        assertNull(viewer.pages[0].currentInstantLoader)
        assertTrue(loader.isDone)
    }

    @Test
    fun minimizedWebViewBelongsToItsTabUntilClosed() {
        val sheet = openBrowser()
        val web: android.webkit.WebView = checkNotNull(sheet.articleViewer.lastWebView)
        val tabs = checkNotNull(NativeDoHooks.getBottomSheetTabs(harness.activity))
        // Use the overlay's ownership handoff without the device-only hardware preview capture.
        val tab = sheet.saveState()
        tabs.pushTab(tab)
        sheet.release()
        try {
            destroyWindow()
            assertTrue(tab in tabs.getTabs())
            assertFalse(org.robolectric.Shadows.shadowOf(web).wasDestroyCalled())
        } finally {
            tabs.removeTab(tab, true)
        }
        assertTrue(org.robolectric.Shadows.shadowOf(web).wasDestroyCalled())
    }

    private fun destroyWindow() {
        android.app.Instrumentation().apply {
            callActivityOnPause(harness.activity)
            callActivityOnStop(harness.activity)
            callActivityOnDestroy(harness.activity)
        }
    }

    @Test
    fun sameAddressReloadRetiresTheReaderBeforeOldJavascriptReturns() {
        val page = openBrowser().articleViewer.pages[0]
        val web: android.webkit.WebView = checkNotNull(page.webView)
        val shadow = org.robolectric.Shadows.shadowOf(web)
        val old = checkNotNull(page.loadInstant())
        val reply = checkNotNull(shadow.lastEvaluatedJavascriptCallback)
        assertFalse(old.isDone)
        shadow.webViewClient.onPageStarted(web, LINK, null)
        assertTrue(old.isDone)
        assertNull(page.currentInstantLoader)
        val fresh = checkNotNull(page.loadInstant())
        assertTrue(fresh !== old)
        reply.onReceiveValue("\"<html>previous document</html>\"")
        assertNull(old.webPage)
        assertSame(fresh, page.currentInstantLoader)
        assertFalse(fresh.isDone)
        fresh.cancel()
    }

    // Failure modes: a host overflow waits forever on Telegram or on a missing JS callback;
    // retry/cancel resurrects a dead page or attempts to cancel a nonexistent tgnet request.
    @Test
    fun localReadingFailureAndCancellationFinishWithoutTelegram() {
        val sheet = openBrowser()
        val pages = ArticleViewer::class.java.getDeclaredField("pages").apply { isAccessible = true }
            .get(sheet.getArticleViewer()) as Array<*>
        val page = pages[0] as ArticleViewer.PageLayout
        val before = ShadowConnectionsManager.REQUEST_ATTEMPTS
        openOverflow(webActionBar(sheet))
        val loader = checkNotNull(page.currentInstantLoader)
        harness.idleClock(16_000, slice = 1_000)
        assertTrue(loader.isDone)
        assertNull(loader.webPage)
        loader.retryLocal(page.webView)
        loader.cancel()
        loader.recycle()
        harness.idleClock(16_000, slice = 1_000)
        assertTrue(loader.isDone)
        assertNull(loader.webPage)
        assertEquals(before, ShadowConnectionsManager.REQUEST_ATTEMPTS)
        harness.assertNoTelegramSideEffects()
    }

    private fun tapSetting(settings: BrowserSettingsFragment, label: String) {
        val list = settings.listView
        val adapter = list.adapter as org.telegram.ui.Components.UniversalAdapter
        val position = (0 until adapter.itemCount).first { adapter.getItem(it).text?.toString() == label }
        list.scrollToPosition(position)
        harness.layoutApp()
        list.clickItem(checkNotNull(list.layoutManager!!.findViewByPosition(position)), position)
        harness.idleClock(400)
    }

    // The delayed writer must not restore a visit after clear. Force a disk read both before
    // and after clearing so an empty in-memory list or a broken writer cannot pass this test.
    @Test
    fun delayedHistorySaveDoesNotRestoreClearedVisitsOnReload() {
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        val settings = BrowserSettingsFragment()
        harness.present(settings)
        harness.await("initial history load") { BrowserHistory.historyLoaded }
        fun reloadAfterSave(): List<String> {
            harness.idleClock(1_100)
            val drained = java.util.concurrent.atomic.AtomicBoolean()
            org.telegram.messenger.Utilities.globalQueue.postRunnable { drained.set(true) }
            harness.await("history writer drained") { drained.get() }
            BrowserHistory.historyLoaded = false
            BrowserHistory.preloadHistory()
            harness.await("history read from disk") { BrowserHistory.historyLoaded }
            return BrowserHistory.getHistory().map { it.url }
        }
        BrowserHistory.pushHistory(historyEntry(LINK))
        assertEquals(listOf(LINK), reloadAfterSave())
        tapSetting(settings, "清除浏览历史")
        // Hold a serialized snapshot on the same queue as BrowserHistory's writer.
        val file = BrowserHistory.getHistoryFile()
        val serialized = file.readBytes()
        val write = java.util.concurrent.CountDownLatch(1)
        org.telegram.messenger.Utilities.globalQueue.postRunnable {
            if (write.await(10, java.util.concurrent.TimeUnit.SECONDS)) file.writeBytes(serialized)
        }
        try {
            (ShadowDialog.getLatestDialog() as org.telegram.ui.ActionBar.AlertDialog)
                .getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        } finally {
            write.countDown()
        }
        assertTrue(BrowserHistory.getHistory().isEmpty())
        assertTrue(reloadAfterSave().isEmpty())
        BrowserHistory.pushHistory(historyEntry(SECOND_LINK))
        assertEquals(listOf(SECOND_LINK), reloadAfterSave())
    }

    // Failure modes: the external choice still launches a custom tab, an exception matches a
    // lookalike host, history keeps recording after opt-out, or cache cleanup signs the reader out.
    @Test
    fun browserSettingsControlRoutingHistoryAndIsolatedCache() {
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        val settings = BrowserSettingsFragment()
        harness.present(settings)
        val list = settings.listView
        fun tap(label: String) = tapSetting(settings, label)
        fun confirm() {
            (ShadowDialog.getLatestDialog() as org.telegram.ui.ActionBar.AlertDialog)
                .getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            harness.idleClock(400)
        }
        fun engines() = views(ShadowDialog.getLatestDialog().window!!.decorView)
            .filterIsInstance<org.telegram.ui.Cells.RadioColorCell>()
        tap("自定义标签页")
        org.telegram.messenger.browser.Browser.openUrl(harness.activity, LINK)
        val custom = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
        assertEquals(LINK, custom.dataString)
        assertTrue(custom.hasExtra(org.telegram.messenger.support.customtabs.CustomTabsIntent.EXTRA_SESSION))
        tap("外部浏览器")
        LinkOpenSettings.load(harness.activity)
        org.telegram.messenger.browser.Browser.openUrl(harness.activity, LINK)
        val external = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
        assertEquals(LINK, external.dataString)
        assertTrue(external.getBooleanExtra(android.provider.Browser.EXTRA_CREATE_NEW_TAB, false))
        tap("添加域名例外")
        views(ShadowDialog.getLatestDialog().window!!.decorView).filterIsInstance<android.widget.EditText>()
            .single().setText("WWW.Example.COM")
        confirm()
        LinkOpenSettings.load(harness.activity)
        assertTrue(NativeDoHooks.isWebBrowserOpenInApp(LINK, false))
        assertFalse(NativeDoHooks.isWebBrowserOpenInApp("https://example.com.evil.test/", false))
        harness.renderApp("browser-domain-exceptions")
        tap("example.com")
        assertTrue(NativeDoHooks.isWebBrowserOpenInApp(LINK, false))
        harness.renderComposite(".amp/in/artifacts/nativedo/browser-remove-domain.png")
        clickMenuItem(latestItemOptionsMenu(harness.activity), "移除")
        harness.idleClock(400)
        assertFalse(NativeDoHooks.isWebBrowserOpenInApp(LINK, false))
        tap("搜索引擎")
        engines()[1].performClick()
        harness.idleClock(400)
        val engine = org.telegram.ui.web.SearchEngine.getSearchEngines()[1]
        assertEquals(engine.getSearchURL("a b"), org.telegram.ui.web.SearchEngine.getCurrent().getSearchURL("a b"))
        tap("搜索引擎")
        assertEquals(listOf(1), engines().indices.filter { engines()[it].isChecked })
        harness.renderComposite(".amp/in/artifacts/browser-engine.png")
        confirm()
        assertEquals(engine, org.telegram.ui.web.SearchEngine.getCurrent())
        val available = org.telegram.ui.web.SearchEngine.getSearchEngines()
        val saved = available.toList()
        try {
            available.clear()
            tap("搜索引擎")
            assertTrue(ShadowDialog.getLatestDialog().isShowing)
            assertTrue(engines().isEmpty())
        } finally {
            available.addAll(saved)
        }
        ShadowDialog.getLatestDialog().dismiss()
        harness.idleClock(400)
        assertEquals(engine, org.telegram.ui.web.SearchEngine.getCurrent())
        assertNull(NativeDoHooks.browserSuggestionInput("draft"))
        // The tapped switch must respond before the next layout, without a full list reload.
        val suggestions = views(list).filterIsInstance<org.telegram.ui.Cells.TextCheckCell>()
            .single { "地址栏搜索建议" in textsOf(it) }
        assertFalse(suggestions.isChecked)
        list.clickItem(suggestions, list.getChildAdapterPosition(suggestions))
        assertTrue(suggestions.isChecked)
        harness.idleClock(400)
        harness.renderApp("browser-suggestions-on")
        LinkOpenSettings.load(harness.activity)
        assertEquals("draft", NativeDoHooks.browserSuggestionInput("draft"))
        val chatSize = org.telegram.messenger.SharedConfig.fontSize
        val slider = views(list).filterIsInstance<org.telegram.ui.Cells.SlideIntChooseView>().single()
        val seek = views(slider).filterIsInstance<org.telegram.ui.Components.SeekBarView>().single()
        for ((fraction, expected) in listOf(0f to 12, 1f to 30, 1f / 3 to 18)) {
            seek.delegate.onSeekBarDrag(true, fraction)
            assertEquals(expected, org.telegram.messenger.SharedConfig.ivFontSize)
        }
        assertEquals(chatSize, org.telegram.messenger.SharedConfig.fontSize)
        AddressBarList.pushRecentSearch(harness.activity, "saved")
        BrowserHistory.pushHistory(historyEntry(LINK))
        tap("保存浏览历史")
        LinkOpenSettings.load(harness.activity)
        AddressBarList.pushRecentSearch(harness.activity, "private")
        assertEquals(listOf("saved"), AddressBarList.getRecentSearches(harness.activity))
        assertEquals("draft", NativeDoHooks.browserSuggestionInput("draft"))
        tap("地址栏搜索建议")
        assertNull(NativeDoHooks.browserSuggestionInput("draft"))
        BrowserHistory.pushHistory(historyEntry(SECOND_LINK).apply { id = 2L })
        assertEquals(listOf(LINK), BrowserHistory.getHistory().map { it.url })
        tap("查看浏览历史")
        harness.await("history") { harness.visibleFragment() is HistoryFragment }
        harness.visibleFragment()!!.finishFragment()
        harness.await("browser settings") { harness.visibleFragment() === settings }
        tap("清除浏览历史")
        confirm()
        assertTrue(BrowserHistory.getHistory().isEmpty())
        assertTrue(AddressBarList.getRecentSearches(harness.activity).isEmpty())
        val cookies = android.webkit.CookieManager.getInstance()
        cookies.setCookie(site.baseUrl, "_t=test-session")
        val cache = WebMetadataCache.getInstance()
        cache.save(WebMetadataCache.WebMetadata().apply { domain = "example.com" })
        assertNotNull(cache.get("example.com"))
        tap("清除网站信息缓存")
        confirm()
        harness.await("website metadata removed") { cache.get("example.com") == null }
        assertTrue(cookies.getCookie(site.baseUrl)?.contains("_t=test-session") == true)
        harness.renderApp("browser-reading-and-privacy")
        harness.assertNoTelegramSideEffects()
    }

    private fun rowCount(): Int = contentRowCount(harness)

    private fun views(view: android.view.View): List<android.view.View> = listOf(view) +
        ((view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }
            ?: emptyList())

    /**
     * Makes Robolectric's instrumentation throw for an intent nothing resolves, the way a device
     * with no matching app does.
     */
    private fun strictActivityResolution() {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .checkActivities(true)
    }

    private fun laidOutCells(): List<ChatMessageCell> {
        val list = listView() ?: return emptyList()
        return (0 until list.childCount)
            .map { list.getChildAt(it) }
            .filterIsInstance<ChatMessageCell>()
    }

    private fun listView(): RecyclerListView? = contentListOf(harness.activity)

    // ------------------------------------------------------------- browser overflow helpers

    /**
     * Drives the shipped flow up to the in-app browser: the feed, a topic, a link pressed in a
     * post. Returns the browser sheet on the shell's layout, the way `ArticleViewer` presents it.
     */
    private fun openBrowser(): ArticleViewer.Sheet {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Link"))
        harness.await("the topic to load") { rowCount() == 1 }
        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        strictActivityResolution()
        cell.delegate.didPressUrl(cell, URLSpan(LINK), false)
        harness.idleClock(200)
        // The press is over; a later startActivity (the share chooser) is a real one, and strict
        // checking would make Robolectric refuse the chooser that has no registered handler.
        relaxActivityResolution()
        val layout = NativeDoHooks.getSafeLastFragment()?.parentLayout as? ActionBarLayout
        val sheet = layout?.getSheetFragment(false)?.getLastSheet() as? ArticleViewer.Sheet
            ?: throw AssertionError("the link did not reach the in-app browser")
        val pages = ArticleViewer::class.java.getDeclaredField("pages").apply { isAccessible = true }
            .get(sheet.getArticleViewer()) as Array<*>
        // WebView loading is deferred until the browser sheet's transition finishes.
        harness.idleClock(600)
        harness.await("the browser's web page to load its address") {
            (pages[0] as ArticleViewer.PageLayout).webView?.url == LINK
        }
        harness.layoutApp()
        harness.drawApp()
        harness.idleClock(400)
        val web = checkNotNull(sheet.articleViewer.lastWebView)
        assertTrue("browser attached=${web.isAttachedToWindow}, size=${web.width}x${web.height}, shown=${sheet.isShown}",
            web.isAttachedToWindow && sheet.isShown)
        return sheet
    }

    /** The browser's own action bar, whose overflow is the menu this test drives. */
    private fun webActionBar(sheet: ArticleViewer.Sheet): WebActionBar {
        val field = ArticleViewer::class.java.getDeclaredField("actionBar").apply { isAccessible = true }
        return field.get(sheet.getArticleViewer()) as WebActionBar
    }

    /** Opens the browser's overflow the way the reader taps it. */
    private fun openOverflow(actionBar: WebActionBar) {
        actionBar.menuButton.performClick()
        harness.idle()
    }

    /** The sheets the shell has opened through `BaseFragment.showAsSheet`, on its own stack. */
    private fun sheetStack(): List<INavigationLayout> = NativeDoHooks.sheetFragmentsStack(harness.activity).orEmpty()

    /** The hosted fragment of [clazz] among the shell's open sheets, or null. */
    private fun hostedFragment(clazz: Class<*>): BaseFragment? =
        sheetStack().asSequence()
            .flatMap { it.fragmentStack.asSequence() }
            .firstOrNull { clazz.isInstance(it) }

    /** Dismisses the sheet just shown, through the same dialog dismiss the reader's Back uses. */
    private fun dismissLatestSheet() {
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue("no bottom sheet was shown", dialog is BottomSheet && dialog.isShowing)
        dialog!!.dismiss()
        harness.idle()
    }

    private fun launchInstance(): Any? =
        LaunchActivity::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null)

    private fun relaxActivityResolution() {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .checkActivities(false)
    }

    /** A visited page, the way upstream's browser records one; its meta must be present. */
    private fun historyEntry(url: String) = BrowserHistory.Entry().apply {
        id = 1L
        time = System.currentTimeMillis()
        this.url = url
        meta = WebMetadataCache.WebMetadata()
    }

    private companion object {
        const val TOPIC_ID = 709L

        /** The post's id, deliberately not the floor [POST_NUMBER] it is addressed by. */
        const val POST_ID = 700700L
        const val POST_NUMBER = 3
        const val LINK = "https://example.com/linked-page"
        const val SECOND_LINK = "https://example.com/second-page"
    }
}
