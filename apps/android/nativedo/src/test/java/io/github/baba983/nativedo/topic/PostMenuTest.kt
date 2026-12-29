package io.github.baba983.nativedo.topic

import androidx.recyclerview.widget.RecyclerView
import org.robolectric.annotation.GraphicsMode
import org.telegram.ui.Components.ChatActivityEnterView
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
 * The post menu: long press asks the cell's delegate, which is where upstream tells a client that a
 * message was long-pressed, and the answer is upstream's own scrim popup anchored on the bubble.
 *
 * <p>The failure this pins: a post body is upstream's rich article, whose own long-press handling
 * belongs to its text selection, so a client that never answers the delegate leaves a long press on
 * the rest of the message doing nothing at all.</p>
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
internal class PostMenuTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serveTopic(TOPIC_ID) { post ->
            post.put("cooked", "<p>Hello from a linux.do post.</p>")
        }
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun longPressShowsThePostMenuAndCopyTakesThePostText() {
        site.serveCooked(TOPIC_ID, "<p>Hello <strong>world</strong></p><pre><code>one\n  two</code></pre>")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        val topic = TopicFragment.forTopic(TOPIC_ID, "Menu")
        harness.present(topic)
        harness.await("the topic to load") { rowCount() == 1 }

        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.layoutApp()
        harness.idleClock(1000)
        val host = topic.fragmentView as android.view.ViewGroup
        val hint = (0 until host.childCount).map(host::getChildAt)
            .filterIsInstance<org.telegram.ui.Components.TextSelectionHint>().single()
        harness.renderComposite(".amp/in/artifacts/nativedo/topic-selection-hint.png")

        val rows = latestItemOptionsMenu(harness.activity)
        val items = menuItemLabels(rows)
        println("menu: items = $items")
        assertEquals("the menu offers the things a reader does", 7, items.size)
        assertTrue("with copy", items.any { it.contains("复制") })
        assertTrue("a link", items.any { it.contains("链接") })
        assertTrue("sharing", items.any { it.contains("分享") })
        assertTrue("a bookmark", items.any { it.contains("书签") })
        assertTrue("reply", items.any { it.contains("回复") })
        assertTrue("and the post's text", items.any { it.contains("选择文本") })

        // The first entry copies the post's text, not its markup.
        clickMenuItem(rows, "复制")
        harness.idle()
        assertEquals(null, hint.parent)
        val clipboard = harness.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
            as android.content.ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        println("menu: clipboard after copy = $copied")
        assertEquals("the post keeps lines and indentation", "Hello world\none\n  two", copied)
        assertTrue(clipboard.primaryClip!!.getItemAt(0).htmlText.orEmpty().contains("<pre"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun reactionRowsLeaveRoomForTheArticleCheckbox() {
        val topic = org.json.JSONObject(harness.fixture("topic-detail.json"))
        val stream = topic.getJSONObject("post_stream")
        val first = stream.getJSONArray("posts").getJSONObject(0)
        val reactions = listOf("heart" to 229, "+1" to 6, "clap" to 1, "open_mouth" to 1, "raised_hands" to 1)
            .map { (emoji, count) -> org.json.JSONObject().put("id", emoji).put("count", count) }
        val posts = (1..2).map { floor ->
            org.json.JSONObject(first.toString()).put("id", 600 + floor).put("post_number", floor)
                .put("username", "user$floor").put("cooked", "<p>来了来了</p>")
                .put("reactions", org.json.JSONArray(reactions.take(6 - floor)))
        }
        stream.put("stream", org.json.JSONArray(listOf(601, 602))).put("posts", org.json.JSONArray(posts))
        site.serveJson("t/$TOPIC_ID.json", topic.put("id", TOPIC_ID).put("posts_count", 2).toString())
        harness.bootApp()
        harness.await("home") { rowCount() == 2 }
        val fragment = TopicFragment.forTopic(TOPIC_ID, "选择")
        harness.present(fragment)
        harness.await("two floors") { laidOutCells().size == 2 }
        harness.drawApp()
        val cell = laidOutCells().last()
        val right = cell.currentBackgroundRight
        cell.delegate.didLongPress(cell, 20f, 20f)
        clickMenuItem(latestItemOptionsMenu(harness.activity), "选择")
        repeat(20) { harness.frame(); harness.drawApp() }
        harness.renderApp("topic-reaction-picks")
        for (row in laidOutCells()) {
            assertTrue("checkbox off screen: right=${row.currentBackgroundRight}, width=${row.width}", row.checkBoxTranslation > 0)
            assertTrue(row.currentBackgroundRight + row.translationX <= row.width)
        }
        assertTrue(!fragment.onBackPressed(true))
        repeat(20) { harness.frame(); harness.drawApp() }
        assertEquals(right, cell.currentBackgroundRight)
        assertEquals(0f, cell.translationX, 0f)
        harness.renderApp("topic-reaction-restored")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Several posts are picked and copied together. The failure modes: the copy in the order they
     * were picked; a tap on a second post opening something instead of picking it; and Back leaving
     * the topic instead of the selection.
     */
    @Test
    @Config(qualifiers = "w320dp-h800dp-xxhdpi")
    fun severalPostsArePickedAndCopiedInTheTopicsOrder() {
        val base = org.json.JSONObject(harness.fixture("topic-detail.json"))
        val stream = base.getJSONObject("post_stream")
        val first = stream.getJSONArray("posts").getJSONObject(0)
        val posts = (1..5).map { floor ->
            org.json.JSONObject(first.toString()).put("id", 500 + floor).put("post_number", floor)
                .put("username", "user$floor").put("cooked", "<p>第 $floor 楼说的话</p>")
        }
        stream.put("stream", org.json.JSONArray(posts.map { it.getInt("id") })).put("posts", org.json.JSONArray(posts))
        site.serveJson("t/$TOPIC_ID.json", base.put("id", TOPIC_ID).put("posts_count", posts.size).toString())
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        val topic = TopicFragment.forTopic(TOPIC_ID, "Pick")
        harness.present(topic)
        harness.await("the topic to load") { laidOutCells().count { it.messageObject != null } >= posts.size }
        harness.drawApp()
        fun cell(id: Int) = laidOutCells().first { it.messageObject?.messageOwner?.id == id }

        val list = cell(501).parent as PostListView
        val input = (list.parent as android.view.ViewGroup).let { root ->
            (0 until root.childCount).map(root::getChildAt)
                .filterIsInstance<org.telegram.ui.Components.chat.ChatInputViewsContainer>().single()
        }
        assertTrue(input.isShown)
        var down = 0L
        fun touch(id: Int, action: Int, gutter: Boolean = false, text: Boolean = false) {
            val at = cell(id)
            val now = android.os.SystemClock.uptimeMillis()
            if (action == android.view.MotionEvent.ACTION_DOWN) down = now
            var x = if (gutter) 8f else (at.backgroundDrawableLeft + at.backgroundDrawableRight) / 2f
            var y = at.y + at.height / 2f
            if (text) {
                val block = at.messageObject.richLayout.textBlocks.first()
                x = at.textX + block.x + block.layout.getPrimaryHorizontal(2)
                y = at.y + at.textY + block.y + block.layout.getLineBottom(0) / 2f
            }
            val event = android.view.MotionEvent.obtain(down, now, action, x, y, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(503, android.view.MotionEvent.ACTION_DOWN)
        harness.idleClock(800)
        assertTrue("hold selects before release", topic.actionBar.isActionModeShowed)
        assertTrue(!input.isShown && !topic.threadStatusView().isShown)
        touch(503, android.view.MotionEvent.ACTION_UP)
        harness.idleClock(400)
        val mode = topic.actionBar.actionMode
        val count = (0 until mode.childCount).map(mode::getChildAt)
            .filterIsInstance<org.telegram.ui.Components.AnimatedTextView>().single()
        assertEquals("已选 1 条", count.text.toString())
        val actions = (list.parent as android.view.ViewGroup).let { root ->
            (0 until root.childCount).map(root::getChildAt)
                .filterIsInstance<org.telegram.ui.Components.chat.layouts.ChatActivityActionsButtonsLayout>().single()
        }
        val reply = actions.getChildAt(0)
        assertTrue("one post can be replied to", reply.isShown)
        harness.drawApp()
        touch(503, android.view.MotionEvent.ACTION_DOWN, text = true)
        harness.idleClock(800)
        touch(503, android.view.MotionEvent.ACTION_UP, text = true)
        assertTrue("holding checked text starts selection", list.hasTextSelection())
        assertTrue(!topic.onBackPressed(true) && topic.actionBar.isActionModeShowed)
        touch(501, android.view.MotionEvent.ACTION_DOWN)
        touch(501, android.view.MotionEvent.ACTION_UP)
        // MessageBackgroundDrawable advances by at most 20 ms per draw, even after a long idle.
        // The bottom reply button takes 320 ms to slide out.
        repeat(24) { harness.frame(); harness.drawApp() }
        assertTrue((501..505).all { cell(it).isCheckBoxVisible })
        assertEquals("a tap picks the second one", listOf(501, 503),
            (501..505).filter { cell(it).isDrawingSelectionBackground })
        harness.renderApp("topic-posts-picked")
        assertEquals("已选 2 条", count.text.toString())
        assertTrue("two posts have no single reply target", !reply.isShown)
        val copy = mode.getItem(MessageSelection.MENU_ITEM_COPY)
        val share = mode.getItem(MessageSelection.MENU_ITEM_SHARE)
        assertTrue("the label fits at 320dp", count.drawable.currentWidth <= count.width)
        // The glass menu overlaps item margins. Each icon centre must still have its own space.
        assertTrue(count.right < copy.x + copy.width / 2 && copy.right < share.x + share.width / 2)
        assertTrue(share.x + share.width / 2 < mode.width)
        assertTrue(copy.performClick())
        harness.idle()
        val clipboard = harness.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        assertEquals("user1:\n第 1 楼说的话\n\nuser3:\n第 3 楼说的话",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertTrue("the copy ends it", !topic.actionBar.isActionModeShowed)
        assertTrue(input.isShown)

        harness.idleClock(400)
        touch(502, android.view.MotionEvent.ACTION_DOWN)
        touch(502, android.view.MotionEvent.ACTION_UP)
        harness.idleClock(700)
        harness.renderComposite(".amp/in/artifacts/nativedo/topic-tap.png")
        clickMenuItem(latestItemOptionsMenu(harness.activity), "选择")
        harness.idle()
        assertTrue("Back is the selection's first", !topic.onBackPressed(true))
        assertTrue(!topic.actionBar.isActionModeShowed)
        harness.idleClock(500)
        touch(503, android.view.MotionEvent.ACTION_DOWN)
        harness.idleClock(800)
        touch(503, android.view.MotionEvent.ACTION_MOVE)
        touch(501, android.view.MotionEvent.ACTION_MOVE)
        touch(502, android.view.MotionEvent.ACTION_MOVE)
        touch(502, android.view.MotionEvent.ACTION_UP)
        fun drag(from: Int, through: Int, to: Int) {
            touch(from, android.view.MotionEvent.ACTION_DOWN, gutter = true)
            harness.idleClock(800)
            assertTrue("another hold takes over scrolling", list.isMultiselect)
            for (id in listOf(from, through, to)) touch(id, android.view.MotionEvent.ACTION_MOVE)
            touch(to, android.view.MotionEvent.ACTION_UP)
            harness.idleClock(400)
            harness.drawApp()
        }
        drag(505, 501, 504)
        assertEquals("backtracking preserves the first range", listOf(502, 503, 504, 505),
            (501..505).filter { cell(it).isDrawingSelectionBackground })
        drag(505, 503, 504)
        assertEquals("dragging from a checked row subtracts", listOf(502, 503),
            (501..505).filter { cell(it).isDrawingSelectionBackground })
        topic.actionBar.actionBarMenuOnItemClick.onItemClick(MessageSelection.MENU_ITEM_COPY)
        assertEquals("drag back releases only the first post", "user2:\n第 2 楼说的话\n\nuser3:\n第 3 楼说的话",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        harness.idleClock(500)
        touch(504, android.view.MotionEvent.ACTION_DOWN)
        harness.idleClock(800)
        touch(504, android.view.MotionEvent.ACTION_UP)
        assertTrue(reply.isShown && reply.performClick())
        assertTrue(input.isShown && !topic.actionBar.isActionModeShowed)
        assertEquals(4, TopicFragment::class.java.getDeclaredField("replyToPostNumber")
            .apply { isAccessible = true }.get(topic))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun quoteFromSelectionInsertsTheSelectedRangeWithoutReplacingTheDraft() {
        site.serveTopic(TOPIC_ID) { it.put("username", "alice").put("post_number", 7)
            .put("cooked", "<p>before selected after</p>") }
        harness.bootApp()
        harness.await("home") { rowCount() == 2 }
        val topic = TopicFragment.forTopic(TOPIC_ID, "Quote")
        harness.present(topic)
        harness.await("post") { laidOutCells().isNotEmpty() }
        val composer = TopicFragment::class.java.getDeclaredField("composer")
            .apply { isAccessible = true }.get(topic) as ChatActivityEnterView
        composer.setFieldText("draft")
        val cell = laidOutCells().first()
        val helper = cell.delegate.textSelectionHelper
        helper.isRich = true
        helper.select(cell, 7, 15)
        // Robolectric does not open the platform floating toolbar. Dispatch its real Quote action.
        val callback = org.telegram.ui.Cells.TextSelectionHelper::class.java.getDeclaredMethod("createActionCallback")
            .apply { isAccessible = true }.invoke(helper) as android.view.ActionMode.Callback
        val menu = android.widget.PopupMenu(harness.activity, cell).menu
        callback.onCreateActionMode(null, menu)
        callback.onPrepareActionMode(null, menu)
        val titles = (0 until menu.size()).map { menu.getItem(it).title.toString() }
        assertTrue(titles.containsAll(listOf("话题内搜索", "站内搜索", "网页搜索", "分享选文", "翻译选文")))
        val quote = menu.findItem(org.telegram.messenger.R.id.menu_quote)
        assertTrue(quote.isVisible)
        callback.onActionItemClicked(null, quote)
        assertEquals("draft\n\n[quote=\"alice, post:7, topic:707\"]\nselected\n[/quote]\n\n", composer.fieldText.toString())
        harness.layoutApp()
        harness.idleClock(600)
        harness.renderApp("post-quote-reply")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aReadOnlyLongPostCanBeSelectedInTheMiddleWithoutOfferingReply() {
        val base = org.json.JSONObject(harness.fixture("topic-detail.json"))
        base.getJSONObject("details").remove("can_create_post")
        val stream = base.getJSONObject("post_stream")
        val post = stream.getJSONArray("posts").getJSONObject(0)
        post.put("cooked", "<p>" + (1..120).joinToString("<br>") { "Line $it of the post" } + "</p>")
        stream.put("stream", org.json.JSONArray().put(post.getInt("id")))
        site.serveJson("t/$TOPIC_ID.json", base.put("posts_count", 1).put("highest_post_number", 1).toString())
        harness.bootApp()
        harness.await("home") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Long post"))
        harness.await("post") { laidOutCells().isNotEmpty() }
        val list = listView()!!
        val cell = laidOutCells().first()
        list.scrollBy(0, cell.top + cell.height / 2 - list.height / 2)
        harness.drawApp()
        assertTrue(cell.top < 0 && cell.bottom > list.height)
        cell.delegate.didLongPress(cell, 0f, cell.height / 2f)
        harness.idle()
        val menu = latestItemOptionsMenu(harness.activity)
        assertTrue("回复" !in menuItemLabels(menu))
        clickMenuItem(menu, "选择文本")
        harness.idleClock(600)
        val helper = cell.delegate.textSelectionHelper
        assertTrue(helper.selectionStart > 0 && helper.selectionEnd > helper.selectionStart)
        assertTrue(helper.selectionEnd < cell.messageObject.richLayout.joinedText.length)
        harness.renderApp("long-post-selection")
    }

    /**
     * The selection the menu starts is upstream's own: the helper upstream's cells hand their
     * touches to is in selection mode over this post, the whole body is picked, and the overlay it
     * draws sits over the list without taking touches that are not its handles - a scroll that
     * landed on the overlay has to reach the list, or a selected post would freeze the screen.
     */
    @Test
    fun theMenuStartsATextSelectionOverThePostAndTheOverlayLeavesTheListItsScroll() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        val topic = TopicFragment.forTopic(TOPIC_ID, "Select")
        harness.present(topic)
        harness.await("the topic to load") { rowCount() == 1 }

        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idle()
        clickMenuItem(latestItemOptionsMenu(harness.activity), "选择文本")
        harness.idle()

        val selection = cell.delegate.textSelectionHelper
            ?: throw AssertionError("the cell has no selection helper")
        println("select: inSelection=" + selection.isInSelectionMode()
            + " rich=" + selection.isRich
            + " start=" + selection.selectionStart + " end=" + selection.selectionEnd)
        assertTrue("the menu started a selection", selection.isInSelectionMode())
        assertTrue("over the bubble's rich text, or nothing would be drawn", selection.isRich)
        assertEquals("the whole post is picked", 0, selection.selectionStart)
        assertEquals(
            "up to its own text",
            "Hello from a linux.do post.".length,
            selection.selectionEnd,
        )
        assertEquals("over the bubble the menu was opened on", cell, selection.getSelectedCell())

        val list = listView()!!
        val top = list.paddingTop
        val bottom = list.paddingBottom
        list.setPadding(list.paddingLeft, top + 18, list.paddingRight, bottom + 42)
        assertEquals(top + 18, selection.parentTopPadding)
        assertEquals(bottom + 42, selection.parentBottomPadding)
        list.setPadding(list.paddingLeft, top, list.paddingRight, bottom)
        assertEquals(top, selection.parentTopPadding)
        assertEquals(bottom, selection.parentBottomPadding)
        harness.renderApp("topic-selection-insets")

        val overlay = findOverlay(harness.activity.findViewById(android.R.id.content))
        assertTrue("the overlay is where the fragment draws", overlay != null)
        val away = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 4f, 4f, 0)
        assertTrue("a touch away from the handles is not the overlay's",
            !overlay!!.onTouchEvent(away))
        away.recycle()

        // And a tap away from the handles ends the selection, the way ChatActivity's dispatch does,
        // without the tap also reaching what it landed on.
        val topicView = topic.fragmentView
        topicView.dispatchTouchEvent(
            android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 8f, 8f, 0))
        topicView.dispatchTouchEvent(
            android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_UP, 8f, 8f, 0))
        assertTrue("a tap away ends the selection", !selection.isInSelectionMode())
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The selection overlay is an inner view of upstream's generic helper, so it is found by its
     * own name rather than by a type this test cannot spell.
     */
    private fun findOverlay(view: android.view.View?): android.view.View? {
        when (view) {
            null -> return null
            is android.view.ViewGroup -> for (index in 0 until view.childCount) {
                findOverlay(view.getChildAt(index))?.let { return it }
            }
            else -> if (view.javaClass.simpleName == "TextSelectionOverlay") {
                return view
            }
        }
        return null
    }

    private fun rowCount(): Int = contentRowCount(harness)

    private fun laidOutCells(): List<ChatMessageCell> {
        val list = listView() ?: return emptyList()
        return (0 until list.childCount)
            .map { list.getChildAt(it) }
            .filterIsInstance<ChatMessageCell>()
    }

    private fun listView(): RecyclerListView? =
        contentListOf(harness.activity)

    private companion object {
        const val TOPIC_ID = 707L
    }
}
