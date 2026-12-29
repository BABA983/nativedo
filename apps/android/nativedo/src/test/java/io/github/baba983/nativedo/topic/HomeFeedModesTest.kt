package io.github.baba983.nativedo.topic

import android.app.Application
import android.view.View
import android.view.ViewGroup
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.ActionBarMenuSubItem
import org.telegram.ui.Components.RecyclerListView

/**
 * The home overflow's entrances to the site's other lists, end to end.
 *
 * <p>The failures this pins: an overflow row that opens nothing; a new/unread entrance that reads
 * the wrong route (the latest feed) or the reader's own route with a stale bundle; and a feed that
 * carries a category strip or tag filter the site's unfiltered routes cannot honour, which would
 * offer a filter whose tap does nothing.</p>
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
internal class HomeFeedModesTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serveBootstrap()
        site.serveFixture("categories.json", "categories.json")
        site.serveFixture("c/feedback/2/l/latest.json", "category-latest.json")
        site.serveFixture("c/develop/4/l/latest.json", "category-latest.json")
        site.serveFixture("new.json", "latest-topics.json")
        site.serveFixture("unread.json", "unread-topics.json")
        site.serveFixture("hot.json", "latest-topics.json")
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun theOverflowOpensTheNewAndUnreadListsAsUnfilteredFeeds() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.layoutApp()

        openHomeMenu()
        val rows = popupRowTexts()
        println("home feed modes: rows = $rows")
        assertTrue("the menu starts a new-topic read", rows.contains("新话题"))
        assertTrue("and the reader's unread list", rows.contains("未读"))

        clickPopupRow("新话题")
        harness.await("the new-topics feed to be read") { site.requestPaths.contains("new.json") }
        harness.await("the new list's rows") { rowCount() == 2 }
        harness.layoutApp()
        val newList = harness.visibleFragment() as TopicListFragment
        assertEquals("the pushed screen is in the new feed mode", "new", fragmentField(newList, "feedMode"))
        assertTrue(
            "an unfiltered feed carries no category strip",
            (fragmentField(newList, "stripHasTabs") as Boolean).not(),
        )
        assertTrue("and no tag item", fragmentField(newList, "tagItem") == null)
        harness.renderApp("home-new-topics")

        val newBack = newList.actionBar.backButton
        assertTrue("a pushed feed offers a visible Back button", newBack != null && newBack.visibility == View.VISIBLE)
        newBack!!.performClick()
        harness.await("back on the home feed") {
            harness.visibleFragment() is TopicListFragment &&
                harness.fragmentStack().size == 1 &&
                fragmentField(harness.visibleFragment()!!, "feedMode") == "latest"
        }

        openHomeMenu()
        clickPopupRow("未读")
        harness.await("the unread feed to be read") { site.requestPaths.contains("unread.json") }
        harness.await("the unread list's rows") { rowCount() == 2 }
        harness.layoutApp()
        val unreadList = harness.visibleFragment() as TopicListFragment
        assertEquals("the pushed screen is in the unread feed mode", "unread", fragmentField(unreadList, "feedMode"))
        harness.renderApp("home-unread")
        val unreadBack = unreadList.actionBar.backButton
        assertTrue("the unread feed has the same Back affordance", unreadBack != null && unreadBack.visibility == View.VISIBLE)
        unreadBack!!.performClick()
        harness.await("Back returns from unread to the home feed") {
            harness.fragmentStack().size == 1 &&
                fragmentField(harness.visibleFragment()!!, "feedMode") == "latest"
        }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * 默认首页 opens the home tab on the chosen list. The failure modes: the choice saved but the
     * tab still reading `latest`, or the overflow offering the list already on screen and no way
     * back to the latest list.
     */
    @Test
    fun theChosenDefaultFeedIsWhatTheHomeTabOpensOn() {
        val context = org.telegram.messenger.ApplicationLoader.applicationContext
        io.github.baba983.nativedo.settings.HomeFeedSettings.setFeed(context, "unread")
        try {
            harness.bootApp()
            harness.await("the unread feed to be read") { site.requestPaths.contains("unread.json") }
            harness.await("its rows") { rowCount() == 2 }
            harness.layoutApp()
            val home = harness.visibleFragment() as TopicListFragment
            assertEquals("the home tab is the unread list", "unread", fragmentField(home, "feedMode"))
            assertEquals("and it is the root, not a pushed screen", 1, harness.fragmentStack().size)

            openHomeMenu()
            val rows = popupRowTexts()
            println("home feed modes: default unread rows = $rows")
            assertTrue("the overflow offers the latest list", rows.contains("最新"))
            assertTrue("and new topics", rows.contains("新话题"))
            assertTrue("but not the list already in front", !rows.contains("未读"))
            harness.assertNoTelegramSideEffects()
        } finally {
            io.github.baba983.nativedo.settings.HomeFeedSettings.setFeed(context, "latest")
        }
    }

    /**
     * The site's hot and top lists. The failure modes: a period tab that re-reads the period before
     * it, a second page that forgets the period (the site then picks its own and the list mixes
     * two), and a strip that offers categories the route was not asked to filter by.
     */
    @Test
    fun hotAndTopAreListsOfTheirOwnAndAPeriodStaysWithItsPages() {
        site.serveJsonFor("top.json") { query ->
            val page = Regex("page=([0-9]+)").find(query)!!.groupValues[1].toInt()
            val period = Regex("period=([a-z]+)").find(query)?.groupValues?.get(1)
            val json = org.json.JSONObject(harness.fixture("latest-topics.json"))
            val list = json.getJSONObject("topic_list")
            val topics = list.getJSONArray("topics")
            for (index in 0 until topics.length()) {
                topics.getJSONObject(index).put("title", "$period $page-$index")
                    .put("id", 7000 + page * 10 + index)
            }
            if (page > 0) list.remove("more_topics_url")
            json.toString()
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.layoutApp()

        openHomeMenu()
        clickPopupRow("热门")
        harness.await("the hot list") { site.requestPaths.contains("hot.json") && rowCount() == 2 }
        harness.layoutApp()
        assertEquals("热门", (harness.visibleFragment() as TopicListFragment).actionBar.title)
        (harness.visibleFragment() as TopicListFragment).actionBar.backButton!!.performClick()
        harness.await("back on the home feed") { harness.fragmentStack().size == 1 }

        openHomeMenu()
        clickPopupRow("排行")
        harness.await("the top list opens on today") {
            site.queriesFor("top.json").any { "period=daily" in it && "page=0" in it }
        }
        harness.await("both pages of today") { rowTitles().contains("daily 1-1") }
        harness.layoutApp()
        assertEquals(listOf("daily 0-0", "daily 0-1", "daily 1-0", "daily 1-1"), rowTitles())
        val strip = views(harness.visibleFragment()!!.fragmentView)
            .filterIsInstance<org.telegram.ui.Components.FilterTabsView>().single()
        assertEquals(
            listOf("今日", "本周", "本月", "本季", "今年", "全部"),
            (0 until strip.tabsCount).map { strip.getTab(it)!!.title.toString() },
        )
        harness.renderApp("home-top-today")

        val weekly = views(strip.tabsContainer).first { it.id == 2 }
        strip.tabsContainer.clickItem(weekly, 1)
        harness.await("this week's own pages") { rowTitles().contains("weekly 1-1") }
        assertEquals(listOf("weekly 0-0", "weekly 0-1", "weekly 1-0", "weekly 1-1"), rowTitles())
        assertTrue("no page went out without its period", site.queriesFor("top.json").all { "period=" in it })
        harness.assertNoTelegramSideEffects()
    }

    /** A row says that its topic is closed and names its tags, without losing what the topic says. */
    @Test
    fun aRowNamesItsTagsAndSaysWhenItsTopicIsClosed() {
        val json = org.json.JSONObject(harness.fixture("latest-topics.json"))
        val topics = json.getJSONObject("topic_list").getJSONArray("topics")
        topics.getJSONObject(0).put("tags", org.json.JSONArray(listOf("公告", "快问快答", "人工智能")))
        topics.getJSONObject(1).put("closed", true)
        site.serveJson("latest.json", json.toString())
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.layoutApp()

        val lines = views(listView()).filterIsInstance<org.telegram.ui.Cells.DialogCell>().map { cell ->
            val row = org.telegram.ui.Cells.DialogCell::class.java.getDeclaredField("customDialog")
                .apply { isAccessible = true }.get(cell) as org.telegram.ui.Cells.DialogCell.CustomDialog
            val node = cell.createAccessibilityNodeInfo()
            assertTrue(node.contentDescription.toString().startsWith(row.name))
            assertTrue(node.isClickable && node.isLongClickable)
            row.message
        }
        assertEquals(
            listOf("#公告 #快问快答 · 从【520专场】你如何理解我们的社区文化继续讨论", "已关闭 · #ai #llm · searcher · 4"),
            lines,
        )
        harness.renderApp("home-row-tags-closed")
        val topic = listView()!!.findViewHolderForAdapterPosition(1)!!.itemView
        assertTrue(topic.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        harness.idle()
        assertTrue("收藏话题" in popupRowTexts())
    }

    /**
     * Clearing the new list. The failure modes: a tap that writes without asking, rows taken away
     * although the site refused, and a write the site ignores because it names no kind.
     */
    @Test
    fun clearingAllNewTopicsAsksFirstAndKeepsTheListWhenTheSiteRefuses() {
        var refuse = true
        var cleared = false
        site.serveJsonFor("new.json") {
            val json = org.json.JSONObject(harness.fixture("latest-topics.json"))
            json.getJSONObject("topic_list").remove("more_topics_url")
            if (cleared) json.getJSONObject("topic_list").put("topics", org.json.JSONArray())
            json.toString()
        }
        site.serveResponse("topics/reset-new") {
            if (refuse) {
                okhttp3.mockwebserver.MockResponse().setResponseCode(422).setBody("""{"errors":["稍后再试"]}""")
            } else {
                cleared = true
                okhttp3.mockwebserver.MockResponse().setBody("""{"topic_ids":[101,202]}""")
            }
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.layoutApp()
        openHomeMenu()
        clickPopupRow("新话题")
        harness.await("the new list's rows") { site.requestPaths.contains("new.json") && rowCount() == 2 }
        harness.layoutApp()

        openHomeMenu()
        clickPopupRow("清除全部新话题")
        assertTrue("nothing is written before the reader confirms", "topics/reset-new" !in site.requestPaths)
        harness.idleClock(400)
        harness.renderComposite(".amp/in/artifacts/nativedo/home-new-confirm.png")
        pressDialogButton("清除")
        harness.await("the refused write") { site.requestPaths.count { it == "topics/reset-new" } == 1 }
        harness.idle()
        assertEquals("a refusal keeps the rows", 2, rowCount())

        refuse = false
        openHomeMenu()
        clickPopupRow("清除全部新话题")
        pressDialogButton("清除")
        harness.await("the emptied list") { rowCount() == 0 }
        assertEquals("dismiss_topics=true", site.requestBodiesFor("topics/reset-new").last())
        harness.layoutApp()
        harness.renderApp("home-new-cleared")
        assertTrue(
            "the empty list says so",
            views(harness.visibleFragment()!!.fragmentView).any {
                it is android.widget.TextView && it.isShown && it.text.toString() == "没有新话题"
            },
        )
    }

    private fun pressDialogButton(label: String) {
        val dialog = harness.visibleFragment()?.visibleDialog
            ?: throw AssertionError("no dialog asks before clearing")
        views(dialog.window!!.decorView).filterIsInstance<android.widget.TextView>()
            .last { it.text.toString() == label }.performClick()
        harness.idle()
    }

    private fun rowTitles(): List<String> =
        (harness.visibleFragment() as TopicListFragment).rows().map { it.title }

    // ------------------------------------------------------------------ the options menu

    private fun openHomeMenu() {
        val item = views(harness.visibleFragment()?.fragmentView)
            .firstOrNull { it.contentDescription == "更多" }
            ?: throw AssertionError("the home action bar has no options item")
        item.performClick()
        harness.idle()
    }

    private fun popupRowTexts(): List<String> =
        popupRows().mapNotNull { (it as? ActionBarMenuSubItem)?.textView?.text?.toString() }

    private fun clickPopupRow(text: String) {
        val row = popupRows().firstOrNull {
            it is ActionBarMenuSubItem && it.textView.text?.toString() == text
        } ?: throw AssertionError("the options menu has no \"$text\" row")
        row.performClick()
        harness.idle()
    }

    private fun popupRows(): List<View> {
        val popup = Shadows.shadowOf(harness.context as Application).latestPopupWindow
            ?: throw AssertionError("the options item showed no popup menu")
        return views(popup.contentView)
    }

    private fun views(view: View?): List<View> = when (view) {
        null -> emptyList()
        is ViewGroup -> listOf(view) + (0 until view.childCount).flatMap { views(view.getChildAt(it)) }
        else -> listOf(view)
    }

    private fun fragmentField(fragment: org.telegram.ui.ActionBar.BaseFragment, name: String): Any? {
        val field = TopicListFragment::class.java.getDeclaredField(name).apply { isAccessible = true }
        return field.get(fragment)
    }

    private fun rowCount(): Int = listView()?.adapter?.itemCount ?: 0

    private fun listView(): RecyclerListView? = contentListOf(harness.activity)
}
