package io.github.baba983.nativedo.search

import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_POSITIVE
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.recyclerview.widget.LinearLayoutManager
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.model.CategorySummary
import io.github.baba983.nativedo.core.model.Tag
import io.github.baba983.nativedo.core.session.AppSessionState
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.clickMenuItem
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
import io.github.baba983.nativedo.topic.SearchPickerSheet
import io.github.baba983.nativedo.topic.TopicFragment
import io.github.baba983.nativedo.topic.TopicTagsSheet
import io.github.baba983.nativedo.topic.tapRetry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.ActionBarPopupWindow.ActionBarPopupWindowLayout
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.GraySectionCell
import org.telegram.ui.Components.FlickerLoadingView
import org.telegram.ui.Components.FragmentFloatingButton
import org.telegram.ui.Components.FragmentSearchField
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.ViewPagerFixed
import okhttp3.mockwebserver.MockResponse

/**
 * Search, the field on the home screen and the pages behind it, end to end.
 *
 * <p>The failure this pins: the site answers a search with three kinds of hit - topics, posts
 * inside topics, and people - and they do not go to the same place. A result page that treats a
 * post hit as a topic (or that sends every hit to the first floor) opens the wrong place for the
 * thing the reader picked, so the assertion is on where a post hit lands: the topic it belongs to,
 * asked for at the floor the post is on.</p>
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
internal class SearchTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serveFixture("search.json", "search.json")
        site.serveJson("u/search/users", PEOPLE)
        site.serveJson("u/recent-searches.json", """{"success":"OK","recent_searches":[]}""")
        site.serveFixture("categories.json", "categories.json")
        site.serveFixture("tags.json", "tags.json")
        site.serveFixture("u/baba.json", "user-profile.json")
        site.serveJson("user_actions.json", """{"user_actions":[]}""")
        // The post hit of the fixture is floor 4 of its topic, answered the way the site answers a
        // request for a floor: the window around it, and the ids of the whole stream.
        site.serveJson("t/$TOPIC_ID/$FLOOR.json", topicAround(FLOOR))
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    // Robolectric 4.15's isActive() always returns false, even after showSoftInput. Telegram
    // checks this before hiding the keyboard. Keep the shadow's own show/hide implementation.
    @org.robolectric.annotation.Implements(android.view.inputmethod.InputMethodManager::class)
    class ActiveIme : org.robolectric.shadows.ShadowInputMethodManager() {
        @org.robolectric.annotation.Implementation
        override fun isActive(): Boolean = isSoftInputVisible
    }

    @Test
    @Config(shadows = [ActiveIme::class])
    fun onlyDraggingEachResultsPageHidesTheKeyboardAndKeepsTheQueryAndChip() {
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        pickAge("最近一周")
        val field = searchField()!!.editText
        val ime = field.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)!!
        val keyboard = org.robolectric.Shadows.shadowOf(ime)
        val panel = searchPanel()!!
        for (page in 0 until SearchPanel.PAGE_COUNT) {
            val query = when (page) {
                SearchPanel.PAGE_CATEGORIES -> "开发"
                SearchPanel.PAGE_TAGS -> "docker"
                else -> QUERY
            }
            if (field.text.toString() != query) type(query)
            if (page > 0) selectPage(page)
            val list = panel.pageList(page)
            harness.await("page $page has a result") { list.isShown && list.childCount > 0 }
            ime.showSoftInput(field, 0)
            list.scrollBy(0, AndroidUtilities.dp(12f))
            harness.layoutApp()
            assertTrue("layout and programmatic scroll keep the IME", keyboard.isSoftInputVisible)
            dragToHideKeyboard(list, keyboard)
            assertEquals(query, field.text.toString())
            assertEquals(1, chips().size)
        }
        harness.renderApp("search-drag-keeps-filter")
        harness.assertNoTelegramSideEffects()
    }

    private fun dragToHideKeyboard(list: RecyclerListView, keyboard: org.robolectric.shadows.ShadowInputMethodManager) {
        val down = android.os.SystemClock.uptimeMillis()
        fun touch(action: Int, time: Long, y: Float) {
            val event = android.view.MotionEvent.obtain(down, down + time, action, list.width / 2f, y, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(android.view.MotionEvent.ACTION_DOWN, 0, list.height * .85f)
        assertTrue("touch down alone is not a drag", keyboard.isSoftInputVisible)
        // The sheet may consume the first move as nested pre-scroll before the list starts.
        touch(android.view.MotionEvent.ACTION_MOVE, 16, list.height * .65f)
        touch(android.view.MotionEvent.ACTION_MOVE, 32, list.height * .4f)
        assertEquals(androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING, list.scrollState)
        assertTrue("drag hides the keyboard", !keyboard.isSoftInputVisible)
        touch(android.view.MotionEvent.ACTION_CANCEL, 48, list.height * .4f)
    }

    @Test
    @Config(shadows = [ActiveIme::class])
    fun localPickerKeepsClearOnNoResultsAndHidesTheKeyboardOnlyOnDrag() {
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        val host = harness.visibleFragment()!!
        val tags = (1L..36L).map { Tag(it, "tag$it", "tag$it") }
        var selected: Tag? = tags.first()
        val sheet = SearchPickerSheet.forTags(host, tags, selected) { selected = it }
        host.showDialog(sheet)
        harness.idleClock(500)
        val root = sheet.window!!.decorView
        val field = (walk(root) { it is FragmentSearchField } as FragmentSearchField).editText
        val list = walk(root) { it is RecyclerListView } as RecyclerListView
        val section = walk(root) { it is GraySectionCell } as GraySectionCell
        val ime = field.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)!!
        val keyboard = org.robolectric.Shadows.shadowOf(ime)
        assertTrue(field.requestFocus())
        ime.showSoftInput(field, 0)
        field.setText("TAG")
        // The sheet has its own window. Lay it out before deriving touch coordinates from it.
        harness.renderComposite(".amp/in/artifacts/nativedo/picker-before-drag.png")
        harness.idleClock(500)
        assertTrue(list.height > 0 && list.childCount > 0)
        list.scrollBy(0, list.height / 2)
        assertTrue(keyboard.isSoftInputVisible)
        dragToHideKeyboard(list, keyboard)
        assertEquals("TAG", field.text.toString())
        field.setText("absent")
        assertEquals("没有找到结果", section.text.toString())
        assertEquals(3, list.adapter!!.itemCount)
        field.setText("tag1")
        assertEquals("标签", section.text.toString())
        field.setText("absent")
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/picker-empty-clear.png")
        val clear = walk(section) { it is org.telegram.ui.Components.AnimatedTextView && it.text.toString() == "清除" }!!
        assertTrue(clear.isShown && clear.performClick())
        assertEquals(null, selected)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aSearchDrawsTheSitesHitsAndAPostHitOpensItsFloor() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }

        openSearch()
        harness.await("the search panel to be built") { searchPanel() != null }
        type(QUERY)

        harness.await("the site to be asked") { site.requestPaths.contains("search.json") }
        val asked = site.queriesFor("search.json")
        println("search: asked " + asked)
        assertEquals("one search for one query", 1, asked.size)
        assertTrue("the reader's own words are what was asked", asked.first().contains("q=$QUERY"))

        // The hits live on their own pages: the posts page holds the post hit, and it opens its
        // topic at floor 4.
        val panel = searchPanel()!!
        harness.await("the posts page to hold the hit") {
            panel.pageList(SearchPanel.PAGE_POSTS).adapter?.itemCount == 1
        }
        selectPage(SearchPanel.PAGE_POSTS)
        val list = panel.pageList(SearchPanel.PAGE_POSTS)
        harness.await("the post hit to be a laid-out row") { list.childCount == 1 }
        harness.renderApp("search-page-posts")
        val row = list.getChildAt(0)
        println("search: the post hit is a " + row.javaClass.simpleName)
        val node = row.createAccessibilityNodeInfo()
        assertTrue(node.contentDescription.toString().contains("Welcome to NativeDo Android"))
        assertTrue(node.isClickable && node.isLongClickable)
        assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        harness.idle()
        val options = latestItemOptionsMenu(harness.activity)
        assertEquals(listOf("复制链接", "分享"), menuItemLabels(options))
        clickMenuItem(options, "分享")
        val chooser = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
        val send = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals(site.url("t/$TOPIC_ID/$FLOOR"), send.getStringExtra(android.content.Intent.EXTRA_TEXT))
        harness.idleClock(350)
        assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        harness.await("the topic at the floor the post is on") {
            site.requestPaths.contains("t/$TOPIC_ID/$FLOOR.json")
        }
        harness.await("the floor to be drawn") { drawnPostIds().isNotEmpty() }
        val drawn = drawnPostIds().first()
        println("search: post hit opened at post " + drawn)
        assertEquals("the floor the post hit stands for", POST_ID_BASE + FLOOR, drawn)
        harness.renderApp("search-result-floor")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun resultAvatarPreviewsKeepSearchAndOnlyExpandAtTheSelectedFloor() {
        val full = topicAround(1, TOTAL_FLOORS)
        site.serveJson("t/202.json", JSONObject(full).put("id", 202).toString())
        site.serveJson("t/$TOPIC_ID/$FLOOR.json", full)
        site.serveJson("topics/timings", "{}")
        val shell = harness.bootApp()
        harness.await("home") { rowCount() == 2 }
        val home = harness.topFragment()
        val feed = harness.visibleFragment()!!.fragmentView as ViewGroup
        fun snapshot() = (0 until feed.childCount).map(feed::getChildAt).singleOrNull {
            it.background is android.graphics.drawable.BitmapDrawable && it.width == feed.width && it.height == feed.height
        }
        val store = NativeDo.container(shell).topicReadPositionStore
        val key = io.github.baba983.nativedo.feature.topic.data.TopicReadPositionKey(site.baseUrl, "baba", TOPIC_ID)
        store.save(key, 1)
        openSearch()
        type(QUERY)
        val panel = searchPanel()!!
        fun hold(page: Int): TopicFragment {
            val list = panel.pageList(page)
            harness.await("search result") { harness.layoutApp(); list.childCount > 0 }
            val row = list.getChildAt(0)
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    AndroidUtilities.dp(30f).toFloat(), row.y + row.height / 2f, 0)
                list.dispatchTouchEvent(event)
                event.recycle()
                if (action == MotionEvent.ACTION_DOWN) harness.idleClock(900)
            }
            val topic = harness.topFragment() as TopicFragment
            harness.await("preview posts") { harness.layoutApp(); chatCells(topic.fragmentView).isNotEmpty() }
            harness.idleClock(6_000)
            assertTrue(topic.isInPreviewMode)
            assertTrue(snapshot()?.alpha == 1f)
            assertEquals(1, store.load(key))
            assertTrue("no preview dwell", "topics/timings" !in site.requestPaths)
            return topic
        }
        val first = hold(SearchPanel.PAGE_TOPICS)
        assertTrue("t/202.json" in site.requestPaths)
        val menu = walk(first.parentLayout.view) { it is ActionBarPopupWindowLayout && it.isShown } as ActionBarPopupWindowLayout
        assertEquals(2, menu.itemsCount)
        assertTrue(menu.getItemAt(0).performClick())
        harness.await("back to search") { harness.topFragment() === home }
        harness.idleClock(500)
        assertTrue(snapshot() == null)
        assertEquals(QUERY, searchField()!!.editText.text.toString())
        selectPage(SearchPanel.PAGE_POSTS)
        val topic = hold(SearchPanel.PAGE_POSTS)
        harness.renderApp("search-preview")
        assertTrue(POST_ID_BASE + FLOOR in drawnPostIds())
        val layout = topic.parentLayout.view
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, down, action, topic.fragmentView.width / 2f, topic.fragmentView.height / 2f, 0)
            layout.dispatchTouchEvent(event)
            event.recycle()
        }
        harness.idleClock(500)
        assertTrue(harness.topFragment() === topic && !topic.isInPreviewMode)
        assertTrue(snapshot() == null)
        harness.renderApp("search-expanded")
        assertEquals(1, site.requestPaths.count { it == "t/$TOPIC_ID/$FLOOR.json" })
        shell.onBackPressed()
        harness.idleClock(700)
        harness.renderApp("search-return")
        assertTrue(searchPanel() === panel && panel.pageList(SearchPanel.PAGE_POSTS).isShown)
        assertEquals(QUERY, searchField()!!.editText.text.toString())
        assertEquals(1, site.queriesFor("search.json").size)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aPersonHitOpensTheirSiteProfile() {
        // Search must retain the site's animated avatar, not just its sized still template.
        val people = JSONObject(PEOPLE)
        people.getJSONArray("users").getJSONObject(0)
            .put("animated_avatar", "/uploads/search-avatar.gif")
        site.serveJson("u/search/users", people.toString())
        site.serveImage("uploads/search-avatar.gif", java.util.Base64.getDecoder().decode(
            "R0lGODlhCAAIAPAAAP8AAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAAAAAACwAAAAACAAIAAAC" +
                "B4SPqcvtXQAAIfkEABQAAAAsAAAAAAgACACAAAD/AAAAAgeEj6nL7V0AADs="), "image/gif")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }

        openSearch()
        harness.await("the search panel to be built") { searchPanel() != null }
        type(QUERY)
        harness.await("the people page to hold the hit") {
            searchPanel()!!.pageList(SearchPanel.PAGE_USERS).adapter?.itemCount == 1
        }

        val panel = searchPanel()!!
        selectPage(SearchPanel.PAGE_USERS)
        val list = panel.pageList(SearchPanel.PAGE_USERS)
        harness.await("the person hit to be a laid-out row") { list.childCount == 1 }
        val person = list.getChildAt(0)
        harness.await("the person's animated avatar") {
            harness.drawApp()
            harness.idleUpstreamQueues()
            (person as org.telegram.ui.Cells.ProfileSearchCell).avatarImage.imageDrawable is
                org.telegram.ui.Components.AnimatedFileDrawable
        }
        assertTrue("the animation uses the session client",
            site.cookieHeaderFor("uploads/search-avatar.gif") != null)
        println("search: the person hit is a " + person.javaClass.simpleName)
        list.clickItem(person, 0)
        harness.await("the person's profile") { site.requestPaths.contains("u/baba.json") }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The pages shimmer while the site is being asked, each with the view type upstream's own
     * search uses for that kind of row (message search: the dialog row; people: the profile
     * search cell). The failure modes: no skeleton while the answer is on its way, and one type
     * for every tab regardless of what the rows are.
     */
    @Test
    fun theSearchPagesShimmerWhileTheSiteIsAsked() {
        // Hold the answer, so the shimmer is looked at while the search really is pending.
        val answer = java.util.concurrent.CountDownLatch(1)
        site.serveResponse("u/search/users") {
            answer.await(10, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse().setHeader("Content-Type", "application/json").setBody(PEOPLE)
        }
        site.serveResponse("search.json") {
            answer.await(10, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("search.json"))
        }

        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        openSearch()
        harness.await("the search panel to be built") { searchPanel() != null }
        type(QUERY)
        harness.await("the site to be asked") { site.requestPaths.contains("search.json") }

        val panel = searchPanel()!!
        harness.await("the topics page to shimmer") {
            panel.pageLoadingView(SearchPanel.PAGE_TOPICS).visibility == View.VISIBLE
        }
        assertEquals(
            "the message search row is the topics shimmer",
            FlickerLoadingView.DIALOG_TYPE,
            panel.pageLoadingView(SearchPanel.PAGE_TOPICS).viewType,
        )
        harness.renderApp("search-topics-loading")

        harness.await("the people page to shimmer") {
            panel.pageLoadingView(SearchPanel.PAGE_USERS).visibility == View.VISIBLE
        }
        assertEquals(
            "the people page uses the user-search row",
            FlickerLoadingView.PROFILE_SEARCH_CELL,
            panel.pageLoadingView(SearchPanel.PAGE_USERS).viewType,
        )
        selectPage(SearchPanel.PAGE_USERS)
        harness.renderApp("search-users-loading")

        answer.countDown()
        harness.await("the hits") {
            panel.pageList(SearchPanel.PAGE_POSTS).adapter?.itemCount == 1
        }
        harness.await("the shimmer to go with the answer") {
            harness.idleClock(120)
            panel.pageLoadingView(SearchPanel.PAGE_TOPICS).visibility != View.VISIBLE
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun reopeningSearchReturnsThePillAndPageToTopicsAndResetsScrolledTags() {
        val tags = JSONArray()
        for (id in 1..40) {
            val name = "docker-$id"
            tags.put(JSONObject().put("id", id).put("name", name).put("slug", name).put("count", id))
        }
        site.serveJson("tags.json", JSONObject().put("tags", tags).toString())
        site.serveJson("u/recent-searches.json", """{"success":"OK","recent_searches":["旧的搜索"]}""")
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        type("docker")
        selectPage(SearchPanel.PAGE_TAGS)
        val panel = searchPanel()!!
        val tabs = walk(panel) { it is ViewPagerFixed.TabsView } as ViewPagerFixed.TabsView
        val list = panel.pageList(SearchPanel.PAGE_TAGS)
        harness.await("tag hits") { list.isShown && list.adapter!!.itemCount == 40 }
        harness.layoutApp()
        list.scrollBy(0, AndroidUtilities.dp(600f))
        harness.renderApp("search-before-close-tags")
        assertEquals(SearchPanel.PAGE_TAGS, tabs.currentTabId)
        assertTrue((list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition() > 0)

        assertTrue(!harness.topFragment()!!.onBackPressed(true))
        harness.idleClock(500)
        openSearch()
        val topics = panel.pageList(SearchPanel.PAGE_TOPICS)
        harness.await("recent search and its header") { topics.adapter!!.itemCount == 2 }
        harness.renderApp("search-reopened-topics")
        assertEquals("", searchField()!!.editText.text.toString())
        assertEquals(SearchPanel.PAGE_TOPICS, tabs.currentTabId)
        assertTrue("the selected pill matches the displayed results", topics.isShown && !list.isShown)
        selectPage(SearchPanel.PAGE_TAGS)
        assertEquals(list.paddingTop, list.findViewHolderForAdapterPosition(0)!!.itemView.top)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The field's own slot. DialogsActivity's search takes the bar over: the field travels up by
     * its own height while the bar's title fades out, and closing sends it back down where the
     * list keeps it. The failure this pins: the search opening while the field stays at the slot
     * the list gave it - the pager then starts under a field that never left the list, and the
     * bar's title stays where the field's glass should be.
     */
    @Test
    fun theSearchFieldTravelsIntoTheBarAndComesBack() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.drawApp()
        val field = searchField() ?: throw AssertionError("no search field")
        val bar = actionBar() ?: throw AssertionError("no action bar")
        val titles = bar.titlesContainer ?: throw AssertionError("the bar has no titles container")
        val compose = shownDescription("发新帖") as FragmentFloatingButton
        assertTrue(compose.buttonVisible && compose.isClickable)

        // At rest the field hangs below the bar's lower edge, over the list's first row.
        assertTrue(
            "the field rests below the bar",
            field.top + field.translationY + field.height >
                bar.bottom + AndroidUtilities.dp(20f),
        )
        assertEquals("and the bar carries its title", 1f, titles.alpha, 0.01f)

        val rest = field.translationY
        field.editText.performClick()
        // Step the open animation frame by frame. The field's slot is written by the draw pass
        // (ContentView.dispatchDraw), so each sample is a bounded draw; the failure being pinned
        // is a field that is still at its rest slot while the search page is arriving.
        var onTheWayUp = false
        repeat(8) { step ->
            harness.frame(2)
            harness.renderAppFrame(
                if (step == 3) "search-field-mid-open" else "search-field-open-steps",
                maxTasks = 2,
            )
            val translation = field.translationY
            val bottom = field.top + translation + field.height
            if (translation < rest - AndroidUtilities.dp(2f) &&
                bottom > bar.bottom + AndroidUtilities.dp(4f)
            ) {
                onTheWayUp = true
            }
        }
        assertTrue("the field was seen between its rest slot and the bar", onTheWayUp)
        harness.idleClock(400)
        harness.renderApp("search-field-open")
        assertTrue(!compose.buttonVisible && !compose.isShown && !compose.isClickable)

        // Open: the field's own lower edge is at the bar's lower edge - it is in the bar.
        assertTrue(
            "the field has moved into the bar",
            field.top + field.translationY + field.height <=
                bar.bottom + AndroidUtilities.dp(4f),
        )
        assertTrue(
            "the bar's title has left",
            titles.alpha < 0.01f || titles.visibility != View.VISIBLE,
        )
        assertTrue("predictive Back only probes", !harness.topFragment()!!.onBackPressed(false))
        harness.idleClock(400)
        assertTrue("probing Back keeps search open", titles.alpha < 0.01f)

        // The close button is the field's own x: it comes back down and the title returns.
        val closeIcon = FragmentSearchField::class.java
            .getDeclaredField("closeIcon").apply { isAccessible = true }
            .get(field) as android.widget.ImageView
        val open = field.translationY
        closeIcon.performClick()
        var onTheWayDown = false
        repeat(8) { step ->
            harness.frame(2)
            harness.renderAppFrame(
                if (step == 3) "search-field-mid-close" else "search-field-close-steps",
                maxTasks = 2,
            )
            val translation = field.translationY
            if (translation > open + AndroidUtilities.dp(2f) &&
                translation < rest - AndroidUtilities.dp(2f)
            ) {
                onTheWayDown = true
            }
        }
        assertTrue("the field was seen between the bar and its rest slot", onTheWayDown)
        harness.idleClock(400)
        harness.renderApp("search-field-closed")
        assertTrue(compose.buttonVisible && compose.isShown && compose.isClickable)
        assertTrue(
            "closing puts the field back below the bar",
            field.top + field.translationY + field.height >
                bar.bottom + AndroidUtilities.dp(20f),
        )
        assertEquals("and the title is back", 1f, titles.alpha, 0.01f)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The home search results are the screen, not a band under it.
     *
     * <p>The pager's own viewport starts at the top of the screen, so a row scrolled up is read
     * through the header's glass instead of being clipped below the bar, while the rows still come
     * to rest on the controls' lower edge (the pill capsule) because the list keeps that height as
     * scrollable padding. The failure this pins: the results' container hung at the bar's own
     * height - its top at the bar's lower edge - which clips every row below the header and leaves
     * the field's glass with no live result source behind it.</p>
     */
    @Test
    fun theHomeSearchResultsFillTheScreenAndRestBelowTheControls() {
        // Enough hits that the page really has somewhere to scroll under the header.
        val many = JSONObject(harness.fixture("search.json"))
        val topics = many.getJSONArray("topics")
        val template = topics.getJSONObject(0)
        for (index in 2..16) {
            topics.put(JSONObject(template.toString()).put("id", 300 + index).put("title", "Topic $index"))
        }
        site.serveJson("search.json", many.toString())

        harness.bootApp()
        harness.await("the home feed") { rowCount() == 2 }
        openSearch()
        harness.await("the search panel to be built") { searchPanel() != null }
        type(QUERY)
        val panel = searchPanel()!!
        harness.await("the topic hits") {
            panel.pageList(SearchPanel.PAGE_TOPICS).adapter?.itemCount == 16
        }
        harness.idleClock(400)
        harness.layoutApp()
        harness.renderApp("home-search-results-full-height")

        val bar = actionBar() ?: throw AssertionError("no action bar")
        val barBottom = IntArray(2).also { bar.getLocationInWindow(it) }[1] + bar.height
        val capsule = firstView(android.R.id.content) {
            it is org.telegram.ui.SearchTabsAndFiltersLayout && it.isShown
        } ?: throw AssertionError("no search capsule")
        val capsuleBottom = IntArray(2).also { capsule.getLocationInWindow(it) }[1] + capsule.height

        val list = panel.pageList(SearchPanel.PAGE_TOPICS)
        val listTop = IntArray(2).also { list.getLocationInWindow(it) }[1]

        // Full height: the results' viewport begins at the screen's own top, so it reaches behind
        // the bar - it is not parked at the bar's lower edge.
        assertTrue(
            "the results' viewport starts at the top of the screen " +
                "(results top $listTop, bar bottom $barBottom)",
            listTop <= AndroidUtilities.dp(1f),
        )
        assertTrue("the results reach behind the bar, not below it", listTop < barBottom)

        // Safe padding, scrollable not fixed: the first row rests just on the capsule's lower
        // edge, so no blank band opens between the controls and the rows.
        val firstRow = list.getChildAt(0) ?: throw AssertionError("no result row was laid out")
        val firstRowTop = IntArray(2).also { firstRow.getLocationInWindow(it) }[1]
        assertTrue(
            "the first row rests below the capsule (row top $firstRowTop, capsule bottom $capsuleBottom)",
            firstRowTop >= capsuleBottom - AndroidUtilities.dp(1f),
        )
        assertTrue(
            "and not on a blank band under it (row top $firstRowTop, capsule bottom $capsuleBottom)",
            firstRowTop <= capsuleBottom + AndroidUtilities.dp(12f),
        )

        // A scroll carries a row behind the bar: its own top is still inside the list's viewport
        // (so it is drawn, not clipped above the list) and it is up in the header's band.
        list.scrollBy(0, AndroidUtilities.dp(80f))
        harness.layoutApp()
        harness.renderApp("home-search-results-scrolled")
        val scrolledRow = list.getChildAt(0) ?: throw AssertionError("no scrolled row")
        val scrolledTop = IntArray(2).also { scrolledRow.getLocationInWindow(it) }[1]
        assertTrue(
            "a scrolled row stays inside the results' viewport (row top $scrolledTop, list top $listTop)",
            scrolledTop >= listTop - AndroidUtilities.dp(1f),
        )
        assertTrue(
            "and goes behind the header, not clipped below it (row top $scrolledTop, bar bottom $barBottom)",
            scrolledTop < barBottom,
        )
        harness.assertNoTelegramSideEffects()
    }

    /** A new query must never put a skeleton behind clickable hits from the previous query. */
    @Test
    fun changingTheQueryClearsOldHitsAndBlankInputFencesThePendingAnswer() {
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        type(QUERY)
        val panel = searchPanel()!!
        harness.await("first results") { panel.pageList(SearchPanel.PAGE_TOPICS).adapter!!.itemCount == 1 }
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponse("search.json") {
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse().setHeader("Content-Type", "application/json").setBody(harness.fixture("search.json"))
        }
        try {
            val priorCallbacks = siteCallbacks()
            searchField()!!.editText.setText("another")
            assertEquals("old rows cannot be mistaken for the new query", 0,
                panel.pageList(SearchPanel.PAGE_TOPICS).adapter!!.itemCount)
            harness.idleClock(2 * SEARCH_DELAY_MS)
            harness.await("second request") { site.queriesFor("search.json").size == 2 }
            val pendingCallbacks = siteCallbacks() - priorCallbacks.toSet()
            harness.renderApp("search-query-replacement-loading")
            assertTrue("results and shimmer are mutually exclusive", !panel.pageList(SearchPanel.PAGE_TOPICS).isShown)
            type("")
            release.countDown()
            awaitSiteCallbacks(pendingCallbacks)
            assertEquals("clear removes old results", 0, panel.pageList(SearchPanel.PAGE_TOPICS).adapter!!.itemCount)
            harness.renderApp("search-query-cleared")
            harness.assertNoTelegramSideEffects()
        } finally { release.countDown() }
    }

    @Test
    fun mixedPickerValuesStayVisibleWithRadiosInOneColumn() {
        site.serveJson("u/search/users", """{"users":[{"username":"baba","name":null},
            {"username":"bar","name":"Bar Lee"}]}""")
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        val host = harness.visibleFragment()!!
        fun checkRows(name: String, value: String) {
            val sheet = host.visibleDialog as SearchPickerSheet
            val list = walk(sheet.window!!.decorView) { it is RecyclerListView } as RecyclerListView
            harness.await("two options") { list.adapter!!.itemCount == 5 }
            harness.idleClock(500)
            harness.renderComposite(".amp/in/artifacts/nativedo/picker-$name.png")
            val first = list.findViewHolderForAdapterPosition(2)!!.itemView
            val second = list.findViewHolderForAdapterPosition(3)!!.itemView
            assertTrue(walk(second) { it is android.widget.TextView && it.isShown && it.text.toString() == value } != null)
            assertEquals(walk(first) { it is org.telegram.ui.Components.RadioButton }!!.left,
                walk(second) { it is org.telegram.ui.Components.RadioButton }!!.left)
            sheet.dismiss()
            harness.idleClock(500)
        }
        val tags = listOf(Tag(1, "linux", "linux"), Tag(2, "forum", "forum", 37))
        host.showDialog(SearchPickerSheet.forTags(host, tags, tags.first()) {})
        checkRows("tags", "37")
        val categories = listOf(CategorySummary(1, "技术"), CategorySummary(2, "开发", parentCategoryId = 1))
        host.showDialog(SearchPickerSheet.forCategories(host, categories, categories.last()) {})
        checkRows("categories", "技术")
        openSearch()
        clickFilter("作者")
        val root = host.visibleDialog!!.window!!.decorView
        (walk(root) { it is FragmentSearchField } as FragmentSearchField).editText.setText("ba")
        checkRows("authors", "Bar Lee")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun searchChallengeKeepsFilteredPostsAndRetriesOnlyAfterVerification() {
        site.serveResponse("search.json") {
            MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge")
                .setHeader("Content-Type", "text/html").setBody("<html>Just a moment...</html>")
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        pickAge("最近一周")
        type(QUERY)
        selectPage(SearchPanel.PAGE_POSTS)
        val panel = searchPanel()!!
        val posts = panel.pageList(SearchPanel.PAGE_POSTS)
        val empty = walk(posts.parent as View) { it is org.telegram.ui.Components.StickerEmptyView }
            as org.telegram.ui.Components.StickerEmptyView
        harness.await("search failure") { empty.title.text.contains("点一下") }
        harness.idleClock(500)
        harness.renderApp("search-challenge")
        assertTrue(empty.title.text.contains("打开验证页"))
        val before = asked()
        assertTrue(empty.performClick())
        harness.await("verification") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        harness.idleClock(500)
        val web = firstView(android.R.id.content) { it is android.webkit.WebView } as android.webkit.WebView
        assertEquals(site.url("/challenge"), org.robolectric.Shadows.shadowOf(web).lastLoadedUrl)
        harness.activity.onBackPressed()
        harness.idleClock(500)
        assertEquals(before, asked())
        assertEquals(QUERY, searchField()!!.editText.text.toString())
        assertEquals(1, chips().size)
        assertEquals(SearchPanel.PAGE_POSTS, (panel.resultsView() as ViewPagerFixed).currentPosition)
        assertTrue(empty.isShown && searchPanel() === panel)
        assertTrue(NativeDo.container(harness.activity).sessionCoordinator.sessionState.value is AppSessionState.Authenticated)

        site.serveResponse("search.json") { MockResponse().setBody(harness.fixture("search.json")) }
        assertTrue(empty.performClick())
        harness.await("verify again") { harness.visibleFragmentName() == "LoginWebViewFragment" }
        val page = firstView(android.R.id.content) { it is android.webkit.WebView } as android.webkit.WebView
        val shadow = org.robolectric.Shadows.shadowOf(page)
        page.loadUrl(site.baseUrl)
        shadow.webViewClient.onPageStarted(page, site.baseUrl, null)
        shadow.webViewClient.onPageFinished(page, site.baseUrl)
        harness.idle()
        val finish = walk(harness.visibleFragment()!!.actionBar) {
            it is org.telegram.ui.ActionBar.ActionBarMenuItem && textOf(it) == "完成验证"
        }!!
        assertTrue(finish.performClick())
        harness.idle()
        shadow.lastEvaluatedJavascriptCallback!!.onReceiveValue(JSONObject.quote("""{"username":"baba","name":"Baba"}"""))
        harness.await("filtered posts restored") { posts.adapter!!.itemCount == 1 && posts.isShown }
        assertEquals(before + before.last(), asked())
        assertTrue(asked().last().contains("q=$QUERY after:7"))
        assertEquals(SearchPanel.PAGE_POSTS, (panel.resultsView() as ViewPagerFixed).currentPosition)
        harness.idleClock(500)
        harness.renderApp("search-verified")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun searchRefusalAndBrokenConnectionRetryWithoutOpeningVerification() {
        site.serveResponse("search.json") {
            MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
                .setBody("""{"errors":["Forbidden"],"error_type":"invalid_access"}""")
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        type(QUERY)
        val topics = searchPanel()!!.pageList(SearchPanel.PAGE_TOPICS)
        val empty = walk(topics.parent as View) { it is org.telegram.ui.Components.StickerEmptyView }
            as org.telegram.ui.Components.StickerEmptyView
        harness.await("permission refusal") { empty.title.text.contains("拒绝") }
        harness.idleClock(500)
        harness.renderApp("search-forbidden")
        site.serveResponse("search.json") {
            MockResponse().setBody(harness.fixture("search.json"))
                .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }
        assertTrue(empty.performClick())
        harness.await("broken connection") { empty.title.text.contains("网络") }
        harness.idleClock(500)
        harness.renderApp("search-network")
        site.serveResponse("search.json") { MockResponse().setBody(harness.fixture("search.json")) }
        assertTrue(empty.performClick())
        harness.await("search recovered") { topics.adapter!!.itemCount == 1 }
        harness.assertNoTelegramSideEffects()
    }

    /** Same text is not the same request: an older A must not overwrite a later A after B. */
    @Test
    fun returningToTheSameQueryKeepsTheNewestAnswerAndRetryStillWorks() {
        val release = java.util.concurrent.CountDownLatch(1)
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val empty = """{"topics":[],"posts":[],"users":[],"grouped_search_result":{}}"""
        site.serveResponse("search.json") {
            if (requests.incrementAndGet() == 1) {
                release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                MockResponse().setHeader("Content-Type", "application/json").setBody(empty)
            } else MockResponse().setResponseCode(503)
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        try {
            val priorCallbacks = siteCallbacks()
            type(QUERY)
            harness.await("older A pending") { requests.get() == 1 }
            val olderCallbacks = siteCallbacks() - priorCallbacks.toSet()
            type("B")
            type(QUERY)
            val panel = searchPanel()!!
            harness.await("newer A failed") { firstView(android.R.id.content) {
                it is android.widget.TextView && it.isShown && it.text.toString().contains("点一下重试") } != null }
            harness.renderApp("search-global-error")
            site.serveResponse("search.json") { MockResponse().setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("search.json")) }
            val state = firstView(android.R.id.content) {
                it is org.telegram.ui.Components.StickerEmptyView && it.isShown }!!
            state.performClick()
            harness.await("newest A hits") { panel.pageList(SearchPanel.PAGE_TOPICS).adapter!!.itemCount == 1 }
            release.countDown()
            awaitSiteCallbacks(olderCallbacks)
            assertEquals("the older empty A cannot erase the new result", 1,
                panel.pageList(SearchPanel.PAGE_TOPICS).adapter!!.itemCount)
            harness.renderApp("search-global-retry-result")
            harness.assertNoTelegramSideEffects()
        } finally { release.countDown() }
    }

    @Test
    fun cachedCategoriesAndTagsRefilterAndAChildCategoryOpensItsOwnFeed() {
        site.serveFixture("c/domestic-lv1/99/l/latest.json", "latest-topics.json")
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        type("开发")
        val panel = searchPanel()!!
        harness.await("category match") { panel.pageList(SearchPanel.PAGE_CATEGORIES).adapter!!.itemCount == 1 }
        selectPage(SearchPanel.PAGE_CATEGORIES)
        harness.renderApp("search-category-result")
        type("android")
        harness.await("cached tag match") { panel.pageList(SearchPanel.PAGE_TAGS).adapter!!.itemCount == 1 }
        assertEquals("the category match follows the changed query", 0,
            panel.pageList(SearchPanel.PAGE_CATEGORIES).adapter!!.itemCount)
        selectPage(SearchPanel.PAGE_TAGS)
        harness.renderApp("search-tag-result")
        type("一号")
        harness.await("child category") { panel.pageList(SearchPanel.PAGE_CATEGORIES).adapter!!.itemCount == 1 }
        selectPage(SearchPanel.PAGE_CATEGORIES)
        harness.renderApp("search-child-category-result")
        val list = panel.pageList(SearchPanel.PAGE_CATEGORIES)
        list.clickItem(list.getChildAt(0), 0)
        harness.await("real child category feed") { site.requestPaths.contains("c/domestic-lv1/99/l/latest.json") }
        harness.assertNoTelegramSideEffects()
    }

    // A callback-completion barrier, not a timed sleep: assertions above must observe the
    // late answer after the real loader has processed it, even when the correct UI stays unchanged.
    private fun siteCallbacks(): List<kotlinx.coroutines.Job> {
        val scope = io.github.baba983.nativedo.topic.DiscourseLoader::class.java
            .getDeclaredField("scope").apply { isAccessible = true }.get(null) as kotlinx.coroutines.CoroutineScope
        return scope.coroutineContext[kotlinx.coroutines.Job]!!.children.toList()
    }

    private fun awaitSiteCallbacks(callbacks: List<kotlinx.coroutines.Job>) {
        assertTrue("the pending request was captured", callbacks.isNotEmpty())
        harness.await("site callbacks completed") { callbacks.none { it.isActive } }
    }

    // Let the old answer reach the main thread without advancing the new query's debounce timer.
    private fun releaseDuringDebounce(gate: java.util.concurrent.CountDownLatch, pending: List<kotlinx.coroutines.Job>) {
        assertTrue(pending.isNotEmpty())
        gate.countDown()
        harness.frame(2)
        repeat(5_000) {
            harness.idle()
            if (pending.none { it.isActive }) return
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000)
        }
        throw AssertionError("the old reply was not processed during debounce")
    }

    @Test
    fun authorEditsImmediatelyDropOffersRetryAndLateReplies() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val route = "u/search/users"
        site.serveResponseByQuery(route) { path ->
            if ("term=fail" in path) return@serveResponseByQuery MockResponse().setResponseCode(503)
            if ("term=slow" in path) gate.await(15, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse().setHeader("Content-Type", "application/json").setBody(PEOPLE)
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        clickFilter("作者")
        val sheet = harness.visibleFragment()!!.visibleDialog as SearchPickerSheet
        val root = sheet.window!!.decorView
        val field = (walk(root) { it is FragmentSearchField } as FragmentSearchField).editText
        val list = walk(root) { it is RecyclerListView } as RecyclerListView
        val section = walk(root) { it is GraySectionCell } as GraySectionCell
        field.setText("ba")
        harness.await("one offer") { list.adapter!!.itemCount == 4 }
        field.setText("fail")
        assertEquals(3, list.adapter!!.itemCount)
        list.onItemClickListener!!.onItemClick(list, 2)
        assertTrue(sheet.isShowing && chips().isEmpty())
        harness.await("retry offered") { section.text.toString() == "没能查到用户" }
        val retry = walk(section) { it is org.telegram.ui.Components.AnimatedTextView && it.text.toString() == "重试" }!!
        val before = siteCallbacks().toSet()
        try {
            field.setText("slow")
            assertTrue(!retry.isShown && !retry.hasOnClickListeners())
            harness.await("held author reply") { site.queriesFor(route).any { "term=slow" in it } }
            val pending = siteCallbacks() - before
            field.setText("")
            assertEquals("输入用户名查找", section.text.toString())
            releaseDuringDebounce(gate, pending)
            assertEquals(3, list.adapter!!.itemCount)
            assertEquals("输入用户名查找", section.text.toString())
            harness.renderComposite(".amp/in/artifacts/nativedo/author-cleared.png")
        } finally { gate.countDown() }
        field.setText("ba")
        harness.await("fresh author") { list.adapter!!.itemCount == 4 }
        pickInSheet(1)
        harness.await("fresh author selected") { asked().any { "q=@baba&" in it } }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun topicTagsKeepOnlyCheckedRowsWhileAnOldReplyArrivesDuringDebounce() {
        val route = "tags/filter/search.json"
        val gate = java.util.concurrent.CountDownLatch(1)
        site.serveResponseByQuery(route) { path ->
            if ("q=fail" in path) return@serveResponseByQuery MockResponse().setResponseCode(503)
            if ("q=slow" in path) gate.await(15, java.util.concurrent.TimeUnit.SECONDS)
            val body = if ("q=none" in path) """{"results":[]}""" else harness.fixture("tag-search.json")
            MockResponse().setHeader("Content-Type", "application/json").setBody(body)
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        val host = harness.visibleFragment()!!
        val changes = mutableListOf<List<Tag>>()
        val sheet = TopicTagsSheet(host, NativeDo.container(harness.activity), 4, emptyList()) { changes.add(it) }
        host.showDialog(sheet)
        val root = sheet.window!!.decorView
        val field = (walk(root) { it is FragmentSearchField } as FragmentSearchField).editText
        val list = walk(root) { it is RecyclerListView } as RecyclerListView
        val section = walk(root) { it is GraySectionCell } as GraySectionCell
        harness.await("two offers") { list.adapter!!.itemCount == 5 }
        pickInSheet(1)
        assertEquals(13L, changes.single().single().id)
        harness.await("offered alongside docker") { list.adapter!!.itemCount == 5 }
        field.setText("fail")
        assertEquals(4, list.adapter!!.itemCount)
        list.onItemClickListener!!.onItemClick(list, 3)
        assertEquals(1, changes.size)
        harness.await("retry offered") { section.text.toString() == "标签读取失败" }
        val action = walk(section) { it is org.telegram.ui.Components.AnimatedTextView } as org.telegram.ui.Components.AnimatedTextView
        assertEquals("重试", action.text.toString())
        val before = siteCallbacks().toSet()
        try {
            field.setText("slow")
            assertEquals("完成", action.text.toString())
            harness.await("held tag reply") { site.queriesFor(route).any { "q=slow" in it } }
            val pending = siteCallbacks() - before
            field.setText("none")
            releaseDuringDebounce(gate, pending)
            assertTrue(site.queriesFor(route).none { "q=none" in it })
            assertEquals("正在读取标签…", section.text.toString())
            assertEquals(4, list.adapter!!.itemCount)
        } finally { gate.countDown() }
        harness.await("empty offer with selection") { section.text.toString() == "标签" }
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/tag-search-retained.png")
        val checked = list.findViewHolderForAdapterPosition(2)!!.itemView as org.telegram.ui.Cells.CheckBoxCell
        assertTrue(checked.isChecked && checked.animatedTextView.text.toString() == "#docker")
        list.clickItem(checked, 2)
        assertTrue(changes.last().isEmpty())
        harness.await("no tags left") { section.text.toString() == "没有可用的标签" }
        sheet.dismiss()
        harness.assertNoTelegramSideEffects()
    }

    /** The field on the home screen, the way the reader reaches it: a tap. */
    private fun openSearch() {
        val field = searchField()!!
        field.editText.performClick()
        // Let the 200ms open animation finish before the next gesture.
        harness.idleClock(400)
    }

    @Test
    fun topicSearchScopesPostsFiltersForeignHitsAndOpensTheExactFloor() {
        site.serveFixture("t/101.json", "topic-detail.json")
        val response = JSONObject(harness.fixture("search.json"))
        response.getJSONArray("posts").put(JSONObject(response.getJSONArray("posts").getJSONObject(0).toString())
            .put("id", 9999).put("topic_id", 999).put("post_number", 8))
        response.getJSONObject("grouped_search_result").put("more_posts", false)
        site.serveJson("search.json", response.toString())
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(101, "Topic search"))
        harness.await("topic") { drawnPostIds().isNotEmpty() }
        openTopicSearch()
        val topic = harness.topFragment()
        val field = topicField()!!
        searchControl("显示为列表").performClick()
        assertEquals("blank input does not ask the whole site", 0, site.queriesFor("search.json").size)
        field.setText("topic:999")
        harness.idleClock(500)
        assertEquals("a typed scope override is refused", 0, site.queriesFor("search.json").size)
        field.setText("NativeDo")
        harness.await("scoped result") { rowCount() == 1 }
        val query = java.net.URLDecoder.decode(site.queriesFor("search.json").single(), "UTF-8")
        assertTrue(query.contains("q=NativeDo topic:101"))
        assertTrue(query.contains("type_filter=posts"))
        harness.renderApp("topic-search-results")
        val list = firstView(android.R.id.content) { it is RecyclerListView && it.isShown } as RecyclerListView
        list.clickItem(list.getChildAt(0), 0)
        harness.await("exact floor") { site.requestPaths.contains("t/101/4.json") }
        assertTrue("a search hit stays in the same topic screen", harness.topFragment() === topic)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun topicSearchRetriesTheSameQueryAndPaginatesWithoutDuplicateFloors() {
        site.serveFixture("t/101.json", "topic-detail.json")
        site.serveResponse("search.json") { MockResponse().setResponseCode(503) }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(101, "Topic search"))
        harness.await("topic") { drawnPostIds().isNotEmpty() }
        openTopicSearch()
        val field = topicField()!!
        searchControl("显示为列表").performClick()
        field.setText("NativeDo")
        harness.await("error") { firstView(android.R.id.content) {
            it is android.widget.TextView && it.text.toString().contains("点击重试") } != null }
        harness.renderApp("topic-search-error")
        site.serveResponse("search.json") { MockResponse().setHeader("Content-Type", "application/json")
            .setBody(moreHits()) }
        val state = firstView(android.R.id.content) { it is org.telegram.ui.Components.EmptyTextProgressView && it.isShown }!!
        state.tapRetry(cancel = true)
        harness.idle()
        assertTrue(state.isClickable)
        state.tapRetry()
        harness.await("retry hits") { rowCount() == 2 }
        assertTrue(!state.isClickable)
        // One post plus the production load-more row. Its next page repeats the first hit.
        val list = firstView(android.R.id.content) { it is RecyclerListView && it.isShown } as RecyclerListView
        harness.layoutApp()
        list.clickItem(list.findViewHolderForAdapterPosition(1)!!.itemView, 1)
        // The site counts pages from 1, so the second is 2: 1 would only repeat the first.
        harness.await("page 2") { site.queriesFor("search.json").any { it.contains("page=2") } }
        harness.await("no duplicate result") { rowCount() == 2 }
        assertEquals(3, site.queriesFor("search.json").size)
        field.setText("")
        harness.await("cleared") { rowCount() == 0 }
        harness.renderApp("topic-search-empty")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The next page of a site search. The failure modes: page 1 asked twice (the site answers 0 and
     * 1 alike), a page without its conditions, a hit drawn twice, and a failed page that either
     * retries for ever or cannot be asked again.
     */
    @Test
    fun aSearchReadsOnToItsNextPageWithItsConditionsAndRetriesAFailedOne() {
        val failing = java.util.concurrent.atomic.AtomicBoolean(true)
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponseByQuery("search.json") { line ->
            val page = Regex("page=([0-9]+)").find(line)!!.groupValues[1].toInt()
            if (page == 2 && failing.get()) return@serveResponseByQuery MockResponse().setResponseCode(503)
            if (page == 2) release.await(30, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse().setHeader("Content-Type", "application/json").setBody(hitsPage(page))
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        pickAge("最近一周")
        type(QUERY)
        val panel = searchPanel()!!
        val list = panel.pageList(SearchPanel.PAGE_TOPICS)
        harness.await("the first page and the failed footer") { list.adapter!!.itemCount == 13 && footerText(list) == "加载失败，点击重试" }
        harness.idleClock(500)
        assertEquals("a failed page waits for the reader", 1, asked().count { "page=2" in it })

        failing.set(false)
        list.scrollToPosition(12)
        harness.layoutApp()
        try {
            val retry = list.findViewHolderForAdapterPosition(12)!!.itemView
            assertTrue(retry.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            harness.await("disabled search tail") { footerText(list) == "正在加载…" }
            val loading = list.findViewHolderForAdapterPosition(12)!!.itemView
            assertTrue(!loading.isEnabled && !loading.createAccessibilityNodeInfo().isClickable)
            assertTrue(!loading.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            harness.renderApp("search-page-loading")
        } finally {
            release.countDown()
        }
        harness.await("the second page, without the hit it repeats") { list.adapter!!.itemCount == 23 }
        assertTrue("every page carries the condition: ${asked()}",
            asked().filter { QUERY in it }.all { "q=$QUERY after:7" in it })
        assertTrue("and no page is asked as page 0", asked().none { "page=0" in it })
        harness.renderApp("search-filtered")
        harness.assertNoTelegramSideEffects()
    }

    /** A condition alone is a search, and taking its chip off asks again without it. */
    @Test
    fun conditionsAreChipsInTheFieldAndSearchOnTheirOwn() {
        site.serveJson("u/search/users", """{"users":[{"id":7,"username":"baba","name":null,"avatar_template":""}],"groups":[]}""")
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        harness.renderApp("search-idle")
        clickFilter("标签")
        val tag = JSONObject(harness.fixture("tags.json")).getJSONArray("tags").getJSONObject(0)
        harness.await("the tags") { harness.visibleFragment()!!.visibleDialog is SearchPickerSheet }
        pickInSheet(1)
        harness.await("a search for the tag alone") { asked().any { "q=tags:${tag.getString("name")}&" in it } }

        clickFilter("作者")
        val sheet = harness.visibleFragment()!!.visibleDialog as SearchPickerSheet
        (walk(sheet.window!!.decorView) { it is android.widget.EditText } as android.widget.EditText).setText("ba")
        harness.await("the site's people") { site.queriesFor("u/search/users").any { "term=ba&" in it } }
        harness.await("the person in the sheet") {
            harness.layoutApp()
            walk(sheet.window!!.decorView) { it is RecyclerListView }.let { (it as RecyclerListView).adapter!!.itemCount == 4 }
        }
        pickInSheet(1)
        harness.await("both conditions") { asked().any { "q=tags:${tag.getString("name")} @baba&" in it } }
        harness.layoutApp()
        harness.renderApp("search-two-conditions")

        val chips = chips()
        assertEquals(2, chips.size)
        chips[1].performClick()
        chips[1].performClick()
        harness.await("the author taken off") { asked().last().contains("q=tags:${tag.getString("name")}&") }
        assertEquals(1, chips().size)
        harness.assertNoTelegramSideEffects()
    }

    /** The site's own history: a tap searches again, and clearing it is the site's to accept. */
    @Test
    fun theLastSearchesStandWhereTheHitsWillAndCanBeCleared() {
        site.serveJson("u/recent-searches.json", """{"success":"OK","recent_searches":["旧的搜索","android"]}""")
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        val list = searchPanel()!!.pageList(SearchPanel.PAGE_TOPICS)
        harness.await("the history") { list.adapter!!.itemCount == 3 }
        harness.layoutApp()
        harness.renderApp("search-recent")
        list.clickItem(list.findViewHolderForAdapterPosition(1)!!.itemView, 1)
        harness.idleClock(2 * SEARCH_DELAY_MS)
        harness.await("the old search asked again") { asked().any { "q=旧的搜索&" in it } }

        type("")
        harness.await("the history back") { list.adapter!!.itemCount == 3 }
        harness.layoutApp()
        val prompt = clearHistory(list)
        harness.renderComposite(".amp/in/artifacts/nativedo/search-clear-confirm.png")
        assertTrue("a second tap keeps the same prompt", prompt === clearHistory(list))
        assertEquals(0, deletes())
        prompt.getButton(BUTTON_NEGATIVE).performClick()
        harness.idleClock(350)
        prompt.getButton(BUTTON_POSITIVE).performClick() // A dismissed prompt no longer owns the action.
        harness.idle()
        assertEquals("cancel leaves the site alone", 0, deletes())
        assertEquals(3, list.adapter!!.itemCount)
        site.serveFor("u/recent-searches.json") { method ->
            if (method == "DELETE") MockResponse().setResponseCode(503) else MockResponse().setResponseCode(200).setBody("{}")
        }
        clearHistory(list).getButton(BUTTON_POSITIVE).performClick()
        harness.awaitNote("没能清除最近搜索")
        harness.idleClock(350)
        harness.renderApp("search-clear-failed")
        assertEquals("no automatic retry", 1, deletes())
        assertEquals("a refusal keeps the history", 3, list.adapter!!.itemCount)
        site.serveFor("u/recent-searches.json") { MockResponse().setBody("""{"success":"OK"}""") }
        clearHistory(list).getButton(BUTTON_POSITIVE).performClick()
        harness.await("the cleared history") { list.adapter!!.itemCount == 0 }
        assertEquals(2, deletes())
        harness.idleClock(4_000)
        harness.renderApp("search-clear-success")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aLateReadCannotRestoreClearedHistoryAndRepeatedTapsCannotDeleteTwice() {
        site.serveJson("u/recent-searches.json", """{"success":"OK","recent_searches":["旧的搜索"]}""")
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        openSearch()
        val panel = searchPanel()!!
        val list = panel.pageList(SearchPanel.PAGE_TOPICS)
        harness.await("history") { list.adapter!!.itemCount == 2 }
        harness.layoutApp()
        val read = java.util.concurrent.CountDownLatch(1)
        val write = java.util.concurrent.CountDownLatch(1)
        site.serveFor("u/recent-searches.json") { method ->
            if (method == "GET") {
                read.await(15, java.util.concurrent.TimeUnit.SECONDS)
                MockResponse().setBody("""{"success":"OK","recent_searches":["过时的搜索"]}""")
            } else {
                write.await(15, java.util.concurrent.TimeUnit.SECONDS)
                MockResponse().setBody("""{"success":"OK"}""")
            }
        }
        try {
            val before = siteCallbacks()
            panel.loadRecent()
            harness.await("refresh") { site.recordedRequests.count { it == "GET /u/recent-searches.json" } == 2 }
            val pending = siteCallbacks() - before.toSet()
            val button = clearHistory(list).getButton(BUTTON_POSITIVE)
            button.performClick()
            button.performClick()
            harness.await("one clear") { deletes() == 1 }
            harness.idleClock(350)
            tapClear(list)
            assertEquals(null, harness.visibleFragment()!!.visibleDialog)
            assertEquals("history stays until acknowledged", 2, list.adapter!!.itemCount)
            write.countDown()
            harness.await("history gone") { list.adapter!!.itemCount == 0 }
            read.countDown()
            awaitSiteCallbacks(pending)
            assertEquals(0, list.adapter!!.itemCount)
            assertEquals(1, deletes())
            harness.assertNoTelegramSideEffects()
        } finally {
            read.countDown()
            write.countDown()
        }
    }

    private fun deletes() = site.recordedRequests.count { it == "DELETE /u/recent-searches.json" }

    private fun asked(): List<String> =
        site.queriesFor("search.json").map { java.net.URLDecoder.decode(it, "UTF-8") }

    private fun clearHistory(list: RecyclerListView): AlertDialog {
        tapClear(list)
        harness.idleClock(350)
        return harness.visibleFragment()!!.visibleDialog as AlertDialog
    }

    private fun tapClear(list: RecyclerListView) {
        val header = list.findViewHolderForAdapterPosition(0)!!.itemView
        (walk(header) { it is org.telegram.ui.Components.AnimatedTextView })!!.performClick()
        harness.idle()
    }

    private fun footerText(list: RecyclerListView): String? {
        list.scrollToPosition(list.adapter!!.itemCount - 1)
        harness.layoutApp()
        val row = list.findViewHolderForAdapterPosition(list.adapter!!.itemCount - 1)?.itemView
        return (row as? org.telegram.ui.Cells.TextSettingsCell)?.textView?.text?.toString()
    }

    private fun clickFilter(kind: String) {
        harness.layoutApp()
        firstView(android.R.id.content) { it.contentDescription == "筛选" && it.isShown }!!.performClick()
        harness.idle()
        clickMenuItem(latestItemOptionsMenu(harness.activity), kind)
        harness.idle()
    }

    private fun pickAge(label: String) {
        clickFilter("时间")
        val dialog = harness.visibleFragment()!!.visibleDialog!!
        val row = walk(dialog.window!!.decorView) {
            it is org.telegram.ui.Cells.RadioColorCell && textOf(it) == label
        } ?: throw AssertionError("the dialog has no $label")
        row.performClick()
        harness.idle()
    }

    private fun textOf(view: View): String? =
        (walk(view) { it is android.widget.TextView } as android.widget.TextView?)?.text?.toString()

    /** Position 0 is the sheet's header row and 1 its space; [row] counts the options from 1. */
    private fun pickInSheet(row: Int) {
        val sheet = harness.visibleFragment()!!.visibleDialog as SearchPickerSheet
        val list = walk(sheet.window!!.decorView) { it is RecyclerListView } as RecyclerListView
        harness.idleClock(400)
        val position = row + 1
        list.onItemClickListener!!.onItemClick(list.findViewHolderForAdapterPosition(position)?.itemView ?: list, position)
        harness.idleClock(400)
    }

    private fun chips(): List<View> {
        val found = mutableListOf<View>()
        walk(searchField()!!) {
            if (it is org.telegram.ui.ActionBar.ActionBarMenuItem.SearchFilterView) found += it
            false
        }
        return found
    }

    /** Twelve hits a page; the second page repeats the first page's last one. */
    private fun hitsPage(page: Int): String {
        val base = JSONObject(harness.fixture("search.json"))
        val topic = base.getJSONArray("topics").getJSONObject(0)
        val first = if (page == 1) 1 else 12
        base.put("topics", JSONArray((first until first + 12).map {
            JSONObject(topic.toString()).put("id", 500 + it).put("title", "Topic $it")
        }))
        base.put("posts", JSONArray())
        base.getJSONObject("grouped_search_result").put("more_full_page_results", if (page == 1) true else JSONObject.NULL)
        return base.toString()
    }

    private fun moreHits(): String = JSONObject(harness.fixture("search.json"))
        .apply { getJSONObject("grouped_search_result").put("more_full_page_results", true) }.toString()

    /** Search changes windows, not screens; closing it restores the reader's context and draft. */
    @Test
    fun topicSearchNavigatesBothWaysHighlightsChineseAndRestoresTheReadingWindow() {
        val initial = JSONObject(topicAround(1))
        initial.getJSONObject("post_stream").getJSONArray("posts").getJSONObject(0)
            .put("cooked", "<p>不太好，太少了。</p><blockquote><p>这里也太少</p></blockquote><pre><code>太多代码</code></pre>")
        site.serveJson("t/101.json", initial.toString())
        site.serveJson("t/101/1.json", initial.toString())
        val response = JSONObject(harness.fixture("search.json"))
        val hit = response.getJSONArray("posts").getJSONObject(0)
        hit.put("post_number", 1).put("id", 1001).put("blurb", "不太好，太少了")
        response.getJSONArray("posts").put(JSONObject(hit.toString()).put("id", 1004).put("post_number", 4))
        response.getJSONObject("grouped_search_result").put("more_posts", false)
        site.serveJson("search.json", response.toString())
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(101, "Topic search"))
        harness.await("initial window") { harness.layoutApp(); drawnPostIds().contains(1001) }
        val topic = harness.topFragment()!!
        val composer = firstView(android.R.id.content) { it is org.telegram.ui.Components.ChatActivityEnterView }
            as org.telegram.ui.Components.ChatActivityEnterView
        composer.editField!!.setText("保留这个草稿")
        openTopicSearch()
        topicField()!!.setText("太")
        harness.await("first search result") {
            harness.drawApp()
            firstView(android.R.id.content) { it.contentDescription?.toString() == "第 1 条，共 2 条" } != null
        }
        harness.renderApp("topic-search-chat-chinese")
        searchControl("下一条搜索结果").performClick()
        harness.await("next result's window") { harness.layoutApp(); drawnPostIds().contains(1004) }
        searchControl("上一条搜索结果").performClick()
        harness.await("previous result's window") { harness.layoutApp(); drawnPostIds().contains(1001) }
        searchControl("显示为列表").performClick()
        harness.renderApp("topic-search-list-chinese")
        org.telegram.ui.ActionBar.Theme.applyTheme(org.telegram.ui.ActionBar.Theme.getTheme("Dark Blue"), false, true)
        org.telegram.messenger.NotificationCenter.getGlobalInstance().postNotificationName(
            org.telegram.messenger.NotificationCenter.didSetNewTheme)
        harness.renderApp("topic-search-list-dark")
        searchControl("显示为消息").performClick()
        harness.renderApp("topic-search-chat-dark")
        assertTrue("predictive Back only probes", !topic.onBackPressed(false))
        assertTrue(topicField()!!.isShown)
        assertTrue("Back exits search, not the topic", !topic.onBackPressed(true))
        harness.await("reading window restored") { harness.layoutApp(); drawnPostIds().contains(1001) }
        assertTrue(harness.topFragment() === topic)
        assertEquals("保留这个草稿", composer.editField!!.text.toString())
        harness.idleClock(400)
        assertTrue("the search field is gone", topicField()?.isShown != true)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The field's IME search action is wired to the session: it lands the reader on the selected
     * hit without pushing a screen, even from list mode where a keystroke alone does not move the
     * window. The failure this pins: an IME action that does nothing, or one that leaves the topic.
     */
    @Test
    fun topicSearchImeActionLandsTheSelectedHitWithoutLeavingTheTopic() {
        site.serveFixture("t/101.json", "topic-detail.json")
        site.serveJson("t/101/4.json", topicAround(4))
        val response = JSONObject(harness.fixture("search.json"))
        response.getJSONArray("posts").put(JSONObject(response.getJSONArray("posts").getJSONObject(0).toString())
            .put("id", 1008).put("post_number", 8).put("blurb", "八楼的结果"))
        response.getJSONObject("grouped_search_result").put("more_posts", false)
        site.serveJson("search.json", response.toString())
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(101, "Topic search"))
        harness.await("topic") { drawnPostIds().isNotEmpty() }
        openTopicSearch()
        searchControl("显示为列表").performClick()
        topicField()!!.setText("NativeDo")
        harness.await("scoped results") { rowCount() == 2 }
        assertTrue("a list-mode search alone does not move the window",
            !site.requestPaths.contains("t/101/4.json"))

        val topic = harness.topFragment()!!
        topicSearchItem()!!.onSearchPressed()
        harness.await("the IME action lands on the selected hit") {
            site.requestPaths.contains("t/101/4.json")
        }
        assertTrue("and stays in the same topic screen", harness.topFragment() === topic)
        harness.assertNoTelegramSideEffects()
    }

    private fun searchControl(description: String): View =
        firstView(android.R.id.content) { it.isShown && it.contentDescription?.toString() == description }
            ?: throw AssertionError("missing search control: $description")

    /**
     * The in-topic search entry is a row of the topic overflow, not an icon on the bar.
     *
     * <p>The failures this pins: a standalone magnifier beside the overflow (the bar then reserves a
     * second icon's width and the reader has two search-looking controls); an overflow row that
     * does not open the bar's own field; and an icon that comes back after the field collapses,
     * because ActionBarMenuItem.toggleSearch re-shows the item it hid on open
     * (ActionBarMenuItem:987).</p>
     */
    @Test
    fun topicSearchIsReachedFromTheOverflowAndNeverStandsOnTheBar() {
        site.serveFixture("t/101.json", "topic-detail.json")
        val response = JSONObject(harness.fixture("search.json"))
        response.getJSONObject("grouped_search_result").put("more_posts", false)
        site.serveJson("search.json", response.toString())
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(101, "Topic search"))
        harness.await("topic") { drawnPostIds().isNotEmpty() }
        harness.layoutApp()

        // At rest the bar shows the overflow alone: the search item is in the menu but not on the
        // bar, so no magnifier reserves width beside the overflow.
        val item = topicSearchItem() ?: throw AssertionError("no in-topic search item")
        assertTrue("the bar shows no standalone search icon", !item.isShown)
        assertTrue("the overflow is the bar's only shown menu item", overflowItem().isShown)
        harness.renderComposite(".amp/in/artifacts/topic-search-menu/01-default.png")

        // The reader's way in is the overflow's own 话题内搜索 row.
        openTopicOverflow()
        val rows = menuItemLabels(latestItemOptionsMenu(harness.activity))
        println("topic-search-menu: overflow rows = $rows")
        assertTrue("the overflow offers 话题内搜索", rows.any { it.contains("话题内搜索") })
        harness.renderComposite(".amp/in/artifacts/topic-search-menu/02-menu-open.png")
        overflowRow("话题内搜索").performClick()
        harness.await("the bar's own field to open") { topicField()?.isShown == true }
        harness.idleClock(400)
        harness.layoutApp()
        harness.renderComposite(".amp/in/artifacts/topic-search-menu/03-expanded.png")
        assertTrue("the row opened the bar's field, not a second icon", !item.isShown)
        harness.drawApp()

        // An unasked search has no result to report: the count must not claim 没有结果.
        assertTrue("a blank query must not claim 没有结果",
            shownDescription("没有结果") == null)

        val bar = actionBar() ?: throw AssertionError("the topic screen has no action bar")
        val field = topicField() ?: throw AssertionError("the in-topic search field is missing")
        val barLocation = IntArray(2).also { bar.getLocationInWindow(it) }
        val fieldLocation = IntArray(2).also { field.getLocationInWindow(it) }
        val hintLeft = fieldLocation[0] - barLocation[0]
        val capsule = glassBounds(bar, "glassDrawable")
        println("topic-search-open geometry: capsule=$capsule hintLeft=$hintLeft")
        assertTrue("the bar draws a center glass capsule while searching", capsule != null)
        assertTrue(
            "the hint must not start left of the bar's center capsule (capsule=$capsule hintLeft=$hintLeft)",
            capsule!!.left <= hintLeft,
        )
        assertTrue("the bar must not reserve a menu capsule while the search owns it",
            bar.createMenu().itemsWidth == 0)

        // Closing puts the bar back exactly as it was: the overflow, and no standalone icon.
        assertTrue("Back exits search, not the topic", !harness.topFragment()!!.onBackPressed(true))
        harness.await("the field to close") { topicField()?.isShown != true }
        harness.idleClock(400)
        harness.layoutApp()
        assertTrue("the search icon does not come back after close", !item.isShown)
        assertTrue("the overflow is still the bar's only shown menu item", overflowItem().isShown)
        harness.renderComposite(".amp/in/artifacts/topic-search-menu/04-after-close.png")

        // Asked again: clearing empties the query and stays; Back leaves the search.
        openTopicSearch()
        val reopened = topicField()!!
        searchControl("显示为列表").performClick()
        reopened.setText("NativeDo")
        harness.await("scoped result") { rowCount() == 1 }

        topicClearButton().performClick()
        harness.await("the query is dropped with its hits") { rowCount() == 0 }
        assertEquals("the field itself is emptied", "", reopened.text.toString())
        assertTrue("clearing keeps the search open", reopened.isShown)
        assertEquals("and clearing is not another search", 1, site.queriesFor("search.json").size)

        val topic = harness.topFragment()!!
        assertTrue("Back exits search, not the topic", !topic.onBackPressed(true))
        harness.await("the session is gone") { topicField()?.isShown != true }
        assertTrue(harness.topFragment() === topic)
        harness.assertNoTelegramSideEffects()
    }

    /** A shown view whose own content description is exactly [description]. */
    private fun shownDescription(description: String): View? =
        firstView(android.R.id.content) {
            it.isShown && it.contentDescription?.toString() == description
        }

    private fun glassBounds(
        bar: org.telegram.ui.ActionBar.ActionBar,
        field: String,
    ): android.graphics.Rect? {
        val declared = org.telegram.ui.ActionBar.ActionBar::class.java.getDeclaredField(field)
        declared.isAccessible = true
        val drawable = declared.get(bar) as android.graphics.drawable.Drawable?
        return drawable?.bounds
    }

    /** The topic bar's own overflow item, the way the reader opens it. */
    private fun overflowItem(): org.telegram.ui.ActionBar.ActionBarMenuItem =
        harness.topFragment()!!.actionBar.createMenu().getItem(1)

    /** Opens the topic overflow: a tap on the bar's own overflow item. */
    private fun openTopicOverflow() {
        overflowItem().performClick()
        harness.idle()
    }

    /** The overflow's row labelled [label], the way the reader taps it. */
    private fun overflowRow(label: String): org.telegram.ui.ActionBar.ActionBarMenuSubItem =
        latestItemOptionsMenu(harness.activity)
            .firstOrNull { menuItemLabels(listOf(it)).first().contains(label) }
            ?: throw AssertionError(
                "the topic overflow has no \"$label\" row among " +
                    menuItemLabels(latestItemOptionsMenu(harness.activity)),
            )

    /**
     * The topic screen's search is the bar's own ActionBar search item, not a drawn field: it is
     * the menu child whose `isSearchField()` is true, and its own EditTextBoldCursor is the field.
     */
    private fun topicSearchItem(): org.telegram.ui.ActionBar.ActionBarMenuItem? {
        val bar = harness.topFragment()?.actionBar ?: return null
        val menu = bar.createMenu()
        for (index in 0 until menu.childCount) {
            val child = menu.getChildAt(index)
            if (child is org.telegram.ui.ActionBar.ActionBarMenuItem && child.isSearchField) {
                return child
            }
        }
        return null
    }

    private fun topicField(): android.widget.EditText? = topicSearchItem()?.searchField

    /** The ActionBar field's own clear X, the way the bar built it (ActionBarMenuItem.clearButton). */
    private fun topicClearButton(): View {
        val item = topicSearchItem() ?: throw AssertionError("no in-topic search item")
        return org.telegram.ui.ActionBar.ActionBarMenuItem::class.java
            .getDeclaredField("clearButton").apply { isAccessible = true }
            .get(item) as View
    }

    /**
     * The reader's own way in: the topic bar's overflow, then its 话题内搜索 row. The entry is a
     * menu row, never an icon of its own on the bar, so this drives the production path.
     */
    private fun openTopicSearch() {
        val topic = harness.topFragment()
        openTopicOverflow()
        overflowRow("话题内搜索").performClick()
        harness.idle()
        assertTrue("topic search must not push another screen", harness.topFragment() === topic)
        harness.await("in-topic search field") { topicField()?.isShown == true }
    }

    private fun type(query: String) {
        searchField()!!.editText.setText(query)
        // The field waits for the reader to stop typing before it asks the site.
        harness.idleClock(2 * SEARCH_DELAY_MS)
    }

    /** Tap the shipped pill: the pager-only API bypasses the tab indicator's animation. */
    private fun selectPage(page: Int) {
        harness.layoutApp()
        val tabs = firstView(android.R.id.content) { it is org.telegram.ui.Components.ViewPagerFixed.TabsView }
            as org.telegram.ui.Components.ViewPagerFixed.TabsView
        val list = tabs.listView
        list.scrollToPosition(page)
        harness.layoutApp()
        list.clickItem(list.findViewHolderForAdapterPosition(page)!!.itemView, page)
        harness.idleClock(700)
        harness.layoutApp()
    }

    private fun searchField(): FragmentSearchField? =
        firstView(android.R.id.content) { it is FragmentSearchField } as FragmentSearchField?

    private fun searchPanel(): SearchPanel? =
        firstView(android.R.id.content) { it is SearchPanel } as SearchPanel?

    /** The list screen's own action bar, the parent the field travels into. */
    private fun actionBar(): org.telegram.ui.ActionBar.ActionBar? =
        firstView(android.R.id.content) { it is org.telegram.ui.ActionBar.ActionBar }
            as org.telegram.ui.ActionBar.ActionBar?

    private fun firstView(id: Int, matches: (View) -> Boolean): View? {
        val root = harness.activity.findViewById<ViewGroup>(id) ?: return null
        return walk(root, matches)
    }

    private fun walk(view: View, matches: (View) -> Boolean): View? {
        if (matches(view)) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                walk(view.getChildAt(index), matches)?.let { return it }
            }
        }
        return null
    }

    /** What the topic screen drew, as the posts behind its bubbles. */
    private fun drawnPostIds(): List<Long> {
        val content = harness.activity.findViewById<ViewGroup>(android.R.id.content) ?: return emptyList()
        return chatCells(content).map { it.messageObject!!.messageOwner.id.toLong() }
    }

    private fun chatCells(view: View): List<ChatMessageCell> {
        if (view is ChatMessageCell && view.isShown) return listOf(view)
        if (view is ViewGroup) {
            return (0 until view.childCount).flatMap { chatCells(view.getChildAt(it)) }
        }
        return emptyList()
    }

    /** A topic answered as the site answers a request for one floor: the window, and the stream. */
    private fun topicAround(floor: Int, through: Int = floor + 2): String {
        val base = JSONObject(harness.fixture("topic-detail.json"))
        val stream = JSONArray()
        val posts = JSONArray()
        val template = base.getJSONObject("post_stream").getJSONArray("posts").getJSONObject(0)
        for (number in 1..TOTAL_FLOORS) {
            stream.put(POST_ID_BASE + number)
            if (number < floor || number > through) continue
            val post = JSONObject(template.toString())
            post.put("id", POST_ID_BASE + number)
            post.put("post_number", number)
            post.put("cooked", "<p>第 $number 楼</p>")
            posts.put(post)
        }
        base.getJSONObject("post_stream").put("stream", stream)
        base.getJSONObject("post_stream").put("posts", posts)
        base.put("posts_count", TOTAL_FLOORS)
        return base.toString()
    }

    private fun rowCount(): Int =
        harness.activity.findViewById<ViewGroup>(android.R.id.content)
            ?.let { findList(it) }?.adapter?.itemCount ?: 0

    private fun findList(view: View): RecyclerListView? {
        if (view is RecyclerListView && view.isShown && view.parent !is org.telegram.ui.Components.FilterTabsView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findList(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private companion object {
        /** `u/search/users`: the route the people page asks; one account has no name set. */
        const val PEOPLE = """{"users":[{"username":"baba","name":null,
            "avatar_template":"/user_avatar/linux.do/baba/{size}/1.png"}]}"""
        const val QUERY = "NativeDo"
        const val TOPIC_ID = 101L
        const val FLOOR = 4
        const val POST_ID_BASE = 1000L
        const val TOTAL_FLOORS = 12
        const val SEARCH_DELAY_MS = 300L
    }
}
