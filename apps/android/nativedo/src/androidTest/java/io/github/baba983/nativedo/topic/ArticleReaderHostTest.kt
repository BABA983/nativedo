package io.github.baba983.nativedo.topic

import android.text.Spanned
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.TopicDetail
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import java.util.concurrent.FutureTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.telegram.messenger.RichMessageLayout
import org.telegram.ui.ActionBar.ActionBarLayout
import org.telegram.ui.Cells.TextSelectionHelper
import org.telegram.ui.Components.TextPaintImageReceiverSpan

/** The accessibility tree cannot report URLSpan targets, table geometry or checkbox actions. */
class ArticleReaderHostTest {
    private fun View.tree(): Sequence<View> = sequence {
        yield(this@tree)
        if (this@tree is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).tree())
    }

    private fun checkReader(html: String, check: (RichMessageLayout) -> Unit) {
        val site = FakeDiscourseSite()
        site.start()
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        try {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext,
                NativeDoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val task = FutureTask({
                try {
                    val nav = activity.window.decorView.tree().filterIsInstance<ActionBarLayout>().first()
                    val post = Post(51, 1, authorUsername = "alice",
                        cookedHtml = html + "<p>${"More reading. ".repeat(45)}</p>")
                    ArticleReader.open(nav.lastFragment, TopicDetail(12, "Article", posts = listOf(post)),
                        post, false, null, null, null)
                    val root = (nav.lastFragment as ArticleReader).fragmentView
                    val body = root.tree().filterIsInstance<TextSelectionHelper.ArticleSelectableView>().single()
                    for (width in listOf(640, 420)) {
                        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
                        root.layout(0, 0, width, 1280)
                        val blocks = arrayListOf<TextSelectionHelper.TextLayoutBlock>()
                        body.fillTextLayoutBlocks(blocks)
                        check(blocks.filterIsInstance<RichMessageLayout.Text>().first().root)
                    }
                } finally {
                    activity.finish()
                }
            }, Unit)
            instrumentation.runOnMainSync(task)
            task.get()
            assertFalse(site.requestPaths.any { it.contains("reader-media/") })
        } finally {
            NativeDo.setContainerFactory { AppContainer(it, NativeDo.SITE_URL, null, null) }
            site.stop()
        }
    }

    @Test fun readerMediaSpansExposeOnlyThePostAfterReflow() = checkReader("""
        <p>Before</p><video controlslist="nodownload" src="/reader-media/private.mp4"></video><p>After</p>
        <p id="sound"><audio><source src="/reader-media/private.m4a"></audio></p>
        <details><summary>Fold</summary><video src="/reader-media/hidden.mp4">private</video></details>
        <audio hidden src="/reader-media/hidden.m4a">private</audio><iframe src="/reader-media/embed"></iframe>
    """) { layout ->
        assertFalse("private" in layout.joinedText)
        val links = layout.textBlocks.mapNotNull { it.layout.text as? Spanned }.flatMap { text ->
            text.getSpans(0, text.length, URLSpan::class.java).map { link ->
                assertEquals("/t/12/1", android.net.Uri.parse(link.url).path)
                text.subSequence(text.getSpanStart(link), text.getSpanEnd(link)).toString()
            }
        }
        assertEquals(listOf("［播放视频］", "［播放音频］", "［回原帖查看嵌入内容］"), links)
    }

    @Test fun chartLinksUseTheOriginalsAndOmitFileDetails() = checkReader("""
        <div class="lightbox-wrapper"><a class="lightbox" href="/uploads/chart.png">
        <img src="/small.png" alt="image"><div class="meta">2770×1400 232 KB</div></a></div>
        <details><summary>Fold</summary><img src="/private.png" alt="private caption"></details>
        <a class="lightbox" href="/private2.png"><img data-spoiler="1" src="/tiny.png" alt="private preview"></a>
        <p><img src="/uploads/inline.png" alt="Inline"><img class="emoji" src="/emoji.png" alt=":sun:"></p>
        <div class="lightbox-wrapper"><a class="lightbox" href="/uploads/chart2.png">
        <img src="/small2.png" alt="八月访问量"></a><div class="meta">八月访问量 232 KB</div></div>
    """) { layout ->
        assertFalse(listOf("image", "2770", "232 KB", "private").any { it in layout.joinedText })
        assertEquals(1, Regex("八月访问量").findAll(layout.joinedText).count())
        val links = layout.textBlocks.mapNotNull { it.layout.text as? Spanned }.flatMap {
            it.getSpans(0, it.length, URLSpan::class.java).map { link -> android.net.Uri.parse(link.url).path }
        }
        assertEquals(listOf("/uploads/chart.png", "/uploads/inline.png", "/uploads/chart2.png"), links)
    }

    @Test fun datesCodeAndFormulaSurviveCleaningWithoutDisclosingHiddenText() = checkReader("""
        <p><span class='discourse-local-date' data-date='2030-03-04' data-format='YYYY/MM/DD'>fallback</span></p>
        <pre lang='kotlin'><code class='lang-java'>val x = 1</code></pre><pre lng='python'>print(2)</pre>
        <pre language='c++' lang='java'>int x;</pre><pre lang='bad hint'>literal</pre>
        <p>Energy <span class='math extra' onclick='privateEvent()'>E = mc^2</span></p>
        <div class='extra math'>\frac{1}{3}</div><div hidden class='math'>privateFormula</div>
        <span class='math spoiler'>privateInline</span>
    """) { layout ->
        assertTrue("2030/03/04" in layout.joinedText)
        assertFalse("fallback" in layout.joinedText || "private" in layout.joinedText)
        val blocks = layout.blocks.filterIsInstance<RichMessageLayout.RichPreformattedBlock>()
        assertEquals(listOf("kotlin", "python", "c++", ""), blocks.map { it.language.orEmpty() })
        val inline = layout.textBlocks.single { "Energy" in it.layout.text }.layout.text as Spanned
        assertEquals(1, inline.getSpans(0, inline.length, TextPaintImageReceiverSpan::class.java).size)
        assertEquals(1, layout.blocks.filterIsInstance<RichMessageLayout.RichMathBlock>().size)
    }

    @Test fun onlyValidListStartsAndReadOnlyCheckmarksSurvive() = checkReader("""
        <ol start=' 7 '><li>Seven</li><li>Eight</li></ol><ol start='9x'><li>Default</li></ol>
        <ol start='99999999999'><li>Overflow</li></ol>
        <ul><li><span class='chcklst-box checked'></span>Published</li>
        <li><span class='chcklst-box'></span>Review <span class='spoiler'>privateTask</span></li>
        <li><span class='chcklst-box permanent'></span>Archived</li></ul>
    """) { layout ->
        val boxes = layout.blocks.filter { it.isAccessibilityElementCheckbox(0) }
        assertEquals(listOf(true, false, true), boxes.map { it.isAccessibilityElementChecked(0) })
        assertTrue(boxes.none { it.isAccessibilityElementClickable(0) })
        assertFalse("privateTask" in layout.joinedText)
        assertEquals(listOf("7.", "8.", "1.", "1."),
            layout.blocks.mapNotNull { it.accessibilityListMarker?.toString() }.take(4))
    }

    @Test fun tablesKeepBoundedSpansAndAlignmentAcrossReflow() = checkReader("""
        <table><thead><tr><th colspan='2' align='center'>Release</th></tr></thead>
        <tbody><tr><td rowspan='2' valign='middle'>Linux</td>
        <td style='color:red; text-align: right; background:url(privateCss)' onclick='privateEvent()'>42</td></tr>
        <tr><td style='text-align:center'><span hidden>privateCell</span>Stable</td></tr></tbody></table>
        <table><tr><td colspan='33' rowspan='33' align='rightish'>Plain</td></tr></table>
    """) { layout ->
        val tables = layout.blocks.filterIsInstance<RichMessageLayout.RichTableBlock>()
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
        assertFalse("private" in layout.joinedText)
    }
}
