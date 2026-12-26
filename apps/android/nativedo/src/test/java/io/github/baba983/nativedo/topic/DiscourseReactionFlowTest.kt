// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.*
import io.github.baba983.nativedo.harness.shadows.*
import io.github.baba983.nativedo.settings.AppearanceFragment
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.SimpleTextView
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.AnimatedTextView
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.ScrollSlidingTextTabStrip
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = ApplicationLoader::class, instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi", shadows = [
        ShadowConnectionsManager::class, ShadowNativeByteBuffer::class, ShadowUtilities::class,
        ShadowMediaController::class, ShadowIntro::class, ShadowMrzRecognizer::class,
        ShadowRLottieNative::class, ShadowAnimatedFileNative::class, ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class, ShadowSQLitePreparedStatement::class,
    ])
internal class DiscourseReactionFlowTest {
    @get:Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before fun boot() {
        site.start()
        site.serveFixture("categories.json", "categories.json")
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        harness.bootApp()
        harness.await("topics") { contentRowCount(harness) == 2 }
    }

    @After fun close() {
        harness.idleClock(600)
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        site.stop()
    }

    private fun tree(view: View): List<View> = listOf(view) + if (view is ViewGroup) {
        (0 until view.childCount).flatMap { tree(view.getChildAt(it)) }
    } else emptyList()

    private fun sheet(label: String): View {
        val windows = Shadow.extract<ShadowWindowManagerImpl>(harness.activity.windowManager)
        return windows.views.asReversed().flatMap(::tree).first { it.contentDescription == label }
    }

    private fun capture(name: String) {
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/reactions/$name.png")
    }

    private fun topic(): ChatMessageCell {
        val topic = JSONObject(harness.fixture("topic-detail.json"))
        val stream = topic.getJSONObject("post_stream")
        stream.put("stream", JSONArray().put(stream.getJSONArray("posts").getJSONObject(0).getLong("id")))
        topic.put("posts_count", 1).put("highest_post_number", 1)
        topic.put("valid_reactions", JSONArray(listOf("heart", "+1", "rocket", "site_custom")))
        site.serveJson("t/100.json", topic.toString())
        harness.present(TopicFragment.forTopic(100L, "Reaction"))
        harness.await("post") { contentRowCount(harness) == 1 }
        harness.layoutApp()
        return tree(contentListOf(harness.activity)!!).filterIsInstance<ChatMessageCell>().first()
    }

    @Test fun fullPickerSendsCustomSiteIdNotItsFallback() {
        val cell = topic()
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idleClock(400)
        clickMenuItem(latestItemOptionsMenu(harness.activity), "全部反应")
        capture("all")
        assertTrue(sheet(":site_custom:").performClick())
        harness.await("custom reaction write") {
            site.recordedRequests.any { it.startsWith("PUT") && it.contains("custom-reactions/site_custom/toggle.json") }
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test fun doubleTapUsesAppearanceChoiceButNeverSubstitutesARevokedIdOrDisabledChoice() {
        val accepted = JSONObject(harness.fixture("topic-detail.json")).getJSONObject("post_stream")
            .getJSONArray("posts").getJSONObject(0)
        accepted.put("current_user_reaction", JSONObject().put("id", "rocket").put("can_undo", true))
        accepted.put("reactions", JSONArray().put(JSONObject().put("id", "rocket").put("count", 1)))
        site.serveJson("discourse-reactions/posts/${accepted.getLong("id")}/custom-reactions/rocket/toggle.json", accepted.toString())
        val cell = topic()
        val container = NativeDo.container(harness.activity)
        harness.present(AppearanceFragment())
        fun choose(label: String) {
            harness.layoutApp()
            val list = contentListOf(harness.activity)!!
            list.scrollToPosition(list.adapter!!.itemCount - 1)
            harness.layoutApp()
            val row = (0 until list.childCount).map(list::getChildAt).first { child ->
                tree(child).any { view -> when (view) {
                    is TextView -> view.text
                    is SimpleTextView -> view.text
                    is AnimatedTextView -> view.text
                    else -> null
                }?.toString() == "双击反应" }
            }
            list.clickItem(row, list.getChildAdapterPosition(row))
            capture("quick-${label.trim(':')}")
            assertTrue(sheet(label).performClick())
            harness.idleClock(600)
        }
        choose("关闭")
        assertNull(DiscourseReactionUi.quickReaction(cell.context, container, listOf("heart")))
        choose(":rocket:")
        assertNull(DiscourseReactionUi.quickReaction(cell.context, container, listOf("heart")))
        harness.visibleFragment()!!.finishFragment()
        harness.idleClock(700)
        harness.layoutApp()
        val list = contentListOf(harness.activity)!!
        val target = tree(list).filterIsInstance<ChatMessageCell>().first()
        repeat(2) {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    target.x + target.width / 2, target.y + target.height / 2, 0)
                list.dispatchTouchEvent(e)
                e.recycle()
                harness.idleClock(60)
            }
        }
        harness.await("only the chosen double tap id") {
            site.recordedRequests.any { it.startsWith("PUT") && it.contains("custom-reactions/rocket/toggle.json") }
        }
        harness.idleClock(180)
        harness.renderComposite(".amp/in/artifacts/reactions/burst.png")
        // Double-tapping a fresh post never opened the rail to populate Telegram's icon table.
        harness.await("the new chip draws its icon as well as the count") {
            harness.drawApp()
            target.reactionsLayoutInBubble.reactionButtons.any { it.imageReceiver?.bitmap != null }
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test fun longPressDoesNotInsertAndFavoriteSurvivesReopenUntilRemoved() {
        for ((id, glyph) in listOf("grin" to "😁", "bell" to "🔔")) {
            val icon = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
            Canvas(icon).drawText(glyph, 4f, 116f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 112f })
            val png = ByteArrayOutputStream()
            icon.compress(Bitmap.CompressFormat.PNG, 100, png)
            site.serveImage("$id.png", png.toByteArray())
        }
        site.serveJson("emojis.json", """{"smileys":[{"name":"grin","url":"/grin.png"}],
            "objects":[{"name":"bell","url":"/bell.png"}]}""")
        val fragment = NewTopicFragment.create()
        harness.present(fragment)
        harness.layoutApp()
        val views = tree(fragment.fragmentView!!)
        val composer = views.filterIsInstance<ChatActivityEnterView>().single()
        val picker = views.filterIsInstance<DiscourseEmojiPicker>().single()
        val grid = tree(picker).filterIsInstance<RecyclerListView>().single()
        val tabs = tree(picker).filterIsInstance<ScrollSlidingTextTabStrip>().single()
        val before = composer.editField!!.text.toString()
        composer.emojiButton.performClick()
        fun preview() {
            harness.await("grin") { harness.layoutApp(); tree(grid).any { it.contentDescription == ":grin:" } }
            val tile = tree(grid).first { it.contentDescription == ":grin:" }
            assertTrue(tile.isEnabled)
            assertTrue(grid.longClickItem(tile, grid.getChildAdapterPosition(tile)))
        }
        preview()
        capture("preview")
        sheet("收藏表情").performClick()
        harness.idleClock(600)
        picker.dismiss()
        picker.show()
        harness.layoutApp()
        assertEquals("收藏", tabs.tabsContainer.getChildAt(0).contentDescription)
        capture("favorites")
        preview()
        capture("remove")
        sheet("取消收藏").performClick()
        harness.idleClock(600)
        harness.layoutApp()
        assertFalse(tree(tabs).any { it.contentDescription == "收藏" })
        assertEquals(before, composer.editField!!.text.toString())
        tabs.tabsContainer.getChildAt(1).performClick()
        harness.idleClock(80)
        harness.renderComposite(".amp/in/artifacts/reactions/category-transition.png")
        harness.await("second category") {
            harness.idleClock(40); harness.layoutApp()
            tabs.currentTabId == 1 && tree(grid).any { it.contentDescription == ":bell:" }
        }
        harness.assertNoTelegramSideEffects()
    }
}
