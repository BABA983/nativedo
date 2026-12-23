package io.github.baba983.nativedo.topic

import android.text.style.URLSpan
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
import org.telegram.ui.Cells.ChatActionCell
import org.telegram.ui.Cells.ChatMessageCell

/**
 * The topic's records (closed, pinned, split) and the posts the site hid.
 *
 * <p>The failures this pins: a record with no body of its own vanishing, so floor numbers skip and
 * the floor is never reported read; a record that does carry words losing them, or its bubble losing
 * its author; and a hidden post offered to a reader the site will not show it to, or a refusal
 * taking the site's sentence away.</p>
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
internal class TopicRecordsTest {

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

    @Test
    fun aRecordIsALineOfItsOwnAndCountsAsRead() {
        site.serveJson("t/$TOPIC_ID.json", topic(
            post(1, "正文"),
            post(2, "").put("action_code", "closed.enabled"),
            post(3, "拆到了新话题").put("action_code", "split_topic"),
            post(4, "").put("action_code", "invited_user").put("action_code_who", "bob"),
            post(5, "").put("action_code", "some_plugin.enabled"),
        ))
        open()
        assertEquals(
            listOf("正文", "[Alice 关闭了话题]", "[Alice 拆分了话题]", "拆到了新话题",
                "[Alice 邀请了 @bob]", "[Alice 更新了话题]"),
            rows(),
        )
        assertTrue("the words under a record still name who wrote them", !cells()[1].isPinnedTop)
        harness.renderApp("topic-records")
        harness.idleClock(8_000)
        harness.await("the records to be reported read") {
            site.requestBodiesFor("topics/timings").any { "timings%5B2%5D" in it && "timings%5B5%5D" in it }
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aHiddenPostOpensOnlyForAReaderTheSiteLetsSeeIt() {
        var refuse = true
        site.serveResponse("posts/9001/cooked.json") {
            if (refuse) MockResponse().setResponseCode(500) else MockResponse()
                .setHeader("Content-Type", "application/json").setBody("""{"cooked":"<p>原来的内容</p>"}""")
        }
        site.serveJson("t/$TOPIC_ID.json", topic(
            post(1, "此帖子已被隐藏").put("cooked_hidden", true).put("can_see_hidden_post", true),
            post(2, "别人的也被隐藏").put("cooked_hidden", true).put("can_see_hidden_post", false),
        ))
        open()
        assertTrue("the reader who may see it is offered it", "查看隐藏内容" in rows()[0])
        assertEquals("another is only told", "别人的也被隐藏", rows()[1])

        harness.renderApp("topic-hidden-post")
        pressReveal()
        harness.await("the refused read") { site.requestPaths.count { it == "posts/9001/cooked.json" } == 1 }
        harness.idle()
        assertTrue("a refusal keeps the way to ask again", "查看隐藏内容" in rows()[0])

        refuse = false
        pressReveal()
        harness.await("the hidden body") { rows()[0] == "原来的内容" }
    }

    private fun open() {
        harness.bootApp()
        harness.await("the topic list to load") { contentRowCount(harness) == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "记录"))
        harness.await("the topic to load") { rows().isNotEmpty() }
    }

    /** The link's own span, handed to the cell's delegate the way a finger on it does. */
    private fun pressReveal() {
        val cell = cells().first()
        cell.delegate.didPressUrl(
            cell, URLSpan(site.baseUrl + "posts/9001/cooked.json"), false)
        harness.idle()
    }

    /** What the rows say, a record's line in brackets; the day's own date rows are left out. */
    private fun rows(): List<String> {
        harness.layoutApp()
        val list = contentListOf(harness.activity) ?: return emptyList()
        return (0 until list.childCount).map { list.getChildAt(it) }.sortedBy { it.top }.mapNotNull { row ->
            when (row) {
                is ChatMessageCell -> row.messageObject?.richLayout?.joinedText?.toString()?.trim()
                is ChatActionCell -> row.messageObject?.takeIf { !it.isDateObject }?.let { "[${it.messageText}]" }
                else -> null
            }
        }
    }

    private fun cells(): List<ChatMessageCell> {
        val list = contentListOf(harness.activity) ?: return emptyList()
        return (0 until list.childCount).map { list.getChildAt(it) }.sortedBy { it.top }.filterIsInstance<ChatMessageCell>()
    }

    private fun post(number: Int, text: String): JSONObject = JSONObject()
        .put("id", 9000 + number).put("post_number", number).put("username", "alice").put("name", "Alice")
        .put("created_at", "2026-04-05T09:07:00.000Z").put("updated_at", "2026-04-05T09:07:00.000Z")
        .put("cooked", if (text.isEmpty()) "" else "<p>$text</p>")

    private fun topic(vararg posts: JSONObject): String = JSONObject()
        .put("id", TOPIC_ID).put("title", "记录").put("posts_count", posts.size)
        .put("highest_post_number", posts.size).put("last_read_post_number", 1)
        .put("post_stream", JSONObject()
            .put("stream", JSONArray(posts.map { it.getLong("id") }))
            .put("posts", JSONArray(posts.toList())))
        .toString()

    private companion object {
        const val TOPIC_ID = 808L
    }
}
