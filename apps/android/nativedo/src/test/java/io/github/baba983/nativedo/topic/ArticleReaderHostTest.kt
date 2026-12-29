package io.github.baba983.nativedo.topic

import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.text.Spanned
import android.text.style.URLSpan
import android.view.ActionMode
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.feature.topic.data.TopicReadReporter
import io.github.baba983.nativedo.harness.*
import io.github.baba983.nativedo.harness.shadows.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.messenger.RichMessageLayout
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.TextSelectionHelper
import org.telegram.ui.Components.AnimatedTextView
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.SeekBarView
import org.telegram.ui.Components.TextPaintImageReceiverSpan
import org.telegram.ui.web.WebActionBar

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    application = ApplicationLoader::class, instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowConnectionsManager::class, ShadowNativeByteBuffer::class, ShadowUtilities::class,
        ShadowMediaController::class, ShadowIntro::class, ShadowMrzRecognizer::class,
        ShadowRLottieNative::class, ShadowAnimatedFileNative::class, ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class, ShadowSQLitePreparedStatement::class,
    ],
)
internal class ArticleReaderHostTest {
    @get:Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before fun start() {
        site.start()
        site.serveFixture("categories.json", "categories.json")
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        harness.bootApp()
        harness.await("home") { contentRowCount(harness) == 2 }
    }

    @After fun stop() {
        harness.visibleFragment()?.onFragmentDestroy()
        site.stop()
    }

    private fun tree(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) repeat(view.childCount) { addAll(tree(view.getChildAt(it))) }
    }

    private fun views() = tree(harness.topFragment()!!.fragmentView)
    private fun tap(label: String) {
        val view = views().first { it.contentDescription == label && it.isShown }
        assertTrue(view.performClick())
        harness.idleClock(600)
        harness.layoutApp()
    }

    private fun topic(html: String): TopicFragment {
        site.serveSinglePost(445566L) { it.put("cooked", html) }
        val owner = TopicFragment.forTopic(445566L, "Reading")
        harness.present(owner)
        harness.await("topic") { harness.visibleFragment() === owner && contentRowCount(harness) == 1 }
        harness.layoutApp()
        return owner
    }

    private fun openReader(owner: TopicFragment) {
        owner.actionBar.createMenu().getItem(1).performClick()
        harness.idle()
        clickMenuItem(latestItemOptionsMenu(harness.activity), "阅读模式")
        harness.idleClock(650)
        harness.layoutApp()
        assertTrue(harness.visibleFragment() is ArticleReader)
        // Pausing the topic flushes its dwell time. Take local-only request baselines after that write.
        val reporter = ReflectionHelpers.getField<TopicReadReporter>(owner, "reporter")
        harness.await("topic dwell report") { reporter.hasSettled() }
    }

    private fun page() = views().filterIsInstance<NestedScrollView>().single { it.isShown }

    private fun header() = views().filterIsInstance<WebActionBar>().single { it.isShown }

    private fun layout() = ReflectionHelpers.getField<RichMessageLayout>(page().getChildAt(0), "rich")

    private fun selection() = ReflectionHelpers.getField<TextSelectionHelper.ArticleTextSelectionHelper>(page().getChildAt(0), "selection")

    private fun selectionMenu(): Map<String, () -> Boolean> {
        val callback = TextSelectionHelper::class.java.getDeclaredMethod("createActionCallback")
            .apply { isAccessible = true }.invoke(selection()) as ActionMode.Callback
        val menu = PopupMenu(harness.activity, page()).menu
        callback.onCreateActionMode(null, menu)
        callback.onPrepareActionMode(null, menu)
        return (0 until menu.size()).map { menu.getItem(it) }.filter { it.isVisible }.associate { item ->
            item.title.toString() to { callback.onActionItemClicked(null, item) }
        }
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val scroll = page()
        val layer = views().filterIsInstance<TextSelectionHelper.ArticleSelectableView>().single().let { (it as View).parent as View }
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, layer.left + x * layer.scaleX,
            layer.top + y * layer.scaleY - scroll.scrollY, 0)
        assertTrue(scroll.dispatchTouchEvent(event))
        event.recycle()
    }

    private fun touchText(action: Int, word: String, offset: Int) {
        val part = layout().textBlocks.single { word in it.layout.text }
        val at = part.layout.text.indexOf(word) + offset
        val line = part.layout.getLineForOffset(at)
        touch(action, part.x + part.layout.getPrimaryHorizontal(at),
            part.y + (part.layout.getLineTop(line) + part.layout.getLineBottom(line)) / 2f)
    }

    @Test fun readerLinksEachChartOnceWithoutLightboxFileDetails() {
        openReader(topic("""
            <p>年度统计</p>
            <div class="lightbox-wrapper"><a class="lightbox" href="/uploads/chart.png">
            <img src="/small.png" alt="image"><div class="meta"><span class="filename">image</span>2770×1400 232 KB</div></a></div>
            <div class="lightbox-wrapper"><a class="lightbox" href="/uploads/chart2.png">
            <img src="/small2.png" alt="八月访问量"></a><div class="meta">八月访问量 232 KB</div></div>
            <p>${"本月统计按日汇总，图中包含每日访问量和新增用户数。".repeat(24)}</p>
        """.trimIndent()))
        harness.renderApp("reader-charts")
        val text = layout().joinedText.toString()
        assertFalse(listOf("image", "2770", "232 KB").any { it in text })
        assertEquals(1, Regex("八月访问量").findAll(text).count())
        val links = layout().textBlocks.mapNotNull { it.layout.text as? Spanned }.flatMap {
            it.getSpans(0, it.length, URLSpan::class.java).map { link -> link.url }
        }
        assertEquals(listOf(site.url("uploads/chart.png"), site.url("uploads/chart2.png")), links)
    }

    @Test fun readerLocalizesDatesAndKeepsOnlySafeCodeLanguagesAfterCleaning() {
        openReader(topic("<p><span class='discourse-local-date' data-date='2030-03-04' data-format='YYYY/MM/DD'>fallback</span></p>" +
            "<pre lang='kotlin'><code class='lang-java'>val x = 1\n  next()</code></pre>" +
            "<pre lng='python'>print(2)</pre><pre language='c++' lang='java'>int x;</pre>" +
            "<pre lang='bad hint'>literal</pre><pre><code class='lang-auto'>plain</code></pre>" +
            "<p>${"Additional text for reading. ".repeat(25)}</p>"))
        fun checkPage() {
            assertTrue("2030/03/04" in layout().joinedText)
            assertFalse("fallback" in layout().joinedText)
            val blocks = layout().blocks.filterIsInstance<RichMessageLayout.RichPreformattedBlock>()
            assertEquals(listOf("kotlin", "python", "c++", "", ""), blocks.map { it.language.orEmpty() })
            assertEquals("val x = 1\n  next()", blocks.first().plain.toString())
        }
        checkPage()
        tap("放大字号")
        checkPage()
    }

    @Config(shadows = [NoSystemClipboardNotice::class])
    @Test fun readerLinkHoldOffersCopyAndNativeOpenWithoutSelectingOrTappingOnRelease() {
        val target = site.url("t/778899?test=a+b%20c")
        val owner = topic("<p><a href='/t/111111'>Other</a> and <a href='$target'>Related</a></p>" +
            "<p>${"Additional text for reading. ".repeat(25)}</p>")
        openReader(owner)
        tap("放大字号")
        val reader = harness.topFragment() as ArticleReader
        val delay = ViewConfiguration.getLongPressTimeout().toLong() + 500
        touchText(MotionEvent.ACTION_DOWN, "Related", 3)
        touchText(MotionEvent.ACTION_CANCEL, "Related", 3)
        harness.idleClock(delay)
        assertNull(reader.visibleDialog)
        fun hold(): BottomSheet {
            touchText(MotionEvent.ACTION_DOWN, "Related", 3)
            harness.idleClock(delay)
            touchText(MotionEvent.ACTION_UP, "Related", 3)
            assertSame(reader, harness.topFragment())
            assertFalse(selection().isInSelectionMode)
            val sheet = reader.visibleDialog as BottomSheet
            assertEquals(listOf(R.string.Open, R.string.Copy).map { LocaleController.getString(it) },
                sheet.itemViews.map { it.textView.text.toString() })
            return sheet
        }
        val first = hold()
        assertCopyRefused(LocaleController.getString(R.string.LinkCopied)) {
            first.dismissWithButtonClick(1)
            harness.idleClock(600)
        }
        hold().dismissWithButtonClick(1)
        harness.idleClock(600)
        val clipboard = harness.activity.getSystemService(ClipboardManager::class.java)
        assertEquals(target, clipboard.primaryClip!!.getItemAt(0).text.toString())
        harness.awaitNote(LocaleController.getString(R.string.LinkCopied))
        assertSame(reader, harness.topFragment())
        site.serveSinglePost(778899L) { it.put("cooked", "<p>Destination</p>") }
        hold().dismissWithButtonClick(0)
        harness.await("native linked topic") { harness.visibleFragment() is TopicFragment && harness.visibleFragment() !== owner }
    }

    // Stripping class/start flattens TeX and restarts a continued list. Restoring all
    // classes would also turn unrelated wrappers into interactive checklist metadata.
    @Test fun readerKeepsOnlyFormulaClassesAndIntegerListStartsAcrossReflow() {
        openReader(topic("<p>Energy <span class='math extra' onclick='privateEvent()'>E = mc^2</span></p>" +
            "<div class='extra math'>\\frac{1}{3}</div><div class='not-math'>Plain</div>" +
            "<div hidden class='math'>privateFormula</div><span class='math spoiler'>privateInline</span>" +
            "<ol start=' 7 '><li class='checkbox'>Seven</li><li>Eight</li></ol>" +
            "<ol start='9x'><li>Default</li></ol><ol start='99999999999'><li>Overflow</li></ol>" +
            "<p>${"More notes. ".repeat(50)}</p>"))
        fun checkPage() {
            val inline = layout().textBlocks.single { "Energy" in it.layout.text }.layout.text as Spanned
            assertEquals(1, inline.getSpans(0, inline.length, TextPaintImageReceiverSpan::class.java).size)
            assertEquals(1, layout().blocks.filterIsInstance<RichMessageLayout.RichMathBlock>().size)
            assertTrue(views().any { it.contentDescription?.contains("\\frac{1}{3}") == true })
            assertTrue("Plain" in layout().joinedText)
            assertFalse("private" in layout().joinedText)
            assertFalse(views().any { it.contentDescription?.contains("private") == true })
            assertEquals(listOf("7.", "8.", "1.", "1."), layout().blocks.mapNotNull { it.accessibilityListMarker?.toString() })
            assertTrue(layout().blocks.none { it.isAccessibilityElementCheckbox(0) })
        }
        checkPage()
        harness.renderApp("reader-formulas-numbering")
        tap("放大字号")
        checkPage()
        harness.renderApp("reader-formulas-numbering-resized")
        harness.assertNoTelegramSideEffects()
    }

    // A bare # must not become the home page. A matching id on another route must not
    // steal its link. Footnote ids can be inside a long paragraph and on the link itself.
    @Test fun readerJumpsToAuthorAnchorsAndBackWithoutOpeningAnotherPage() {
        val filler = "Some more material for this chapter. ".repeat(45)
        val id = org.json.JSONObject(harness.fixture("topic-detail.json")).getLong("id")
        val owner = topic("<p><a href='#part%2B2'>Chapter</a> <a href='#hidden'>Missing</a></p>" +
            "<p>$filler</p><h2 id='part+2'>Second section</h2>" +
            "<p>Source <sup><a id='fnref:1' href='${site.url("t/guide/$id/1#fn:1")}'>Note</a></sup></p>" +
            "<p><a href='/t/778899#fn:1'>Other topic</a></p><p>$filler</p>" +
            "<h2 hidden id='hidden'>privateSection</h2><ol><li id='fn:1'><p>Footnote <a href='#fnref:1'>Return</a></p></li></ol>" +
            "<p>$filler</p>")
        openReader(owner)
        val reader = harness.visibleFragment()
        val requests = site.recordedRequests
        fun follow(word: String) {
            touchText(MotionEvent.ACTION_DOWN, word, 2)
            touchText(MotionEvent.ACTION_UP, word, 2)
            harness.idleClock(400)
            harness.layoutApp()
        }
        fun atTop(word: String) {
            assertSame(reader, harness.visibleFragment())
            val part = layout().textBlocks.single { word in it.layout.text }
            val layer = (page().getChildAt(0) as ViewGroup).getChildAt(0)
            assertEquals(dp(20f).toFloat(), layer.top + part.y * layer.scaleY - page().scrollY, 3f)
        }
        follow("Missing")
        assertEquals(0, page().scrollY)
        assertFalse("privateSection" in layout().joinedText)
        follow("Chapter")
        atTop("Second section")
        harness.renderApp("reader-author-heading")
        tap("放大字号")
        follow("Note")
        atTop("Footnote")
        harness.renderApp("reader-author-footnote")
        follow("Return")
        atTop("Source")
        harness.renderApp("reader-author-backlink")
        assertEquals(requests, site.recordedRequests)
        site.serveSinglePost(778899L) { it.put("cooked", "<p>Other</p>") }
        follow("Other topic")
        harness.await("other topic with matching fragment") { harness.visibleFragment() is TopicFragment && harness.visibleFragment() !== owner }
        harness.assertNoTelegramSideEffects()
    }

    // A delayed search cannot apply an old query or paint a layout destroyed by resizing
    // or closing the search field. Exercise the real searchQueue with a long visible page.
    @Test fun longFindDebouncesAndOnlyMarksTheCurrentVisibleLayout() {
        val filler = "<p>${"Long reading sample. ".repeat(50)}</p>".repeat(34)
        openReader(topic("<p>First result</p>$filler<p>Last result</p><span class='spoiler'>Last secret</span>"))
        val requests = site.recordedRequests
        tap("在文章中查找")
        val field = header().searchEditText
        field.setText("sample")
        field.setText("Last")
        harness.idleClock(150)
        assertTrue(views().any { it.contentDescription == "查找中…" })
        val old = layout()
        tap("放大字号")
        harness.await("resized long search") { views().any { it.contentDescription == "1 / 1" } }
        fun marked(page: RichMessageLayout) = page.textBlocks.filterIsInstance<RichMessageLayout.Text>().filter { it.markPath != null }
        assertNotSame(old, layout())
        assertTrue(marked(old).isEmpty())
        assertTrue("Last result" in marked(layout()).single().layout.text)
        assertTrue(page().scrollY > page().height)
        harness.renderApp("reader-long-find-resized")
        field.setText("result")
        assertTrue(marked(layout()).isEmpty())
        assertTrue(header().backButton.performClick())
        harness.idleClock(800)
        harness.layoutApp()
        assertTrue(marked(layout()).isEmpty())
        assertEquals(0, page().scrollY)
        assertEquals(requests, site.recordedRequests)
        harness.renderApp("reader-long-find-closed")
        harness.assertNoTelegramSideEffects()
    }

    // Losing li attributes turns completed work back into ordinary bullets. Restoring the
    // marker must not also restore the post's toggle or disclose a concealed item.
    @Test fun readerChecklistKeepsReadOnlyStatesAndHidesSpoilers() {
        openReader(topic("<ul><li><span class='chcklst-box checked'></span>Published</li>" +
            "<li><span class='chcklst-box'></span>Review <span class='spoiler'>privateTask</span></li>" +
            "<li><span class='chcklst-box permanent'></span>Archived</li></ul>" +
            "<p>${"Notes from the release. ".repeat(30)}</p>"))
        val boxes = layout().blocks.filter { it.isAccessibilityElementCheckbox(0) }
        assertEquals(listOf(true, false, true), boxes.map { it.isAccessibilityElementChecked(0) })
        assertTrue(boxes.none { it.isAccessibilityElementClickable(0) })
        assertFalse("privateTask" in layout().joinedText)
        assertTrue(views().none { it.contentDescription?.contains("privateTask") == true })
        val states = views().mapNotNull { androidx.core.view.ViewCompat.getStateDescription(it)?.toString() }
        assertTrue("已勾选" in states && "未勾选" in states)
        harness.renderApp("reader-checklist")
        val box = boxes[1]
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            touch(action, box.padding.left - dp(16f).toFloat(), box.currY + box.currH / 2f)
        }
        harness.idleClock(400)
        assertFalse(box.isAccessibilityElementChecked(0))
        assertTrue(site.requestPaths.none { it.contains("checklist/toggle") })
        harness.assertNoTelegramSideEffects()
    }

    // A lost colspan narrows the first row below the grid width. Only alignment, never
    // arbitrary style or event text, should survive the reader's clean and reflow.
    @Test fun readerTableKeepsBoundedSpansAndAlignmentAcrossReflow() {
        openReader(topic("<table><thead><tr><th colspan='2' align='center'>Release</th></tr></thead>" +
            "<tbody><tr><td rowspan='2' valign='middle'>Linux</td>" +
            "<td style='color:red; text-align: right; background:url(privateCss)' onclick='privateEvent()'>42</td></tr>" +
            "<tr><td style='text-align:center'><span hidden>privateCell</span>Stable</td></tr></tbody></table>" +
            "<table><tr><td colspan='33' rowspan='33' align='rightish'>Plain</td></tr></table>" +
            "<p>${"Release notes and more information. ".repeat(20)}</p>"))
        fun checkTables() {
            val tables = layout().blocks.filterIsInstance<RichMessageLayout.RichTableBlock>()
            assertEquals(2, tables.size)
            val rows = tables.first().pageBlock.rows
            assertEquals(2, rows[0].cells.single().colspan)
            assertTrue(rows[0].cells.single().align_center)
            assertEquals(2, rows[1].cells[0].rowspan)
            assertTrue(rows[1].cells[0].valign_middle)
            assertTrue(rows[1].cells[1].align_right)
            assertTrue(rows[2].cells.single().align_center)
            val plain = tables.last().pageBlock.rows.single().cells.single()
            assertEquals(0, plain.colspan)
            assertEquals(0, plain.rowspan)
            assertFalse(plain.align_right)
            assertFalse("private" in layout().joinedText)
            assertTrue(views().none { it.contentDescription?.contains("private") == true })
        }
        checkTables()
        harness.renderApp("reader-table")
        val before = layout()
        tap("放大字号")
        assertNotSame(before, layout())
        checkTables()
        harness.renderApp("reader-table-reflow")
        harness.assertNoTelegramSideEffects()
    }

    @Test fun localFindTracksTheRenderedLineAcrossReflowAndBackRestoresReading() {
        val filler = "More lines for the reader. ".repeat(65)
        val owner = topic("<p>Needle first</p><p>$filler</p><h2>Resume here</h2>" +
            "<p><span class='spoiler'>privateWord</span><a href='/privateWord'>Public</a></p>" +
            "<p>$filler <b>NEEDLE</b> second $filler</p>")
        openReader(owner)
        tap("目录")
        tap("Resume here")
        val reader = harness.topFragment() as ArticleReader
        val start = page().scrollY
        assertTrue(start > 0)
        val requests = site.recordedRequests
        tap("在文章中查找")
        val field = header().searchEditText
        assertTrue(field.isShown)
        val count = views().filterIsInstance<AnimatedTextView>().single { it.isShown }
        fun query(value: String) {
            field.setText(value)
            harness.idleClock(600)
            harness.layoutApp()
        }
        fun marked() = layout().textBlocks.filterIsInstance<RichMessageLayout.Text>().filter { it.markPath != null }
        fun checkSecond() {
            assertEquals("2 / 2", count.text.toString())
            val part = marked().single()
            val line = part.layout.getLineForOffset(part.layout.text.indexOf("NEEDLE"))
            val center = part.markPath.centerY
            assertTrue(center >= part.layout.getLineTop(line) && center <= part.layout.getLineBottom(line))
            val layer = (page().getChildAt(0) as ViewGroup).getChildAt(0)
            val y = layer.top + (part.getY() + center) * layer.scaleY - page().scrollY
            assertTrue("highlight is inside the viewport: $y", y > 0 && y < page().height)
            assertFalse(views().single { it.contentDescription == "下一个" }.isEnabled)
        }
        query("privateWord")
        assertEquals("0 / 0", count.text.toString())
        assertTrue(marked().isEmpty())
        harness.renderApp("reader-find-empty")
        query("needle")
        assertEquals("1 / 2", count.text.toString())
        assertTrue(page().scrollY < start)
        assertFalse(views().single { it.contentDescription == "上一个" }.isEnabled)
        harness.renderApp("reader-find-first")
        tap("下一个")
        checkSecond()
        val old = marked().single()
        tap("放大字号")
        assertNull(old.markPath)
        checkSecond()
        harness.renderApp("reader-find-second-resized")
        tap("上一个")
        assertTrue("Needle first" in marked().single().layout.text)
        field.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        harness.idleClock(500)
        checkSecond()
        tap("清空查找")
        assertTrue(marked().isEmpty())
        val restored = page().scrollY
        assertTrue(restored > 0)
        query("needle")
        assertFalse(reader.onBackPressed(false))
        assertTrue(field.isShown)
        assertFalse(reader.onBackPressed(true))
        harness.idleClock(600)
        harness.layoutApp()
        assertSame(reader, harness.visibleFragment())
        assertFalse(field.isShown || count.isShown)
        assertTrue(marked().isEmpty())
        assertEquals(restored, page().scrollY)
        assertEquals(requests, site.recordedRequests)
        harness.renderApp("reader-find-restored")
        touchText(MotionEvent.ACTION_DOWN, "Resume here", 2)
        harness.idleClock(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        val selection = ReflectionHelpers.getField<TextSelectionHelper.ArticleTextSelectionHelper>(page().getChildAt(0), "selection")
        assertTrue(selection.isInSelectionMode)
        touchText(MotionEvent.ACTION_UP, "Resume here", 2)
        val selected = selection.selectedTextPublic.toString()
        header().menuButton.performClick()
        assertFalse(selection.isInSelectionMode)
        assertTrue(field.text.isEmpty())
        assertFalse(reader.onBackPressed(false))
        assertTrue(field.isShown)
        assertFalse(selection.isInSelectionMode)
        assertFalse(reader.onBackPressed(true))
        assertTrue(selection.isInSelectionMode)
        assertEquals(selected, selection.selectedTextPublic.toString())
        assertFalse(reader.onBackPressed(false))
        assertEquals(selected, selection.selectedTextPublic.toString())
        assertFalse(reader.onBackPressed(true))
        assertFalse(selection.isInSelectionMode)
        assertTrue(reader.onBackPressed(false))
        assertSame(reader, harness.visibleFragment())
        harness.renderApp("reader-back-selection-cleared")
        harness.assertNoTelegramSideEffects()
    }

    // A stationary finger must advance the range, not just scroll the page or snap to
    // the last line of a paragraph taller than the screen. Reversing must scroll back.
    @Test fun zoomedLongPressFollowsBothViewportEdgesAndStopsOnRelease() {
        openReader(topic("<p>Alpha ${"Words on another line. ".repeat(240)} Omega</p>"))
        tap("放大字号")
        val viewport = page()
        val helper = selection()
        fun edge(action: Int, y: Float) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, viewport.width / 2f, y, 0)
            assertTrue(viewport.dispatchTouchEvent(event))
            event.recycle()
        }
        touchText(MotionEvent.ACTION_DOWN, "Alpha", 2)
        harness.idleClock(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        assertTrue(helper.isInSelectionMode)
        edge(MotionEvent.ACTION_MOVE, viewport.height - 2f)
        val first = helper.selectedTextPublic.length
        harness.idleClock(500)
        val down = viewport.scrollY
        assertTrue(down > 0)
        val extended = helper.selectedTextPublic.toString()
        assertTrue(extended.length > first && "Alpha" in extended && "Omega" !in extended)
        harness.renderApp("reader-zoomed-drag-down")
        edge(MotionEvent.ACTION_MOVE, 2f)
        harness.idleClock(160)
        assertTrue(viewport.scrollY < down)
        assertTrue(helper.selectedTextPublic.length < extended.length)
        edge(MotionEvent.ACTION_UP, 2f)
        val stopped = viewport.scrollY
        harness.idleClock(400)
        assertEquals(stopped, viewport.scrollY)
        assertTrue(helper.isInSelectionMode)
        harness.renderApp("reader-zoomed-drag-released")

        assertFalse(harness.topFragment()!!.onBackPressed(true))
        viewport.scrollTo(0, 0)
        touchText(MotionEvent.ACTION_DOWN, "Alpha", 2)
        harness.idleClock(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        edge(MotionEvent.ACTION_MOVE, viewport.height - 2f)
        harness.idleClock(120)
        assertTrue(viewport.scrollY > 0)
        edge(MotionEvent.ACTION_CANCEL, viewport.height - 2f)
        val cancelled = viewport.scrollY
        harness.idleClock(400)
        assertEquals(cancelled, viewport.scrollY)
        harness.assertNoTelegramSideEffects()
    }

    @Test fun foldingDetailsUpdatesTheHostAndOnlyVisibleContentCanBeReadOrSelected() {
        val owner = topic("<details><summary>Toggle</summary><h2>Inside</h2>" +
            "<p><a href='/t/778899'>HiddenLink</a></p></details><h2>Outside</h2>" +
            "<p>${"Further reading. ".repeat(45)}</p>")
        openReader(owner)
        fun toggle() {
            touchText(MotionEvent.ACTION_DOWN, "Toggle", 2)
            touchText(MotionEvent.ACTION_UP, "Toggle", 2)
            harness.idleClock(500)
            harness.layoutApp()
        }
        fun linkSpan(): URLSpan {
            val text = layout().textBlocks.single { "HiddenLink" in it.layout.text }.layout.text as Spanned
            return text.getSpans(0, text.length, URLSpan::class.java).single()
        }
        fun outside() = views().single { it.contentDescription?.contains("Outside") == true }
        val span = linkSpan()
        val height = page().getChildAt(0).height
        val top = outside().top
        assertTrue(views().any { it.contentDescription?.contains("HiddenLink") == true })
        toggle()
        assertFalse("HiddenLink" in layout().joinedText)
        assertTrue(page().getChildAt(0).height < height)
        assertTrue(outside().top < top)
        assertFalse(views().any { it.contentDescription?.contains("HiddenLink") == true })
        harness.renderApp("reader-details-collapsed")
        val body = views().filterIsInstance<TextSelectionHelper.ArticleSelectableView>().single()
        val end = layout().textBlocks.indexOfFirst { "Outside" in it.layout.text }
        assertTrue(selection().selectChildRange(body, 0, 0, end, 7))
        assertEquals("Toggle\nOutside", selection().selectedTextPublic.toString())
        val clip = copyRange()
        assertEquals("Toggle\nOutside", clip.text.toString())
        assertFalse("HiddenLink" in clip.htmlText.orEmpty() || "Inside" in clip.htmlText.orEmpty())
        tap("目录")
        assertFalse(views().any { it.isShown && it.contentDescription == "Inside" })
        tap("回到开头")
        tap("在文章中查找")
        header().searchEditText.setText("HiddenLink")
        harness.idleClock(500)
        harness.layoutApp()
        assertTrue(views().any { it.isShown && it.contentDescription == "0 / 0" })
        header().backButton.performClick()
        harness.idleClock(500)
        toggle()
        assertSame(span, linkSpan())
        assertEquals(height, page().getChildAt(0).height)
        toggle()
        tap("放大字号")
        assertFalse("HiddenLink" in layout().joinedText)
        toggle()
        linkSpan()
        assertEquals(1, views().count { it.contentDescription?.contains("HiddenLink") == true })
        harness.renderApp("reader-details-reopened")
        site.serveSinglePost(778899L) { it.put("cooked", "<p>Destination</p>") }
        touchText(MotionEvent.ACTION_DOWN, "HiddenLink", 2)
        touchText(MotionEvent.ACTION_UP, "HiddenLink", 2)
        harness.await("reopened link") { harness.visibleFragment() is TopicFragment && harness.visibleFragment() !== owner }
        harness.assertNoTelegramSideEffects()
    }

    private fun copyRange(): android.content.ClipData.Item {
        assertTrue(selectionMenu().getValue(harness.activity.getString(android.R.string.copy))())
        assertFalse(selection().isInSelectionMode)
        return harness.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0)
    }

    @Config(shadows = [NoSystemClipboardNotice::class])
    @Test fun copyUsesJoinedOffsetsForBothEndsAndNeverExpandsATableCell() {
        openReader(topic("<p>Before</p><p>Alpha <strong>first</strong></p><p>Bravo after</p>" +
            "<table><tr><td>Linux</td><td>Private</td></tr></table>" +
            "<p>${"More reading. ".repeat(45)}</p>"))
        val body = views().filterIsInstance<TextSelectionHelper.ArticleSelectableView>().single()
        assertTrue(selection().selectChildRange(body, 1, 6, 2, 5))
        val copy = selectionMenu().getValue(harness.activity.getString(android.R.string.copy))
        assertCopyRefused("已复制") { assertTrue(copy()) }
        assertFalse(selection().isInSelectionMode)
        assertTrue(selection().selectChildRange(body, 1, 6, 2, 5))
        val rich = copyRange()
        assertEquals("first\nBravo", rich.text.toString())
        assertEquals("first\nBravo", rich.coerceToStyledText(harness.activity).toString())
        val html = checkNotNull(rich.htmlText)
        assertTrue("first" in html && "Bravo" in html)
        assertFalse(listOf("Before", "Alpha", "after", "Private").any { it in html })
        harness.awaitNote("已复制")
        val cell = layout().textBlocks.indexOfFirst { "Linux" in it.layout.text }
        assertTrue(cell >= 0)
        assertTrue(selection().selectChildRange(body, cell, 1, cell, 4))
        val plain = copyRange()
        assertEquals("inu", plain.text.toString())
        assertNull(plain.htmlText)
        harness.assertNoTelegramSideEffects()
    }

    @Test fun selectionMenuFindsSharesAndSearchesTheSameParagraphRange() {
        openReader(topic("<p>Alpha first</p><p>Bravo second</p><p>${"More reading. ".repeat(45)}</p>"))
        val body = views().filterIsInstance<TextSelectionHelper.ArticleSelectableView>().single()
        val selected = "first\nBravo"
        val requests = site.recordedRequests
        assertTrue(selection().selectChildRange(body, 0, 6, 1, 5))
        assertTrue(selectionMenu().getValue("在文章中查找")())
        harness.idleClock(500)
        harness.layoutApp()
        assertEquals(selected, header().searchEditText.text.toString())
        assertTrue(views().any { it.isShown && it.contentDescription == "1 / 1" })
        assertEquals(2, layout().textBlocks.filterIsInstance<RichMessageLayout.Text>().count { it.markPath != null })
        harness.renderApp("reader-selection-find")
        tap("放大字号")
        header().backButton.performClick()
        harness.idleClock(500)
        harness.layoutApp()
        assertEquals(selected, selection().selectedTextPublic.toString())
        harness.renderApp("reader-selection-restored")
        assertTrue(selectionMenu().getValue("分享选文")())
        val chooser = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(selected, send.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(requests, site.recordedRequests)
        site.serveFixture("search.json", "search.json")
        assertTrue(selection().selectChildRange(body, 0, 6, 1, 5))
        assertTrue(selectionMenu().getValue("站内搜索")())
        harness.await("site search") { harness.visibleFragment() is TopicListFragment }
        harness.idleClock(600)
        harness.layoutApp()
        assertTrue(views().filterIsInstance<EditText>().any { it.text.toString() == selected })
        harness.renderApp("reader-selection-site-search")
        harness.assertNoTelegramSideEffects()
    }

    @Test fun selectionCrossesParagraphsAndReflowKeepsCodeCopyAndSiteLinksTouchable() {
        val owner = topic("<p>Alpha first</p><p>Bravo second</p><p><a href='/t/778899'>Related topic</a></p>" +
            "<pre><code>echo hello</code></pre><p>${"Additional text for reading. ".repeat(25)}</p>")
        openReader(owner)
        val first = views().single { it.contentDescription?.contains("Alpha first") == true }
        val second = views().single { it.contentDescription?.contains("Bravo second") == true }
        assertTrue(first.isImportantForAccessibility && first.bottom <= second.top)
        val selection = ReflectionHelpers.getField<TextSelectionHelper.ArticleTextSelectionHelper>(page().getChildAt(0), "selection")
        touchText(MotionEvent.ACTION_DOWN, "Alpha", 2)
        harness.idleClock(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        assertTrue(selection.isInSelectionMode)
        // Telegram uses the first move over a block boundary to switch the active layout.
        touchText(MotionEvent.ACTION_MOVE, "Bravo", 2)
        touchText(MotionEvent.ACTION_MOVE, "second", 3)
        touchText(MotionEvent.ACTION_UP, "second", 3)
        harness.layoutApp()
        val selected = selection.selectedTextPublic.toString()
        assertTrue(selected, selected.contains("Alpha first\nBravo"))
        harness.renderApp("reader-selection-across-paragraphs")
        tap("放大字号")
        assertFalse(selection.isInSelectionMode)
        val code = layout().blocks.filterIsInstance<RichMessageLayout.RichPreformattedBlock>().single()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            touch(action, (layout().minWidth - code.padding.right - dp(19f)).toFloat(), code.currY + code.padding.top + dp(22f))
        }
        val clipboard = harness.activity.getSystemService(ClipboardManager::class.java)
        assertEquals("echo hello", clipboard.primaryClip!!.getItemAt(0).text.toString().trim())
        harness.renderApp("reader-code-copy")
        site.serveSinglePost(778899L) { it.put("cooked", "<p>Destination</p>") }
        touchText(MotionEvent.ACTION_DOWN, "Related", 3)
        touchText(MotionEvent.ACTION_UP, "Related", 3)
        harness.await("native linked topic") { harness.visibleFragment() is TopicFragment && harness.visibleFragment() !== owner }
        harness.assertNoTelegramSideEffects()
    }

    // Translating bars alone leaves blank space. Search and selection scroll the same
    // viewport, and ActionBarLayout can start a swipe without consulting onBackPressed.
    @Test fun readingScrollReclaimsBothRowsAndLocalModesOwnBack() {
        val owner = topic("<h2>Opening</h2>" + "<p>${"A long reading sample. ".repeat(50)}</p>".repeat(6))
        openReader(owner)
        val reader = harness.topFragment() as ArticleReader
        val requests = site.recordedRequests
        val viewport = page()
        val height = viewport.height
        fun shown(label: String) = views().any { it.isShown && it.contentDescription == label }
        fun move(dy: Int) {
            val start = viewport.scrollY
            viewport.scrollBy(0, dy)
            harness.idleClock(250)
            harness.layoutApp()
            assertEquals(start + dy, viewport.scrollY)
        }
        fun checkBack(allowed: Boolean) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 1f, viewport.height / 2f, 0)
            assertEquals(allowed, reader.isSwipeBackEnabled(event))
            event.recycle()
            assertEquals(allowed, reader.canBeginSlide())
            assertEquals(allowed, reader.onBackPressed(false))
        }
        fun back() {
            reader.getParentLayout().onBackPressed()
            harness.idleClock(600)
            harness.layoutApp()
        }
        move(dp(180f))
        assertTrue(shown("目录") && !shown("回复"))
        assertEquals(height + dp(32f) + dp(48f) + dp(50f), viewport.height)
        assertEquals(viewport.scrollY.toFloat() / (viewport.getChildAt(0).height - viewport.height), header().progress[0], .0001f)
        checkBack(true)
        harness.renderApp("reader-scroll-collapsed")
        move(-dp(80f))
        assertTrue(shown("目录") && shown("回复"))
        assertEquals(height, viewport.height)
        harness.renderApp("reader-scroll-restored")
        tap("目录")
        checkBack(false)
        assertTrue(shown("回到开头") && !viewport.isShown)
        back()
        assertSame(viewport, page())
        move(dp(120f))
        val start = viewport.scrollY
        tap("在文章中查找")
        move(dp(120f))
        checkBack(false)
        assertTrue(shown("放大字号") && shown("下一个"))
        assertFalse(shown("目录") || shown("回复"))
        assertEquals(height, viewport.height)
        harness.renderApp("reader-scroll-find")
        back()
        assertEquals(start.toFloat(), viewport.scrollY.toFloat(), 2f)
        assertTrue(shown("目录") && shown("回复"))
        assertTrue(header().performClick())
        // A layout pass alone doesn't advance NestedScrollView's animated title tap.
        repeat(20) {
            harness.idleClock(20)
            viewport.computeScroll()
        }
        harness.layoutApp()
        assertEquals(0, viewport.scrollY)
        assertEquals(0f, header().progress[0], 0f)
        touchText(MotionEvent.ACTION_DOWN, "Opening", 2)
        harness.idleClock(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        touchText(MotionEvent.ACTION_UP, "Opening", 2)
        harness.idleClock(200)
        harness.renderApp("reader-scroll-selection")
        assertEquals(0, viewport.scrollY)
        move(dp(40f))
        checkBack(false)
        assertTrue(selection().isInSelectionMode)
        assertEquals(height, viewport.height)
        back()
        assertFalse(selection().isInSelectionMode)
        checkBack(true)
        assertEquals(requests, site.recordedRequests)
        back()
        assertSame(owner, harness.visibleFragment())
        harness.assertNoTelegramSideEffects()
    }

    @Test fun fontSliderKeepsTheSectionAndRestoresSingleStepSizes() {
        val owner = topic((1..10).joinToString("") {
            "<h2>Section $it</h2><p>${"A paragraph for long-form reading. ".repeat(10)}</p>"
        })
        openReader(owner)
        tap("目录")
        tap("Section 5")
        fun bar() = views().filterIsInstance<SeekBarView>().single { it.isShown }
        fun checkSize(size: Int) {
            assertEquals((size - 14) / 12f, bar().progress, .01f)
            assertTrue(views().filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "$size" })
            val heading = layout().blocks.filterIsInstance<RichMessageLayout.RichTextBlock>()
                .single { it.text.layout.text.toString() == "Section 5" }
            val layer = (page().getChildAt(0) as ViewGroup).getChildAt(0)
            assertEquals(page().scrollY.toFloat(), layer.top + heading.currY * layer.scaleY, 4f)
        }
        fun seek(x: Float) {
            val slider = bar()
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, x, slider.height / 2f, 0)
                slider.dispatchTouchEvent(event)
                event.recycle()
            }
            harness.idleClock(300)
            harness.layoutApp()
        }
        seek(1f)
        checkSize(14)
        val small = page().getChildAt(0).height
        seek(bar().width - 1f)
        checkSize(26)
        assertTrue(page().getChildAt(0).height > small)
        tap("缩小字号")
        checkSize(24)
        // SeekBarView centres a 24dp thumb on a tap and reserves 32dp for the selector.
        seek(dp(12f) + (bar().width - dp(32f)) * 7f / 12f)
        checkSize(21)
        harness.renderApp("reader-font-slider")
        harness.topFragment()!!.finishFragment()
        harness.idleClock(600)
        openReader(owner)
        checkSize(21)
        harness.assertNoTelegramSideEffects()
    }

    @Test fun readerRemembersTheSectionAcrossReflowAndReturnsToTheRealReplyComposer() {
        val owner = topic((1..10).joinToString("") {
            "<h2>Section $it</h2><p>${"A paragraph for long-form reading. ".repeat(10)}</p>"
        })
        openReader(owner)
        tap("目录")
        harness.renderApp("reader-contents")
        val reader = harness.topFragment() as ArticleReader
        assertFalse(reader.onBackPressed(false))
        assertTrue(views().any { it.isShown && it.contentDescription == "回到开头" })
        assertFalse(reader.onBackPressed(true))
        harness.layoutApp()
        assertSame(reader, harness.visibleFragment())
        assertEquals(0, page().scrollY)
        assertTrue(reader.onBackPressed(false))
        harness.renderApp("reader-back-from-contents")
        tap("目录")
        tap("Section 5")
        assertTrue(page().scrollY > page().height)
        val height = page().getChildAt(0).height
        tap("放大字号")
        assertTrue(page().getChildAt(0).height > height)
        assertTrue(page().scrollY > page().height)
        val offset = page().scrollY
        harness.renderApp("reader-section-five")
        harness.topFragment()!!.finishFragment()
        harness.idleClock(600)
        openReader(owner)
        assertEquals(offset.toDouble(), page().scrollY.toDouble(), 3.0)
        site.serveJson("t/445566/bookmark.json", "{}")
        tap("收藏")
        harness.await("topic bookmark") { "PUT /t/445566/bookmark.json" in site.recordedRequests }
        assertSame(owner, harness.visibleFragment())
        openReader(owner)
        tap("回复")
        assertSame(owner, harness.visibleFragment())
        assertTrue(views().filterIsInstance<ChatActivityEnterView>().single().editField!!.hasFocus())
        harness.assertNoTelegramSideEffects()
    }

    @Test fun replyPreviewLeavesTheDraftAndItsLinksLocal() = preview(topic("<p>First post</p>"), "reply")

    @Test fun newTopicPreviewLeavesTheDraftAndItsLinksLocal() {
        val owner = NewTopicFragment.create()
        harness.present(owner)
        preview(owner, "new-topic")
    }

    private fun preview(owner: BaseFragment, name: String) {
        val composer = views().filterIsInstance<ChatActivityEnterView>().single()
        val draft = "## Local preview\n\n**Strong** [Unsent](${site.url("private-link")})\n\n![Photo](${site.url("private-image")})"
        composer.setFieldText(draft)
        harness.idleClock(450)
        harness.layoutApp()
        val chip = views().filterIsInstance<TextView>().single { it.contentDescription == "Markdown 预览" }
        assertTrue(chip.isShown && chip.text.contains("Unsent"))
        harness.renderApp("$name-local-link")
        tap("Markdown 预览")
        assertTrue(harness.visibleFragment() is ArticleReader)
        assertFalse(header().menuButton.isShown || header().searchEditText.isShown)
        assertTrue(views().any { it.contentDescription?.contains("Strong Unsent") == true })
        assertTrue(layout().textBlocks.none {
            val text = it.layout.text as? Spanned ?: return@none false
            text.getSpans(0, text.length, URLSpan::class.java).isNotEmpty()
        })
        touchText(MotionEvent.ACTION_DOWN, "Unsent", 2)
        touchText(MotionEvent.ACTION_UP, "Unsent", 2)
        assertTrue(harness.visibleFragment() is ArticleReader)
        touchText(MotionEvent.ACTION_DOWN, "Unsent", 2)
        harness.idleClock(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        touchText(MotionEvent.ACTION_UP, "Unsent", 2)
        assertNull(harness.topFragment()!!.visibleDialog)
        selection().clear(true)
        harness.renderApp("$name-markdown-preview")
        val body = views().filterIsInstance<TextSelectionHelper.ArticleSelectableView>().single()
        assertTrue(selection().selectChildRange(body, 0, 0, 0, 3))
        val menu = selectionMenu()
        assertFalse(listOf("在文章中查找", "站内搜索", "分享选文").any { it in menu })
        val selected = selection().selectedTextPublic.toString()
        val clip = copyRange()
        assertEquals(selected, clip.text.toString())
        assertNull(clip.htmlText)
        tap("继续编辑")
        assertSame(owner, harness.visibleFragment())
        assertEquals(draft, composer.editField!!.text.toString())
        assertTrue(site.queriesFor("private-link").isEmpty())
        assertTrue(site.queriesFor("private-image").isEmpty())
        assertNull(site.requestBodyFor("posts.json"))
        harness.assertNoTelegramSideEffects()
    }

    @Test fun standaloneCardUsesTheTitleDestinationNotTheAvatarOrPublisher() {
        topic("""<aside class="onebox"><header><a href="/publisher">Publisher</a></header>
            <article class="onebox-body"><a href="/author"></a><h2><a href="https://example.org/guide">Guide</a></h2>
            <p></p><p>Read the manual.</p></article></aside>""")
        val cell = views().filterIsInstance<ChatMessageCell>().single()
        val layout = cell.messageObject.richLayout!!
        assertTrue(layout.joinedText.contains("Guide"))
        assertTrue(layout.joinedText.contains("Read the manual."))
        val links = layout.blocks.filterIsInstance<org.telegram.messenger.RichMessageLayout.RichTextBlock>()
            .mapNotNull { it.text.layout.text as? android.text.Spanned }
            .flatMap { it.getSpans(0, it.length, android.text.style.URLSpan::class.java).toList() }
        assertTrue(links.any { it.url == "https://example.org/guide" })
        harness.renderApp("reader-standalone-onebox")
        harness.assertNoTelegramSideEffects()
    }
}
