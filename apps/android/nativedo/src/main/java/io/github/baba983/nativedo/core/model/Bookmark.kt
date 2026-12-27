package io.github.baba983.nativedo.core.model

/**
 * One post this reader bookmarked, as the site lists it.
 *
 * <p>A bookmark is a post, not a topic: the list carries the topic the post is in and the post's own
 * floor inside it, which is where a tap on the row goes. The list also holds whole topics and chat
 * messages, whose `bookmarkable_id` in [postId] is no post's: a row is removed by its own [id].</p>
 */
data class Bookmark(
    val id: Long,
    val topicId: Long,
    val postId: Long,
    val postNumber: Int,
    val title: String,
    val excerpt: String = "",
    val createdAt: String = "",
    val authorUsername: String = "",
    val authorDisplayName: String = "",
    val authorAvatarTemplate: String = "",
    /** The note the reader gave the bookmark; a write that leaves it out erases it. */
    val name: String = "",
    /** When the site reminds the reader, or blank. */
    val reminderAt: String = "",
) {
    fun withDetails(note: String, at: String): Bookmark = copy(name = note, reminderAt = at)
}
