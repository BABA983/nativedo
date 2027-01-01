package io.github.baba983.nativedo.topic

import android.text.SpannableString
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.telegram.ui.Components.TextStyleSpan
import org.telegram.ui.Components.URLSpanReplacement
import org.telegram.ui.iv.RichHtml

/**
 * The editor's content and Discourse's wire format.
 *
 * <p>Each test names a way the round trip can lose or corrupt what the reader typed, and checks it
 * against the site's own semantics (upstream [RichHtml] / `MarkdownParser`, not a copy of the
 * converter): literal punctuation must stay literal, a code span must keep its backticks and
 * asterisks, a link must keep its query ampersands, nested lists and quotes must keep their depth,
 * and an uploaded file's `upload://` markup must survive a reopen. Content Discourse can store is
 * stored; only a construct with no Discourse form (a Telegram media id, an inline button) is
 * refused, and never silently dropped.</p>
 */
internal class DiscourseRichTextTest {

    @Test fun formattedCaptionKeepsHiddenCodeAndLinkDestinationInsideSpoiler() {
        val caption = SpannableString("bold secret link")
        fun style(value: Int) = TextStyleSpan.TextStyleRun().apply { flags = value }
        caption.setSpan(TextStyleSpan(style(TextStyleSpan.FLAG_STYLE_BOLD)), 0, 4, SPAN_EXCLUSIVE_EXCLUSIVE)
        caption.setSpan(TextStyleSpan(style(TextStyleSpan.FLAG_STYLE_SPOILER)), 5, 12, SPAN_EXCLUSIVE_EXCLUSIVE)
        caption.setSpan(TextStyleSpan(style(TextStyleSpan.FLAG_STYLE_MONO)), 5, 11, SPAN_EXCLUSIVE_EXCLUSIVE)
        caption.setSpan(URLSpanReplacement("https://example.org/a(b)", style(TextStyleSpan.FLAG_STYLE_SPOILER_REVEALED)),
            12, 16, SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals("**bold** [spoiler]`secret` [link](<https://example.org/a(b)>)[/spoiler]",
            DiscourseComposerMarkdown.raw(caption))
    }

    /** The formatting a reopened post must not lose. */
    private fun reopen(raw: String): String = DiscourseRichText.blocksToRaw(DiscourseRichText.rawToBlocks(raw))

    @Test
    fun lineBreaksStayInsideTheirParagraphQuoteOrListItem() {
        for (raw in listOf(
            "Question\nParagraph\nDetails",
            "first\n**second**\n\nthird",
            "> first\n> second\n>\n> third",
            "> first\n> - second",
            "- one\n  continued\n  - nested\n    more\n- two",
            "1. first\n   continued\n2. second",
        )) assertEquals(raw, reopen(raw))
    }

    @Test
    fun unchangedOrRevertedDraftKeepsExactSiteSourceButEditsAreExported() {
        val source = "[quote=\"user, post:1, topic:42\"]\r\nline  \r\n[/quote]\r\n\r\n" +
            "[poll type=regular]\n* yes\n* no\n[/poll]\n"
        val rows = DiscourseRichText.rawToBlocks(source).toMutableList()
        val draft = DiscourseRichText.Draft(source, rows)
        assertEquals(source, draft.raw(rows))
        val original = rows.toList()
        rows.clear()
        assertEquals("", draft.raw(rows))
        rows.addAll(RichHtml.parse("<p>new<br><b>text</b></p>"))
        assertEquals("new\n**text**", draft.raw(rows))
        assertEquals(source, draft.raw(original))
    }

    private val poll = "[poll type=regular results=always chartType=bar]\n# Color\n* red\n* blue\n[/poll]"
    private val quote = "[quote=\"user, post:1, topic:42\"]\nline  \n[/quote]"

    @Test
    fun editingTheLeadKeepsTheRestOfTheArticleVerbatim() {
        val rest = "\r\n\r\n$poll\r\n\r\n$quote\n\n![screen_shot|640x480](upload://abc.png)\n"
        val source = "old$rest"
        val rows = DiscourseRichText.rawToBlocks(source).toMutableList()
        val draft = DiscourseRichText.Draft(source, rows)
        rows[0] = RichHtml.parse("<p>new [literal]</p>").single()
        assertEquals("new \\[literal\\]$rest", draft.raw(rows))
        assertEquals("**new**$rest", draft.raw(DiscourseRichText.rawToBlocks("**new**$rest")))
    }

    @Test
    fun movingTheQuoteBeforeThePollSurvivesAnExtraSeedRow() {
        val source = "$poll\n\n$quote"
        val rows = DiscourseRichText.rawToBlocks(source).toMutableList()
        val draft = DiscourseRichText.Draft(source, rows)
        val normalized = DiscourseRichText.Draft(source, rows + RichHtml.parse("<p></p>"))
        rows.add(0, rows.removeAt(rows.lastIndex))
        assertEquals("$quote\n\n$poll", draft.raw(rows))
        assertEquals("$quote\n\n$poll", normalized.raw(rows))
    }

    @Test
    fun insertingDeletingAndRestylingRowsKeepsOnlyTheSurvivingSource() {
        val source = "__same__\n\nremove\n\n[quote]\nbody\n[/quote]\n\n**same**\n\ntail"
        val rows = DiscourseRichText.rawToBlocks(source).toMutableList()
        val draft = DiscourseRichText.Draft(source, rows)
        rows.removeAt(1)
        rows[2] = RichHtml.parse("<p><i>same</i></p>").single()
        rows.addAll(3, RichHtml.parse("<p>new</p><p>more</p>"))
        assertEquals("__same__\n\n[quote]\nbody\n[/quote]\n\n*same*\n\nnew\n\nmore\n\ntail", draft.raw(rows))
    }

    @Test
    fun deletingOneOfTwoIdenticallyFormattedRowsKeepsTheRightSpelling() {
        val source = "__same__\n\n**same**"
        val rows = DiscourseRichText.rawToBlocks(source)
        val draft = DiscourseRichText.Draft(source, rows)
        assertEquals("**same**", draft.raw(rows.drop(1)))
        assertEquals("__same__", draft.raw(rows.dropLast(1)))
    }

    @Test
    fun expandingDetailsIsNotAnEdit() {
        val source = "[details=More]\nbody\n[/details]\n"
        val draft = DiscourseRichText.Draft(source, DiscourseRichText.rawToBlocks(source))
        val expanded = RichHtml.parse("<details open><summary>More</summary><p>body</p></details>")
        assertEquals(source, draft.raw(expanded))
    }

    @Test
    fun escapedAsterisksStayLiteralAndDoNotBecomeEmphasis() {
        val raw = "a \\*literal\\* star"
        val html = DiscourseRichText.rawToHtml(raw)
        assertFalse("an escaped asterisk is not emphasis", html.contains("<i>"))
        assertEquals("the escape survives the round trip", raw, reopen(raw))
    }

    @Test
    fun aCodeSpanKeepsItsLiteralAsterisksAndBackticks() {
        val simple = "`a*b*c` is code"
        val withBacktick = "``a`b`` is code"
        val html = DiscourseRichText.rawToHtml(simple)
        assertTrue("the code text is monospace", html.contains("<code>a*b*c</code>"))
        assertFalse("asterisks inside code are not emphasis", html.contains("<i>"))
        assertEquals("literal asterisks survive", simple, reopen(simple))
        assertEquals("a literal backtick inside code survives", withBacktick, reopen(withBacktick))
    }

    @Test
    fun aLinkKeepsItsQueryAmpersandsExactlyOnce() {
        val raw = "[q](https://linux.do/x?a=1&b=2)"
        val raw2 = reopen(raw)
        assertEquals("the query string survives the round trip", raw, raw2)
        assertFalse("the ampersand is not double-escaped", raw2.contains("&amp;"))
    }

    @Test
    fun aNestedListKeepsItsDepth() {
        val raw = "- one\n  - nested\n    - deep"
        val back = reopen(raw)
        assertEquals("nested items keep their indentation", raw, back)
    }

    @Test
    fun aNestedQuoteWithInlineCodeKeepsItsDepthAndItsCode() {
        val raw = "> outer\n>\n> > inner `x*y`"
        val html = DiscourseRichText.rawToHtml(raw)
        assertTrue("a quote inside a quote stays nested", html.contains("<blockquote><p>outer</p><blockquote>"))
        assertTrue("the inline code is untouched", html.contains("<code>x*y</code>"))
        assertEquals("the quote survives the round trip", raw, reopen(raw))
    }

    @Test
    fun anUploadedImageMarkupSurvivesReopen() {
        val raw = "![screenshot.png|1080x720](upload://9d5a2f6f0a1b.png)"
        val back = reopen(raw)
        assertEquals("the upload handle and its label survive", raw, back)
    }

    @Test
    fun anAttachmentMarkupSurvivesReopen() {
        val raw = "[session-notes.zip|attachment](upload://1a2b3c4d.zip) (1.2 MB)"
        val back = reopen(raw)
        assertEquals("an attachment link keeps its marker and its handle", raw, back)
    }

    @Test
    fun aTableIsStoredNotRefused() {
        val raw = "| a | b |\n| --- | --- |\n| c | d |"
        val back = reopen(raw)
        assertEquals("Discourse stores tables, so the table survives", raw, back)
    }

    @Test
    fun anExpandableSectionRoundTrips() {
        val raw = "[details=More]\n\nbody text\n\n[/details]"
        val back = reopen(raw)
        assertEquals("a details section keeps its title and body", raw, back)
    }

    @Test
    fun aSpoilerRoundTrips() {
        val raw = "a [spoiler]secret[/spoiler] b"
        val html = DiscourseRichText.rawToHtml(raw)
        assertTrue("the spoiler is the editor's own tag", html.contains("<spoiler>secret</spoiler>"))
        assertEquals("the spoiler survives the round trip", raw, reopen(raw))
    }

    @Test
    fun headingsRulesAndUnderlineRoundTrip() {
        for (raw in listOf("# Title", "## Sub", "---", "x <u>under</u> y")) {
            val back = reopen(raw)
            assertEquals("the round trip of \"$raw\" changed it", raw, back)
        }
    }

    @Test
    fun theSupportedFormattingSurvivesTheWireRoundTrip() {
        val cases = listOf(
            "a **bold** and *italic* word",
            "[a link](https://linux.do/t/123)",
            "> a quoted line",
            "```kotlin\nval x = 1\n```",
            "- first\n- second",
            "1. first\n2. second",
        )
        for (raw in cases) {
            val back = reopen(raw)
            assertEquals("the round trip of \"$raw\" changed it", raw, back)
        }
    }

    @Test
    fun theEditorsOwnHtmlIsWhatDiscourseGets() {
        // The document the editor builds, through its own export, becomes the markdown Discourse
        // stores - not plain text, and not its HTML.
        val html = "<p><b>bold</b> then <i>italic</i> and <a href=\"https://linux.do\">a link</a></p>" +
            "<ul><li>one</li><li>two</li></ul>"
        val raw = DiscourseRichText.blocksToRaw(RichHtml.parse(html))
        assertTrue("bold is markdown bold", raw.contains("**bold**"))
        assertTrue("italic is markdown italic", raw.contains("*italic*"))
        assertTrue("a link keeps its target", raw.contains("[a link](https://linux.do)"))
        assertTrue("the list is markdown bullets", raw.contains("- one") && raw.contains("- two"))
        assertTrue("no HTML tag leaked into the wire format", !raw.contains("<"))
    }

    @Test
    fun aTelegramMediaIdHasNoDiscourseFormAndIsRefusedNotDropped() {
        // The editor carries an inserted photo as a numeric media id, which no `upload://` URL can
        // name; refusing tells the reader instead of dropping it from their post.
        val rows = RichHtml.parse("<p>before</p><img src=\"123456\" />")
        val thrown = runCatching { DiscourseRichText.blocksToRaw(rows) }.exceptionOrNull()
        assertTrue(
            "an embedded Telegram photo is reported, not silently dropped",
            thrown is DiscourseRichText.UnsupportedContentException,
        )
    }
}
