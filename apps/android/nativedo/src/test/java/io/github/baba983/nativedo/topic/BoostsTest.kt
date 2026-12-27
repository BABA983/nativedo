package io.github.baba983.nativedo.topic

import android.content.DialogInterface
import android.widget.EditText
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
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
import okhttp3.mockwebserver.MockResponse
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

/**
 * Boosts (discourse-boosts): the short notes readers leave on a post.
 *
 * <p>The failures this pins: a post's boosts not drawn at all; a boost offered when the site says
 * the reader may not add one, or a second one; a boost over the site's limits sent only to be
 * refused; the typed text drawn instead of the site's answer; and a boost the reader took back
 * still on the post.</p>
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
internal class BoostsTest {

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
    fun aReaderBoostsAPostAndTakesTheirBoostBack() {
        site.serveSinglePost(TOPIC_ID) { post ->
            post.put("can_boost", true)
            post.put("boosts", org.json.JSONArray().put(org.json.JSONObject(
                """{"id":31,"cooked":"<p>写得好</p>","can_delete":false,"can_flag":true,
                   "user":{"id":8,"username":"alice","name":"Alice","avatar_template":"/a/{size}.png"}}""",
            )))
        }
        var refuse = true
        site.serveResponse("discourse-boosts/posts/$POST_ID/boosts") {
            val response = MockResponse().setHeader("Content-Type", "application/json")
            if (refuse) response.setResponseCode(422).setBody("""{"errors":["请稍后再试"]}""")
            else response.setBody("""{"id":32,"cooked":"<p>收藏了</p>","can_delete":true,"can_flag":false,
               "user":{"id":7,"username":"baba","name":"Baba","avatar_template":"/b/{size}.png"}}""")
        }
        site.serveResponse("discourse-boosts/boosts/32") { MockResponse().setResponseCode(204) }

        harness.bootApp()
        harness.await("the topic list to load") { contentRowCount(harness) == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Boost"))
        harness.await("the topic to load") { bodyText().isNotEmpty() }
        assertEquals("another reader's boost ends the post, with the button to add one",
            listOf("alice 的 Boost：写得好", "添加 Boost"), pills())
        assertFalse("a boost is not the post's text: copying or selecting it never takes one", bodyText().contains("写得好"))
        harness.layoutApp()
        harness.renderApp("topic-boosts")

        assertTrue("the site lets the reader boost, so the menu offers it", "Boost" in menuItems())
        tapPill(1)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val input = views(dialog.window!!.decorView).filterIsInstance<EditText>().first()
        val send = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        input.setText("😀😀😀😀😀😀")
        harness.idle()
        assertFalse("six emoji are over the site's five: nothing to send", send.isEnabled)
        input.setText("这一条超过了十六个字的上限会被拒绝的")
        harness.idle()
        assertFalse("and so are eighteen characters, past the site's sixteen", send.isEnabled)
        input.setText("收藏了")
        harness.idle()
        assertTrue("a short note is", send.isEnabled)
        send.performClick()
        send.performClick()
        assertTrue(dialog.isShowing && !input.isEnabled)

        harness.await("the refusal leaves the same field editable") { dialog.isShowing && input.isEnabled }
        assertEquals("收藏了", input.text.toString())
        assertEquals(1, site.recordedRequests.count { it == "POST /discourse-boosts/posts/$POST_ID/boosts" })
        harness.idleClock(400)
        harness.renderComposite(".amp/in/artifacts/nativedo/boost-refused.png")
        refuse = false
        send.performClick()
        val body = site.requestBodyFor("discourse-boosts/posts/$POST_ID/boosts")!!
        assertEquals("the text goes as the site's raw field", "raw=" + java.net.URLEncoder.encode("收藏了", "UTF-8"), body)
        assertEquals("with the write token", "csrf-token-demo", site.csrfHeaderFor("discourse-boosts/posts/$POST_ID/boosts"))
        harness.await("the site's answer to be drawn") { pills().size == 2 && pills()[1] == "baba 的 Boost：收藏了" }
        assertFalse(dialog.isShowing)
        assertEquals(2, site.recordedRequests.count { it == "POST /discourse-boosts/posts/$POST_ID/boosts" })
        assertEquals("after the boost already there; one per reader, so nothing more to add",
            listOf("alice 的 Boost：写得好", "baba 的 Boost：收藏了"), pills())
        harness.renderApp("topic-boosts-own")

        val menu = menuItems()
        println("boosts: the menu now offers $menu")
        assertFalse("one boost per reader: no second one", "Boost" in menu)
        assertTrue("and theirs is the one to take back", "撤回 Boost" in menu)
        tapPill(0)
        assertEquals("another reader's boost only names them", listOf("@alice"),
            menuItemLabels(latestItemOptionsMenu(harness.activity)))
        tapPill(1)
        clickMenuItem(latestItemOptionsMenu(harness.activity), "撤回 Boost")
        harness.await("the site to drop it") {
            site.recordedRequests.any { it == "DELETE /discourse-boosts/boosts/32" }
        }
        harness.await("the post to lose it") { pills().none { it.startsWith("baba") } }
        assertEquals("the other reader's boost stays", "alice 的 Boost：写得好", pills().first())
        harness.idleClock(400)
        assertTrue("and the reader may boost again", "Boost" in menuItems())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aCrowdOfBoostsFoldsUntilTheReaderOpensIt() {
        site.serveTopic(TOPIC_ID) { post ->
            val boosts = org.json.JSONArray()
            for (id in 1..30) boosts.put(org.json.JSONObject(
                """{"id":$id,"cooked":"<p>第${id}条</p>","can_delete":false,
                   "user":{"id":$id,"username":"reader$id","name":"","avatar_template":"/a/{size}.png"}}"""))
            post.put("boosts", boosts)
        }
        harness.bootApp()
        harness.await("the topic list to load") { contentRowCount(harness) == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Boost"))
        harness.await("the topic to load") { bodyText().isNotEmpty() }
        assertEquals("twelve show, the rest are counted", 13, pills().size)
        assertEquals("展开其余 18 个 Boost", pills().last())
        harness.renderApp("topic-boosts-folded")
        val folded = cells().first().height
        tapPill(12)
        harness.await("every boost to show") { pills().size == 30 }
        assertTrue("and the bubble grew to hold them", cells().first().height > folded)
        harness.renderApp("topic-boosts-open")
    }

    private fun boostsBlock() = cells().first().messageObject!!.richLayout.blocks.last()

    private fun pills(): List<String> {
        harness.layoutApp()
        val block = boostsBlock()
        return (0 until block.accessibilityElementCount).map { block.getAccessibilityElementText(it).toString() }
    }

    /** A finger on the pill, through the cell's own touch handling. */
    private fun tapPill(index: Int) {
        harness.layoutApp()
        harness.drawApp()
        val cell = cells().first()
        val bounds = android.graphics.Rect()
        boostsBlock().getAccessibilityElementBounds(index, bounds)
        // Clear of the avatar, whose own tap opens the profile.
        val x = cell.textX + bounds.right - bounds.height() / 2f
        val y = cell.textY + bounds.exactCenterY()
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(now, now + 20, action, x, y, 0)
            cell.dispatchTouchEvent(event)
            event.recycle()
        }
        harness.idle()
    }

    private fun cells(): List<ChatMessageCell> {
        val list = contentListOf(harness.activity) ?: return emptyList()
        return (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<ChatMessageCell>()
    }

    private fun bodyText(): String {
        harness.layoutApp()
        return cells().mapNotNull { it.messageObject?.richLayout?.joinedText?.toString() }.joinToString("\n")
    }

    private fun openTheMenu() {
        val cell = cells().first()
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idle()
    }

    private fun menuItems(): List<String> {
        openTheMenu()
        // The next long press dismisses this menu before it opens its own.
        return menuItemLabels(latestItemOptionsMenu(harness.activity))
    }

    private fun views(view: android.view.View): List<android.view.View> = when (view) {
        is android.view.ViewGroup -> listOf(view) + (0 until view.childCount).flatMap { views(view.getChildAt(it)) }
        else -> listOf(view)
    }

    private companion object {
        const val TOPIC_ID = 707L
        const val POST_ID = 1001L
    }
}
