package io.github.baba983.nativedo.topic

/**
 * Discourse reactions as upstream's message chips.
 *
 * <p>Discourse names a reaction ("+1", "heart", "tieba_087"); upstream draws a chip from an
 * emoticon. The table below is read in both directions, so the reaction a chip stands for is the
 * one a tap toggles — an id upstream cannot draw as an emoji is shown as its own text.</p>
 */
object DiscourseReactions {

    private val glyphs = mapOf(
        "+1" to "\uD83D\uDC4D",
        "heart" to "\u2764",
        // Discourse's `laughing` is the squinting grin (U+1F606), not the open-eyed smile.
        "laughing" to "\uD83D\uDE06",
        "open_mouth" to "\uD83D\uDE2E",
        "clap" to "\uD83D\uDC4F",
        // Two different reactions, two different glyphs: the table is read back to find the id a
        // chip toggles, so an id that shares another's glyph would toggle the wrong one. Discourse's
        // `confetti_ball` is the confetti ball (U+1F38A), not the party popper (U+1F389).
        "confetti_ball" to "\uD83C\uDF8A",
        "tada" to "\uD83C\uDF89",
        "hugs" to "\uD83E\uDD17",
        // Unicode 17's distorted face (U+1FAEA), which the site draws; not the woozy face.
        "distorted_face" to "\uD83E\uDEEA",
        "eyes" to "\uD83D\uDC40",
        "rocket" to "\uD83D\uDE80",
        "thinking" to "\uD83E\uDD14",
    )

    fun emoticonOf(reactionId: String): String = glyphs[reactionId] ?: reactionId

    /** The reaction a chip stands for; a variation selector on the chip's glyph does not change it. */
    fun idOf(emoticon: String): String {
        val bare = emoticon.replace("\uFE0F", "")
        return glyphs.entries.firstOrNull { it.value == bare }?.key ?: emoticon
    }
}
