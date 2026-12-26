package io.github.baba983.nativedo.topic

import org.jsoup.nodes.Element
import org.jsoup.parser.Tag
import java.net.URI

/**
 * A Discourse onebox: the link preview the site renders for a link in a post.
 *
 * Upstream's rich body has no web-page preview block, so a onebox is not lifted out into a message
 * of its own. It stays where the link was written, as one [PREVIEW_CLASS] blockquote that
 * [DiscourseCookedHtml] reads as a quote container: upstream draws that with the accent bar and
 * tint Telegram's own link preview has, and the bare link line the card stands for goes out of the
 * text the way the site's own renderer takes it.
 */
object DiscourseOnebox {

    /** The blockquote class that marks a link preview for [DiscourseCookedHtml]. */
    const val PREVIEW_CLASS = "nd-link-preview"

    /**
     * Below this width, or taller than wide, a thumbnail is a site's logo or a user's face: Telegram
     * draws such a picture as a small corner tile, which a rich body cannot, and stretched across the
     * bubble it would dwarf the preview it decorates.
     */
    private const val LARGE_THUMBNAIL_MIN_WIDTH = 400

    /** Whether a body element is one of the site's oneboxes. */
    @JvmStatic
    fun isOnebox(element: Element): Boolean =
        (element.tagName() == "aside" || element.tagName() == "div") && element.hasClass("onebox")

    /**
     * [onebox] as body markup: one preview blockquote holding, in Telegram's link preview order, the
     * site's own name and the linked page's title as links, the description the site found, and a
     * large thumbnail last. Empty for a box with nothing to draw, so the caller can leave the box
     * (and its bare link) where they are.
     *
     * <p>The decoration - the favicon, the metadata row, the clearing div, a small thumbnail - is
     * dropped, because it says nothing the parts do not.</p>
     */
    @JvmStatic
    fun preview(onebox: Element): List<Element> {
        val header = onebox.selectFirst("header.source, header")
        val body = onebox.selectFirst(".onebox-body") ?: onebox
        val heading = body.selectFirst("h1, h2, h3, h4, .onebox-title")
        // A standalone card often starts with an author portrait linked to a profile.
        val url = sequenceOf(
            onebox.attr("data-onebox-src"), heading?.selectFirst("a[href]")?.attr("href"),
            body.selectFirst("a[href]")?.attr("href"), header?.selectFirst("a[href]")?.attr("href"),
        ).filterNotNull().map(String::trim).firstOrNull {
            it.startsWith('/') || it.startsWith("https://", true) || it.startsWith("http://", true)
        }.orEmpty()
        val title = heading?.text()?.trim().orEmpty()
        val publisher = header?.selectFirst("a[href]")?.text()?.trim().orEmpty()
        val description = body.select("p, .onebox-description").asSequence().map { it.text().trim() }
            .firstOrNull { it.isNotEmpty() && it != title && it != publisher && it != url }.orEmpty()
        val thumbnail = onebox.selectFirst("img.thumbnail")?.takeIf(::isLarge) ?: largestImage(onebox)
        if (publisher.isEmpty() && title.isEmpty() && description.isEmpty() && thumbnail == null) {
            return emptyList()
        }
        val siteName = publisher.ifEmpty { runCatching { URI(url).host }.getOrNull().orEmpty() }
        val card = Element(Tag.valueOf("blockquote"), "").addClass(PREVIEW_CLASS)
        if (siteName.isNotEmpty()) card.appendChild(strongLink(url, siteName))
        if (title.isNotEmpty() && title != siteName) card.appendChild(strongLink(url, title))
        if (description.isNotEmpty()) card.appendChild(Element(Tag.valueOf("p"), "").text(description))
        if (thumbnail != null) card.appendChild(thumbnail.clone())
        return listOf(card)
    }

    /** A landscape picture wide enough to stand as the preview's banner. */
    private fun isLarge(image: Element): Boolean {
        val width = image.attr("width").toIntOrNull() ?: return false
        val height = image.attr("height").toIntOrNull() ?: return false
        return width >= LARGE_THUMBNAIL_MIN_WIDTH && height in 1 until width && image.attr("src").isNotBlank()
    }

    /**
     * The largest picture in [onebox] that is not the site's own decoration, for a box whose
     * thumbnail carries no `thumbnail` class. Null when the box has no such picture.
     */
    private fun largestImage(onebox: Element): Element? {
        var best: Element? = null
        var bestArea = 0L
        for (image in onebox.select("img")) {
            if (image.hasClass("site-icon") || !isLarge(image)) continue
            val area = image.attr("width").toLong() * image.attr("height").toLong()
            if (best == null || area > bestArea) {
                best = image
                bestArea = area
            }
        }
        return best
    }

    /** A paragraph holding one bold link: the shape upstream's importer reads as a clickable URL. */
    private fun strongLink(url: String, label: String): Element {
        val paragraph = Element(Tag.valueOf("p"), "")
        val anchor = Element(Tag.valueOf("a"), "")
        if (url.isNotEmpty()) anchor.attr("href", url)
        anchor.text(label)
        paragraph.appendChild(Element(Tag.valueOf("strong"), "").appendChild(anchor))
        return paragraph
    }
}
