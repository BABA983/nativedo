package io.github.baba983.nativedo.core.model

/**
 * Something the reader began writing on the web, as the site keeps it. [data] is the web composer's
 * own JSON; the fields below are what this app reads out of it, and saving the draft again changes
 * only those.
 */
data class SiteDraft(
    val key: String,
    /** Goes up with every save; the site refuses a save or a removal that names an older one. */
    val sequence: Long,
    val data: String,
    val savedAt: String = "",
    /** The topic a reply or an edit belongs to, or 0. */
    val topicId: Long = 0,
    val topicTitle: String = "",
    val action: String = "",
    val raw: String = "",
    val title: String = "",
    val categoryId: Int? = null,
    val tags: List<Tag> = emptyList(),
    val recipients: String = "",
    /** The post being edited, or answered. */
    val postId: Long = 0,
    /** The markdown an edit was written over. */
    val originalText: String = "",
) {
    val isNewTopic: Boolean get() = key.startsWith("new_topic")
    val isPrivateMessage: Boolean get() = key.startsWith("new_private_message")
    val isReply: Boolean get() = topicId > 0 && action == "reply"
    val isEdit: Boolean get() = topicId > 0 && action == "edit" && postId > 0

    /** The same draft as the reader left it in this app's form. */
    fun withForm(title: String, raw: String, categoryId: Int?, tags: List<Tag>, recipients: String): SiteDraft =
        copy(title = title, raw = raw, categoryId = categoryId, tags = tags, recipients = recipients)
}
