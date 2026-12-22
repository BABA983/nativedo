package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.PostBoost

/**
 * discourse-boosts on a post: the short notes readers leave on it, and the rules the site writes
 * them under.
 *
 * <p>[PostBoosts] draws them, as the web client does, as small bubbles under the post.</p>
 */
object DiscourseBoosts {

    /** The plugin's own limits (`Boost::MAX_VISIBLE_LENGTH`, `MAX_EMOJI`). */
    const val MAX_VISIBLE_LENGTH = 16
    const val MAX_EMOJI = 5

    /** The class of the rule that holds the boosts' place at the end of a body; see [PostBoosts]. */
    const val MARKER_CLASS = "nativedo-boosts"

    /** Ends a boosted post's body with the boosts' place, so even a post that is only a poll has one. */
    @JvmStatic
    fun marker(post: Post): String = if (post.boosts.isEmpty()) "" else "<hr class=\"$MARKER_CLASS\">"

    /** The reader's own boost on [post], which is the one they may take back, or null. */
    @JvmStatic
    fun own(post: Post, username: String?): PostBoost? =
        post.boosts.firstOrNull { boost -> boost.canDelete && boost.username.equals(username, ignoreCase = true) }

    /**
     * Whether [raw] fits the site's rules before it is sent, counting what the site counts: each
     * `:shortcode:` and each grapheme is one visible character, and shortcodes and Unicode emoji
     * are the emoji. The site checks again; this only spares the reader a refused write.
     */
    @JvmStatic
    fun problem(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return "Boost 不能为空"
        val shortcodes = Regex(":[a-z0-9_+\\-]+:")
        var visible = 0
        var emoji = shortcodes.findAll(text).count()
        // The site stands an object replacement character in for each shortcode, as here.
        val rest = shortcodes.replace(text) { "￼" }
        val graphemes = java.text.BreakIterator.getCharacterInstance()
        graphemes.setText(rest)
        var start = graphemes.first()
        var end = graphemes.next()
        while (end != java.text.BreakIterator.DONE) {
            val cluster = rest.substring(start, end)
            visible++
            if (cluster != "￼" && cluster.codePoints().anyMatch { Character.getType(it) == Character.OTHER_SYMBOL.toInt() }) {
                emoji++
            }
            start = end
            end = graphemes.next()
        }
        return when {
            visible > MAX_VISIBLE_LENGTH -> "Boost 最多 $MAX_VISIBLE_LENGTH 个字"
            emoji > MAX_EMOJI -> "Boost 最多 $MAX_EMOJI 个表情"
            else -> null
        }
    }
}
