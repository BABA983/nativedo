package io.github.baba983.nativedo.topic

import android.view.View
import android.view.ViewGroup
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.contentRowCount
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.Cells.DialogRadioCell
import org.telegram.ui.Components.RecyclerListView

/**
 * The topic list's tag filter.
 *
 * <p>The failure this pins: linux.do runs on tags as much as on categories, so a list that can only
 * be narrowed by category hides most of its topics. The bar carries the site's tags - read from
 * {@code /tags.json} - in a dialog, and picking one asks for that tag's own feed
 * ({@code /tag/{slug}/l/latest.json}); picking a category as well asks for the site's combined
 * route, and clearing returns to what the category alone asks for. What the filter is set to is
 * visible in the title and droppable from the bar, because a filter a reader cannot see is one they
 * cannot trust.</p>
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
internal class TopicTagsTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serveFixture("categories.json", "categories.json")
        site.serveFixture("c/develop/4/l/latest.json", "category-latest.json")
        site.serveFixture("tags.json", "tags.json")
        site.serveFixture("tag/android/12/l/latest.json", "tag-latest.json")
        site.serveFixture("tags/c/develop/4/android/12/l/latest.json", "category-latest.json")
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun tagLoadingFailureAndEmptyAreDifferentAndOnlyFailureRetries() {
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponse("tags.json") {
            release.await(15, java.util.concurrent.TimeUnit.SECONDS)
            okhttp3.mockwebserver.MockResponse().setResponseCode(502)
        }
        fun label() = menuItem(TopicListFragment.TAG_ITEM)?.contentDescription.toString()
        try {
            harness.bootApp()
            harness.await("feed before tags") { rowCount() == 2 && "正在加载" in label() }
            clickMenuItem(TopicListFragment.TAG_ITEM)
            harness.awaitNote("正在加载标签")
            harness.idleClock(300)
            harness.renderApp("topic-tags-loading")
            assertEquals(1, site.queriesFor("tags.json").size)
        } finally {
            release.countDown()
        }
        harness.await("failed tags, not an empty list") { "查看重试选项" in label() }
        site.serveResponse("tags.json") {
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json").setBody("""{"tags":[]}""")
        }
        clickMenuItem(TopicListFragment.TAG_ITEM)
        val note = harness.awaitNote("标签加载失败")
        harness.idleClock(300)
        harness.renderApp("topic-tags-retrying")
        assertEquals(1, site.queriesFor("tags.json").size)
        (note.layout as org.telegram.ui.Components.Bulletin.ButtonLayout).button.performClick()
        harness.await("successful empty tags") { label() == "标签筛选，暂无可选标签" }
        clickMenuItem(TopicListFragment.TAG_ITEM)
        harness.awaitNote("暂无可选标签")
        harness.idleClock(300)
        harness.renderApp("topic-tags-empty")
        assertEquals(2, site.queriesFor("tags.json").size)
        assertEquals(2, rowCount())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aNewReaderDoesNotInheritThePreviousReadersTagSheet() {
        site.serveFixture("tag/docker/13/l/latest.json", "tag-latest.json")
        harness.bootApp()
        harness.await("the tag menu") { menuItem(TopicListFragment.TAG_ITEM)?.contentDescription == "标签筛选" }
        pickTag("#docker")
        harness.await("the first reader's filtered feed") { rowCount() == 1 }
        harness.idleClock(400)
        openSheetRows()
        val sheet = ShadowDialog.getLatestDialog() as SearchPickerSheet
        site.serveJson("tags.json", """{"tags":[]}""")
        kotlinx.coroutines.runBlocking {
            NativeDo.container(harness.context).sessionCoordinator.completeLoginFromWebViewStaged("another")
        }
        harness.await("the old sheet dismissed and the new reader's empty result") {
            !sheet.isShowing && menuItem(TopicListFragment.TAG_ITEM)?.contentDescription == "标签筛选，暂无可选标签"
        }
        assertEquals(2, site.queriesFor("tags.json").size)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun theBarOffersTheSitesTagsAndOneTagNarrowsTheFeedUntilItIsDropped() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's tags to arrive") { site.requestPaths.contains("tags.json") }
        harness.layoutApp()
        harness.renderApp("topic-tags-all")

        pickTag("#android")

        harness.await("the tag's own feed") {
            site.requestPaths.contains("tag/android/12/l/latest.json")
        }
        harness.await("the list to hold that tag's topics") { rowCount() == 1 }
        println("tags: asked=" + site.queriesFor("tag/android/12/l/latest.json"))
        assertEquals(
            "the tag travels as its slug and its id: the site looks a slug alone up as a name",
            "/tag/android/12/l/latest.json?page=0",
            site.recordedRequests.last { it.startsWith("GET /tag/") }.removePrefix("GET "),
        )
        harness.layoutApp()
        harness.drawApp()
        harness.idleClock(400)
        assertEquals(
            "the tag in hand is named in the title",
            "#android",
            title(),
        )
        val checked = openSheetRows().filter { (cell, _) -> cell.isChecked }.map { it.second }
        assertEquals("the sheet checks the tag in hand", listOf("#android"), checked)
        harness.idleClock(600)
        harness.renderComposite(".amp/in/artifacts/nativedo/topic-tag-sheet.png")
        (ShadowDialog.getLatestDialog() as SearchPickerSheet).dismiss()
        harness.idle()
        harness.renderApp("topic-tags")

        clearTagInSheet()
        harness.await("the unfiltered feed") {
            // The head of the feed, not a later page of it: one read at boot and one when the
            // tag was dropped.
            site.queriesFor("latest.json").count { it.contains("page=0") } == 2
        }
        harness.await("the list to hold it again") { rowCount() == 2 }
        assertEquals(
            "clearing the tag leaves nothing selected",
            "NativeDo",
            title(),
        )
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aTagAndACategoryTogetherAskTheSitesCombinedRoute() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's categories to arrive") { site.requestPaths.contains("categories.json") }
        harness.await("the site's tags to arrive") { site.requestPaths.contains("tags.json") }

        // The category first, the way the strip hands it over.
        harness.layoutApp()
        val strip = viewsUnder(harness.activity.window.decorView)
            .filterIsInstance<org.telegram.ui.Components.FilterTabsView>().firstOrNull()
            ?: throw AssertionError("the topic list carries no category strip")
        val tabPosition = (0 until strip.tabsCount).first { position ->
            strip.getTab(position)!!.title.toString().contains(CATEGORY)
        }
        val container = strip.tabsContainer
        val tab = (0 until container.childCount)
            .map { index -> container.getChildAt(index) }
            .first { it.id == strip.getTab(tabPosition)!!.id }
        container.clickItem(tab, tabPosition)
        harness.idle()
        harness.await("that category's own feed") { site.requestPaths.contains("c/develop/4/l/latest.json") }
        harness.await("its rows") { rowCount() == 3 }

        pickTag("#android")

        harness.await("the combined route") {
            site.requestPaths.contains("tags/c/develop/4/android/12/l/latest.json")
        }
        println("tags: with a category, asked=" +
            site.queriesFor("tags/c/develop/4/android/12/l/latest.json"))
        harness.layoutApp()
        harness.drawApp()
        harness.idleClock(400)
        assertEquals(
            "the title names both filters",
            "$CATEGORY · #android",
            title(),
        )
        harness.renderApp("topic-category-tag")

        clearTagInSheet()
        harness.await("the category on its own again") {
            // The category's head, not a later page of it: one read at the tab, one at the drop.
            site.queriesFor("c/develop/4/l/latest.json").count { it.contains("page=0") } == 2
        }
        assertEquals(
            "dropping the tag keeps the category",
            "$CATEGORY",
            title(),
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The strip lists only top-level categories; a long press on one with children offers them,
     * as Telegram's long press on a folder tab does. The failure modes: a press that offers
     * nothing, a child whose pick opens its parent's feed, or a child that never gets a tab.
     */
    @Test
    fun aLongPressOnACategoryOffersItsSubcategories() {
        site.serveFixture("c/domestic-lv1/99/l/latest.json", "category-latest.json")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's categories to arrive") { site.requestPaths.contains("categories.json") }
        harness.layoutApp()
        val strip = viewsUnder(harness.activity.window.decorView)
            .filterIsInstance<org.telegram.ui.Components.FilterTabsView>().first()
        val position = (0 until strip.tabsCount).first { strip.getTab(it)!!.title.toString().contains("国内吹水") }
        val list = strip.tabsContainer
        val tab = (0 until list.childCount).map { list.getChildAt(it) }
            .first { it.id == strip.getTab(position)!!.id }
        assertEquals("the long press is taken", true, list.longClickItem(tab, position))
        harness.layoutApp()

        val menu = io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity)
        val labels = io.github.baba983.nativedo.harness.menuItemLabels(menu)
        println("tags: the category menu offers $labels")
        assertEquals("the parent, its child, then the reader's own level", 3, labels.size)
        assertEquals("全部 国内吹水", labels[0])
        harness.renderComposite(".amp/in/artifacts/nativedo/topic-subcategory-menu.png")
        io.github.baba983.nativedo.harness.clickMenuItem(menu, labels[1])
        harness.idle()

        harness.await("the subcategory's own feed") { site.requestPaths.contains("c/domestic-lv1/99/l/latest.json") }
        harness.idleClock(400)
        assertEquals("the title names the subcategory", "一号水区", title())
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Following and muting a board or a tag. The failure modes: a board without children that
     * offers nothing, a level shown as changed though the site refused it, a mute that leaves the
     * board's topics in the list being read, and a tag written before its present level is known.
     */
    @Test
    fun aBoardAndATagTakeTheReadersOwnLevel() {
        var refuse = true
        site.serveFor("category/4/notifications.json") { method ->
            assertEquals("POST", method)
            if (refuse) {
                okhttp3.mockwebserver.MockResponse().setResponseCode(422).setBody("""{"errors":["稍后再试"]}""")
            } else {
                okhttp3.mockwebserver.MockResponse().setBody("""{"success":"OK","indirectly_muted_category_ids":[]}""")
            }
        }
        site.serveFor("tag/13/notifications.json") { method ->
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json").setBody(
                if (method == "GET") """{"tag_notification":{"id":13,"name":"docker","notification_level":2}}"""
                else """{"watched_tags":[],"watching_first_post_tags":[],"tracked_tags":[],"muted_tags":[],"regular_tags":[]}""",
            )
        }
        site.serveFixture("tag/docker/13/l/latest.json", "tag-latest.json")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's categories to arrive") { site.requestPaths.contains("categories.json") }
        harness.layoutApp()

        assertEquals(listOf("通知级别 · 常规"), longPressBoard(CATEGORY))
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/board-menu.png")
        pick("通知级别 · 常规")
        assertEquals(listOf("静音", "常规", "关注第一个帖子", "跟踪", "关注"), menuLabels())
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/board-levels.png")
        pick("静音")
        harness.awaitNote("设置失败")
        assertEquals("a refusal changes nothing", listOf("通知级别 · 常规"), longPressBoard(CATEGORY))

        refuse = false
        val reads = site.queriesFor("latest.json").count { it.contains("page=0") }
        pick("通知级别 · 常规")
        pick("静音")
        harness.await("the list without the muted board") {
            site.queriesFor("latest.json").count { it.contains("page=0") } == reads + 1
        }
        assertEquals("notification_level=0", site.requestBodiesFor("category/4/notifications.json").last())
        assertEquals(listOf("通知级别 · 静音"), longPressBoard(CATEGORY))
        pick("通知级别 · 静音")
        pick("静音") // the level in force is not written again
        assertEquals(2, site.requestBodiesFor("category/4/notifications.json").size)

        harness.await("the site's tags to arrive") { site.requestPaths.contains("tags.json") }
        pickTag("#docker")
        harness.await("the tag's feed") { site.requestPaths.contains("tag/docker/13/l/latest.json") && rowCount() == 1 }
        (ShadowDialog.getLatestDialog() as? SearchPickerSheet)?.dismiss()
        harness.idleClock(400)
        viewsUnder(harness.activity.window.decorView).first { it.contentDescription == "更多" && it.isShown }.performClick()
        harness.idle()
        pick("#docker 的通知级别")
        harness.await("the tag's present level") { "关注" in menuLabels() }
        pick("关注")
        harness.await("the tag's new level") {
            site.recordedRequests.any { it.startsWith("PUT /tag/13/notifications.json") }
        }
        assertEquals(
            "tag_notification[notification_level]=3",
            java.net.URLDecoder.decode(site.requestBodiesFor("tag/13/notifications.json").last(), "UTF-8"),
        )
        harness.awaitNote("#docker")
        harness.assertNoTelegramSideEffects()
    }

    private fun menuLabels() = io.github.baba983.nativedo.harness.menuItemLabels(
        io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity),
    )

    private fun pick(label: String) {
        io.github.baba983.nativedo.harness.clickMenuItem(
            io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity), label,
        )
        harness.idle()
        harness.layoutApp()
    }

    /** Holds a board's tab and answers what its menu offers. */
    private fun longPressBoard(name: String): List<String> {
        harness.idleClock(500)
        harness.layoutApp()
        val strip = viewsUnder(harness.activity.window.decorView)
            .filterIsInstance<org.telegram.ui.Components.FilterTabsView>().first()
        val position = (0 until strip.tabsCount).first { strip.getTab(it)!!.title.toString().contains(name) }
        val list = strip.tabsContainer
        val tab = (0 until list.childCount).map { list.getChildAt(it) }.first { it.id == strip.getTab(position)!!.id }
        assertEquals("the long press is taken", true, list.longClickItem(tab, position))
        harness.layoutApp()
        return menuLabels()
    }

    /** The sheet the bar's tag item opens, with the site's own tags in it: one row tapped. */
    private fun pickTag(label: String) {
        val rows = openSheetRows()
        println("tags: the sheet offers " + rows.map { it.second })
        val (cell, _) = rows.firstOrNull { (_, text) -> text == label }
            ?: throw AssertionError("the sheet has no $label: " + rows.map { it.second })
        val list = cell.parent as RecyclerListView
        list.clickItem(cell, list.getChildAdapterPosition(cell))
        harness.idle()
        assertEquals("标签筛选，已选 $label", menuItem(TopicListFragment.TAG_ITEM)?.contentDescription)
    }

    /** Drops the tag in hand through the sheet section's own 清除. */
    private fun clearTagInSheet() {
        openSheetRows()
        val sheet = ShadowDialog.getLatestDialog() as SearchPickerSheet
        val clear = viewsUnder(sheet.window!!.decorView)
            .filterIsInstance<org.telegram.ui.Components.AnimatedTextView>()
            .firstOrNull { it.hasOnClickListeners() && it.text.toString() == "清除" }
            ?: throw AssertionError("the sheet offers no 清除")
        clear.performClick()
        harness.idle()
        assertEquals("标签筛选", menuItem(TopicListFragment.TAG_ITEM)?.contentDescription)
    }

    /** Opens the sheet (the tags arrive over the network, so press until it opens) and reads its rows. */
    private fun openSheetRows(): List<Pair<DialogRadioCell, String>> {
        var sheet: SearchPickerSheet? = null
        for (attempt in 0 until 50) {
            clickMenuItem(TopicListFragment.TAG_ITEM)
            sheet = ShadowDialog.getLatestDialog() as? SearchPickerSheet
            if (sheet != null && sheet.isShowing) break
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        val open = sheet ?: throw AssertionError("the tag item opened no sheet")
        val decor = open.window!!.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(harness.activity.window.decorView.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(harness.activity.window.decorView.height, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        harness.idle()
        return viewsUnder(decor).filterIsInstance<DialogRadioCell>().map { cell ->
            cell to viewsUnder(cell).filterIsInstance<android.widget.TextView>()
                .first().text.toString()
        }
    }

    /** The action bar's own item for [id], the way its menu holds one. */
    private fun menuItem(id: Int): View? =
        viewsUnder(harness.activity.window.decorView)
            .filterIsInstance<ActionBar>()
            .firstOrNull()
            ?.createMenu()
            ?.getItem(id)

    private fun clickMenuItem(id: Int) {
        harness.layoutApp()
        val item = menuItem(id) ?: throw AssertionError("the bar has no item $id")
        println("tags: clicking the bar item $id")
        item.performClick()
        harness.idle()
    }

    /** The bar's title, which is the text upstream's own title view is drawing. */
    private fun title(): String =
        viewsUnder(harness.activity.window.decorView)
            .filterIsInstance<org.telegram.ui.ActionBar.SimpleTextView>()
            .map { it.text.toString() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

    private fun viewsUnder(root: View): List<View> {
        val found = mutableListOf<View>()
        fun walk(view: View) {
            found += view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))
                }
            }
        }
        walk(root)
        return found
    }

    private fun rowCount(): Int = contentRowCount(harness)

    private companion object {
        const val CATEGORY = "开发调优"
    }
}
