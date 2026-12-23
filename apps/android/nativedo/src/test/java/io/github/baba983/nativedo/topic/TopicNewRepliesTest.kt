package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.app.NativeDo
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
import io.github.baba983.nativedo.harness.describedView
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
import org.telegram.ui.Components.RecyclerListView

/**
 * Replies that arrive while a topic is open. Failure modes, written before the code:
 *
 *  - a reader at the end is never told, or the list moves under them;
 *  - the arrow's tap does not reach the new floor, or its reading is never reported;
 *  - a reader in the middle has the end of the topic fetched for them, or a deleted reply stays counted;
 *  - a reply written while a window read is on its way is lost when that older answer lands;
 *  - ignored people, or everybody while only the poster is shown, count as new.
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
internal class TopicNewRepliesTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private val events = java.util.concurrent.LinkedBlockingQueue<String>()
    private var eventId = 9100L

    @Before
    fun setUp() {
        site.start()
        site.serveBootstrap()
        site.serveMessageBusPoll { events.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: "[]" }
        site.serveJsonFor("t/$TOPIC_ID/posts.json") { query ->
            val asked = Regex("post_ids%5B%5D=(\\d+)").findAll(query).map { it.groupValues[1].toInt() - 1000 }
            JSONObject().put("post_stream", JSONObject().put("posts", JSONArray(asked.map { post(it) }.toList()))).toString()
        }
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun aReaderAtTheEndIsToldAndTheArrowGoesToTheNewReply() {
        site.serveJson("t/$TOPIC_ID.json", topic(loaded = 1..20, last = 20, lastRead = 20))
        open()
        toTheEnd()
        val before = visibleIds()
        assertTrue("the reader is at the last floor", 1020 in before)

        publish("created", floor = 21, username = "noisy")
        publish("created", floor = 22, username = "alice")
        harness.await("the arrow says so") { arrow() == "有 1 条新回复，点按查看" }
        harness.await("the new reply loaded below") { floorIds().contains(1022) }
        settle()
        assertEquals("the list stays where the reader is", before.first(), visibleIds().first())
        assertTrue("an ignored person's reply is not shown", 1021 !in floorIds())
        harness.renderApp("topic-new-reply")

        describedView(harness.activity.window.decorView, "有 1 条新回复，点按查看")!!.performClick()
        settle()
        assertTrue("the tap reaches the new reply: ${visibleIds()}", 1022 in visibleIds())
        harness.await("the new floor is reported as read") {
            harness.idleClock(300)
            site.requestBodiesFor("topics/timings").any { "%5B22%5D" in it }
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun inTheMiddleNewRepliesOnlyRaiseTheCountAndADeletedOneLowersIt() {
        site.serveJson("t/$TOPIC_ID.json", topic(loaded = 1..20, last = 60, lastRead = 1))
        open()
        settle()
        assertTrue(arrow(), arrow().startsWith("还有 "))
        val unread = countIn(arrow())
        val pages = site.requestPaths.count { it == "t/$TOPIC_ID/posts.json" }

        publish("created", floor = 61, username = "alice")
        publish("created", floor = 62, username = "bob")
        harness.await("two more unread") { countIn(arrow()) == unread + 2 }
        publish("deleted", floor = 61)
        harness.await("one of them gone") { countIn(arrow()) == unread + 1 }
        settle()
        assertEquals("nothing is fetched for a reader far above", pages,
            site.requestPaths.count { it == "t/$TOPIC_ID/posts.json" })
    }

    @Test
    fun aReplyWrittenWhileAWindowIsOnItsWayIsNotLost() {
        site.serveJson("t/$TOPIC_ID.json", topic(loaded = 1..20, last = 60, lastRead = 1))
        val answer = java.util.concurrent.CountDownLatch(1)
        site.serveJsonFor("t/$TOPIC_ID/60.json") {
            answer.await(20, java.util.concurrent.TimeUnit.SECONDS)
            topic(loaded = 41..60, last = 60, lastRead = 1)
        }
        val fragment = open()
        settle()
        val unread = countIn(arrow())
        TopicFragment::class.java.getDeclaredMethod("loadWindow", Int::class.java, Int::class.java)
            .apply { isAccessible = true }.invoke(fragment, 60, 60)
        publish("created", floor = 61, username = "alice")
        harness.await("the arrival") { countIn(arrow()) == unread + 1 }
        answer.countDown()
        harness.await("the window with the reply after it") { floorIds().contains(1061) }
    }

    @Test
    fun whileOnlyThePosterIsShownOnlyTheirNewFloorsAreAdded() {
        val whole = topic(loaded = 1..20, last = 20, lastRead = 20)
        val filtered = topic(loaded = 1..1, last = 20, lastRead = 20, stream = listOf(1001L))
        val answer = { query: String -> if ("username_filters" in query) filtered else whole }
        site.serveJsonFor("t/$TOPIC_ID.json", answer)
        (1..20).forEach { floor -> site.serveJsonFor("t/$TOPIC_ID/$floor.json", answer) }
        val fragment = open()
        settle()
        TopicFragment::class.java.getDeclaredMethod("toggleOnlyOp").apply { isAccessible = true }.invoke(fragment)
        harness.await("the poster's floors") { floorIds() == listOf(1001) }

        publish("created", floor = 21, username = "alice")
        publish("created", floor = 23, username = "u1")
        harness.await("the poster's new floor") { floorIds() == listOf(1001, 1023) }
        settle()
        assertEquals("nobody else's", listOf(1001, 1023), floorIds())
    }

    private fun open(): TopicFragment {
        harness.bootApp()
        harness.await("the topic list") { contentRowCount(harness) == 2 }
        val fragment = TopicFragment.forTopic(TOPIC_ID, "正在讨论的主题")
        harness.present(fragment)
        harness.await("the topic") { floorIds().isNotEmpty() }
        harness.await("the live channel, from the answer's own position") {
            site.pollBodies().any { "%2Ftopic%2F$TOPIC_ID=9100" in it }
        }
        return fragment
    }

    /** One batch as the site sends it: the post's own event, then the topic's new totals. */
    private fun publish(type: String, floor: Int, username: String? = null) {
        val data = JSONObject().put("type", type).put("id", 1000 + floor).put("post_number", floor)
            .put("user_id", 40).put("version", 1)
        username?.let { data.put("username", it) }
        val stats = JSONObject().put("type", "stats").put("id", TOPIC_ID).put("posts_count", floor)
        events += JSONArray().put(message(data)).put(message(stats)).toString()
    }

    private fun message(data: JSONObject): JSONObject {
        eventId++
        return JSONObject().put("global_id", eventId).put("message_id", eventId)
            .put("channel", "/topic/$TOPIC_ID").put("data", data)
    }

    private fun topic(
        loaded: IntRange,
        last: Int,
        lastRead: Int,
        stream: List<Long> = (1..last).map { 1000L + it },
    ): String {
        val base = JSONObject(harness.fixture("topic-detail.json"))
        base.put("id", TOPIC_ID).put("title", "正在讨论的主题").put("posts_count", last)
            .put("highest_post_number", last).put("last_read_post_number", lastRead)
            .put("last_read_post_id", 1000 + lastRead)
        base.getJSONObject("details").put("created_by", JSONObject().put("username", "u1"))
        base.getJSONObject("post_stream").put("stream", JSONArray(stream)).put("posts", JSONArray(loaded.map { post(it) }))
        return base.toString()
    }

    private fun post(floor: Int): JSONObject {
        val author = when (floor) { 22 -> "alice"; 23 -> "u1"; else -> "u$floor" }
        return JSONObject().put("id", 1000 + floor).put("post_number", floor)
            .put("username", author).put("name", "").put("reply_count", 0)
            .put("created_at", "2026-12-20T10:00:00.000Z")
            .put("avatar_template", "/user_avatar/linux.do/$author/{size}.png")
            .put("cooked", (1..5).joinToString("") { "<p>第 $floor 楼的第 $it 段。</p>" })
    }

    private fun list(): RecyclerListView = contentListOf(harness.activity)!!

    private fun toTheEnd() {
        list().scrollToPosition(list().adapter!!.itemCount - 1)
        harness.layoutApp()
        list().scrollBy(0, 100_000)
        settle()
    }

    private fun settle() {
        harness.idleClock(600)
        harness.layoutApp()
        harness.idleClock(300)
    }

    private fun arrow(): String =
        (harness.visibleFragment() as TopicFragment).threadStatusView()?.contentDescription?.toString().orEmpty()

    private fun countIn(text: String): Int = Regex("\\d+").find(text)?.value?.toInt() ?: 0

    @Suppress("UNCHECKED_CAST")
    private fun floorIds(): List<Int> {
        val fragment = harness.visibleFragment() as? TopicFragment ?: return emptyList()
        val floors = TopicFragment::class.java.getDeclaredField("floors").apply { isAccessible = true }.get(fragment)
        return (floors as List<io.github.baba983.nativedo.core.model.Post>).map { it.id.toInt() }
    }

    private fun visibleIds(): List<Int> = (0 until list().childCount).map { list().getChildAt(it) }
        .filterIsInstance<ChatMessageCell>()
        .filter { it.bottom > list().paddingTop && it.top < list().height - list().paddingBottom }
        .sortedBy { it.top }.map { it.messageObject!!.messageOwner.id }

    private companion object {
        const val TOPIC_ID = 828290L
    }
}
