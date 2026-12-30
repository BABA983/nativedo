// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic

import android.text.Spanned
import org.telegram.ui.Components.QuoteSpan
import org.telegram.ui.Components.TextStyleSpan
import org.telegram.ui.Components.URLSpanReplacement

/** Only serialize explicit editor styles. The remaining text is already Discourse source. */
object DiscourseComposerMarkdown {
    private data class Mark(val open: String, val close: String = open)

    private const val SPOILER_FLAGS = TextStyleSpan.FLAG_STYLE_SPOILER or TextStyleSpan.FLAG_STYLE_SPOILER_REVEALED
    private val spoiler = Mark("[spoiler]", "[/spoiler]")
    private val styles = listOf(
        TextStyleSpan.FLAG_STYLE_UNDERLINE to Mark("<u>", "</u>"),
        TextStyleSpan.FLAG_STYLE_SUBSCRIPT to Mark("<sub>", "</sub>"),
        TextStyleSpan.FLAG_STYLE_SUPERSCRIPT to Mark("<sup>", "</sup>"),
        TextStyleSpan.FLAG_STYLE_MARKED to Mark("=="),
        TextStyleSpan.FLAG_STYLE_STRIKE to Mark("~~"),
        TextStyleSpan.FLAG_STYLE_BOLD to Mark("**"),
        TextStyleSpan.FLAG_STYLE_ITALIC to Mark("*"),
    )

    @JvmStatic fun raw(value: CharSequence?): String {
        if (value !is Spanned) return value?.toString().orEmpty()
        val text = if (value.getSpans(0, value.length, QuoteSpan.QuoteButtonNewLineSpan::class.java).isEmpty()) {
            value
        } else QuoteSpan.stripNewlineHacks(value) as Spanned
        val spans = text.getSpans(0, text.length, Any::class.java).filter {
            it is TextStyleSpan || it is URLSpanReplacement || it is QuoteSpan
        }
        val source = text.toString()
        if (spans.isEmpty()) return source
        val edges = sortedSetOf(0, text.length)
        for (span in spans) {
            edges.add(text.getSpanStart(span))
            edges.add(text.getSpanEnd(span))
        }
        // Telegram splits a bold run into three runs when italic is added in its middle.
        // Keep common outer delimiters open instead of emitting adjacent **...****...**.
        val out = StringBuilder()
        var open = emptyList<Mark>()
        fun transition(next: List<Mark>) {
            var keep = 0
            while (keep < minOf(open.size, next.size) && open[keep] == next[keep]) keep++
            for (i in open.lastIndex downTo keep) out.append(open[i].close)
            for (i in keep until next.size) out.append(next[i].open)
            open = next
        }
        for ((start, end) in edges.zipWithNext()) {
            var flags = 0
            var link: String? = null
            var quoted = false
            for (span in spans) {
                if (text.getSpanStart(span) > start || text.getSpanEnd(span) < end) continue
                when (span) {
                    is TextStyleSpan -> flags = flags or span.styleFlags
                    is URLSpanReplacement -> {
                        flags = flags or (span.textStyleRun?.flags ?: 0)
                        link = span.url
                    }
                    is QuoteSpan -> quoted = true
                }
            }
            val body = source.substring(start, end)
            val marks = mutableListOf<Mark>()
            // Conceal the destination too, even when a code run suppresses other styles.
            if (flags and SPOILER_FLAGS != 0) marks += spoiler
            link?.takeIf { it.isNotBlank() }?.let { url ->
                val dest = url.replace("<", "%3C").replace(">", "%3E").replace("\n", "%0A")
                marks += Mark("[", if (dest.any { it in " ()" }) "](<$dest>)" else "]($dest)")
            }
            if (flags and CODE_FLAGS != 0) {
                val longest = ticks.findAll(body).maxOfOrNull { it.value.length } ?: 0
                val fence = "`".repeat(longest + 1)
                val pad = if (body.startsWith('`') || body.endsWith('`')) " " else ""
                marks += Mark(fence + pad, pad + fence)
            } else {
                for ((mask, mark) in styles) if (flags and mask != 0) marks += mark
            }
            if (quoted && (start == 0 || source[start - 1] == '\n')) out.append("> ")
            transition(marks)
            for (i in start until end) {
                out.append(source[i])
                if (quoted && source[i] == '\n' && i + 1 < end) out.append("> ")
            }
        }
        transition(emptyList())
        return out.toString()
    }

    private val ticks = Regex("`+")
}

internal const val CODE_FLAGS = TextStyleSpan.FLAG_STYLE_MONO or TextStyleSpan.FLAG_STYLE_CODE
