package io.github.baba983.nativedo.profile

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.topic.TopicFragment
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.telegram.ui.ActionBar.ActionBarLayout
import org.telegram.ui.Components.ChatAvatarContainer
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.PhotoViewer
import org.telegram.ui.ProfileActivity.AvatarImageView
import java.util.concurrent.FutureTask

class ProfileTransitionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val site = FakeDiscourseSite()
    private lateinit var activity: NativeDoActivity
    private lateinit var layout: ActionBarLayout

    private fun View.tree(): Sequence<View> = sequence {
        yield(this@tree)
        if (this@tree is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).tree())
        }
    }

    private fun <T> main(block: () -> T): T {
        val task = FutureTask(block)
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(what: String, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15_000
        while (!main(ready)) {
            check(SystemClock.uptimeMillis() < end) { "Timed out waiting for $what" }
            SystemClock.sleep(16)
        }
    }

    @Before fun launch() {
        site.start()
        site.serveCooked(4242, "<p>Profile source</p>")
        site.serveJson("u/baba.json", """{"user":{"id":7,"username":"baba","name":"Baba",
            "avatar_template":"/user_avatar/linux.do/baba/{size}/1.png"}}""")
        site.serveFixture("u/baba/summary.json", "user-summary.json")
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, NativeDoActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as NativeDoActivity
        layout = main { activity.window.decorView.tree().filterIsInstance<ActionBarLayout>().first() }
        await("home") { "latest.json" in site.requestPaths && !layout.isTransitionAnimationInProgress }
    }

    @After fun close() {
        if (::activity.isInitialized) main { activity.finish() }
        instrumentation.waitForIdleSync()
        NativeDo.setContainerFactory { AppContainer(it, NativeDo.SITE_URL, null, null) }
        site.stop()
    }

    @Test fun cancellingTheOpeningFlightRestoresTheTopicHeader() {
        val topic = main { TopicFragment.forTopic(4242, "Profile source").also(activity::present) }
        fun capsule() = topic.actionBar.tree().filterIsInstance<ChatAvatarContainer>().single()
        await("topic author") {
            !layout.isTransitionAnimationInProgress && capsule().avatarImageView.imageReceiver.bitmap != null
        }
        // The capsule stays VISIBLE even when the bar skips drawing it. Observe a real draw pass.
        fun drawsCapsule(): Boolean {
            val bar = topic.actionBar
            val header = capsule()
            var drawn = false
            val marker = object : ColorDrawable() {
                override fun draw(canvas: Canvas) { drawn = true }
            }
            val original = header.background
            header.background = marker
            try {
                bar.draw(Canvas(Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888)))
                return drawn
            } finally {
                header.background = original
            }
        }
        await("drawn topic header") { drawsCapsule() }
        main { capsule().performClick() }
        await("running capsule transition") {
            val profile = layout.lastFragment as? ProfileFragment ?: return@await false
            val alpha = profile.simpleActionBar?.alpha ?: return@await false
            if (!layout.isTransitionAnimationInProgress || alpha <= 0f || alpha >= 1f) return@await false
            assertFalse(drawsCapsule())
            // ActionBarLayout cancels the live animator before launching. Null launches nothing.
            layout.startActivityForResult(null, 0)
            assertFalse(layout.isTransitionAnimationInProgress)
            assertTrue(drawsCapsule())
            val views = profile.fragmentView.tree()
            val avatar = views.filterIsInstance<AvatarImageView>().single()
            assertTrue(AvatarImageView.CROSSFADE_PROGRESS.get(avatar) == 0f)
            assertTrue(views.filterIsInstance<ProfileActionsView>().single().alpha == 1f)
            true
        }
        main { layout.lastFragment.finishFragment() }
        await("restored topic capsule") {
            layout.lastFragment === topic && !layout.isTransitionAnimationInProgress &&
                capsule().isShown && drawsCapsule()
        }
    }

    @Test fun mediaSwipesStayInsideTheProfileUntilTheFirstTab() {
        val profile = main { ProfileFragment.forUser("baba", "Baba").also(activity::present) }
        fun views() = profile.fragmentView.tree()
        await("pinned media") {
            if (layout.isTransitionAnimationInProgress || "u/baba/summary.json" !in site.requestPaths) return@await false
            val list = views().filterIsInstance<RecyclerListView>().first()
            list.scrollBy(0, list.height)
            views().filterIsInstance<ProfileSharedMediaView>().any { it.isPinnedToTop }
        }
        val media = main { views().filterIsInstance<ProfileSharedMediaView>().single() }
        fun checkGesture(y: Float, allowBack: Boolean) {
            val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, media.width / 2f, y, 0)
            try {
                assertTrue(profile.isSwipeBackEnabled(down) == allowBack)
                assertTrue(profile.canParentTabsSlide(down, false) == allowBack)
            } finally {
                down.recycle()
            }
        }
        main {
            checkGesture(profile.fragmentView.height * .7f, true)
            assertTrue(media.tabStrip.tabsContainer.getChildAt(1).performClick())
            assertTrue(media.tabStrip.currentTabId == media.pager.currentPosition)
        }
        await("second media tab") {
            media.currentTab == 1 && media.pager.currentPosition == 1 && media.tabStrip.currentTabId == 1
        }
        main {
            checkGesture(1f, true)
            checkGesture(profile.fragmentView.height * .7f, false)
            assertTrue(media.pager.scrollToPosition(0))
            if (media.pager.isManualScrolling) assertFalse(profile.canBeginSlide())
        }
        await("first media tab") { media.pager.isCurrentTabFirst && profile.canBeginSlide() }
    }

    @Test fun cancelledPullReturnsToTheRoundPhoto() {
        val profile = main { ProfileFragment.forUser("baba", "Baba").also(activity::present) }
        fun views() = profile.fragmentView.tree()
        await("round avatar") {
            !layout.isTransitionAnimationInProgress && views().filterIsInstance<AvatarImageView>().single().imageReceiver.hasNotThumb()
        }
        val avatar = main { views().filterIsInstance<AvatarImageView>().single() }
        val list = main { views().filterIsInstance<RecyclerListView>().first() }
        fun rect() = Rect().also { assertTrue(avatar.getGlobalVisibleRect(it)) }
        val round = main { rect() }
        val start = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float) = main {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, list.width / 2f, list.height * y, 0)
            try { list.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, .46f)
        for (i in 1..10) {
            SystemClock.sleep(16)
            touch(MotionEvent.ACTION_MOVE, .46f + i * .045f)
        }
        await("expanding photo") { avatar.foregroundAlpha > 0f }
        touch(MotionEvent.ACTION_CANCEL, .91f)
        await("round photo after cancel") { avatar.foregroundAlpha == 0f && rect() == round }
        assertFalse(main { PhotoViewer.getInstance().isVisible })
    }

    @Test fun firstTapExpandsTheRoundPhotoAndOnlyTheSecondOpensTheViewer() {
        val profile = main { ProfileFragment.forUser("baba", "Baba").also(activity::present) }
        fun image() = profile.fragmentView.tree().filterIsInstance<AvatarImageView>().single()
        await("round avatar") {
            !layout.isTransitionAnimationInProgress && image().imageReceiver.hasNotThumb()
        }
        val avatar = main { image() }
        fun width() = Rect().also { assertTrue(avatar.getGlobalVisibleRect(it)) }.width()
        val round = main {
            assertTrue(avatar.foregroundAlpha == 0f)
            width().also { avatar.performClick() }
        }
        await("expanded photo") { avatar.foregroundAlpha > .99f && width() > round * 2 }
        main {
            assertFalse(PhotoViewer.getInstance().isVisible)
            avatar.performClick()
        }
        await("photo viewer") { PhotoViewer.getInstance().isVisible }
        // PhotoViewer ignores close while its opening animation is running. Its own
        // checkAnimation releases that guard after 500 ms even on a delayed frame.
        SystemClock.sleep(550)
        main { PhotoViewer.getInstance().closePhoto(false, false) }
        await("return to expanded photo") { !PhotoViewer.getInstance().isVisible && avatar.isShown }
    }
}
