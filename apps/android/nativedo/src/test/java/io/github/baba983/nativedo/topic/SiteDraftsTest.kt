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
import android.view.accessibility.AccessibilityNodeInfo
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
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraft
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraftKey
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraft
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraftKey
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraft
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey
import java.net.URLDecoder

/**
 * What the reader began writing on the web. The failures: a draft that cannot be found or loses its
 * title, category, tags, recipients or target on the way; one that lands on top of something else
 * the reader wrote on the phone, or takes its place without asking; a change made here that the web
 * never sees, or that disappears when the site refuses it; a draft still offered after it was
 * posted, so it goes out twice; and an edit that is posted as a new reply.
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
internal class SiteDraftsTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer
    private val drafts = JSONObject(harness.fixture("drafts.json")).getJSONArray("drafts")

    @Before
    fun setUp() {
        site.start()
        site.serveFixture("categories.json", "categories.json")
        container = site.authenticatedContainer(harness.context)
        NativeDo.setContainerFactory { container }
        site.serveJsonFor("drafts.json") { path ->
            val offset = path.substringAfter("offset=").substringBefore('&').toInt()
            val rows = synchronized(drafts) { (offset until drafts.length()).map { drafts.getJSONObject(it) } }
            JSONObject().put("drafts", JSONArray(rows)).toString()
        }
    }

    @After
    fun tearDown() = site.stop()

    @Test
    fun failedNextPageKeepsDraftsUntilOneExplicitRetryAtTheSameOffset() {
        val first = JSONArray((0 until 50).map {
            JSONObject(drafts.getJSONObject(0).toString()).put("draft_key", "new_topic_${1766400000000L + it}")
        })
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        site.serveResponseByQuery("drafts.json") { path ->
            when {
                "offset=0" in path -> answer(JSONObject().put("drafts", first).toString())
                attempts.incrementAndGet() == 1 -> answer("{}", 503)
                else -> answer(JSONObject().put("drafts", JSONArray().put(drafts.getJSONObject(1))).toString())
            }
        }
        harness.bootApp()
        harness.await("home") { rowCount() == 2 }
        harness.present(DraftsFragment())
        harness.await("first page") { rowCount() == 50 }
        val list = contentListOf(harness.activity)!!
        list.scrollToPosition(49)
        harness.await("retry below the retained page") {
            harness.layoutApp()
            if (rowCount() == 51) list.scrollToPosition(50)
            list.findViewHolderForAdapterPosition(50)?.itemView is org.telegram.ui.Cells.TextSettingsCell
        }
        harness.idleClock(500)
        harness.renderApp("drafts-page-retry")
        assertEquals(1, attempts.get())
        val retained = list.findViewHolderForAdapterPosition(49)!!.itemView
        assertTrue(retained.createAccessibilityNodeInfo().contentDescription.toString().contains("网页上起的标题"))
        val retry = list.findViewHolderForAdapterPosition(50)!!.itemView
        assertFalse(retry.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        assertTrue(retry.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertFalse(retry.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        harness.await("last draft replaces the retry") {
            harness.layoutApp()
            list.findViewHolderForAdapterPosition(50)?.itemView?.contentDescription.toString().contains("私信标题")
        }
        assertEquals(listOf("0", "50", "50"), site.queriesFor("drafts.json").map {
            it.substringAfter("offset=").substringBefore('&')
        })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aTopicBegunOnTheWebIsFinishedHereAndIsGoneOncePosted() {
        val own = NewTopicDraft(title = "手机上另一篇", raw = "别动我")
        container.topicReplyDraftStore.saveNewTopic(NewTopicDraftKey(site.baseUrl, "baba"), own)
        site.serveJson("posts.json", harness.fixture("new-topic-post.json"))
        site.serveFor("drafts/new_topic_1766400000000.json") {
            synchronized(drafts) { drafts.remove(0) }
            answer("""{"success":"OK"}""")
        }
        harness.bootApp()
        harness.await("the topic list") { rowCount() == 2 }
        openDrafts()
        harness.layoutApp()
        harness.idleClock(500)
        harness.renderApp("drafts")

        tap(0)
        harness.await("the form") { "开发调优" in shown() }
        assertEquals("网页上起的标题", fields()[0].text.toString())
        assertEquals("写到一半的正文", composer().fieldText.toString())
        assertTrue(shown(), "#docker" in shown())
        harness.layoutApp()
        harness.renderApp("draft-continued")
        composer().sendMessage()
        harness.idleClock(400)
        harness.await("the draft to go") {
            site.recordedRequests.contains("DELETE /drafts/new_topic_1766400000000.json?sequence=3")
        }
        val sent = form("posts.json")
        assertEquals("网页上起的标题", sent["title"])
        assertEquals("4", sent["category"])
        assertEquals("13", sent["tags[][id]"])
        harness.await("the list without it") {
            harness.visibleFragmentName() == "DraftsFragment" && rowCount() == drafts.length()
        }
        assertEquals("the phone's own draft is another piece of work", own,
            container.topicReplyDraftStore.loadNewTopic(NewTopicDraftKey(site.baseUrl, "baba")))
        assertFalse("nothing is stored back", site.recordedRequests.contains("POST /drafts.json"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aChangeMadeHereGoesBackToTheSiteAndARefusedOneIsNotLost() {
        var refuse = true
        harness.bootApp()
        harness.await("the topic list") { rowCount() == 2 }
        openDrafts()
        tap(1)
        harness.await("the message form") { harness.visibleFragmentName() == "NewTopicFragment" }
        assertEquals(listOf("私信标题", "orchid.hu,quiet-user"), fields().take(2).map { it.text.toString() })
        leave()
        assertFalse("an unchanged draft is left alone", site.recordedRequests.contains("POST /drafts.json"))

        site.serveFor("drafts.json") { method ->
            if (method == "GET") answer(JSONObject().put("drafts", drafts).toString())
            else if (refuse) answer("""{"errors":["草稿在别处改过"]}""", 409)
            else answer("""{"success":"OK","draft_sequence":9}""")
        }
        tap(1)
        harness.await("the form") { harness.visibleFragmentName() == "NewTopicFragment" }
        composer().setFieldText("手机上改过的私信")
        harness.idle()
        leave()
        harness.await("the change to be sent") { site.recordedRequests.contains("POST /drafts.json") }
        val sent = form("drafts.json")
        assertEquals("new_private_message_1766400000001", sent["draft_key"])
        assertEquals("5", sent["sequence"])
        val data = JSONObject(sent["data"]!!)
        assertEquals("手机上改过的私信", data.getString("reply"))
        assertEquals("orchid.hu,quiet-user", data.getString("recipients"))
        assertEquals("what the app does not know stays", 5200, data.getInt("typingTime"))

        harness.idleClock(500)
        tap(1)
        harness.await("the question") { "手机上" in dialogText() }
        harness.idleClock(300)
        harness.renderComposite(".amp/in/artifacts/nativedo/draft-two-versions.png")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(-1).performClick()
        harness.await("the form") { harness.visibleFragmentName() == "NewTopicFragment" }
        assertEquals("手机上改过的私信", composer().fieldText.toString())
        refuse = false
        leave()
        harness.await("the second try to be taken") {
            container.topicReplyDraftStore.loadPrivateMessage(
                PrivateMessageDraftKey(site.baseUrl, "baba", siteDraft = "new_private_message_1766400000001")) == PrivateMessageDraft()
        }
        tap(1)
        harness.await("no question this time") { harness.visibleFragmentName() == "NewTopicFragment" }
        assertEquals("the site's copy is the only one now", "私信写了一半", composer().fieldText.toString())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aReplyComesBackToItsTopicAndAsksBeforeReplacingAnother() {
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        container.topicReplyDraftStore.save(key, TopicReplyDraft("手机上写的回复"))
        harness.bootApp()
        harness.await("the topic list") { rowCount() == 2 }
        openDrafts()
        tap(2)
        harness.await("the question") { "手机上" in dialogText() }
        assertEquals("手机上写的回复", container.topicReplyDraftStore.load(key).raw)
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(-2).performClick()
        harness.await("the topic") { harness.visibleFragmentName() == "TopicFragment" }
        harness.await("the web's reply") { composer().fieldText?.toString() == "网页上写的回复" }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun anUnfinishedEditOpensAsAnEditOfThatPost() {
        val post = JSONObject(harness.fixture("own-post.json"))
        val id = post.getLong("id")
        val number = post.getInt("post_number")
        post.put("can_edit", true).put("raw", "原文").put("topic_id", 101)
        synchronized(drafts) {
            val row = drafts.getJSONObject(3)
            row.put("data", JSONObject(row.getString("data")).put("postId", id).toString())
        }
        site.serveJson("posts/$id.json", post.toString())
        val detail = JSONObject(harness.fixture("topic-detail.json"))
        detail.getJSONObject("post_stream").put("posts", JSONArray().put(post)).put("stream", JSONArray().put(id))
        site.serveJson("t/101.json", detail.toString())
        site.serveJson("t/101/$number.json", detail.toString())
        harness.bootApp()
        harness.await("the topic list") { rowCount() == 2 }
        openDrafts()
        tap(3)
        harness.await("the edit") {
            harness.visibleFragmentName() == "TopicFragment" && composer().fieldText?.toString() == "改到一半的正文"
        }
        assertTrue("it is an edit, not a reply", screen().any { it.contentDescription == "取消编辑" })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aDraftIsDeletedOnlyAfterTheReaderConfirms() {
        site.serveFor("drafts/topic_101.json") { answer("""{"success":"OK"}""") }
        harness.bootApp()
        harness.await("the topic list") { rowCount() == 2 }
        openDrafts()
        val list = contentListOf(harness.activity)!!
        assertTrue(list.getChildAt(2).performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        harness.idle()
        clickMenuItem(latestItemOptionsMenu(harness.activity), "删除草稿")
        harness.idleClock(300)
        assertTrue(site.recordedRequests.none { it.startsWith("DELETE") })
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(-1).performClick()
        harness.idleClock(500)
        assertTrue(site.recordedRequests.none { it.startsWith("DELETE") })
        harness.renderApp("draft-undo")
        harness.idleClock(6000)
        harness.await("the row to leave") { rowCount() == 3 }
        assertTrue(site.recordedRequests.contains("DELETE /drafts/topic_101.json?sequence=7"))
        harness.assertNoTelegramSideEffects()
    }

    private fun openDrafts() {
        harness.present(DraftsFragment())
        harness.await("the drafts") { rowCount() == 4 }
        harness.layoutApp()
    }

    private fun tap(index: Int) {
        harness.await("the list in front") { harness.visibleFragmentName() == "DraftsFragment" && rowCount() > index }
        harness.layoutApp()
        val list = contentListOf(harness.activity)!!
        list.clickItem(list.getChildAt(index), index)
        harness.idle()
    }

    private fun leave() {
        harness.visibleFragment()!!.finishFragment(false)
        harness.idleClock(500)
    }

    private fun composer(): ChatActivityEnterView = screen().filterIsInstance<ChatActivityEnterView>().first()

    private fun fields(): List<EditTextBoldCursor> = screen().filterIsInstance<EditTextBoldCursor>()

    private fun form(path: String): Map<String, String> = site.requestBodyFor(path)!!.split('&').associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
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
}
