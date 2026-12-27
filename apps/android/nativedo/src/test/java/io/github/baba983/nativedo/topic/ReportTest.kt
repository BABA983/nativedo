package io.github.baba983.nativedo.topic

import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.chat.ChatChannelFragment
import io.github.baba983.nativedo.harness.clickMenuItem
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.latestItemOptionsMenu
import io.github.baba983.nativedo.harness.menuItemLabels
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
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
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.Cells.ChatMessageCell
import java.net.URLDecoder

/**
 * Reporting. The failures: a reason the site would refuse is offered (or one of its own is missing);
 * the wrong reason or thing is reported; the words are lost when the site refuses them; and a post
 * already reported is offered again.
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
internal class ReportTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.serveJson("site.json", harness.fixture("site-report-reasons.json"))
    }

    @After
    fun tearDown() = site.stop()

    @Test
    fun aPostIsReportedForOneOfTheSitesReasonsAndTheWordsSurviveARefusal() {
        // 4 is not open to this reader, 2 is the like, 1004 is for profiles and never comes with a post.
        val open = JSONArray(listOf(2, 3, 1002, 7).map { JSONObject().put("id", it).put("can_act", true) })
            .put(JSONObject().put("id", 4).put("count", 1))
        val detail = JSONObject(harness.fixture("topic-detail.json"))
        val post = detail.getJSONObject("post_stream").getJSONArray("posts").getJSONObject(0)
        post.put("actions_summary", open)
        val postId = post.getLong("id")
        site.serveSinglePost(TOPIC_ID) { it.put("actions_summary", open) }
        var refuse = true
        site.serveFor("post_actions.json") {
            if (refuse) MockResponse().setResponseCode(422).setHeader("Content-Type", "application/json")
                .setBody("""{"errors":["正文过短"]}""")
            else MockResponse().setHeader("Content-Type", "application/json").setBody(
                JSONObject(post.toString()).put("actions_summary",
                    JSONArray().put(JSONObject().put("id", 7).put("acted", true))).toString())
        }
        harness.bootApp()
        harness.await("the topic list") { contentListOf(harness.activity)?.adapter?.itemCount == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Report"))
        harness.await("the topic") { harness.layoutApp(); cells().isNotEmpty() }

        openMenu(0)
        clickMenuItem(latestItemOptionsMenu(harness.activity), "举报")
        val sheet = awaitDialog<BottomSheet>()
        assertEquals(listOf("Off-Topic", "AIGC未截图", "Something Else"), sheet.itemViews.map { it.textView.text.toString() })
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/report-reasons.png")
        sheet.dismissWithButtonClick(2)

        val form = awaitDialog<AlertDialog>()
        assertFalse("the site wants words for this one", form.getButton(-1).isEnabled)
        val explanation = views(form.window!!.decorView).filterIsInstance<org.telegram.ui.Cells.TextInfoPrivacyCell>()
            .single().text.toString()
        assertTrue(explanation.isNotBlank())
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/report-form.png")
        field(form).setText("看这里")
        form.getButton(-1).performClick()
        form.getButton(-1).performClick()
        assertTrue(form.isShowing && !field(form).isEnabled)
        harness.await("the refusal, in the site's words") {
            form.isShowing && field(form).isEnabled && "正文过短" in textsOf(form)
        }
        assertEquals(1, site.recordedRequests.count { it == "POST /post_actions.json" })
        assertEquals("看这里", field(form).text.toString())
        assertTrue("the retry keeps the reason alongside the refusal", explanation in textsOf(form))
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/report-refused.png")

        refuse = false
        field(form).setText("看这里，附上链接和说明")
        form.getButton(-1).performClick()
        harness.awaitNote("已举报")
        assertEquals(
            mapOf("id" to "$postId", "post_action_type_id" to "7", "message" to "看这里，附上链接和说明"),
            fields("post_actions.json"),
        )
        openMenu(0)
        assertFalse("it is not offered twice", "举报" in menuItemLabels(latestItemOptionsMenu(harness.activity)))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aChatMessageIsReportedForTheReasonsItsOwnReadNames() {
        val channel = JSONObject(harness.fixture("chat-channel.json"))
        channel.getJSONObject("channel").getJSONObject("meta").put("can_flag", true)
        site.serveJson("chat/api/channels/71.json", channel.toString())
        site.serveJson("chat/api/channels/71/read.json", harness.fixture("chat-read.json"))
        // The window has none, as a message that came live; the read around the message names them.
        val read = JSONObject(harness.fixture("chat-messages.json"))
        read.getJSONArray("messages").getJSONObject(1)
            .put("available_flags", JSONArray(listOf("spam", "custom_aigc")))
        site.serveJsonFor("chat/api/channels/71/messages.json") { path ->
            if ("target_message_id=9002" in path) read.toString() else harness.fixture("chat-messages.json")
        }
        site.serveJson("chat/api/channels/71/messages/9002/flags", """{"success":"OK"}""")
        harness.bootApp()
        harness.await("the topic list") { harness.visibleFragmentName() == "TopicListFragment" }
        harness.present(ChatChannelFragment.forChannel(71L, "站点反馈"))
        harness.await("the messages") { harness.layoutApp(); cells().size == 3 }

        openMenu(0)
        assertFalse("not the reader's own", "举报" in menuItemLabels(latestItemOptionsMenu(harness.activity)))
        openMenu(1)
        clickMenuItem(latestItemOptionsMenu(harness.activity), "举报")
        val sheet = awaitDialog<BottomSheet>()
        assertEquals(listOf("Spam", "AIGC未截图"), sheet.itemViews.map { it.textView.text.toString() })
        sheet.dismissWithButtonClick(1)
        val form = awaitDialog<AlertDialog>()
        assertTrue("no words are asked for", views(form.window!!.decorView).none { it is EditText })
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/report-chat.png")
        form.getButton(-1).performClick()
        harness.await("the report") {
            site.recordedRequests.contains("POST /chat/api/channels/71/messages/9002/flags")
        }
        assertEquals(mapOf("flag_type_id" to "1002"), fields("chat/api/channels/71/messages/9002/flags"))
        harness.assertNoTelegramSideEffects()
    }

    private fun cells(): List<ChatMessageCell> = contentListOf(harness.activity)
        ?.let { list -> (0 until list.childCount).map(list::getChildAt) }.orEmpty()
        .filterIsInstance<ChatMessageCell>().sortedBy { it.top }

    private fun openMenu(index: Int) {
        val cell = cells()[index]
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idle()
    }

    private inline fun <reified D : Dialog> awaitDialog(): D {
        harness.await("a ${D::class.java.simpleName}") { ShadowDialog.getLatestDialog() is D }
        harness.idle()
        return ShadowDialog.getLatestDialog() as D
    }

    private fun field(dialog: Dialog): EditText =
        views(dialog.window!!.decorView).filterIsInstance<EditText>().single()

    private fun textsOf(dialog: Dialog): String =
        views(dialog.window!!.decorView).filterIsInstance<TextView>().joinToString("\n") { it.text }

    private fun views(view: View): List<View> = listOf(view) +
        ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun fields(path: String): Map<String, String> = site.requestBodyFor(path)!!.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    private companion object {
        const val TOPIC_ID = 991_001L
    }
}
