package io.github.baba983.nativedo.bookmarks

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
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
import io.github.baba983.nativedo.profile.ProfileActionsView
import io.github.baba983.nativedo.profile.ProfileFragment
import io.github.baba983.nativedo.topic.TopicFragment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.AlertsCreator
import java.net.URLDecoder

/**
 * Bookmarks: the reader's own list, and the menu that fills it.
 *
 * <p>The failures this pin: a reader who finds a post worth keeping has nowhere to put it, and a
 * bookmark list that is not reachable. Discourse's own bookmark is a post - {@code
 * POST /bookmarks.json} with the post's id, {@code DELETE /posts/{id}/bookmark} to take it back, and
 * {@code GET /u/{username}/bookmarks.json} for the list, which the site answers for the reader
 * themselves.</p>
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
internal class BookmarksTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    private fun pullBookmarks() {
        harness.layoutApp()
        val refresh = views(harness.visibleFragment()!!.fragmentView)
            .filterIsInstance<org.telegram.ui.Components.FeedRefreshLayout>().single { it.isShown }
        fun touch(action: Int, y: Int) {
            val event = MotionEvent.obtain(0, 0, action, refresh.width / 2f, dp(y.toFloat()).toFloat(), 0)
            refresh.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 80)
        for (step in 1..10) touch(MotionEvent.ACTION_MOVE, 80 + step * 24)
        touch(MotionEvent.ACTION_UP, 320)
    }

    @Test
    fun pullingFromTheProfileBookmarksKeepsRowsOnFailureAndRetriesPageZeroInsteadOfAppending() {
        site.serveFixture("u/baba.json", "user-profile.json")
        site.serveJson("user_actions.json", """{"user_actions":[]}""")
        val route = "u/baba/bookmarks.json"
        val release = java.util.concurrent.CountDownLatch(1)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        site.serveResponseByQuery(route) { path ->
            val response = okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json")
            if ("page=0" in path) {
                when (reads.incrementAndGet()) {
                    1 -> response.setBody(harness.fixture("user-bookmarks.json"))
                    2 -> response.setResponseCode(502)
                    else -> response.setBody("""{"bookmarks":[{"id":90,"topic_id":390,"title":"新书签"}]}""")
                }
            } else if (reads.get() == 1) {
                release.await(15, java.util.concurrent.TimeUnit.SECONDS)
                response.setBody("""{"bookmarks":[{"id":91,"topic_id":391,"title":"旧分页"}]}""")
            } else response.setBody("""{"bookmarks":[]}""")
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        val profile = ProfileFragment.forUser("baba", "Baba")
        harness.present(profile)
        harness.await("own profile") { profile.hasAction(ProfileActionsView.KEY_BOOKMARKS) }
        profile.onActionClicked(ProfileActionsView.KEY_BOOKMARKS, 0f, 0f)
        try {
            harness.await("old page one in flight") { site.queriesFor(route).size == 2 && rowCount() == 3 }
            val list = contentListOf(harness.activity)!!
            pullBookmarks()
            fun row(index: Int) = list.findViewHolderForAdapterPosition(index)?.itemView
            harness.await("refresh retry below the old rows") { row(2) is org.telegram.ui.Cells.TextSettingsCell }
            assertEquals(listOf(42L, 41L), (0..1).map { list.adapter!!.getItemId(it) })
            release.countDown()
            harness.idleClock(500)
            val retry = row(2) as org.telegram.ui.Cells.TextSettingsCell
            list.clickItem(retry, 2)
            list.clickItem(retry, 2)
            harness.await("only the new bookmark remains") {
                site.queriesFor(route).size == 5 && rowCount() == 1 && list.adapter!!.getItemId(0) == 90L
            }
            assertTrue(row(0)!!.createAccessibilityNodeInfo().contentDescription.toString().startsWith("新书签"))
            assertEquals(listOf(0, 1, 0, 0, 1).map { "page=$it&limit=20" }, site.queriesFor(route))
            assertTrue(site.recordedRequests.none { it.startsWith("DELETE") })
            harness.assertNoTelegramSideEffects()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aFailedNextPageKeepsTheBookmarksAndWaitsForOneTapOnTheFooter() {
        val route = "u/baba/bookmarks.json"
        val release = java.util.concurrent.CountDownLatch(1)
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        site.serveResponseByQuery(route) { path ->
            val page = path.substringAfter("page=").substringBefore('&').toInt()
            if (page == 1 && attempts.incrementAndGet() == 1) {
                release.await(15, java.util.concurrent.TimeUnit.SECONDS)
                return@serveResponseByQuery okhttp3.mockwebserver.MockResponse().setResponseCode(502)
            }
            val rows = if (page == 0) (1..20).joinToString { id ->
                """{"id":$id,"topic_id":${300 + id},"title":"书签 $id"}"""
            } else ""
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"bookmarks":[$rows]}""")
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(BookmarksFragment())
        harness.await("first page") { rowCount() == 20 }
        val list = contentListOf(harness.activity)!!
        fun footer() = list.findViewHolderForAdapterPosition(20)?.itemView
        try {
            list.scrollToPosition(19)
            harness.await("one loading row") { attempts.get() == 1 && rowCount() == 21 }
            list.scrollToPosition(20)
            harness.layoutApp()
            val spinner = footer() as org.telegram.ui.Cells.LoadingCell
            assertTrue(!list.longClickItem(spinner, 20))
            list.clickItem(spinner, 20)
            assertTrue(harness.visibleFragment() is BookmarksFragment)
            // RadialProgressView advances its arc only when drawn.
            repeat(20) { harness.frame(); harness.drawApp() }
            harness.renderApp("bookmarks-more-loading")
        } finally {
            release.countDown()
        }
        harness.await("retry instead of the spinner") { footer() is org.telegram.ui.Cells.TextSettingsCell }
        list.scrollBy(0, -100)
        list.scrollToPosition(20)
        harness.layoutApp()
        harness.idleClock(400)
        assertEquals(1, attempts.get())
        assertEquals(21, rowCount())
        assertTrue(list.findViewHolderForAdapterPosition(19)?.itemView is org.telegram.ui.Cells.DialogCell)
        val retry = footer()!!
        assertTrue(io.github.baba983.nativedo.harness.textsOf(retry).any { "点一下重试" in it })
        assertTrue(!list.longClickItem(retry, 20))
        harness.renderApp("bookmarks-more-failed")
        list.clickItem(retry, 20)
        list.clickItem(retry, 20)
        harness.await("end of list without a footer") { rowCount() == 20 }
        assertEquals(listOf("page=0&limit=20", "page=1&limit=20", "page=1&limit=20"), site.queriesFor(route))
        assertTrue(site.recordedRequests.none { it.startsWith("DELETE") })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun thePostMenuBookmarksTheFloorAndOffersToTakeItBack() {
        site.serveTopic(TOPIC_ID) { post -> post.put("cooked", "<p>一行值得留下的文字。</p>") }
        site.serveJson("bookmarks.json", """{"success":"OK","id":41}""")
        site.serveJson("posts/$POST_ID/bookmark", """{"success":"OK","topic_bookmarked":false}""")

        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Bookmark"))
        harness.await("the topic to load") { rowCount() == 1 }

        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        val postId = cell.messageObject!!.messageOwner.id.toLong()

        openTheMenu(cell)
        val items = menuItems()
        println("bookmarks: the menu offers $items")
        assertEquals(
            "the menu offers the bookmark and the post's text too",
            listOf("复制", "复制链接", "分享", "添加书签", "回复", "选择文本", "选择"),
            items,
        )

        clickMenuItem(menuRows(), "添加书签")
        harness.idle()

        harness.await("the site to take the bookmark") {
            site.recordedRequests.any { it.startsWith("POST /bookmarks.json") }
        }
        val body = site.requestBodyFor("bookmarks.json")
        println("bookmarks: body = $body csrf = " + site.csrfHeaderFor("bookmarks.json"))
        assertNotNull("the bookmark carried a body", body)
        val fields = body!!.split('&').associate { field ->
            field.substringBefore('=') to URLDecoder.decode(field.substringAfter('='), "UTF-8")
        }
        assertEquals("it is the post the reader is looking at", postId.toString(), fields["bookmarkable_id"])
        assertEquals("a post bookmark", "Post", fields["bookmarkable_type"])
        assertEquals("with the site's own default lifetime", "0", fields["auto_delete_preference"])
        assertEquals(
            "and the token the site asks its writes for",
            "csrf-token-demo",
            site.csrfHeaderFor("bookmarks.json"),
        )

        // The site took it, so the floor is bookmarked now - and the menu is where the reader sees
        // that: the answer to the write is what the next long press draws from.
        harness.await("the menu the reader opens again to offer the way back") {
            menuOffers("取消书签")
        }
        openTheMenu(cell)
        println("bookmarks: the menu now offers " + menuItems())
        clickMenuItem(menuRows(), "取消书签")
        harness.idle()
        harness.await("the site to be told the bookmark goes") {
            site.recordedRequests.any { it == "DELETE /posts/$postId/bookmark" }
        }
        assertEquals(
            "and with the token, like every write",
            "csrf-token-demo",
            site.csrfHeaderFor("posts/$postId/bookmark"),
        )
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun theReadersOwnProfileListsTheirBookmarksAndARowOpensItsFloor() {
        site.serveFixture("u/baba.json", "user-profile.json")
        // The site lists bookmarks twenty at a time and answers the page after the last one with
        // the bare empty body it uses for "nothing here" (no wrapper around it at all).
        site.serveJsonFor("u/baba/bookmarks.json") { path ->
            if (path.contains("page=1")) """{"bookmarks":[]}""" else harness.fixture("user-bookmarks.json")
        }
        site.serveJson("user_actions.json", """{"user_actions":[]}""")
        // The two bookmarks of the fixture are floors of the site's own topics: the row the reader
        // taps is about one of them.
        site.serveFixture("t/$BOOKMARKED_TOPIC_ID/${BOOKMARKED_FLOOR}.json", "topic-detail.json")

        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }

        val profile = ProfileFragment.forUser("baba", "Baba")
        harness.present(profile)
        harness.await("the reader's own profile") { site.requestPaths.contains("u/baba.json") }
        harness.await("the profile's own fields") { rowLabels().isNotEmpty() }
        harness.layoutApp()
        harness.renderApp("profile-own")
        // 书签 is one of the action row's buttons on the reader's own profile (the row under the
        // header), and pressing it is how the reader reaches their list.
        assertTrue(
            "the reader's own profile offers their bookmarks",
            profile.hasAction(ProfileActionsView.KEY_BOOKMARKS),
        )
        profile.onActionClicked(ProfileActionsView.KEY_BOOKMARKS, 0f, 0f)
        harness.idle()

        harness.await("the site for the reader's own bookmarks") {
            site.requestPaths.contains("u/baba/bookmarks.json")
        }
        harness.await("the bookmarks the site listed and the end of the list") {
            site.queriesFor("u/baba/bookmarks.json").size == 2 && rowCount() == 2
        }
        val asked = site.queriesFor("u/baba/bookmarks.json")
        println("bookmarks: asked $asked rows = " + rowCount())
        assertEquals(
            "the first page, asked the way the site pages it",
            "page=0&limit=20",
            asked.first(),
        )
        assertEquals(
            "and the bare empty answer is where the list ends, not another page",
            2,
            asked.size,
        )
        harness.layoutApp()
        harness.idleClock(600)
        harness.renderApp("bookmarks")

        // A long press is the list's own way back: the row leaves only once the site has
        // dropped that bookmark, by its own id - the second row's, not the first.
        site.serveJson("bookmarks/$SECOND_BOOKMARK_ID.json", """{"success":"OK","topic_bookmarked":false}""")
        val list = contentListOf(harness.activity) ?: throw AssertionError("no list")
        val second = list.getChildAt(1) ?: throw AssertionError("the list drew one row")
        assertTrue("a long press on a row opens its menu",
            second.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        harness.idle()
        val rowMenu = menuItems()
        println("bookmarks: the row menu offers $rowMenu")
        assertEquals(listOf("复制链接", "编辑备注", "设置提醒", "取消书签"), rowMenu)
        clickMenuItem(menuRows(), "取消书签")
        harness.idleClock(500)
        assertTrue("no edit while deletion is pending", !list.longClickItem(second, 1))
        val undo = views(org.telegram.ui.Components.Bulletin.getVisibleBulletin().layout)
            .filterIsInstance<org.telegram.ui.Components.Bulletin.UndoButton>().single()
        harness.renderApp("bookmark-undo")
        pullBookmarks()
        undo.performClick()
        harness.idleClock(6000)
        harness.await("refresh after undo") { site.queriesFor("u/baba/bookmarks.json").size == 4 && rowCount() == 2 }
        assertTrue(site.recordedRequests.none { it.startsWith("DELETE") })
        // Hold an old snapshot across the DELETE. It may neither restore the row nor repeat the write.
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponseByQuery("u/baba/bookmarks.json") { path ->
            release.await(15, java.util.concurrent.TimeUnit.SECONDS)
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json").setBody(
                if ("page=0" in path) harness.fixture("user-bookmarks.json") else """{"bookmarks":[]}""",
            )
        }
        openRowMenu(1)
        clickMenuItem(menuRows(), "取消书签")
        harness.idleClock(500)
        try {
            pullBookmarks()
            harness.await("refresh during the undo window") { site.queriesFor("u/baba/bookmarks.json").size == 5 }
            harness.idleClock(6000)
            harness.await("the acknowledged row to leave") { rowCount() == 1 }
        } finally {
            release.countDown()
        }
        harness.await("the stale refresh and the end of the list") {
            site.queriesFor("u/baba/bookmarks.json").drop(5).any { "page=1" in it } && rowCount() == 1
        }
        assertEquals(1, site.recordedRequests.count { it == "DELETE /bookmarks/$SECOND_BOOKMARK_ID.json" })

        // A bookmark is a post in a topic: the row opens that topic at that floor. The row left is
        // the first bookmark, so this also shows the long press removed the one it was on.
        val bookmarks = contentListOf(harness.activity) ?: throw AssertionError("no list")
        val first = bookmarks.getChildAt(0) ?: throw AssertionError("the list drew no rows")
        bookmarks.clickItem(first, positionOf(first))
        harness.await("the topic at the floor the bookmark is on") {
            site.requestPaths.contains("t/$BOOKMARKED_TOPIC_ID/$BOOKMARKED_FLOOR.json")
        }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Taking bookmarks back while the list still has pages. The failures: a crash when the next page
     * lands, because the rows and their authors no longer match; a whole-topic bookmark sent as if
     * its id were a post's; and the row that moved up a page never being read at all.
     */
    @Test
    fun removingARowLeavesTheRestOfTheListReadable() {
        val stored = (1L..25L).toMutableList()
        site.serveJsonFor("u/baba/bookmarks.json") { path ->
            val page = path.substringAfter("page=").substringBefore('&').toInt()
            val rows = synchronized(stored) { stored.drop(page * 20).take(20) }.map { id ->
                org.json.JSONObject().put("id", id).put("bookmarkable_id", 500 + id)
                    .put("bookmarkable_type", if (id == 2L) "Topic" else "Post")
                    .put("topic_id", 300 + id).put("linked_post_number", 1).put("title", "书签 $id")
                    .put("user", org.json.JSONObject().put("id", 40 + id).put("username", "u$id").put("name", "U$id")
                        .put("avatar_template", "/user_avatar/linux.do/u$id/{size}/1.png"))
            }
            if (rows.isEmpty()) """{"bookmarks":[]}"""
            else org.json.JSONObject().put("user_bookmark_list",
                org.json.JSONObject().put("bookmarks", org.json.JSONArray(rows))).toString()
        }
        site.serveFor("bookmarks/2.json") { method ->
            if (method == "DELETE") synchronized(stored) { stored.remove(2L) }
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"success":"OK","topic_bookmarked":false}""")
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(BookmarksFragment())
        harness.await("the first page") { rowCount() == 20 }
        harness.layoutApp()

        val list = contentListOf(harness.activity)!!
        val second = list.getChildAt(1)
        list.longClickItem(second, list.getChildAdapterPosition(second))
        harness.idle()
        clickMenuItem(menuRows(), "取消书签")
        harness.idleClock(6000)
        harness.await("the row to leave") { rowCount() == 19 }
        assertTrue(!second.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        val shifted = list.findViewHolderForAdapterPosition(1)!!.itemView
        assertTrue(shifted.createAccessibilityNodeInfo().contentDescription.toString().startsWith("书签 3"))

        harness.await("every other bookmark and the empty final page") {
            list.scrollToPosition(rowCount() - 1)
            harness.layoutApp()
            site.queriesFor("u/baba/bookmarks.json").any { "page=2" in it } && rowCount() == 24
        }
        assertEquals("the list ends there", 24, rowCount())
        list.scrollToPosition(23)
        harness.layoutApp()
        val last = list.findViewHolderForAdapterPosition(23)!!.itemView
        assertTrue(last.createAccessibilityNodeInfo().contentDescription.toString().startsWith("书签 25"))
        harness.assertNoTelegramSideEffects()
    }

    private fun openNote(): Pair<AlertDialog, AlertsCreator.ThemedCursorEditText> {
        openRowMenu(0)
        clickMenuItem(menuRows(), "编辑备注")
        harness.idleClock(400)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        return dialog to views(dialog.window!!.decorView).filterIsInstance<AlertsCreator.ThemedCursorEditText>().single()
    }

    private fun firstDescription() = contentListOf(harness.activity)!!
        .findViewHolderForAdapterPosition(0)?.itemView?.createAccessibilityNodeInfo()?.contentDescription.toString()

    /** A refusal must not lose the draft, a stale refresh must not undo it, and clearing it must not cancel the reminder. */
    @Test
    fun editingAndClearingTheNotePreservesTheTitleAndReminderAcrossAnOlderRefresh() {
        val at = java.time.Instant.now().plusSeconds(86400).toString()
        val route = "u/baba/bookmarks.json"
        val release = java.util.concurrent.CountDownLatch(1)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        site.serveJsonFor(route) { path ->
            if ("page=0" in path) {
                if (reads.incrementAndGet() > 1) release.await(15, java.util.concurrent.TimeUnit.SECONDS)
                """{"bookmarks":[{"id":42,"topic_id":101,"title":"原话题","name":"旧备注","reminder_at":"$at","excerpt":"摘要"}]}"""
            } else """{"bookmarks":[]}"""
        }
        val writes = java.util.concurrent.atomic.AtomicInteger()
        site.serveResponse("bookmarks/42.json") {
            val reply = okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json")
            if (writes.incrementAndGet() == 1) reply.setResponseCode(400).setBody("""{"errors":["修改失败"]}""")
            else reply.setBody("""{"success":"OK"}""")
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(BookmarksFragment())
        harness.await("bookmarks") { site.queriesFor(route).size == 2 && rowCount() == 1 }
        assertTrue(firstDescription().startsWith("原话题，提醒："))
        assertTrue("备注：旧备注" in firstDescription())
        try {
            pullBookmarks()
            harness.await("stale snapshot held") { reads.get() == 2 }
            val (editor, input) = openNote()
            assertEquals("旧备注", input.text.toString())
            input.setText("新备注 & +")
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            save.performClick()
            save.performClick()
            harness.await("refusal keeps the draft") { input.isEnabled && input.error != null }
            assertTrue(editor.isShowing)
            assertEquals(1, writes.get())
            assertEquals("新备注 & +", input.text.toString())
            assertTrue("旧备注" in firstDescription())
            save.performClick()
            harness.await("explicit retry accepted") { !editor.isShowing && "新备注 & +" in firstDescription() }
            assertEquals(mapOf("name" to "新备注 & +", "reminder_at" to at), reminderFields())
        } finally {
            release.countDown()
        }
        harness.await("refresh drained") { site.queriesFor(route).size == 4 && rowCount() == 1 }
        assertTrue("新备注 & +" in firstDescription())
        val (editor, input) = openNote()
        assertEquals("新备注 & +", input.text.toString())
        input.setText("")
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        harness.await("excerpt restored") { !editor.isShowing && "摘要" in firstDescription() }
        assertTrue(firstDescription().startsWith("原话题，提醒："))
        assertEquals(mapOf("reminder_at" to at), reminderFields())
        assertEquals(3, site.recordedRequests.count { it == "PUT /bookmarks/42.json" })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun anOpenEditorCannotOverwriteANewerReminderOrWriteAfterLogout() {
        val route = "u/baba/bookmarks.json"
        val release = java.util.concurrent.CountDownLatch(1)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val at = java.time.Instant.now().plusSeconds(86400).toString()
        site.serveJsonFor(route) { path ->
            if ("page=0" !in path) return@serveJsonFor """{"bookmarks":[]}"""
            val reminder = if (reads.incrementAndGet() == 1) "" else {
                release.await(15, java.util.concurrent.TimeUnit.SECONDS)
                at
            }
            """{"bookmarks":[{"id":42,"topic_id":101,"title":"原话题","reminder_at":"$reminder"}]}"""
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(BookmarksFragment())
        harness.await("bookmark") { site.queriesFor(route).size == 2 && rowCount() == 1 }
        val (editor, input) = try {
            pullBookmarks()
            harness.await("refresh in flight") { reads.get() == 2 }
            openNote()
        } finally {
            release.countDown()
        }
        input.setText("旧快照")
        harness.await("reminder changed underneath the editor") { "提醒：" in firstDescription() }
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(editor.isShowing && input.error != null)
        editor.dismiss()
        harness.idleClock(400)
        val (next, nextInput) = openNote()
        nextInput.setText("不同会话")
        NativeDo.container(harness.activity).sessionCoordinator.onLogout()
        next.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        harness.idleClock(400)
        assertTrue(site.recordedRequests.none { it.startsWith("PUT /bookmarks/") })
        next.dismiss()
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aNoteCannotSilentlyClearAnExpiredReminder() {
        site.serveJsonFor("u/baba/bookmarks.json") { path ->
            if ("page=0" in path) {
                """{"bookmarks":[{"id":42,"topic_id":101,"title":"话题","reminder_at":"2020-01-01T00:00:00Z"}]}"""
            } else """{"bookmarks":[]}"""
        }
        harness.bootApp()
        harness.await("feed") { rowCount() == 2 }
        harness.present(BookmarksFragment())
        harness.await("bookmark") { rowCount() == 1 }
        val (editor, input) = openNote()
        assertEquals("", input.text.toString())
        input.setText("不要丢失提醒")
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        harness.idleClock(400)
        assertTrue(editor.isShowing && "过期" in input.error.toString())
        assertTrue(site.recordedRequests.none { it.startsWith("PUT /bookmarks/") })
        editor.dismiss()
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Reminders. The failures: one set for the wrong bookmark or the wrong hour (the site speaks
     * UTC), one that wipes the note the reader gave the bookmark on the web, a row that does not say
     * it has one, and no way to change or take it back.
     */
    @Test
    fun aBookmarkRemindsTheReaderAndTheReminderCanBeTakenBack() {
        site.serveJsonFor("u/baba/bookmarks.json") { path ->
            if (path.contains("page=0")) harness.fixture("user-bookmarks.json") else """{"bookmarks":[]}"""
        }
        site.serveJson("bookmarks/42.json", """{"success":"OK"}""")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(BookmarksFragment())
        harness.await("the bookmarks") { rowCount() == 2 }
        harness.layoutApp()
        openRowMenu(0)
        clickMenuItem(menuRows(), "设置提醒")
        harness.idleClock(400)
        val sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog() as org.telegram.ui.ActionBar.BottomSheet
        assertEquals(listOf("3 小时后", "明天上午 8:00", "下周一上午 8:00", "选择时间…"),
            sheet.itemViews.map { it.textView.text.toString() })
        harness.renderComposite(".amp/in/artifacts/nativedo/bookmark-reminder-times.png")
        val tomorrow = java.time.LocalDate.now().plusDays(1).atTime(8, 0).atZone(java.time.ZoneId.systemDefault()).toInstant()
        sheet.dismissWithButtonClick(1)
        harness.await("the reminder") { site.recordedRequests.contains("PUT /bookmarks/42.json") }
        val sent = reminderFields()
        assertEquals("the reader's own note stays", "Baba", sent["name"])
        assertEquals(tomorrow, java.time.Instant.parse(sent["reminder_at"]))
        awaitInNote("提醒你")
        harness.layoutApp()
        harness.renderApp("bookmark-with-reminder")
        openRowMenu(0)
        assertEquals(listOf("复制链接", "编辑备注", "修改提醒", "取消提醒", "取消书签"), menuItems())
        clickMenuItem(menuRows(), "取消提醒")
        harness.await("the reminder to go") { site.requestBodiesFor("bookmarks/42.json").size == 2 }
        assertEquals(mapOf("name" to "Baba"), reminderFields())
        awaitInNote("已取消提醒")
        openRowMenu(0)
        assertEquals(listOf("复制链接", "编辑备注", "设置提醒", "取消书签"), menuItems())
        harness.assertNoTelegramSideEffects()
    }

    /** The moment of bookmarking is when a reader knows they want to come back to it. */
    @Test
    fun aNewBookmarkOffersAReminderAtOnce() {
        site.serveTopic(TOPIC_ID) { post -> post.put("cooked", "<p>一行值得留下的文字。</p>") }
        site.serveJson("bookmarks.json", """{"success":"OK","id":77}""")
        site.serveJson("bookmarks/77.json", """{"success":"OK"}""")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Bookmark"))
        harness.await("the topic to load") { rowCount() == 1 }
        openTheMenu(laidOutCells().first())
        clickMenuItem(menuRows(), "添加书签")
        val offer = awaitInNote("设置提醒")
        offer.let { if (it.hasOnClickListeners()) it else it.parent as View }.performClick()
        harness.idleClock(400)
        (org.robolectric.shadows.ShadowDialog.getLatestDialog() as org.telegram.ui.ActionBar.BottomSheet)
            .dismissWithButtonClick(0)
        harness.await("the new bookmark's reminder") { site.recordedRequests.contains("PUT /bookmarks/77.json") }
        harness.assertNoTelegramSideEffects()
    }

    /** The text holding [part] in the passing note. */
    private fun awaitInNote(part: String): View =
        views(harness.awaitNote(part).layout).first { it is TextView && part in it.text }

    private fun openRowMenu(index: Int) {
        val list = contentListOf(harness.activity)!!
        list.longClickItem(list.getChildAt(index), index)
        harness.idle()
    }

    private fun reminderFields(): Map<String, String> = site.requestBodyFor("bookmarks/42.json")!!.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    /** A blank page says neither that the read failed nor that there is nothing to read. */
    @Test
    fun aListWithNoRowsSaysWhyAndCanBeAskedAgain() {
        site.serveResponse("u/baba/bookmarks.json") { okhttp3.mockwebserver.MockResponse().setResponseCode(502) }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(BookmarksFragment())
        harness.await("the failure to be said") { shownText().any { "点一下重试" in it } }
        harness.idleClock(400)
        harness.renderApp("bookmarks-failed")

        site.serveResponse("u/baba/bookmarks.json") {
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"bookmarks":[]}""")
        }
        views(harness.visibleFragment()!!.fragmentView)
            .filterIsInstance<org.telegram.ui.Components.EmptyTextProgressView>().single().performClick()
        harness.await("the empty list to be said") { shownText().any { "还没有书签" in it } }
        harness.idleClock(400)
        harness.renderApp("bookmarks-empty")
        harness.assertNoTelegramSideEffects()
    }

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group ->
            (0 until group.childCount).flatMap { views(group.getChildAt(it)) }
        }.orEmpty())

    private fun shownText(): List<String> = views(harness.visibleFragment()!!.fragmentView)
        .filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    /**
     * Whether the menu the reader opens offers [item]. The menu is what the reader sees, so it is
     * what a test can read: opening it is exactly what the reader does.
     */
    private fun menuOffers(item: String): Boolean {
        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        openTheMenu(cell)
        val offered = menuItemLabels(latestItemOptionsMenu(harness.activity)).contains(item)
        harness.idle()
        return offered
    }

    private fun openTheMenu(cell: ChatMessageCell) {
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idle()
    }

    private fun menuItems(): List<String> = menuItemLabels(menuRows())

    /** The menu's rows are upstream's own ItemOptions items, one per choice. */
    private fun menuRows(): List<org.telegram.ui.ActionBar.ActionBarMenuSubItem> =
        latestItemOptionsMenu(harness.activity)

    /** The labels the profile's own rows draw, for the row that opens the bookmarks. */
    private fun rowLabels(): List<String> {
        val list = contentListOf(harness.activity) ?: return emptyList()
        return (0 until list.childCount).flatMap { index -> rowLabelsOf(list.getChildAt(index)) }
    }

    private fun rowLabelsOf(view: View): List<String> {
        val out = mutableListOf<String>()
        collectText(view, out)
        return out
    }

    private fun collectText(view: View?, out: MutableList<String>) {
        when (view) {
            is TextView -> out += view.text.toString()
            is ViewGroup -> for (index in 0 until view.childCount) collectText(view.getChildAt(index), out)
        }
    }

    private fun positionOf(view: View): Int {
        val list = contentListOf(harness.activity) ?: return -1
        val first = (list.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: return -1
        // The list's children sit consecutively from the first attached one, and the collapsing
        // header's padding can leave the first ones inside the padding area, which the layout
        // manager does not count as visible; the attached window starts a few rows above its answer.
        val visibleIndex = (0 until list.childCount).firstOrNull { index ->
            list.getChildAt(index).bottom > list.paddingTop
        } ?: return -1
        val index = (0 until list.childCount).firstOrNull { list.getChildAt(it) === view } ?: return -1
        return first + (index - visibleIndex)
    }

    private fun rowCount(): Int = contentRowCount(harness)

    private fun laidOutCells(): List<ChatMessageCell> {
        val list = contentListOf(harness.activity) ?: return emptyList()
        return (0 until list.childCount)
            .map { list.getChildAt(it) }
            .filterIsInstance<ChatMessageCell>()
    }

    private companion object {
        const val TOPIC_ID = 707L
        const val POST_ID = 1001L
        const val BOOKMARKED_TOPIC_ID = 101L
        const val BOOKMARKED_FLOOR = 2
        const val SECOND_BOOKMARK_ID = 41L
    }
}
