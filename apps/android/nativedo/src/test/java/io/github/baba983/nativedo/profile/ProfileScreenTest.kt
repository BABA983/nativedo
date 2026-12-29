package io.github.baba983.nativedo.profile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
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
import io.github.baba983.nativedo.topic.DiscourseAvatars
import io.github.baba983.nativedo.topic.TopicFragment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.tgnet.TLRPC
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.TextDetailCell
import org.telegram.ui.Components.RecyclerListView
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okio.Buffer

/**
 * A post's author, tapped.
 *
 * <p>The failure this pins: a tap on the avatar or the name above a bubble goes to upstream's own
 * delegate method, and a client that leaves it unanswered opens nothing - the reader cannot reach
 * the person who wrote the post. The screen behind it has to be the site's own profile
 * (`/u/{username}.json`), shown in upstream's cells, and it must not touch Telegram: upstream's
 * `ProfileActivity` would load the full user through tgnet and write it into Telegram's database.
 * </p>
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
internal class ProfileScreenTest {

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
    fun tappingTheAuthorsAvatarOpensTheirSiteProfile() {
        val avatarPath = "user_avatar/linux.do/baba/96/1.png"
        site.serveJson("u/baba.json", staticProfile().toString())
        site.serveImage(avatarPath, magentaPng(96, 96))
        site.serveCooked(TOPIC_ID, "<p>你好。</p>")

        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "A post"))
        harness.await("the topic to load") { rowCount() == 1 }

        val cell = laidOutCells().first { it.messageObject != null }
        val author = authorOf(cell.messageObject!!)

        // The tap upstream's own cell hands over for both the avatar and the name.
        cell.delegate.didPressUserAvatar(cell, author, 0f, 0f, false)
        harness.idle()

        harness.await("the site for the profile") { site.requestPaths.contains("u/baba.json") }
        harness.await("the profile screen to show the site's fields") {
            harness.layoutApp()
            detailValue("信任等级") == "3"
        }
        assertEquals("the handle the site sent", "baba", author.username)
        assertEquals("the joined date", "2024-05-26", scrollToDetail("加入时间"))
        assertEquals("the title the site sent", "活跃用户", detailValue("头衔"))
        // A list binds the rows that are on screen: the fields below the fold need a scroll, which
        // is what the reader does to reach them. The stats section sits under the info rows now
        // that the head is the collapsing header and the tab area closes the list.
        assertEquals("the score the site sent", "2731", scrollToDetail("得分"))
        assertEquals("the followers the site sent", "340", scrollToDetail("关注者"))
        assertEquals("seconds read as hours", "79 小时", scrollToDetail("阅读时长"))
        assertEquals("the views the site sent", "97", scrollToDetail("浏览"))
        assertEquals("the accepted answers the site sent", "18", scrollToDetail("被采纳回复"))

        harness.await("the avatar to be fetched") {
            site.recordedRequests.any { it.contains(avatarPath) }
        }
        harness.await("the avatar to land where the row reads it") {
            val avatarUser = DiscourseAvatars.user(
                "baba", "Baba", "/user_avatar/linux.do/baba/{size}/1.png", site.baseUrl,
            )
            DiscourseAvatars.isCached(avatarUser)
        }

        // The head of the screen is what the reader sees first: back to it, and the picture the
        // site served has to be in the pixels.
        listView()?.scrollToPosition(0)
        harness.layoutApp()
        var magenta = 0
        harness.await("the header to draw the site's picture", iterations = 200) {
            magenta = magentaPixels(harness.renderApp("profile-screen"))
            magenta > 0
        }
        println("profile: magenta pixels in the render = $magenta")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aProfileAvatarArrivingWhileItsHeaderIsOffscreenAppearsOnReturn() {
        // A missing file must not leave an upstream datacenter load pending under the same key
        // when the HTTP download arrives while the header is recycled below the fold.
        val path = "uploads/late-profile-${System.nanoTime()}.png"
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val profile = staticProfile()
        profile.getJSONObject("user").put("avatar_template", "/$path")
        site.serveJson("u/baba.json", profile.toString())
        val bytes = magentaPng(96, 96)
        site.serveResponse(path) {
            entered.countDown()
            check(release.await(30, TimeUnit.SECONDS)) { "the test did not release the avatar" }
            MockResponse().setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(bytes))
        }
        try {
            harness.bootApp()
            harness.await("the topic list to load") { rowCount() == 2 }
            harness.present(ProfileFragment.forUser("baba", "Baba"))
            harness.await("the profile header before its photo arrives") {
                harness.drawApp()
                entered.count == 0L && detailValue("信任等级") == "3"
            }
            harness.idleUpstreamQueues()
            harness.idle()
            assertEquals("no photo was delivered yet", 0,
                magentaPixels(harness.renderApp("profile-avatar-pending")))
            assertEquals("the header is offscreen", "18", scrollToDetail("被采纳回复"))
            release.countDown()
            val author = DiscourseAvatars.user("baba", "Baba", "/$path", site.baseUrl)
            harness.await("the delayed avatar to land on disk") { DiscourseAvatars.isCached(author) }
            listView()?.scrollToPosition(0)
            harness.layoutApp()
            harness.await("the already bound header to draw the delayed photo", iterations = 200) {
                magentaPixels(harness.renderApp("profile-avatar-delayed")) > 0
            }
            // ImageReceiver advances its crossfade on draw, not just when the clock advances.
            repeat(15) {
                harness.idleClock(20)
                harness.drawApp()
            }
            harness.renderApp("profile-avatar-delayed-settled")
            harness.assertNoTelegramSideEffects()
        } finally {
            release.countDown()
        }
    }

    /**
     * The header and the list at the same time.
     *
     * <p>The failure this pins: the collapsing header is drawn over the list and hides the fields
     * the site sent, or the list stops binding its rows once the header's position starts moving.</p>
     */
    @Test
    fun theCollapsingHeaderKeepsTheProfileReadable() {
        site.serveJson("u/baba.json", staticProfile().toString())
        site.serveImage("user_avatar/linux.do/baba/96/1.png", magentaPng(96, 96))

        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("the profile to load") { detailValue("信任等级") == "3" }

        // Part of the way up: the header sits between its rest position and its collapsed one. It
        // takes two events, because the first upward one only disarms the pull-down and returns the
        // list to rest (the profile header's own clamp, upstream's).
        val list = listView()!!
        list.scrollBy(0, 1)
        list.scrollBy(0, AndroidUtilities.dp(100f))
        harness.layoutApp()
        harness.idle()
        assertEquals(
            "the fields stay readable while the header collapses",
            "3",
            detailValue("信任等级"),
        )
        harness.renderApp("profile-screen-mid")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun tappingTheAvatarExpandsThenOpensAndLandscapeUsesTheSmallSource() {
        val path = "uploads/tappable-${System.nanoTime()}"
        val releaseLarge = CountDownLatch(1)
        val json = staticProfile()
        json.getJSONObject("user").put("avatar_template", "/$path/{size}.png")
        site.serveJson("u/baba.json", json.toString())
        site.serveImage("$path/96.png", magentaPng(96, 96))
        val photo = magentaPng(320, 320)
        site.serveResponse("$path/720.png") {
            check(releaseLarge.await(30, TimeUnit.SECONDS))
            MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(photo))
        }
        harness.bootApp()
        harness.await("home") { rowCount() == 2 }
        val profile = ProfileFragment.forUser("baba", "Baba")
        harness.present(profile)
        val root = profile.fragmentView
        val small = ProfileFragment::class.java.getDeclaredField("avatarImage").apply { isAccessible = true }
            .get(profile) as org.telegram.ui.ProfileActivity.AvatarImageView
        val large = small.foregroundImageReceiver
        harness.await("small avatar") { harness.drawApp(); small.imageReceiver.bitmap != null }
        fun tap(view: View, hold: Boolean = false) {
            val r = android.graphics.Rect()
            assertTrue("source bounds: $view", view.getGlobalVisibleRect(r))
            val origin = IntArray(2).also { root.getLocationOnScreen(it) }
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                if (hold && action == MotionEvent.ACTION_UP) harness.idleClock(900)
                MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), action, r.exactCenterX() - origin[0], r.exactCenterY() - origin[1], 0).also {
                    root.dispatchTouchEvent(it); it.recycle()
                }
            }
            harness.idleClock(700)
        }
        repeat(20) { harness.idleClock(20); harness.drawApp() }
        val round = magentaPixels(harness.renderApp("avatar-round"))
        assertTrue(round > 0)
        val viewer = org.telegram.ui.PhotoViewer.getInstance()
        fun checkViewer(source: org.telegram.messenger.ImageReceiver) {
            assertTrue("viewer opened from $source", viewer.isVisible)
            val provider = viewer.javaClass.getDeclaredField("placeProvider").apply { isAccessible = true }
                .get(viewer) as org.telegram.ui.PhotoViewer.PhotoViewerProvider
            assertEquals("Baba", provider.getTitleFor(0))
            assertEquals("@baba", provider.getSubtitleFor(0))
            val place = viewer.javaClass.getDeclaredField("currentPlaceObject").apply { isAccessible = true }
                .get(viewer) as org.telegram.ui.PhotoViewer.PlaceProviderObject
            assertEquals(source, place.imageReceiver)
            assertEquals((small.parent as View).scaleX, place.scale, .001f)
            viewer.closePhoto(true, false)
            harness.idleClock(450)
            assertTrue(!viewer.isVisible && source.visible)
        }
        tap(small, hold = true)
        harness.renderComposite(".amp/in/artifacts/nativedo/avatar-held.png")
        checkViewer(small.imageReceiver)
        assertTrue(small.isShown && small.foregroundAlpha == 0f)
        tap(small)
        repeat(20) { harness.idleClock(20); harness.drawApp() }
        assertTrue("the preview fills the header while the full photo loads",
            magentaPixels(harness.renderApp("avatar-square-pending")) > round * 4)
        releaseLarge.countDown()
        harness.await("the late full photo replaces the preview without another tap") {
            harness.drawApp()
            small.foregroundAlpha == 1f && (large.bitmap?.width ?: 0) > 96
        }
        assertTrue("the expanded photo is drawn: $large", magentaPixels(harness.renderApp("avatar-square")) > round * 4)
        assertTrue("the same avatar opens the square", small.isShown && small.foregroundAlpha == 1f)
        val bounds = android.graphics.Rect().also { small.getGlobalVisibleRect(it) }
        assertEquals("the photo spans the header", root.width.toFloat(), bounds.width().toFloat(), 1f)
        tap(small)
        checkViewer(large)
        fun resize(w: Int, h: Int) {
            repeat(2) {
                root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, w, h)
            }
        }
        resize(harness.height, harness.width)
        assertTrue("the square cannot hide landscape rows", small.isShown && small.foregroundAlpha == 0f)
        assertTrue(small.performClick())
        harness.idleClock(500)
        checkViewer(small.imageReceiver)
        resize(harness.width, harness.height)
        assertTrue(small.isShown && small.foregroundAlpha == 0f)
        val list = listView()!!
        val manager = list.layoutManager!!
        fun top() = manager.getDecoratedTop(manager.findViewByPosition(0)!!)
        val rest = top()
        val now = android.os.SystemClock.uptimeMillis()
        fun pull(step: Int, action: Int) {
            MotionEvent.obtain(now, now + step * 30L, action, list.width / 2f, list.height * (.35f + .04f * step), 0).also {
                list.dispatchTouchEvent(it); it.recycle()
            }
            harness.frame()
        }
        pull(0, MotionEvent.ACTION_DOWN)
        for (step in 1..9) pull(step, MotionEvent.ACTION_MOVE)
        assertTrue("the gesture actually stretches the header", top() > rest)
        pull(10, MotionEvent.ACTION_CANCEL)
        harness.idleClock(800)
        harness.renderApp("avatar-cancel")
        assertEquals(rest, top())
        assertTrue(small.isShown && small.foregroundAlpha == 0f && !viewer.isVisible)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * What the screen shows for [label], read out of upstream's own detail cell: the site's answer
     * is the line upstream draws large, the field's name is the line under it.
     */
    private fun detailValue(label: String): String? {
        val list = listView() ?: return null
        for (index in 0 until list.childCount) {
            val cell = list.getChildAt(index)
            if (cell is TextDetailCell && cell.valueTextView.text.toString() == label) {
                return cell.textView.text.toString()
            }
        }
        return null
    }

    /**
     * The value of [label] after scrolling the list to where the row is bound. The fields below
     * the fold are not bound until the list reaches them, which is what a reader does to read them.
     */
    private fun scrollToDetail(label: String): String? {
        val list = listView() ?: return null
        var position = 0
        while (position < list.adapter!!.itemCount) {
            list.scrollToPosition(position)
            harness.layoutApp()
            detailValue(label)?.let { return it }
            position += 1
        }
        return detailValue(label)
    }

    /** The author upstream's own tap hands over: the sender of the floor's message. */
    private fun authorOf(message: MessageObject): TLRPC.User {
        val peer = message.messageOwner.from_id
        val id = (peer as? TLRPC.TL_peerUser)?.user_id
            ?: throw AssertionError(
                "the floor's sender is not a user: " + (peer?.javaClass?.simpleName ?: "null"),
            )
        return MessagesController.getInstance(0).getUser(id)
            ?: throw AssertionError("the sender $id is not among the message's users")
    }

    private fun magentaPixels(file: File): Int {
        val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
            ?: throw AssertionError("the render did not decode: $file")
        var magenta = 0
        for (x in 0 until bitmap.width step 4) {
            for (y in 0 until bitmap.height step 4) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.red(pixel) > 200 && Color.green(pixel) < 60 && Color.blue(pixel) > 200) {
                    magenta++
                }
            }
        }
        return magenta
    }

    /** These pixel checks serve PNGs; animated-avatar coverage lives in GifMediaTest. */
    private fun staticProfile() = org.json.JSONObject(harness.fixture("user-profile.json")).apply {
        getJSONObject("user").remove("animated_avatar")
    }

    private fun magentaPng(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(255, 0, 255))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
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
        const val TOPIC_ID = 4002L
    }
}
