package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.harness.clickMenuItem
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.latestItemOptionsMenu
import io.github.baba983.nativedo.harness.menuItemLabels
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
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
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.TextSettingsCell
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.EditTextBoldCursor

/**
 * Changing what a topic is called and where it lives, and reading what a post used to say. The
 * failures: the change is offered to a reader the site refuses, or not offered to the author; it
 * writes over somebody else's change; a tag taken off comes back; the typed title is lost when the
 * site refuses it or the reader leaves by accident; the topic keeps its old title on screen; and an
 * edit history that names the wrong version, or shows removed words as if they still stood.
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
internal class TopicEditTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serveFixture("categories.json", "categories.json")
        site.serveJson("tags/filter/search.json", """{"results": []}""")
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() = site.stop()

    @Test
    fun theAuthorChangesTheTitleAndTagsAndARefusalKeepsWhatTheyTyped() {
        val topic = topic(canEdit = true)
        var refuse = true
        site.serveFor("t/$TOPIC_ID.json") { method ->
            when {
                method == "GET" -> answer(topic.toString())
                refuse -> answer("""{"errors":["这个话题刚被别人改过"]}""", 409)
                else -> answer("""{"basic_topic":{"id":$TOPIC_ID,"title":"站点整理过的标题","fancy_title":"站点整理过的标题","slug":"t","posts_count":1},"tags":[{"id":13,"name":"docker","slug":"13-tag"}]}""")
            }
        }
        openTopic()
        overflow("编辑标题和标签")
        harness.await("the form") { harness.visibleFragmentName() == "NewTopicFragment" }
        harness.await("the category by name") { "开发调优" in shown() }
        assertTrue("a title has no body to write", screen().none { it is ChatActivityEnterView })
        assertEquals("原来的标题", title().text.toString())
        assertTrue(shown(), "#docker #纯水" in shown())
        harness.layoutApp()
        harness.renderApp("topic-edit-form")

        title().setText("新的标题")
        screen().filterIsInstance<TextSettingsCell>()[1].performClick()
        harness.idle()
        takeOff("#纯水")
        ShadowDialog.getLatestDialog().dismiss()
        harness.idleClock(400)
        // Leaving with a change in hand asks first.
        harness.activity.onBackPressed()
        harness.idleClock(300)
        assertTrue("leaving asks: ${dialogText()}", "放弃" in dialogText())
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(-2).performClick()
        harness.idleClock(300)

        save()
        harness.await("the refusal in the site's words") { "这个话题刚被别人改过" in dialogText() }
        assertEquals("新的标题", title().text.toString())
        ShadowDialog.getLatestDialog().dismiss()
        harness.idleClock(300)

        refuse = false
        save()
        harness.await("the topic again") { harness.visibleFragmentName() == "TopicFragment" }
        val sent = JSONObject(site.requestBodyFor("t/$TOPIC_ID.json")!!)
        assertEquals("新的标题", sent.getString("title"))
        assertEquals("the site compares what the reader saw", "原来的标题", sent.getString("original_title"))
        assertEquals("[13]", ids(sent.getJSONArray("tags")))
        assertEquals("[13,21]", ids(sent.getJSONArray("original_tags")))
        assertFalse("an unchanged category is not a move", sent.has("category_id"))
        harness.idleClock(500)
        val header = views(harness.visibleFragment()!!.fragmentView)
            .filterIsInstance<org.telegram.ui.ActionBar.SimpleTextView>().map { it.text.toString() }
        assertTrue("the header has the site's title: $header", "站点整理过的标题" in header)
        // The next edit starts from what the site has now.
        overflow("编辑标题和标签")
        harness.await("the form again") { harness.visibleFragmentName() == "NewTopicFragment" }
        assertEquals("站点整理过的标题", title().text.toString())
        assertTrue(shown(), "#docker" in shown() && "#纯水" !in shown())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun onlyAReaderTheSiteLetsEditIsOfferedItAndAPrivateMessageHasOnlyATitle() {
        val served = topic(canEdit = false)
        site.serveFor("t/$TOPIC_ID.json") { answer(served.toString()) }
        openTopic()
        openOverflow()
        assertTrue(menuItemLabels(latestItemOptionsMenu(harness.activity).filter { it.visibility == View.VISIBLE })
            .none { "编辑" in it })
        harness.visibleFragment()!!.finishFragment(false)
        harness.idleClock(500)

        served.getJSONObject("details").put("can_edit", true)
        served.put("category_id", JSONObject.NULL).put("archetype", "private_message")
        harness.present(TopicFragment.forTopic(TOPIC_ID, "原来的标题"))
        harness.await("the message") { harness.layoutApp(); screen().any { it is ChatMessageCell } }
        overflow("编辑标题")
        harness.await("the form") { harness.visibleFragmentName() == "NewTopicFragment" }
        assertTrue("no category or tags", screen().none { it is TextSettingsCell })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun anEditedPostShowsEachVersionAndWhatChanged() {
        val topic = topic(canEdit = false)
        val post = topic.getJSONObject("post_stream").getJSONArray("posts").getJSONObject(0)
        post.put("version", 3).put("can_view_edit_history", true)
        site.serveFor("t/$TOPIC_ID.json") { answer(topic.toString()) }
        site.serveFixture("posts/$POST_ID/revisions/latest.json", "post-revision.json")
        val first = JSONObject(harness.fixture("post-revision.json"))
            .put("current_revision", 2).put("previous_revision", JSONObject.NULL).put("next_revision", 3)
            .put("current_version", 2).put("edit_reason", JSONObject.NULL)
            .put("title_changes", JSONObject.NULL).put("tags_changes", JSONObject.NULL)
            .put("body_changes", JSONObject().put("inline_markdown", "<div class=\"raw-diff\"><ins><span>早先的一行</span></ins></div>"))
        var broken = true
        site.serveFor("posts/$POST_ID/revisions/2.json") { if (broken) answer("{}", 502) else answer(first.toString()) }
        openTopic()
        val cell = screen().filterIsInstance<ChatMessageCell>().first()
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idle()
        clickMenuItem(latestItemOptionsMenu(harness.activity), "编辑历史")
        harness.await("the latest version") { "改了错别字" in shown() }
        val text = shown()
        println("history: $text")
        assertTrue(text, "第 3 版，共 3 版" in header())
        assertTrue("both sides of a changed line", "旧的说法 & 保留" in text && "新的说法 & 保留" in text)
        assertTrue("an untouched line", "没有变的一行" in text)
        val body = screen().filterIsInstance<TextView>().single { "旧的说法" in it.text }.text as android.text.Spanned
        assertEquals("only the removed words are struck out, in the title and the body", listOf("旧", "旧的说法"),
            body.getSpans(0, body.length, android.text.style.StrikethroughSpan::class.java)
                .map { body.substring(body.getSpanStart(it), body.getSpanEnd(it)) })
        assertTrue("the tags: $text", "docker" in text && "纯水" in text)
        assertTrue(button("上一版").isEnabled)
        assertFalse(button("下一版").isEnabled)
        harness.idleClock(500)
        harness.renderApp("post-history")

        button("上一版").performClick()
        harness.await("the failure") { "点一下重试" in shown() }
        assertFalse(button("上一版").isEnabled)
        assertFalse(button("下一版").isEnabled)
        harness.idleClock(500)
        harness.renderApp("post-history-failed")
        broken = false
        val retry = screen().filterIsInstance<org.telegram.ui.Components.EmptyTextProgressView>().single()
        assertTrue(retry.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        assertFalse(retry.isClickable)
        harness.await("the version before") { "早先的一行" in shown() }
        assertEquals(2, site.requestPaths.count { it == "posts/$POST_ID/revisions/2.json" })
        assertTrue(header(), "第 2 版，共 3 版" in header())
        assertFalse("nothing before it", button("上一版").isEnabled)
        assertTrue(button("下一版").isEnabled)
        harness.idleClock(500)
        harness.renderApp("post-history-earliest")
        harness.assertNoTelegramSideEffects()
    }

    private fun topic(canEdit: Boolean): JSONObject = JSONObject(harness.fixture("topic-detail.json")).apply {
        put("id", TOPIC_ID).put("title", "原来的标题").put("category_id", 4)
        put("tags", JSONArray("""[{"id":13,"name":"docker","slug":"13-tag"},{"id":21,"name":"纯水","slug":"21-tag"}]"""))
        getJSONObject("details").put("can_edit", canEdit)
        getJSONObject("post_stream").put("stream", JSONArray(listOf(POST_ID)))
    }

    private fun ids(tags: JSONArray): String =
        (0 until tags.length()).map { tags.getJSONObject(it).getLong("id") }.joinToString(",", "[", "]")

    private fun openTopic() {
        harness.bootApp()
        harness.await("the topic list") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "原来的标题"))
        harness.await("the topic") { harness.layoutApp(); screen().any { it is ChatMessageCell } }
    }

    private fun openOverflow() {
        harness.topFragment()!!.actionBar.createMenu().getItem(1).performClick()
        harness.idle()
    }

    private fun overflow(label: String) {
        openOverflow()
        clickMenuItem(latestItemOptionsMenu(harness.activity), label)
        harness.idle()
    }

    private fun title(): EditTextBoldCursor = screen().filterIsInstance<EditTextBoldCursor>().first()

    private fun save() {
        harness.topFragment()!!.actionBar.createMenu().getItem(2).performClick()
        harness.idle()
    }

    private fun header(): String = harness.topFragment()!!.actionBar.subtitle.toString()

    private fun button(label: String): View = screen().single { it.isClickable && it.contentDescription == label }

    private fun takeOff(tag: String) {
        val decor = ShadowDialog.getLatestDialog().window!!.decorView
        val root = harness.activity.window.decorView
        harness.idleClock(400)
        decor.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        val cell = views(decor).filterIsInstance<org.telegram.ui.Cells.CheckBoxCell>()
            .first { it.animatedTextView.text.toString() == tag }
        val list = cell.parent as org.telegram.ui.Components.RecyclerListView
        list.clickItem(cell, list.getChildAdapterPosition(cell))
        harness.idle()
    }

    private fun rowCount(): Int = contentListOf(harness.activity)?.adapter?.itemCount ?: 0

    private fun views(view: View?): List<View> = when (view) {
        null -> emptyList()
        is ViewGroup -> listOf(view) + (0 until view.childCount).flatMap { views(view.getChildAt(it)) }
        else -> listOf(view)
    }

    private fun screen(): List<View> = views(harness.visibleFragment()?.fragmentView)

    private fun shown(): String = screen().filter { it.isShown }
        .mapNotNull { (it as? TextView)?.text ?: (it as? org.telegram.ui.Components.AnimatedTextView)?.text }
        .joinToString("\n")

    private fun dialogText(): String = views(ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView)
        .filterIsInstance<TextView>().joinToString("\n") { it.text }

    private fun answer(json: String, status: Int = 200): MockResponse =
        MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(json)

    private companion object {
        const val TOPIC_ID = 991_001L
        const val POST_ID = 1001L
    }
}
