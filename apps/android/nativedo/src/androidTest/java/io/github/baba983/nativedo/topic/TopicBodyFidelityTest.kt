package io.github.baba983.nativedo.topic

import android.text.Spanned
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.core.web.DiscourseLinks
import io.github.baba983.nativedo.core.web.DiscourseTopicLink
import io.github.baba983.nativedo.hooks.NativeDoHooks
import org.junit.Assert.*
import org.junit.Test
import org.telegram.messenger.RichMessageLayout
import org.telegram.tgnet.tl.TL_iv
import org.telegram.ui.Components.URLSpanReplacement
import org.telegram.ui.Components.AnimatedEmojiSpan
import org.telegram.ui.iv.RichTextStyle
import org.telegram.ui.iv.TableModel

internal class TopicBodyFidelityTest {
    private val base = "https://linux.do/"

    private fun importPost(html: String) = DiscourseCookedHtml.richMessage(
        DiscourseImageBridge.prepare(DiscoursePostBody.segments(html).single().html, base))

    @Test
    fun spacesCollapseAcrossStylesButCodeAndExplicitLineBreaksSurvive() {
        val rich = importPost("<p>First <b> bold </b> <a href='/x'> link </a><br><b>  Second</b></p>" +
            "<p>alpha <i>  beta  </i>  gamma</p><p>keep&nbsp;nbsp <b> and </b> tail</p>" +
            "<p>one<br><br>two</p><p>code <code>a  b</code> tail</p>")
        assertEquals(listOf("First bold link\nSecond", "alpha beta gamma", "keep\u00A0nbsp and tail",
            "one\n\ntwo", "code a  b tail"), rich.blocks.map { RichMessageLayout.getString(it.text) })
    }

    @Test
    fun hiddenMediaStaysConcealedAndItsDocumentNeverBecomesADownload() {
        val html = "<div class='spoiler'><table><tr><td><img src='/hidden.png' width='200'></td></tr></table>" +
            "<video src='/clip.mp4' poster='/cover.png'></video>" +
            "<p><a class='attachment' href='/file.pdf'>file.pdf</a></p></div>"
        val body = DiscourseImageBridge.prepare(DiscoursePostBody.segments(html).single().html, base)
        assertTrue(body.tablePhotos.getValue(base + "hidden.png").concealed)
        assertTrue(body.videos.single().concealed)
        assertTrue(body.attachments.isEmpty())
        val table = DiscourseCookedHtml.richMessage(body).blocks.filterIsInstance<TL_iv.pageBlockTable>().single()
        val text = TableModel.readStyledText(table.rows.single().cells.single()) as Spanned
        assertTrue(text.getSpans(0, text.length, org.telegram.ui.Components.TextStyleSpan::class.java).any { it.isSpoiler })
    }

    @Test
    fun onlyOwnedSchemesAndTheConfiguredSiteCanOpenATopic() {
        for (prefix in listOf("nativedo://topic/", "linuxdo://topic/", "https://linux.do/t/welcome/")) {
            assertEquals(DiscourseTopicLink(101, 3), DiscourseLinks.topicLink(prefix + "101/3", base))
        }
        for (link in listOf("https://evil.example/t/101/3", "tg://topic/101", "nativedo://evil/t/101",
            "linuxdo://user@topic/101", "linuxdo://topic:80/101", "javascript:alert(1)")) {
            assertNull(DiscourseLinks.topicLink(link, base))
        }
    }

    @Test
    fun unwrappingTheWrapperKeepsTheGrid() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val cooked = assets.open("discourse/cooked-table-lightbox-blockquote.html").bufferedReader().use { it.readText() }
        val table = importPost(cooked).blocks.filterIsInstance<TL_iv.pageBlockTable>().single()
        assertEquals(3, table.rows.size)
        assertEquals(listOf(2, 2, 2), table.rows.map { it.cells.size })
    }

    @Test
    fun onlyCatalogAndCookedEmojiClaimSpansBeforeArtworkArrives() {
        val prepared = DiscourseImageBridge.prepare("<p>hi :wave: :unknown: <code>:wave:</code>" +
            "<img class='emoji' src='/smile.png' alt=':smile:' width='160'></p>", base, mapOf("wave" to "/wave.png"))
        assertEquals(setOf(base + "wave.png", base + "smile.png"), prepared.emojis.map { it.url }.toSet())
        assertTrue(prepared.photos.isEmpty())
        val block = DiscourseCookedHtml.richMessage(prepared).blocks.single()
        val text = RichTextStyle.toSpannable(block.text) as Spanned
        assertTrue(text.contains(":unknown:"))
        val spans = text.getSpans(0, text.length, AnimatedEmojiSpan::class.java)
        assertEquals(2, spans.size)
        assertEquals(prepared.emojis.map { it.id }.toSet(), spans.map { it.documentId }.toSet())
    }

    @Test
    fun animatedOriginalDoesNotTurnItsPreviewOrAdjacentPhotoIntoAGif() {
        val body = DiscourseImageBridge.prepare("<a class='lightbox' href='/loop.gif?v=1'>" +
            "<img width='240' height='150' src='/preview.png'></a><img width='240' height='150' src='/still.png'>", base)
        val (animation, still) = body.images
        assertTrue(NativeDoHooks.isClientMediaAnimated(DiscourseImageBridge.photoFileName(animation)))
        assertFalse(NativeDoHooks.isClientMediaAnimated(DiscourseImageBridge.previewFileName(animation)))
        assertFalse(NativeDoHooks.isClientMediaAnimated(DiscourseImageBridge.photoFileName(still)))
    }

    @Test
    fun genericWrapperKeepsHeadingsAndTableGridInOrder() {
        val rich = importPost("<div class='post-content'>" +
            "<h2>Heading Alpha</h2>" +
            "<p>Paragraph Beta</p>" +
            "<table><tbody><tr><td>left-top</td><td>right-top</td></tr>" +
            "<tr><td>left-bottom</td><td>right-bottom</td></tr></tbody></table>" +
            "<div>Paragraph Gamma</div><div>Paragraph Delta</div>" +
            "</div>")
        assertEquals("a generic wrapper must preserve each block boundary", 5, rich.blocks.size)
        assertTrue("the heading must survive as a heading", rich.blocks[0] is TL_iv.pageBlockHeading2)
        assertEquals("Heading Alpha", RichMessageLayout.getString(rich.blocks[0].text))
        assertEquals("Paragraph Beta", RichMessageLayout.getString(rich.blocks[1].text))
        val table = rich.blocks[2] as? TL_iv.pageBlockTable
        assertNotNull("a table inside a generic wrapper must stay a grid", table)
        assertEquals("two rows", 2, table!!.rows.size)
        assertEquals("left-top", TableModel.readPlainText(table.rows[0].cells[0]))
        assertEquals("right-top", TableModel.readPlainText(table.rows[0].cells[1]))
        assertEquals("left-bottom", TableModel.readPlainText(table.rows[1].cells[0]))
        assertEquals("right-bottom", TableModel.readPlainText(table.rows[1].cells[1]))
        assertEquals("Paragraph Gamma", RichMessageLayout.getString(rich.blocks[3].text))
        assertEquals("Paragraph Delta", RichMessageLayout.getString(rich.blocks[4].text))
    }

    @Test
    fun mediaInsideListsQuotesAndDetailsStaysNestedInItsContainer() {
        val rich = importPost("<p>Lead paragraph.</p>" +
            "<ul><li>list-alpha</li><li>list-beta <img width='240' height='120' src='/uploads/list-photo.png'> list-omega</li></ul>" +
            "<blockquote><p>quote-lead</p><ul><li>quoted-alpha <img width='240' height='120' src='/uploads/quote-photo.png'></li>" +
            "<li>quoted-omega</li></ul><p>quote-tail</p></blockquote>" +
            "<details open><summary>Fold title</summary><p>fold-lead</p>" +
            "<img width='240' height='120' src='/uploads/fold-photo.png'></details>" +
            "<p>Tail paragraph.</p>")
        assertTrue("no content photo may escape to the top level",
            rich.blocks.none { it is TL_iv.pageBlockPhoto })
        assertEquals("the list, quote and details stay top-level siblings, with lead and tail", 5, rich.blocks.size)

        val list = rich.blocks[1] as TL_iv.pageBlockList
        assertEquals("list-alpha", RichMessageLayout.getString((list.items[0] as TL_iv.TL_pageListItemText).text))
        val listItem = list.items[1] as? TL_iv.TL_pageListItemBlocks
        assertNotNull("a list item with a picture must keep it nested inside the item", listItem)
        assertEquals("the item's text stays on either side of the picture",
            listOf("list-beta", "list-omega"),
            listItem!!.blocks.filterIsInstance<TL_iv.pageBlockParagraph>()
                .map { RichMessageLayout.getString(it.text) })
        val listPhotos = collectPhotos(listItem.blocks)
        assertEquals("the list item owns one picture", 1, listPhotos.size)
        assertTrue("the nested picture is a message photo", rich.photos.any { it.id == listPhotos.single() })

        val quote = rich.blocks[2] as TL_iv.pageBlockBlockquoteBlocks
        assertEquals("the quote owns its list's picture", 1, collectPhotos(quote.blocks).size)
        val quotedItem = quote.blocks.filterIsInstance<TL_iv.pageBlockList>().single().items[0]
        assertTrue("a quoted list item keeps its picture inside the quote",
            quotedItem is TL_iv.TL_pageListItemBlocks)
        assertEquals(1, collectPhotos((quotedItem as TL_iv.TL_pageListItemBlocks).blocks).size)

        val details = rich.blocks[3] as TL_iv.pageBlockDetails
        assertEquals("the details block owns its picture", 1, collectPhotos(details.blocks).size)
    }

    @Test
    fun tableCellMediaDegradesToASourceLinkInPlace() {
        val photo = "uploads/table-photo.png"
        val rich = importPost("<div class='post-content'><table><tbody><tr>" +
            "<td>before-cell</td>" +
            "<td>cell-alpha <img width='320' height='180' src='/$photo'> cell-omega</td>" +
            "<td>after-cell</td>" +
            "</tr></tbody></table></div>")
        assertTrue("a cell picture must not be promoted to a media block",
            rich.blocks.none { it is TL_iv.pageBlockPhoto })
        val table = rich.blocks.filterIsInstance<TL_iv.pageBlockTable>().firstOrNull()
        assertNotNull("the generic wrapper must keep the table a grid", table)
        assertEquals("the cell reads as its surrounding text with a compact media entry in place",
            listOf("before-cell", "cell-alpha 🖼 图片 cell-omega", "after-cell"),
            table!!.rows[0].cells.map { TableModel.readPlainText(it) })
        val styled = TableModel.readStyledText(table.rows[0].cells[1]) as android.text.Spannable
        val links = styled.getSpans(0, styled.length, URLSpanReplacement::class.java)
        assertEquals("the cell media degrades to a tappable link to its own source",
            listOf("https://linux.do/$photo"), links.map { it.url })
    }

    @Test
    fun cookedListMarkersKeepTheirCheckedStateAndStartNumber() {
        val rich = importPost("<ul><li class='task-list-item'><span class='chcklst-box checked'></span>Done</li>" +
            "<li class='task-list-item'><p><span class='chcklst-box'></span>Pending</p></li>" +
            "<li>Ordinary</li></ul><ol start='3'><li>Third</li><li>Fourth</li></ol>" +
            "<ol start='0'><li>Zero</li><li>One</li></ol>" +
            "<p>Inline <span class='chcklst-box checked'></span> remains readable</p>")
        val blocks = rich.blocks
        val tasks = blocks[0] as TL_iv.pageBlockList
        assertTrue("the completed task must retain a checked marker", tasks.items[0].checkbox && tasks.items[0].checked)
        assertTrue("the pending task must retain an unchecked marker", tasks.items[1].checkbox && !tasks.items[1].checked)
        assertFalse("an ordinary bullet is not a checkbox", tasks.items[2].checkbox)
        assertEquals(listOf("3.", "4."), (blocks[1] as TL_iv.pageBlockOrderedList).items.map { it.num })
        assertEquals(listOf("0.", "1."), (blocks[2] as TL_iv.pageBlockOrderedList).items.map { it.num })
        assertEquals("Inline ☑ remains readable", RichMessageLayout.getString(blocks[3].text))
    }

    @Test
    fun aNarrowLightboxIsAPhotoButItsInlineIconIsNot() {
        val html = "<p>Before<br><div class='lightbox-wrapper'><a class='lightbox' " +
            "href='/original/4X/long.jpeg' data-download-href='/uploads/short-url/long.jpeg?dl=1'>" +
            "<img src='/optimized/long.jpeg' width='83' height='499'></a></div></p>" +
            "<p>After<img src='/icon.png' width='83' height='83'></p>"
        val body = DiscourseImageBridge.prepare(DiscoursePostBody.segments(html).single().html, base)
        val photo = body.images.single()
        assertEquals(base + "original/4X/long.jpeg", photo.url)
        assertEquals(base + "optimized/long.jpeg", photo.previewUrl)
        val block = DiscourseCookedHtml.richMessage(body).blocks.filterIsInstance<TL_iv.pageBlockPhoto>().single()
        assertEquals(photo.id, block.photo_id)
    }

    @Test
    fun aParagraphWrappedLightboxDoesNotCreatePhantomTextLines() {
        val rich = importPost("<p>Before</p><p><div class='lightbox-wrapper'><a class='lightbox' href='/photo.png'>" +
            "<img src='/photo.png' width='320' height='180'></a></div></p><p>After</p>")
        val blocks = rich.blocks
        assertEquals("text, photo, text without parser-generated empty paragraphs", 3, blocks.size)
        assertEquals("Before", RichMessageLayout.getString(blocks[0].text))
        assertTrue(blocks[1] is TL_iv.pageBlockPhoto)
        assertEquals("After", RichMessageLayout.getString(blocks[2].text))
    }

    @Test
    fun nestedListsQuotesAndDetailsKeepTheirChildrenAndAuthors() {
        val rich = importPost("<p>Outside before</p><ol><li>First<ul><li>Nested A</li><li>Nested B</li></ul></li>" +
            "<li>Second</li></ol><blockquote><p>Outer quote</p><blockquote><p>Inner quote</p>" +
            "<cite>Inner author</cite></blockquote><details><summary>Quoted fold</summary>" +
            "<p>Inside fold</p><details open><summary>Inner fold</summary><p>Deep fold</p></details>" +
            "</details><cite>Outer author</cite></blockquote><p>Outside after</p>")
        val blocks = rich.blocks
        assertEquals("list, quote and trailing paragraph must remain top-level siblings", 4, blocks.size)
        val ordered = blocks[1] as TL_iv.pageBlockOrderedList
        assertEquals(2, ordered.items.size)
        val first = ordered.items[0] as TL_iv.TL_pageListOrderedItemBlocks
        assertEquals("1.", first.num)
        assertEquals("First", RichMessageLayout.getString(first.blocks[0].text))
        val nested = first.blocks[1] as TL_iv.pageBlockList
        assertEquals(listOf("Nested A", "Nested B"), nested.items.map {
            RichMessageLayout.getString((it as TL_iv.TL_pageListItemText).text)
        })
        assertEquals("Second", RichMessageLayout.getString((ordered.items[1] as TL_iv.TL_pageListOrderedItemText).text))
        val quote = blocks[2] as TL_iv.pageBlockBlockquoteBlocks
        assertEquals("Outer author", RichMessageLayout.getString(quote.caption))
        assertEquals(3, quote.blocks.size)
        val innerQuote = quote.blocks[1] as TL_iv.pageBlockBlockquote
        assertEquals("Inner quote", RichMessageLayout.getString(innerQuote.text))
        assertEquals("Inner author", RichMessageLayout.getString(innerQuote.caption))
        val details = quote.blocks[2] as TL_iv.pageBlockDetails
        assertEquals(2, details.blocks.size)
        assertEquals("Inside fold", RichMessageLayout.getString(details.blocks[0].text))
        assertEquals("Deep fold", RichMessageLayout.getString((details.blocks[1] as TL_iv.pageBlockDetails).blocks[0].text))
        assertEquals("Outside after", RichMessageLayout.getString(blocks[3].text))
    }

    private fun collectPhotos(blocks: List<TL_iv.PageBlock>): List<Long> = blocks.flatMap { block ->
        when (block) {
            is TL_iv.pageBlockPhoto -> listOf(block.photo_id)
            is TL_iv.pageBlockList -> block.items.flatMap { item ->
                if (item is TL_iv.TL_pageListItemBlocks) collectPhotos(item.blocks) else emptyList()
            }
            is TL_iv.pageBlockOrderedList -> block.items.flatMap { item ->
                if (item is TL_iv.TL_pageListOrderedItemBlocks) collectPhotos(item.blocks) else emptyList()
            }
            is TL_iv.pageBlockBlockquoteBlocks -> collectPhotos(block.blocks)
            is TL_iv.pageBlockDetails -> collectPhotos(block.blocks)
            else -> emptyList()
        }
    }
}
