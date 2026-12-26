// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.text.Editable
import android.text.Spanned
import android.text.style.ImageSpan
import android.util.LruCache
import android.view.inputmethod.BaseInputConnection
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.html.resolvePostImageUrl
import io.github.baba983.nativedo.core.model.MentionCandidate
import io.github.baba983.nativedo.core.network.toEmojiCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.telegram.ui.Components.EditTextCaption
import org.telegram.ui.Components.TextStyleSpan

private val shortcode = Regex(":([a-zA-Z0-9_+.-]+):")
private val delimiters = Regex("`+|^ {0,3}~{3,}", RegexOption.MULTILINE)
private val url = Regex("(?:https?://|upload://)\\S+", RegexOption.IGNORE_CASE)

/** Include unfinished code while typing, not only well-formed Markdown at submit time. */
internal fun protectedRanges(text: CharSequence): List<IntRange> = buildList {
    var opening = -1
    var marker = ""
    for (match in delimiters.findAll(text)) {
        val start = match.range.first
        val run = match.value.trimStart()
        if (opening < 0) {
            if (text.getOrNull(start - 1) == '\\') continue
            opening = start
            marker = run
        } else if (run == marker || marker.length >= 3 && run.startsWith(marker)) {
            add(opening..match.range.last)
            opening = -1
        }
    }
    if (opening >= 0) add(opening until text.length)
    for (match in url.findAll(text)) add(match.range)
    if (text is Spanned) {
        for (span in text.getSpans(0, text.length, TextStyleSpan::class.java)) {
            if (span.styleFlags and CODE_FLAGS != 0) add(text.getSpanStart(span) until text.getSpanEnd(span))
        }
    }
}

/** The editable always retains :name:. Only the display span is replaced when the file arrives. */
internal class ComposerShortcodes(
    private val field: EditTextCaption,
    private val container: AppContainer,
    private val scope: CoroutineScope,
    private val panel: DiscourseMentionsPanel,
    private val catalogReady: () -> Unit,
) {
    private class Picture(drawable: BitmapDrawable, val name: String) : ImageSpan(drawable)

    private var catalog = emptyMap<String, String>()
    private var loading = false
    private val pictures = LruCache<String, Bitmap>(64)
    private val pending = mutableSetOf<String>()
    private val failed = mutableSetOf<String>()
    private var deleteFrom = -1
    private var deferred = false

    fun candidates(query: String): List<MentionCandidate> = catalog.keys.asSequence()
        .filter { it.startsWith(query, ignoreCase = true) }
        .take(20)
        .map { name ->
            request(name)
            MentionCandidate(name, ":$name:")
        }.toList()

    fun bitmap(name: String): Bitmap? = pictures.get(name)

    fun selectionChanged() {
        val cursor = field.selectionStart
        val text = field.text ?: return
        if (cursor !in 0..text.length || cursor != field.selectionEnd) return
        // A tap normally respects ImageSpan, but an IME can position its cursor by UTF-16 index.
        for (span in text.getSpans(cursor, cursor, Picture::class.java)) {
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            if (cursor > start && cursor < end) {
                field.setSelection(if (cursor - start < end - cursor) start else end)
                return
            }
        }
        if (deferred) render()
    }

    fun spanRemoved() {
        if (deferred && BaseInputConnection.getComposingSpanStart(field.text) < 0) render()
    }

    fun beforeChange(text: CharSequence?, start: Int, count: Int, after: Int) {
        deleteFrom = -1
        if (text !is Spanned || count != 1 || after != 0 || field.selectionStart != start + 1 ||
            field.selectionEnd != start + 1 || text[start] != ':' || catalog.isEmpty()) return
        val first = text.lastIndexOf(':', start - 1)
        if (first < 0 || text.subSequence(first + 1, start).toString() !in catalog) return
        if (protectedRanges(text).none { it.first <= start && it.last >= first } &&
            text.getOrNull(first - 1) != '\\') deleteFrom = first
    }

    fun afterChange(text: Editable) {
        // Hardware DEL respects ReplacementSpan. Some IMEs delete just the final colon.
        val from = deleteFrom
        deleteFrom = -1
        if (from >= 0 && field.selectionStart > from) {
            text.delete(from, field.selectionStart)
            return
        }
        render()
    }

    fun render() {
        val text = field.text ?: return
        deferred = false
        val old = text.getSpans(0, text.length, Picture::class.java).toMutableSet()
        if (':' !in text && old.isEmpty()) return
        if (catalog.isEmpty() && !loading) {
            val kept = container.emojiCatalogStore.groups.value
            if (kept.isNotEmpty()) catalog = kept.toEmojiCatalog() else {
                loading = true
                scope.launch(Dispatchers.Main) {
                    val groups = runCatching { container.discourseApiClient.fetchEmojiCatalog() }.getOrNull()
                    loading = false
                    if (!groups.isNullOrEmpty()) {
                        catalog = groups.toEmojiCatalog()
                        render()
                        catalogReady()
                    }
                }
            }
        }
        val protected = protectedRanges(text)
        val composingStart = BaseInputConnection.getComposingSpanStart(text)
        val composingEnd = BaseInputConnection.getComposingSpanEnd(text)
        for (match in shortcode.findAll(text)) {
            val name = match.groupValues[1]
            val start = match.range.first
            val end = match.range.last + 1
            if (name !in catalog || text.getOrNull(start - 1) == '\\' ||
                protected.any { it.first < end && it.last >= start }) continue
            if (start < composingEnd && end > composingStart ||
                field.selectionStart in start + 1 until end || field.selectionEnd in start + 1 until end) {
                // Don't move a selection or obscure live IME composition when a late image lands.
                deferred = true
                continue
            }
            val existing = old.firstOrNull {
                it.name == name && text.getSpanStart(it) == start && text.getSpanEnd(it) == end
            }
            if (existing != null) {
                old.remove(existing)
                continue
            }
            val bitmap = bitmap(name)
            if (bitmap == null) {
                request(name)
                continue
            }
            val size = field.lineHeight
            val drawable = BitmapDrawable(field.resources, bitmap).apply { setBounds(0, 0, size, size) }
            text.setSpan(Picture(drawable, name), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        old.forEach(text::removeSpan)
    }

    private fun request(name: String) {
        val path = catalog[name]?.takeIf { it.isNotBlank() } ?: return
        if (bitmap(name) != null || name in failed || !pending.add(name)) return
        val url = resolvePostImageUrl(container.baseUrl, path)
        val size = field.lineHeight.coerceAtLeast(1)
        scope.launch(Dispatchers.Main) {
            val image = withContext(Dispatchers.IO) {
                val file = DiscourseReactionEmoji.cache(container.imageOkHttpClient, url) ?: return@withContext null
                val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return@withContext null
                Bitmap.createScaledBitmap(decoded, size, size, true)
            }
            pending.remove(name)
            if (image == null) failed.add(name) else {
                pictures.put(name, image)
                render()
                if (panel.isShowing) panel.refreshRows()
            }
        }
    }
}
