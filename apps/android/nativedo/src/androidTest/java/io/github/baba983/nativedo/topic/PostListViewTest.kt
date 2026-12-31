package io.github.baba983.nativedo.topic

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Cells.ChatActionCell
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.ChatReplyContainer
import org.telegram.ui.Components.MessagePreviewView

class PostListViewTest {
    private val site = FakeDiscourseSite()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: NativeDoActivity
    private lateinit var topic: TopicFragment
    private lateinit var list: PostListView
    private lateinit var row: ChatMessageCell

    @Before fun openTopic() {
        site.start()
        val detail = instrumentation.context.assets
            .open("discourse/topic-detail.json").bufferedReader().use { JSONObject(it.readText()) }
        val stream = detail.getJSONObject("post_stream")
        val first = stream.getJSONArray("posts").getJSONObject(0)
        val posts = listOf("Hello <strong>world</strong>", "Skipped", "Last").mapIndexed { index, text ->
            JSONObject(first.toString()).put("id", 501 + index).put("post_number", index + 1)
                .put("created_at", if (index == 2) "2026-04-07T09:07:00.000Z" else first.getString("created_at"))
                .put("username", "user${index + 1}").put("cooked", "<p>$text</p>")
        }
        stream.put("stream", JSONArray(posts.map { it.getInt("id") })).put("posts", JSONArray(posts))
        site.serveJson("t/707.json", detail.put("id", 707).put("posts_count", 3).put("highest_post_number", 3).toString())
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        val intent = Intent(instrumentation.targetContext, NativeDoActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        activity = instrumentation.startActivitySync(intent) as NativeDoActivity
        onMain {
            topic = TopicFragment.forTopic(707L, "Copy")
            activity.present(topic)
        }
        await {
            val postsList = topic.fragmentView?.let { root -> views(root).filterIsInstance<PostListView>().firstOrNull() }
                ?: return@await false
            val cells = (0 until postsList.childCount).map(postsList::getChildAt).filterIsInstance<ChatMessageCell>()
            if (cells.size != 3 || cells.any { it.height == 0 } || !postsList.hasWindowFocus()) return@await false
            list = postsList
            row = cells.single { it.messageObject.id == 501 }
            true
        }
    }

    private fun onMain(block: () -> Unit) {
        val task = java.util.concurrent.FutureTask(block, Unit)
        instrumentation.runOnMainSync(task)
        task.get()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(100)
        }
        error("topic interaction timed out")
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    @After fun close() {
        if (::activity.isInitialized) onMain { activity.finish() }
        NativeDo.setContainerFactory { AppContainer(it, NativeDo.SITE_URL, null, null) }
        site.stop()
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun selectedWordKeepsItsHtmlAndARefusedCopyIsNotRetriedAsPlainText() {
        for (refuse in listOf(false, true)) {
            onMain {
                val helper = row.delegate.textSelectionHelper
                helper.select(row, 6, 11)
                helper.finishOneTouchSelection()
            }
            await {
                val copy = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::views)
                    .firstOrNull { it.isShown && (it.tag as? MenuItem)?.itemId == android.R.id.copy }
                    ?: return@await false
                val app = ApplicationLoader.applicationContext
                var attempts = 0
                try {
                    if (refuse) ApplicationLoader.applicationContext = object : ContextWrapper(app) {
                        override fun getSystemService(name: String): Any? {
                            if (name != Context.CLIPBOARD_SERVICE) return super.getSystemService(name)
                            attempts++
                            throw SecurityException("Clipboard unavailable")
                        }
                    }
                    assertTrue(copy.performClick())
                    if (refuse) assertEquals(1, attempts)
                } finally {
                    ApplicationLoader.applicationContext = app
                }
                assertFalse(list.hasTextSelection())
                true
            }
            onMain {
                val clip = activity.getSystemService(ClipboardManager::class.java)!!.primaryClip!!.getItemAt(0)
                assertEquals("world", clip.text.toString())
                assertEquals("<b>world</b>", clip.htmlText)
            }
        }
    }

    @Test fun dateTapCanBeCancelledOrJumpToTheFirstPostOfAnotherDay() {
        await { !topic.parentLayout.isTransitionAnimationInProgress && !topic.parentLayout.checkTransitionAnimation() }
        fun openDates() {
            onMain {
                val date = views(list).filterIsInstance<ChatActionCell>()
                    .filter { it.messageObject?.isDateObject == true }.maxBy { it.y }
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now, action, list.width / 2f, date.y + date.height / 2f, 0)
                    list.dispatchTouchEvent(event)
                    event.recycle()
                }
            }
            await { topic.visibleDialog?.isShowing == true }
        }
        var top = 0
        onMain { top = row.top }
        openDates()
        onMain { (topic.visibleDialog as AlertDialog).getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick() }
        await { list.hasWindowFocus() }
        onMain {
            assertEquals(top, row.top)
            assertFalse(row.isHighlightedAnimated)
        }
        openDates()
        onMain {
            val choices = views(topic.visibleDialog.window!!.decorView).filterIsInstance<AlertDialog.AlertDialogCell>().toList()
            assertEquals(2, choices.size)
            choices.first().performClick()
        }
        await { row.isHighlightedAnimated }
    }

    @Test fun pickingLastThenFirstCopiesOnlyThoseFloorsInTopicOrder() {
        fun pick(id: Int, hold: Boolean) {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                onMain {
                    val cell = (0 until list.childCount).map(list::getChildAt).filterIsInstance<ChatMessageCell>()
                        .single { it.messageObject.id == id }
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        (cell.backgroundDrawableLeft + cell.backgroundDrawableRight) / 2f, cell.y + cell.height / 2f, 0)
                    list.dispatchTouchEvent(event)
                    event.recycle()
                }
                if (hold && action == MotionEvent.ACTION_DOWN) await { topic.actionBar.isActionModeShowed }
            }
        }
        pick(503, true)
        pick(501, false)
        await { row.isDrawingSelectionBackground }
        onMain {
            assertTrue(topic.actionBar.actionMode.getItem(MessageSelection.MENU_ITEM_COPY).performClick())
            assertFalse(topic.actionBar.isActionModeShowed)
            val clip = activity.getSystemService(ClipboardManager::class.java)!!.primaryClip!!.getItemAt(0)
            assertEquals("user1:\nHello world\n\nuser3:\nLast", clip.text.toString())
        }
    }

    @Test fun closingTheReplyPreviewDiscardsItsSelectionButConfirmationInsertsOnlyThatRange() {
        fun preview() = views(topic.fragmentView).filterIsInstance<MessagePreviewView>().firstOrNull()
        fun strip() = views(topic.fragmentView).filterIsInstance<ChatReplyContainer>().single { it.isClickable }
        fun composer() = views(topic.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        onMain {
            composer().setFieldText("draft")
            val down = SystemClock.uptimeMillis()
            for ((action, left) in listOf(MotionEvent.ACTION_DOWN to 0, MotionEvent.ACTION_MOVE to 48,
                    MotionEvent.ACTION_MOVE to 120, MotionEvent.ACTION_UP to 120)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    list.width * .8f - dp(left.toFloat()), row.y + row.height / 2f, 0)
                list.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        await { composer().topViewVisible() == 1f && strip().isShown && !list.isLayoutRequested }
        val world = "\n\n[quote=\"user1, post:1, topic:707\"]\nworld\n[/quote]\n\n"
        var top = 0
        for (confirm in listOf(false, true)) {
            onMain {
                top = row.top
                assertTrue(strip().performClick())
            }
            await { preview()?.let { views(it).filterIsInstance<ChatMessageCell>().any { cell -> cell.isLaidOut } } == true }
            onMain {
                val cell = views(preview()!!).filterIsInstance<ChatMessageCell>().single()
                cell.delegate.textSelectionHelper.select(cell, 6, 11)
                assertFalse(list.hasTextSelection())
                assertEquals("draft", composer().fieldText.toString())
                if (confirm) {
                    val label = org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.QuoteSelectedPart)
                    val action = views(preview()!!).filterIsInstance<org.telegram.ui.ActionBar.ActionBarMenuSubItem>()
                        .single { it.textView.text.toString() == label }
                    assertTrue(action.performClick())
                } else {
                    assertFalse(topic.onBackPressed(true))
                }
            }
            await { preview() == null }
            onMain {
                // Confirmation grows the composer; only cancellation keeps its original height.
                if (!confirm) assertEquals(top, row.top)
                assertTrue(strip().isShown)
                assertEquals(if (confirm) "draft$world" else "draft", composer().fieldText.toString())
            }
        }

        fun reopen(expectedStart: Int, action: String, selectStart: Int = expectedStart, edit: () -> Unit = {}) {
            onMain { assertTrue(strip().performClick()) }
            await { preview()?.let { views(it).filterIsInstance<ChatMessageCell>().any { cell -> cell.isLaidOut } } == true }
            onMain {
                val cell = views(preview()!!).filterIsInstance<ChatMessageCell>().single()
                val selection = cell.delegate.textSelectionHelper
                assertEquals(expectedStart, selection.selectionStart)
                assertEquals(expectedStart + 5, selection.selectionEnd)
                selection.select(cell, selectStart, selectStart + 5)
                edit()
                val item = views(preview()!!).filterIsInstance<org.telegram.ui.ActionBar.ActionBarMenuSubItem>()
                    .single { it.textView.text.toString() == action }
                assertTrue((if (action == "清除本段") item.parent as View else item).performClick())
            }
            await { preview() == null }
            onMain { assertFalse(views(topic.fragmentView).any { it is org.telegram.ui.Components.BluredView }) }
        }
        val hello = world.replace("world", "Hello")
        fun draftText() = composer().editField!!.text!!
        onMain { draftText().insert(0, "my ") }
        reopen(6, "更新本段")
        onMain { assertEquals("my draft$world", composer().fieldText.toString()) }
        reopen(6, "更新本段", 0)
        onMain { assertEquals("my draft$hello", composer().fieldText.toString()) }
        reopen(0, "更新本段", 6) {
            val draft = draftText()
            val at = draft.indexOf("Hello")
            draft.replace(at, at + 5, "typed")
        }
        onMain {
            assertEquals("my draft${hello.replace("Hello", "typed")}", composer().fieldText.toString())
            val draft = draftText()
            val at = draft.indexOf("typed")
            draft.replace(at, at + 5, "Hello")
        }
        reopen(0, "另加一段", 6)
        onMain { assertEquals("my draft$hello$world", composer().fieldText.toString()) }
        // Make the older block identical. Clear must still target the marked one.
        reopen(6, "清除本段") {
            val draft = draftText()
            val at = draft.indexOf("Hello")
            draft.replace(at, at + 5, "world")
            draft.insert("my draft$world".length, "between")
        }
        onMain { assertEquals("my draft${world}between", composer().fieldText.toString()) }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            onMain { assertTrue(strip().performClick()) }
            await { preview()?.let { views(it).filterIsInstance<ChatMessageCell>().any { cell -> cell.isLaidOut } } == true }
            onMain {
                val cell = views(preview()!!).filterIsInstance<ChatMessageCell>().single()
                cell.delegate.textSelectionHelper.select(cell, 6, 11)
                cell.delegate.textSelectionHelper.finishOneTouchSelection()
            }
            await {
                WindowInspector.getGlobalWindowViews().asSequence().flatMap(::views)
                    .firstOrNull { it.isShown && (it.tag as? MenuItem)?.itemId == android.R.id.copy }?.performClick() == true
            }
            onMain {
                val clip = activity.getSystemService(ClipboardManager::class.java)!!.primaryClip!!.getItemAt(0)
                assertEquals("world", clip.text.toString())
                assertEquals("<b>world</b>", clip.htmlText)
                assertFalse(topic.onBackPressed(true))
                assertEquals("my draft${world}between", composer().fieldText.toString())
            }
        }
    }

    @Test fun cancellationReversalSelectionAndRevocationReleaseScrollWithoutReplying() {
        onMain {
            val replies = mutableListOf<ChatMessageCell>()
            list.setSwipeReplyListener { replies.add(it) }
            var down = 0L
            fun touch(action: Int, left: Int, up: Int = 0) {
                val now = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_DOWN) down = now
                val event = MotionEvent.obtain(down, now, action,
                    list.width * 0.8f - dp(left.toFloat()), row.y + row.height / 2f - dp(up.toFloat()), 0)
                try {
                    list.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
            fun drag() {
                touch(MotionEvent.ACTION_DOWN, 0)
                touch(MotionEvent.ACTION_MOVE, 48)
                touch(MotionEvent.ACTION_MOVE, 120)
                assertFalse(list.layoutManager!!.canScrollVertically())
            }
            touch(MotionEvent.ACTION_DOWN, 0)
            touch(MotionEvent.ACTION_MOVE, 48, 36)
            touch(MotionEvent.ACTION_MOVE, 120, 90)
            assertEquals(0f, row.slidingOffsetX, 0f)
            touch(MotionEvent.ACTION_CANCEL, 120, 90)
            drag()
            touch(MotionEvent.ACTION_CANCEL, 120)
            assertTrue(list.layoutManager!!.canScrollVertically())
            drag()
            touch(MotionEvent.ACTION_UP, 24)
            drag()
            list.setPicking(true)
            assertTrue(list.layoutManager!!.canScrollVertically())
            touch(MotionEvent.ACTION_UP, 120)
            list.setPicking(false)
            drag()
            list.setSwipeReplyListener(null)
            assertTrue(list.layoutManager!!.canScrollVertically())
            list.setSwipeReplyListener { replies.add(it) }
            touch(MotionEvent.ACTION_UP, 120)
            assertTrue(replies.isEmpty())
            val selection = row.delegate.textSelectionHelper
            selection.select(row, 6, 11)
            selection.finishOneTouchSelection()
            touch(MotionEvent.ACTION_DOWN, 0)
            touch(MotionEvent.ACTION_MOVE, 48)
            touch(MotionEvent.ACTION_MOVE, 120)
            touch(MotionEvent.ACTION_UP, 120)
            assertTrue(list.hasTextSelection())
            assertFalse(row.delegate.canPerformActions())
            assertTrue(replies.isEmpty())
            selection.clear()
            assertTrue(row.delegate.canPerformActions())
            drag()
            touch(MotionEvent.ACTION_UP, 120)
            assertEquals(listOf(row), replies)
            assertTrue(list.layoutManager!!.canScrollVertically())
        }
    }
}
