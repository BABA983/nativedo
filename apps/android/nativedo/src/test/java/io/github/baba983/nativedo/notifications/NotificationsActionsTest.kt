package io.github.baba983.nativedo.notifications

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.recyclerview.widget.LinearLayoutManager
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.textsOf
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
import io.github.baba983.nativedo.messagecenter.MessageCenterFragment
import okhttp3.mockwebserver.MockResponse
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
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.DialogCell
import org.telegram.ui.Components.RecyclerListView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What a tap on a notification does, end to end.
 *
 * <p>The failures this pins: a tap that only navigates and never tells the site the notification
 * was read; a topic-less notification (a badge, the types the site gives no post) that is not
 * tappable at all, so it can never be cleared without the action bar; a topic that waits for the
 * read's answer, so a tap on a slow network does nothing for seconds; a read shown as done before
 * the site took the write, which turns a refusal into a lie; a badge moved by the screen's own
 * guess instead of the site's count; and an all-read action that marks one row or nothing.</p>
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
internal class NotificationsActionsTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private var container: AppContainer? = null

    @Before
    fun setUp() {
        site.start()
        // The badge seeds from the page; a later page says the inbox is empty.
        site.serveJson("", bootstrapHtml(allUnread = 5))
        site.serveJson("notifications.json", notificationsJson())
        site.serveJson("notifications/mark-read.json", """{"success":"OK"}""")
        site.serveJson("t/$TOPIC_ID/$FLOOR.json", topicAround(FLOOR))
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context).also { container = it } }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        container = null
        site.stop()
    }

    @Test
    fun tappingANotificationOpensItsFloorWithoutWaitingForTheRead() {
        val release = CountDownLatch(1)
        site.serveResponse("notifications/mark-read.json") {
            release.await(30, TimeUnit.SECONDS)
            okResponse()
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()

        val cells = notificationCells()
        assertEquals("one row per notification", 2, cells.size)
        assertTrue(cells[0].createAccessibilityNodeInfo().contentDescription.toString().contains("有回复的话题"))
        assertTrue(cells[0].performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))

        harness.await("the site to be told the notification is read") {
            site.recordedRequests.any { it == "PUT /notifications/mark-read.json" }
        }
        val body = site.requestBodyFor("notifications/mark-read.json").orEmpty()
        println("notifications: mark-read body = $body")
        assertTrue("the write names the notification the reader tapped", body.contains("id=$NOTIFICATION_ID"))

        harness.await("the topic at the notification's floor") {
            site.requestPaths.contains("t/$TOPIC_ID/$FLOOR.json")
        }
        harness.await("the floor to be drawn") { drawnPostIds().isNotEmpty() }
        assertEquals(
            "the floor the notification is about",
            POST_ID_BASE + FLOOR,
            drawnPostIds().first(),
        )
        harness.renderApp("notification-marked-read")
        release.countDown()
        harness.topFragment()!!.finishFragment(false)
        harness.await("the row to be read once the site took it") {
            notificationCells().firstOrNull()?.getHasUnread() == false
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aTopiclessNotificationIsMarkedReadWithoutOpeningAnything() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()
        val stackBefore = harness.fragmentStack().size

        val badge = notificationCells().last()
        listView()!!.clickItem(badge, positionOf(badge))

        harness.await("the site to be told the topic-less notification is read") {
            site.recordedRequests.any { it == "PUT /notifications/mark-read.json" }
        }
        assertEquals(
            "the badge's own id, not a topic",
            "id=$BADGE_ID",
            site.requestBodyFor("notifications/mark-read.json"),
        )
        assertEquals("no screen was pushed for a notification with no post", stackBefore, harness.fragmentStack().size)
        assertTrue(
            "nothing was read as a topic",
            site.requestPaths.none { it.startsWith("t/") },
        )
        harness.await("the row to lose its unread badge") {
            notificationCells().last().getHasUnread().not()
        }
        harness.layoutApp()
        harness.renderApp("notification-topicless-read")
        val read = notificationCells().last()
        assertTrue(!read.createAccessibilityNodeInfo().isClickable)
        assertTrue(!read.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue(!read.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        harness.assertNoTelegramSideEffects()
    }

    /**
     * What each type says and opens. The failure modes: a type said to be another (a followed
     * category's new post called a new topic), a person left out of a row without a topic, the
     * reader named as who did it, the number of posts read as a number of people, and a row the web
     * opens that goes nowhere here.
     */
    @Test
    fun eachTypeSaysWhatHappenedAndOpensWhatItIsAbout() {
        site.serveJson("chat/api/channels/71.json", harness.fixture("chat-channel.json"))
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveJson("chat/api/channels/71/read.json", harness.fixture("chat-read.json"))
        site.serveFixture("u/searcher.json", "user-profile.json")
        val rows = listOf(
            topicRow(17) to ("话题甲" to "searcher · 发了新话题"),
            topicRow(36) to ("话题甲" to "searcher · 发了新帖子"),
            topicRow(6) to ("话题甲" to "searcher · 发来了私信"),
            topicRow(9) to ("话题甲" to "searcher · 发了新回复"),
            topicRow(26) to ("话题甲" to "你在这个话题投的票已退回"),
            row(19, """{"display_username":"searcher","username":"searcher","count":5}""") to
                ("searcher" to "赞了你的 5 个帖子"),
            row(12, """{"badge_id":12,"badge_name":"热心肠","badge_slug":"warm","username":"baba"}""") to
                ("获得了徽章「热心肠」" to ""),
            row(29, """{"chat_message_id":9002,"chat_channel_id":71,"mentioned_by_username":"searcher","chat_channel_title":"站点反馈"}""") to
                ("站点反馈" to "searcher · 在聊天里提到了你"),
            row(800, """{"display_username":"searcher"}""") to ("searcher" to "关注了你"),
        )
        val items = rows.mapIndexed { index, (row, _) -> row.replace("ID", (9000 - index).toString()) }
        site.serveJson("notifications.json", """{"notifications":[${items.joinToString(",")}]}""")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(NotificationsFragment())
        harness.await("the notifications to arrive") { rowCount() == rows.size }
        harness.layoutApp()
        harness.renderApp("notification-kinds-of-row")
        assertEquals(rows.map { it.second }, notificationCells().map(::texts))

        tapRow(7)
        harness.await("the channel, at the message") {
            harness.visibleFragmentName() == "ChatChannelFragment" &&
                site.queriesFor("chat/api/channels/71/messages.json").any { "target_message_id=9002" in it }
        }
        harness.visibleFragment()!!.finishFragment(false)
        harness.await("the list again") { rowCount() == rows.size }
        harness.layoutApp()

        tapRow(8)
        harness.await("the person") { harness.visibleFragmentName() == "ProfileFragment" }
        harness.visibleFragment()!!.finishFragment(false)
        harness.await("the list again") { rowCount() == rows.size }
        harness.layoutApp()

        tapRow(6)
        harness.idleClock(800)
        val layout = harness.topFragment()!!.parentLayout as org.telegram.ui.ActionBar.ActionBarLayout
        harness.await("the badge's own page in the default browser sheet") {
            val sheet = layout.getSheetFragment(false)?.lastSheet as? org.telegram.ui.ArticleViewer.Sheet
            sheet?.articleViewer?.lastWebView?.url == site.url("badges/12/warm?username=baba")
        }
    }

    @Test
    fun failedFilteredPageRetriesItsCursorWithoutOpeningARow() {
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        val release = CountDownLatch(1)
        site.serveResponseByQuery("notifications.json") { line ->
            val response = MockResponse().setHeader("Content-Type", "application/json")
            when {
                "liked" !in line -> response.setBody(notificationsJson())
                "before_id" !in line -> response.setBody(notificationsJson(hasMore = true))
                !failed.getAndSet(true) -> response.setResponseCode(500)
                else -> {
                    release.await(30, TimeUnit.SECONDS)
                    response.setBody(pageWithThirdNotification())
                }
            }
        }
        try {
            harness.bootApp()
            harness.await("the home list") { rowCount() == 2 }
            presentNotifications()
            pickKind("赞")
            harness.await("retry below the kind header and two notifications") {
                listView()?.findViewHolderForAdapterPosition(3)?.itemView is org.telegram.ui.Cells.TextSettingsCell
            }
            loadNextPage()
            harness.renderApp("notifications-page-retry")
            fun cursors() = site.queriesFor("notifications.json").filter { "before_id=" in it }
            assertEquals(1, cursors().size)
            val list = listView()!!
            val retry = list.findViewHolderForAdapterPosition(3)!!.itemView
            assertTrue(retry.isEnabled && !list.longClickItem(retry, 3))
            list.clickItem(retry, 3)
            list.clickItem(retry, 3)
            harness.await("the one retry in flight") {
                cursors().size == 2 && list.findViewHolderForAdapterPosition(3)?.itemView is org.telegram.ui.Cells.LoadingCell
            }
            assertEquals(2, notificationCells().size)
            val loading = list.findViewHolderForAdapterPosition(3)!!.itemView
            assertTrue(!loading.isEnabled && !list.longClickItem(loading, 3))
            list.clickItem(loading, 3)
            harness.drawApp()
            harness.idleClock(100)
            harness.renderApp("notifications-page-loading")
            release.countDown()
            harness.await("three notifications and no tail") { notificationCells().size == 3 && rowCount() == 4 }
            assertEquals(listOf(cursors().first(), cursors().first()), cursors())
            assertTrue("liked" in cursors().first() && "before_id=$BADGE_ID" in cursors().first())
            assertEquals(0, markReadRequests())
            harness.assertNoTelegramSideEffects()
        } finally {
            release.countDown()
        }
    }

    /**
     * One kind of notification. The failure modes: older pages asked without the kind, so others
     * slip in; rows and taps one off because of the kind's own row; a late answer for the list
     * before; and no way to see that the list is not everything.
     */
    @Test
    fun aKindNarrowsEveryPageAndSaysSo() {
        site.serveResponseByQuery("notifications.json") { line ->
            val body = when {
                "liked" !in line -> notificationsJson()
                "before_id" in line -> """{"notifications":[${topicRow(5).replace("ID", "7001")}]}"""
                else -> """{"notifications":[${topicRow(25).replace("ID", "7002")}],
                    "load_more_notifications":"/notifications?username=baba&before_created_at=2024-06-01T21%3A05%3A00.000Z&before_id=7002&limit=30&filter_by_types=x"}"""
            }
            okResponse().setHeader("Content-Type", "application/json").setBody(body)
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()
        pickKind("赞")
        harness.await("two pages of likes under the kind's row") { rowCount() == 3 && notificationCells().size == 2 }
        harness.layoutApp()
        harness.renderApp("notifications-likes")
        assertEquals(listOf("话题甲" to "searcher · 回应了你的帖子", "话题甲" to "searcher · 赞了你的帖子"),
            notificationCells().map(::texts))
        val asked = site.queriesFor("notifications.json").map { java.net.URLDecoder.decode(it, "UTF-8") }
        assertEquals("both pages name the kind: $asked", 2,
            asked.count { "filter_by_types=liked,liked_consolidated,reaction" in it })

        tapRow(1)
        harness.await("the row under the kind's own is the one opened") {
            site.requestBodyFor("notifications/mark-read.json").orEmpty().contains("id=7002")
        }
        harness.await("its topic") { harness.visibleFragmentName() == "TopicFragment" }
        harness.visibleFragment()!!.finishFragment(false)
        harness.await("the list again") { rowCount() == 3 }
        harness.layoutApp()
        views(listView()!!.findViewHolderForAdapterPosition(0)!!.itemView)
            .first { it is org.telegram.ui.Components.AnimatedTextView }.performClick()
        harness.await("everything again") { rowCount() == 2 }
        harness.assertNoTelegramSideEffects()
    }

    private fun topicRow(type: Int): String = row(type, """{"display_username":"searcher"}""", topic = true)

    private fun row(type: Int, data: String, topic: Boolean = false): String =
        """{"id":ID,"user_id":7,"notification_type":$type,"read":false,"created_at":"2024-06-03T09:20:00.000Z",""" +
            (if (topic) """"topic_id":$TOPIC_ID,"post_number":$FLOOR,"slug":"a","fancy_title":"话题甲",""" else "") +
            """"data":$data}"""

    /** The two lines the row was given to draw. */
    private fun texts(cell: DialogCell): Pair<String, String> {
        val row = DialogCell::class.java.getDeclaredField("customDialog").apply { isAccessible = true }.get(cell)
            as DialogCell.CustomDialog
        return row.name to row.message
    }

    private fun tapRow(position: Int) {
        val list = listView()!!
        list.clickItem(list.findViewHolderForAdapterPosition(position)!!.itemView, position)
    }

    private fun pickKind(label: String) {
        val bar = harness.visibleFragment()!!.actionBar
        views(bar).first { it.contentDescription == "更多" }.performClick()
        harness.idle()
        io.github.baba983.nativedo.harness.clickMenuItem(
            io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity), label)
        harness.idle()
    }

    @Test
    fun theAllReadActionClearsTheInboxAndFollowsTheSiteCount() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the badge seeded by the page") {
            NativeDo.container(harness.context).messageBusSession.notificationCounts.value.allUnread == 5
        }
        // The site's own counts have moved since the page was rendered: the badge must be re-read
        // from the site after the write, never moved by the screen.
        site.serveJson("", bootstrapHtml(allUnread = 0))
        presentNotifications()

        allReadItem().performClick()
        harness.await("the site to be told to clear the inbox") {
            site.recordedRequests.any { it == "PUT /notifications/mark-read.json" }
        }
        val body = site.requestBodyFor("notifications/mark-read.json").orEmpty()
        println("notifications: all-read body = '$body'")
        assertTrue("no id is the site's own all-read", !body.contains("id="))
        harness.await("every row to lose its unread badge") {
            notificationCells().all { !it.getHasUnread() }
        }
        harness.await("the badge to follow the site's count") {
            NativeDo.container(harness.context).messageBusSession.notificationCounts.value.allUnread == 0
        }
        harness.renderApp("notifications-all-read")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun onlyACompletedEdgeSwipeMarksOneUnreadRowWithoutOpeningIt() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()
        swipeNotification(travel = .25f)
        swipeNotification(end = MotionEvent.ACTION_CANCEL)
        swipeNotification(start = .7f)
        assertEquals(0, markReadRequests())
        swipeNotification(capture = true)
        harness.await("only the reply is read") {
            notificationCells().map { it.getHasUnread() } == listOf(false, true)
        }
        assertEquals("id=$NOTIFICATION_ID", site.requestBodyFor("notifications/mark-read.json"))
        swipeNotification()
        assertEquals(1, markReadRequests())
        assertTrue(harness.visibleFragment() is NotificationsFragment)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun invalidIdsAndRefusedSwipesNeverClearTheInboxOrRetry() {
        site.serveJson("notifications.json", notificationsJson().replace("\"id\":$NOTIFICATION_ID,", "\"id\":0,"))
        site.serveResponse("notifications/mark-read.json") {
            MockResponse().setResponseCode(422).setBody("""{"errors":["不能标记已读"]}""")
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()
        swipeNotification()
        assertEquals(0, markReadRequests())
        swipeNotification(position = 1)
        val note = harness.awaitNote("标记已读失败")
        assertTrue("重试" !in textsOf(note.layout))
        harness.idleClock(3000)
        assertEquals(1, markReadRequests())
        assertEquals("id=$BADGE_ID", site.requestBodyFor("notifications/mark-read.json"))
        assertEquals(listOf(true, true), notificationCells().map { it.getHasUnread() })
        harness.assertNoTelegramSideEffects()
    }

    private fun swipeNotification(
        position: Int = 0, start: Float = .91f, travel: Float = .6f,
        end: Int = MotionEvent.ACTION_UP, capture: Boolean = false,
    ) {
        harness.idleClock(450)
        harness.layoutApp()
        val list = listView()!!
        val cell = list.findViewHolderForAdapterPosition(position)!!.itemView as DialogCell
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, step: Int) {
            val x = list.width * (start - travel * step / 16f)
            val event = MotionEvent.obtain(down, down + step * 16L, action, x, cell.y + cell.height / 2f, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0)
        for (step in 1..16) send(MotionEvent.ACTION_MOVE, step)
        if (capture) {
            harness.renderAppFrame("notification-read-swipe", 0)
            assertTrue(cell.translationX < -cell.width * .45f)
        }
        send(end, 16)
        harness.idleClock(700)
        harness.layoutApp()
        assertEquals("the row recovered", 0f, cell.translationX, 0f)
    }

    @Test
    fun aRefusedReadLeavesTheRowUnreadAndSaysSo() {
        site.serveResponse("notifications/mark-read.json") {
            MockResponse()
                .setResponseCode(422)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"errors":["不能标记已读"]}""")
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()

        val badge = notificationCells().last()
        listView()!!.clickItem(badge, positionOf(badge))

        val texts = textsOf(harness.awaitNote("标记已读失败").layout)
        println("notifications: refusal bulletin = $texts")
        assertTrue(
            "the row keeps its unread badge after a refusal",
            notificationCells().last().getHasUnread(),
        )
        harness.renderApp("notification-refused")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A tap on a notification the site already read. The failure this pins: writing again on every
     * tap, so opening a row the reader has seen tells the site about a change that already happened.
     */
    @Test
    fun anAlreadyReadNotificationOpensWithoutAnotherWrite() {
        site.serveJson("notifications.json", notificationsJson(readFirst = true))
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()

        val cells = notificationCells()
        assertTrue("the first row is already read", !cells[0].getHasUnread())
        listView()!!.clickItem(cells[0], positionOf(cells[0]))
        harness.await("the topic at the notification's floor") {
            site.requestPaths.contains("t/$TOPIC_ID/$FLOOR.json")
        }
        assertEquals("an already-read notification is not written again", 0, markReadRequests())
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A second tap while the first write is still out. The failure this pins: both taps send their
     * own mark-read, so the site is told twice - or the one write blocks every other row, which
     * then stays unread although the reader opened it.
     */
    @Test
    fun aSecondTapWhileTheWriteIsInFlightOnlyWritesOnce() {
        val release = CountDownLatch(1)
        site.serveResponse("notifications/mark-read.json") {
            release.await(30, TimeUnit.SECONDS)
            okResponse()
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()

        val cells = notificationCells()
        listView()!!.clickItem(cells[0], positionOf(cells[0]))
        harness.await("the write to reach the site") { markReadRequests() >= 1 }
        harness.topFragment()!!.finishFragment(false)
        harness.idleClock(400)
        // Both rows are tapped while the first write is still out.
        val again = notificationCells()
        listView()!!.clickItem(again[0], positionOf(again[0]))
        harness.idleClock(400)
        harness.topFragment()!!.finishFragment(false)
        harness.idleClock(400)
        assertEquals("the same row is one write, not two", 1, markReadRequests())
        val other = notificationCells().last()
        listView()!!.clickItem(other, positionOf(other))
        harness.await("the other row's own write") { markReadRequests() == 2 }
        release.countDown()
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A read that lands after the account changed. The failure this pins: a slow mark-read from the
     * previous reader repainting the next reader's list by id - the next account's own notification
     * with the same id would show as read, and its badge would be re-read, for a write it never
     * asked for.
     */
    @Test
    fun aLateReadFromThePreviousAccountDoesNotMarkTheNextAccountsRows() {
        val release = CountDownLatch(1)
        site.serveResponse("notifications/mark-read.json") {
            release.await(30, TimeUnit.SECONDS)
            okResponse()
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()

        val badge = notificationCells().last()
        listView()!!.clickItem(badge, positionOf(badge))
        harness.await("the write to reach the site") { markReadRequests() >= 1 }

        // The account changes while the write is out; the next account's list carries the same ids.
        switchAccount("carol")
        harness.await("the next account's list") {
            rowCount() == 2 && notificationCells().lastOrNull()?.getHasUnread() == true
        }

        release.countDown()
        harness.idleClock(400)
        assertTrue(
            "the previous account's write must not mark the next account's row",
            notificationCells().last().getHasUnread(),
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A notification that arrives while the all-read write is out. The failure this pins: the
     * answer marking every row on screen, including one that was not part of the request, so a
     * notification that arrived after the reader asked to clear the inbox is shown as already read.
     */
    @Test
    fun theAllReadOnlyMarksTheRowsThatExistedWhenItStarted() {
        val releasePage = CountDownLatch(1)
        site.serveJsonFor("notifications.json") { path ->
            if (path.contains("before_id=")) {
                // The site rejects offset pagination, so page two is asked for by the cursor
                // page one carried. This small list automatically requests it as soon as it is
                // laid out; hold the answer until the all-read starts so the third row really
                // arrives afterward.
                releasePage.await(30, TimeUnit.SECONDS)
                pageWithThirdNotification()
            } else notificationsJson(hasMore = true)
        }
        val release = CountDownLatch(1)
        site.serveResponse("notifications/mark-read.json") {
            release.await(30, TimeUnit.SECONDS)
            okResponse()
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()
        assertEquals(2, notificationCells().size)

        allReadItem().performClick()
        harness.await("the all-read write to reach the site") { markReadRequests() >= 1 }

        // A newer notification is already on the site and the list fetches it while the write is out.
        loadNextPage()
        releasePage.countDown()
        harness.await("the newer notification to join the list") { notificationCells().size == 3 }
        // The site rejects offset pagination outright; every page is asked for by the cursor
        // the previous page issued, and the first page by no cursor at all.
        val notificationQueries = site.queriesFor("notifications.json")
        println("notifications: queries = $notificationQueries")
        assertTrue(
            "no notifications page is asked for by offset",
            notificationQueries.none { it.contains("offset=") },
        )
        assertTrue(
            "page two asks strictly after page one's load-more cursor",
            notificationQueries.any {
                it.contains("before_id=$BADGE_ID") && it.contains("before_created_at=")
            },
        )
        harness.layoutApp()

        release.countDown()
        harness.await("the rows that were there to lose their badges") {
            val cells = notificationCells()
            cells.size == 3 && cells.take(2).all { !it.getHasUnread() }
        }
        assertTrue(
            "the notification that arrived after the write started stays unread",
            notificationCells().last().getHasUnread(),
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * An all-read and a row tap at the same time. The failure this pins: both writes going out, so
     * the all-read and the single row's write race on the site and the badge is re-read twice.
     */
    @Test
    fun aTapWhileTheAllReadIsInFlightDoesNotStartASecondWrite() {
        val release = CountDownLatch(1)
        site.serveResponse("notifications/mark-read.json") {
            release.await(30, TimeUnit.SECONDS)
            okResponse()
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        presentNotifications()

        val action = allReadItem()
        try {
            action.performClick()
            harness.await("the all-read write to reach the site") { markReadRequests() >= 1 }
            assertTrue(!action.isEnabled && action.contentDescription == "正在标为全部已读")
            action.performClick()
            val badge = notificationCells().last()
            listView()!!.clickItem(badge, positionOf(badge))
            harness.idleClock(300)
            harness.drawApp()
            harness.idleClock(180)
            harness.renderApp("notifications-all-read-pending")
            assertTrue(notificationCells().all { it.getHasUnread() })
        } finally {
            release.countDown()
        }
        harness.await("every row to lose its badge") {
            notificationCells().size == 2 && notificationCells().all { !it.getHasUnread() }
        }
        assertTrue(action.isEnabled && action.contentDescription == "全部已读")
        assertEquals("the all-read and the row tap are one write", 1, markReadRequests())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun reopeningTheCenterMenuShowsThePendingWriteAndRecoversAfterRefusal() {
        val release = CountDownLatch(1)
        site.serveResponse("notifications/mark-read.json") {
            release.await(30, TimeUnit.SECONDS)
            MockResponse().setResponseCode(422).setBody("""{"errors":["拒绝"]}""")
        }
        harness.bootApp()
        harness.await("the home list") { rowCount() == 2 }
        val center = io.github.baba983.nativedo.messagecenter.MessageCenterFragment.create(
            io.github.baba983.nativedo.messagecenter.MessageCenterFragment.PAGE_NOTIFICATIONS,
        )
        harness.present(center)
        harness.await("the center inbox") { notificationCells().size == 2 }
        fun menuAction(): org.telegram.ui.ActionBar.ActionBarMenuSubItem {
            views(center.actionBar).first { it.contentDescription == "更多" }.performClick()
            harness.layoutApp()
            return io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity)
                .single { it.textView.text.toString().contains("全部已读") }
        }
        try {
            menuAction().performClick()
            harness.await("the center's write") { markReadRequests() == 1 }
            harness.idleClock(400)
            val pending = menuAction()
            assertTrue(!pending.isEnabled && pending.textView.text.toString() == "正在标为全部已读")
            pending.performClick()
            harness.idleClock(300)
            harness.renderComposite(".amp/in/artifacts/nativedo/notifications-center-all-read-pending.png")
            release.countDown()
            harness.await("the open menu to recover") {
                pending.isEnabled && pending.textView.text.toString() == "全部已读"
            }
            assertEquals(1, markReadRequests())
            assertTrue(notificationCells().all { it.getHasUnread() })
            harness.assertNoTelegramSideEffects()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun centerSelectionWritesOnlyCheckedIdsOnceInPickOrder() {
        val release = CountDownLatch(1)
        site.serveResponse("notifications/mark-read.json") {
            release.await(30, TimeUnit.SECONDS)
            okResponse()
        }
        try {
            val action = startCenterSelection()
            tapRow(2)
            tapRow(0)
            tapRow(2)
            harness.idleClock(400)
            assertEquals(listOf(true, true, false), checkedRows())
            assertEquals(0, markReadRequests())
            harness.renderApp("notifications-center-selected")
            action.performClick()
            action.performClick()
            tapRow(2)
            harness.await("only the first checked id is out") { markReadRequests() == 1 }
            assertTrue(!action.isEnabled && notificationCells().all { it.getHasUnread() })
            assertEquals(listOf("id=$BADGE_ID"), site.requestBodiesFor("notifications/mark-read.json"))
            release.countDown()
            harness.await("the two acknowledged rows only") {
                notificationCells().map { it.getHasUnread() } == listOf(false, false, true) && !action.isShown
            }
            action.performClick()
            harness.idleClock(500)
            assertEquals(listOf("id=$BADGE_ID", "id=$NOTIFICATION_ID"), site.requestBodiesFor("notifications/mark-read.json"))
            assertTrue(site.requestPaths.none { it.startsWith("t/") })
            harness.assertNoTelegramSideEffects()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun refusedSelectionStopsBeforeTheNextRowAndDoesNotReplay() {
        site.serveResponse("notifications/mark-read.json") {
            if (markReadRequests() == 1) okResponse()
            else MockResponse().setResponseCode(422).setBody("""{"errors":["拒绝"]}""")
        }
        val action = startCenterSelection()
        tapRow(0)
        tapRow(2)
        action.performClick()
        val note = harness.awaitNote("标记已读失败，已停止")
        assertTrue("重试" !in textsOf(note.layout))
        harness.layoutApp()
        harness.idleClock(400)
        harness.renderAppFrame("notifications-center-selection-refused", 0)
        assertEquals(listOf(true, false, true), notificationCells().map { it.getHasUnread() })
        assertEquals(listOf(true, false, true), checkedRows())
        assertTrue(action.isEnabled)
        harness.idleClock(3000)
        assertEquals(listOf("id=$BADGE_ID", "id=$NOTIFICATION_ID"), site.requestBodiesFor("notifications/mark-read.json"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun switchingReadersDropsTheSelectionAndStopsAfterTheOutstandingId() {
        val release = CountDownLatch(1)
        site.serveResponse("notifications/mark-read.json") {
            release.await(30, TimeUnit.SECONDS)
            okResponse()
        }
        try {
            val action = startCenterSelection()
            tapRow(0)
            action.performClick()
            harness.await("first id on the old account") { markReadRequests() == 1 }
            switchAccount("carol")
            harness.await("new account with the same ids and no selection") {
                site.queriesFor("notifications.json").any { "username=carol" in it } &&
                    !action.isShown && checkedRows() == listOf(false, false, false)
            }
            release.countDown()
            harness.idleClock(600)
            assertTrue(notificationCells().all { it.getHasUnread() })
            assertEquals(listOf("id=$BADGE_ID"), site.requestBodiesFor("notifications/mark-read.json"))
            harness.assertNoTelegramSideEffects()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun readAndInvalidRowsCannotJoinASelectionAndClearingTheLastCheckNeverWrites() {
        val action = startCenterSelection(readFirst = true, thirdId = 0L)
        tapRow(0)
        tapRow(2)
        assertEquals(listOf(false, true, false), checkedRows())
        tapRow(1)
        assertTrue(!action.isShown)
        action.performClick()
        harness.idleClock(500)
        assertEquals(0, markReadRequests())
        assertTrue(site.requestPaths.none { it.startsWith("t/") })
        harness.assertNoTelegramSideEffects()
    }

    private fun checkedRows() = notificationCells().map { it.createAccessibilityNodeInfo().isChecked }

    private fun startCenterSelection(readFirst: Boolean = false, thirdId: Long = NEWEST_ID): View {
        val page = JSONObject(notificationsJson(readFirst))
        page.getJSONArray("notifications").put(JSONObject(topicRow(5).replace("ID", thirdId.toString())))
        site.serveJson("notifications.json", page.toString())
        harness.bootApp()
        harness.await("the home list") { rowCount() == 2 }
        val center = MessageCenterFragment.create(MessageCenterFragment.PAGE_NOTIFICATIONS)
        harness.present(center)
        harness.await("three center notifications") { notificationCells().size == 3 }
        harness.layoutApp()
        assertTrue(listView()!!.longClickItem(notificationCells()[1], 1))
        harness.idle()
        io.github.baba983.nativedo.harness.clickMenuItem(
            io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity), "多选",
        )
        harness.idleClock(500)
        harness.layoutApp()
        assertEquals(listOf(false, true, false), checkedRows())
        return views(center.fragmentView).single { it.isShown && it.contentDescription == "选中项标为已读" }
    }

    // ------------------------------------------------------------------ helpers

    private fun okResponse(): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody("""{"success":"OK"}""")

    /** How many mark-read writes the site actually received. */
    private fun markReadRequests(): Int =
        site.recordedRequests.count { it == "PUT /notifications/mark-read.json" }

    /** Signs the reader in as a new account in place, so the screen's own observer reacts to it. */
    private fun switchAccount(username: String) {
        site.seedSharedJarCookie("_t=session-token; Path=/; HttpOnly")
        site.seedSharedJarCookie("_forum_session=forum-session; Path=/; HttpOnly")
        site.seedSharedJarCookie("cf_clearance=clearance; Path=/")
        val active = container ?: throw AssertionError("the screen has no container")
        kotlinx.coroutines.runBlocking {
            active.sessionCoordinator.completeLoginFromWebViewStaged(username, username)
        }
        harness.idle()
    }

    /** Asks the screen for its next page the way reaching the end of the list would. */
    private fun loadNextPage() {
        val fragment = harness.visibleFragment() as NotificationsFragment
        val method = NotificationsFragment::class.java.getDeclaredMethod("loadNextPageIfNeeded")
        method.isAccessible = true
        method.invoke(fragment)
        harness.idle()
    }

    private fun presentNotifications() {
        harness.present(NotificationsFragment())
        harness.await("the notifications to arrive") { notificationCells().size == 2 }
        harness.layoutApp()
    }

    /** The action bar's all-read item, found the way the reader finds it: by what it says. */
    private fun allReadItem(): View {
        val fragment = harness.visibleFragment() ?: throw AssertionError("no screen is visible")
        return views(fragment.fragmentView)
            .firstOrNull { it.contentDescription?.toString() == "全部已读" }
            ?: throw AssertionError("the notifications action bar has no all-read item")
    }

    private fun views(view: View?): List<View> = when (view) {
        null -> emptyList()
        is ViewGroup -> listOf(view) + (0 until view.childCount).flatMap { views(view.getChildAt(it)) }
        else -> listOf(view)
    }

    private fun notificationCells(): List<DialogCell> {
        val list = listView() ?: return emptyList()
        return (0 until list.childCount)
            .map { list.getChildAt(it) }
            .filterIsInstance<DialogCell>()
    }

    private fun positionOf(view: View): Int {
        val list = listView() ?: return -1
        val first = (list.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: return -1
        val index = (0 until list.childCount).firstOrNull { list.getChildAt(it) === view } ?: return -1
        return first + index
    }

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

    private fun rowCount(): Int = listView()?.adapter?.itemCount ?: 0

    private fun listView(): RecyclerListView? = contentListOf(harness.activity)

    /**
     * Two notifications: a reply on a floor, and a badge the site gave no post. With [hasMore]
     * the answer carries the load-more cursor past the badge row, the boundary the next page is
     * asked strictly after.
     */
    private fun notificationsJson(readFirst: Boolean = false, hasMore: Boolean = false): String {
        val loadMore = if (hasMore) {
            ""","load_more_notifications":"/notifications?username=baba&before_created_at=2024-06-01T21%3A05%3A00.000Z&before_id=$BADGE_ID&limit=30""""
        } else {
            ""
        }
        return """
        {"notifications":[
        {"id":$NOTIFICATION_ID,"user_id":7,"notification_type":2,"read":$readFirst,"high_priority":false,"created_at":"2024-06-03T09:20:00.000Z","post_number":$FLOOR,"topic_id":$TOPIC_ID,"slug":"a-reply","fancy_title":"有回复的话题","data":{"topic_title":"有回复的话题","display_username":"searcher"},"acting_user_name":"Searcher","acting_user_avatar_template":"/user_avatar/linux.do/searcher/{size}/3.png"},
        {"id":$BADGE_ID,"user_id":7,"notification_type":12,"read":false,"high_priority":false,"created_at":"2024-06-01T21:05:00.000Z","topic_id":null,"slug":null,"fancy_title":null,"data":{"badge_name":"热心肠","username":"baba"}}
        ]$loadMore}
        """.trimIndent()
    }

    /** The next page's single notification: one that arrived after the all-read write started. */
    private fun pageWithThirdNotification(): String = """
        {"notifications":[
        {"id":$NEWEST_ID,"user_id":7,"notification_type":12,"read":false,"high_priority":false,"created_at":"2024-06-05T09:20:00.000Z","topic_id":null,"slug":null,"fancy_title":null,"data":{"badge_name":"热心肠","username":"baba"}}
        ]}
    """.trimIndent()

    /** The bootstrap page the badge is seeded from, with the site's own counts. */
    private fun bootstrapHtml(allUnread: Int): String =
        """<html><body><div id="data-preloaded" data-preloaded='{"topicTrackingStateMeta":"{\"/latest\":4106,\"/new\":4107}","currentUser":"{\"id\":7,\"username\":\"baba\",\"notification_channel_position\":4108,\"unread_notifications\":$allUnread,\"unread_high_priority_notifications\":0,\"all_unread_notifications_count\":$allUnread}"}'></div></body></html>"""

    /** A topic answered as the site answers a request for one floor: the window, and the stream. */
    private fun topicAround(floor: Int): String {
        val base = JSONObject(harness.fixture("topic-detail.json"))
        val stream = JSONArray()
        val posts = JSONArray()
        val template = base.getJSONObject("post_stream").getJSONArray("posts").getJSONObject(0)
        for (number in 1..TOTAL_FLOORS) {
            stream.put(POST_ID_BASE + number)
            if (number < floor || number > floor + 2) continue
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

    private companion object {
        const val TOPIC_ID = 4004L
        const val FLOOR = 3
        const val NOTIFICATION_ID = 7001L
        const val BADGE_ID = 7002L
        const val NEWEST_ID = 7003L
        const val POST_ID_BASE = 1000L
        const val TOTAL_FLOORS = 12
    }
}
