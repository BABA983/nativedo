package io.github.baba983.nativedo.topic

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.PermissionRequest
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.hooks.NativeDoHooks
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.telegram.messenger.RichMessageLayout
import org.telegram.messenger.browser.Browser
import org.telegram.ui.ActionBar.ActionBarLayout
import org.telegram.ui.ArticleViewer
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.web.AddressBarList
import java.util.concurrent.FutureTask

internal class PostLinkBrowserTest {
    private val site = FakeDiscourseSite()
    private lateinit var activity: NativeDoActivity

    @Before
    fun start() {
        site.start()
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, NativeDoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as NativeDoActivity
        await("signed-in home") { "latest.json" in site.requestPaths && NativeDoHooks.getSafeLastFragment(it) != null }
    }

    @After
    fun stop() {
        if (::activity.isInitialized) onMain { it.finish() }
        NativeDo.setContainerFactory { AppContainer(it) }
        site.stop()
    }

    // An animated title keeps scheduling redraws. Read the current frame without waiting for idle.
    private fun onMain(block: (NativeDoActivity) -> Unit) {
        val task = FutureTask({ block(activity) }, Unit)
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task)
        task.get()
    }

    private fun await(description: String, ready: (NativeDoActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        var done = false
        while (!done && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100)
            onMain { done = ready(it) }
        }
        assertTrue(description, done)
    }

    @Test
    fun addressBarCanReopenAndAcceptInputWithoutTelegramBookmarks() {
        onMain { host ->
            val root = host.findViewById<ViewGroup>(android.R.id.content)
            val bar = AddressBarList(host)
            repeat(2) {
                bar.setOpened(true)
                root.addView(bar)
                try {
                    assertTrue(bar.opened)
                    bar.setInput("reader.invalid")
                    bar.setInput(null)
                    bar.setOpened(false)
                    assertFalse(bar.opened)
                } finally {
                    root.removeView(bar)
                }
            }
        }
    }

    @Test
    fun browserRejectsForeignOriginsInsecurePagesAndStalePermissionPrompts() {
        val url = site.url("page")
        site.serveResponse("page") { MockResponse().setHeader("Content-Type", "text/html").setBody("<p>Fixture</p>") }
        onMain { assertTrue(Browser.openInTelegramBrowser(it, url, null)) }
        fun page(host: NativeDoActivity) = ((NativeDoHooks.getSafeLastFragment(host)?.parentLayout as? ActionBarLayout)
            ?.getSheetFragment(false)?.lastSheet as? ArticleViewer.Sheet)?.articleViewer?.lastWebView
        await("attached browser") { page(it)?.url == url && page(it)?.isAttachedToWindow == true }
        var denials = 0
        fun mic(origin: String) = object : PermissionRequest() {
            override fun getOrigin() = Uri.parse(origin)
            override fun getResources() = arrayOf(RESOURCE_AUDIO_CAPTURE)
            override fun grant(resources: Array<String>) = fail("unexpected grant")
            override fun deny() { denials++ }
        }
        val secure = "https://reader.invalid/"
        onMain { host ->
            val web = checkNotNull(page(host))
            assertTrue(host.blockWebPermission(web, mic(url)))
            // Set a secure document origin without contacting any external site.
            web.loadDataWithBaseURL(secure, "<p>Local</p>", "text/html", "UTF-8", null)
        }
        await("local HTTPS document") { page(it)?.url == secure }
        onMain { host ->
            val web = checkNotNull(page(host))
            assertTrue(host.blockWebPermission(web, mic("https://other.invalid/")))
            assertTrue(host.blockWebPermission(web, mic("https://reader.invalid:444/")))
            assertEquals(3, denials)
            val prompt = mic(secure)
            assertFalse(host.blockWebPermission(web, prompt))
            host.invalidateWebRequests(web)
            val answers = mutableListOf<Boolean>()
            host.requestWebPermissions(web, arrayOf(android.Manifest.permission.RECORD_AUDIO)) { answers.add(it) }
            assertEquals(listOf(false), answers)
        }
    }

    @Test
    fun wideTableIsReachableInsideTheBubbleAndTheAuthorTagKeepsItsGradient() {
        site.serveSinglePost(101) { post ->
            post.put("user_title", "种子用户").put("cooked", """
                <div class="md-table"><table>
                <tr><th>Post</th><th>Author</th><th>Replies</th><th>Views</th><th>Last activity</th></tr>
                <tr><td>1</td><td>alice</td><td>12</td><td>345</td><td>2026-03-31</td></tr>
                </table></div><p>After the table.</p>
            """.trimIndent())
        }
        lateinit var topic: TopicFragment
        onMain {
            topic = TopicFragment.forTopic(101L, "Wide table")
            NativeDoHooks.getSafeLastFragment(it)!!.presentFragment(topic, false, true)
        }
        fun findCell(view: View?): ChatMessageCell? {
            if (view is ChatMessageCell && view.messageObject?.richLayout != null && view.width > 0) return view
            if (view !is ViewGroup) return null
            return (0 until view.childCount).firstNotNullOfOrNull { findCell(view.getChildAt(it)) }
        }
        await("measured post") { findCell(topic.fragmentView) != null }
        val phase = DiscourseUserTitles.phase
        await("title animates without a tap") { DiscourseUserTitles.phase != phase }
        onMain {
            val cell = checkNotNull(findCell(topic.fragmentView))
            assertTrue(cell.backgroundDrawableLeft >= 0 && cell.backgroundDrawableRight <= cell.width)
            val table = cell.messageObject.richLayout.blocks.filterIsInstance<RichMessageLayout.RichTableBlock>().single()
            val last = (0 until table.tableLayout.childCount).map { table.tableLayout.getChildAt(it) }
                .maxBy { it.x + it.measuredWidth }
            val overflow = last.x + last.measuredWidth - table.maxWidth
            if (overflow > 0) {
                val text = last.textLayout as RichMessageLayout.Text
                val before = text.x
                val now = SystemClock.uptimeMillis()
                val start = table.maxWidth * 0.8f
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL)) {
                    val x = if (action == MotionEvent.ACTION_DOWN) start else start - overflow - 100f
                    val event = MotionEvent.obtain(now, now + 100, action, x, table.height / 2f, 0)
                    val handled = table.onTouchEvent(event)
                    event.recycle()
                    assertTrue("table handles action $action", handled)
                }
                assertTrue("drag exposes the last column", before - text.x >= overflow)
            }
            val rank = cell.messageObject.messageOwner.from_rank
            assertEquals("种子用户", rank)
            fun tagPaint(title: String): TextPaint {
                val tag = NativeDoHooks.decorateNameTag(SpannableStringBuilder(title))
                val paint = TextPaint()
                tag.getSpans(0, tag.length, CharacterStyle::class.java).forEach { it.updateDrawState(paint) }
                return paint
            }
            assertNotNull(tagPaint(rank).shader)
            assertNull(tagPaint("普通用户").shader)
            topic.finishFragment(false)
        }
    }
}
