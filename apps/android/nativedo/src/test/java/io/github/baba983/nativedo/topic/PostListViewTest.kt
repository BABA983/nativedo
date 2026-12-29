package io.github.baba983.nativedo.topic

import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import androidx.recyclerview.widget.RecyclerView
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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.Cells.ChatMessageCell

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    application = ApplicationLoader::class,
    instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowConnectionsManager::class, ShadowNativeByteBuffer::class, ShadowUtilities::class,
        ShadowMediaController::class, ShadowIntro::class, ShadowMrzRecognizer::class,
        ShadowRLottieNative::class, ShadowAnimatedFileNative::class, ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class, ShadowSQLitePreparedStatement::class,
    ],
)
internal class PostListViewTest {
    @get:Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var list: PostListView
    private lateinit var row: ChatMessageCell
    private val replies = mutableListOf<ChatMessageCell>()

    @Before
    fun openTwoFloorsByOneAuthor() {
        site.start()
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        val topic = JSONObject(harness.fixture("topic-detail.json"))
        val stream = topic.getJSONObject("post_stream")
        val posts = stream.getJSONArray("posts")
        val first = posts.getJSONObject(0).put("username", "alice").put("cooked", "<p>第一层</p>")
        posts.put(JSONObject(first.toString()).put("id", 1002).put("post_number", 2).put("cooked", "<p>第二层</p>"))
        stream.put("stream", JSONArray().put(first.getLong("id")).put(1002))
        topic.put("posts_count", 2).put("highest_post_number", 2)
        site.serveJson("t/101.json", topic.toString())
        harness.bootApp()
        harness.await("topic feed") { contentRowCount(harness) == 2 }
        shadowOf(harness.activity.getSystemService(AccessibilityManager::class.java)!!).setEnabled(true)
        harness.present(TopicFragment.forTopic(101L, "独立楼层"))
        harness.await("two bound floors") {
            harness.layoutApp()
            val postsList = contentListOf(harness.activity) as? PostListView ?: return@await false
            list = postsList
            cells().size == 2
        }
        harness.idleClock(400)
        harness.drawApp()
        row = cells().single { it.messageObject.id == 1002 }
        list.setSwipeReplyListener { replies.add(it) }
    }

    @After
    fun closeSite() {
        site.stop()
    }

    private fun cells() = (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<ChatMessageCell>()

    @Test
    fun cancellingAnIncomingFloorRestoresTheSameBubbleWithoutASendTransition() {
        val animator = checkNotNull(list.itemAnimator)
        val holder = list.getChildViewHolder(row)
        val top = row.top
        assertTrue(animator.canReuseUpdatedViewHolder(holder))
        // Drive RecyclerView's appearance contract on the bound tail, before the next frame.
        holder.setIsRecyclable(false)
        assertTrue(animator.animateAppearance(holder, null, RecyclerView.ItemAnimator.ItemHolderInfo().setFrom(holder)))
        assertTrue(row.scaleX < 1f)
        assertFalse(row.transitionParams.messageEntering)
        animator.runPendingAnimations()
        assertEquals(0f, row.translationY, 0f)
        harness.idleClock(140)
        harness.renderAppFrame("post-list-entering", 0)
        animator.endAnimations()
        harness.idleClock(400)
        assertFalse(animator.isRunning)
        assertTrue(holder.isRecyclable)
        assertEquals(1f, row.alpha, 0f)
        assertEquals(1f, row.scaleX, 0f)
        assertEquals(1f, row.scaleY, 0f)
        assertEquals(top.toFloat(), row.y, 0f)
        assertEquals(row, cells().single { it.messageObject.id == 1002 })
    }

    @Test
    fun oneColumnIncludesDateRowsAndDoesNotMergeNeighbouringFloors() {
        val collection = checkNotNull(list.createAccessibilityNodeInfo().collectionInfo)
        assertEquals(list.adapter!!.itemCount, collection.rowCount)
        assertEquals(1, collection.columnCount)
        for (cell in cells()) {
            val item = checkNotNull(cell.createAccessibilityNodeInfo().collectionItemInfo)
            assertEquals(list.getChildAdapterPosition(cell), item.rowIndex)
            assertEquals(0, item.columnIndex)
            assertEquals(1, item.columnSpan)
            assertFalse(item.isHeading)
            assertTrue(checkNotNull(cell.avatarImage).visible)
        }
        harness.renderApp("post-list-independent-floors")
    }

    private var down = 0L

    private fun touch(action: Int, left: Int, up: Int = 0) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) down = now
        val event = MotionEvent.obtain(down, now, action,
            list.width * 0.8f - dp(left.toFloat()), row.y + row.height / 2f - dp(up.toFloat()), 0)
        list.dispatchTouchEvent(event)
        event.recycle()
        harness.frame()
    }

    private fun drag(diagonal: Boolean = false) {
        touch(MotionEvent.ACTION_DOWN, 0)
        touch(MotionEvent.ACTION_MOVE, 48, if (diagonal) 36 else 0)
        touch(MotionEvent.ACTION_MOVE, 120, if (diagonal) 90 else 0)
    }

    @Test
    fun diagonalReverseAndCancelNeverCommitAndANewSwipeRepliesOnlyOnce() {
        drag(diagonal = true)
        assertEquals(0f, row.slidingOffsetX, 0f)
        touch(MotionEvent.ACTION_CANCEL, 120, 90)
        drag()
        assertTrue(row.slidingOffsetX <= -dp(50f))
        touch(MotionEvent.ACTION_MOVE, 24)
        assertEquals(0f, row.slidingOffsetX, 0f)
        touch(MotionEvent.ACTION_UP, 24)
        drag()
        touch(MotionEvent.ACTION_UP, 24) // reversal delivered with the release itself
        drag()
        touch(MotionEvent.ACTION_CANCEL, 120)
        assertTrue(list.layoutManager!!.canScrollVertically())
        assertTrue(replies.isEmpty())
        drag()
        assertFalse(list.layoutManager!!.canScrollVertically())
        harness.drawApp()
        harness.frame(5)
        harness.renderApp("post-list-swipe-reply")
        touch(MotionEvent.ACTION_UP, 120)
        assertEquals(listOf(row), replies)
        assertTrue(list.layoutManager!!.canScrollVertically())
    }

    @Test
    fun revokingReplyOrRecyclingTheRowAbortsTheDragImmediately() {
        drag()
        assertFalse(list.layoutManager!!.canScrollVertically())
        list.setSwipeReplyListener(null)
        assertEquals(0f, row.slidingOffsetX, 0f)
        assertTrue(list.layoutManager!!.canScrollVertically())
        list.setSwipeReplyListener { replies.add(it) }
        touch(MotionEvent.ACTION_UP, 120)
        drag()
        assertFalse(list.layoutManager!!.canScrollVertically())
        list.adapter = null
        assertTrue(list.layoutManager!!.canScrollVertically())
        assertEquals(0f, row.slidingOffsetX, 0f)
        touch(MotionEvent.ACTION_UP, 120)
        assertTrue(replies.isEmpty())
    }

    @Test
    fun releasingAReboundCellCannotReplyToItsNewFloor() {
        drag()
        val other = cells().single { it !== row }.messageObject
        row.setMessageObject(other, null, false, false, false)
        assertEquals(other, row.messageObject)
        touch(MotionEvent.ACTION_MOVE, 124)
        touch(MotionEvent.ACTION_UP, 124)
        assertTrue(replies.isEmpty())
        assertTrue(list.layoutManager!!.canScrollVertically())
        assertEquals(0f, row.slidingOffsetX, 0f)
    }

    @Test
    fun cancelledSwipeSettlesBeforeTheNextShortDrag() {
        drag()
        harness.drawApp()
        harness.idleClock(300)
        harness.drawApp()
        val dragged = row.slidingOffsetX
        touch(MotionEvent.ACTION_CANCEL, 120)
        harness.drawApp()
        assertTrue(row.slidingOffsetX > dragged && row.slidingOffsetX < 0f)
        harness.idleClock(200)
        harness.drawApp()
        assertEquals(0f, row.slidingOffsetX, 0f)
        touch(MotionEvent.ACTION_DOWN, 0)
        touch(MotionEvent.ACTION_MOVE, 48)
        touch(MotionEvent.ACTION_MOVE, 83)
        harness.drawApp()
        harness.idleClock(300)
        harness.renderAppFrame("post-list-short-swipe", 0)
        touch(MotionEvent.ACTION_UP, 83)
        assertTrue(replies.isEmpty())
    }

    @Test
    fun localNegativeIdsNeverSlideAndSelectionReleasesTheScrollLock() {
        drag()
        assertFalse(list.layoutManager!!.canScrollVertically())
        var picks = 0
        list.setPickListener { picks++ }
        assertTrue(list.layoutManager!!.canScrollVertically())
        assertEquals(0f, row.slidingOffsetX, 0f)
        touch(MotionEvent.ACTION_CANCEL, 120)
        touch(MotionEvent.ACTION_DOWN, 0)
        touch(MotionEvent.ACTION_UP, 0)
        assertEquals(1, picks)
        list.setPickListener(null)
        // Keep the same bound row and gesture, changing only the local message identity.
        row.messageObject.messageOwner.id = -1
        drag()
        assertTrue(list.layoutManager!!.canScrollVertically())
        assertEquals(0f, row.slidingOffsetX, 0f)
        touch(MotionEvent.ACTION_UP, 120)
        assertTrue(replies.isEmpty())
    }
}
