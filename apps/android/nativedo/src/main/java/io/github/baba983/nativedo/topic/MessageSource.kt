package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.model.CategorySummary
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.TopicDetail
import java.security.MessageDigest
import org.jsoup.Jsoup

/** Only the addressed author can receive this excerpt. Never persist the excerpt in the draft key. */
class MessageSource private constructor(
    val author: String,
    val topicTitle: String,
    val number: Int,
    val excerpt: String,
    val topicId: Long,
    private val postId: Long,
    private val selected: Boolean,
) {
    val title = "关于「$topicTitle」第 $number 楼"
    val draftId: String = "$topicId:$number:$postId:$selected:" +
        MessageDigest.getInstance("SHA-256").digest(excerpt.toByteArray()).joinToString("") { "%02x".format(it) }

    fun body(baseUrl: String, recipient: String, raw: String): String {
        require(author.equals(recipient, true))
        val text = excerpt.replace(Regex("(?i)\\[(?=/?quote\\b)"), "&#91;")
        return "[quote=\"$author, post:$number, topic:$topicId\"]\n$text\n[/quote]\n\n" +
            "${baseUrl.trimEnd('/')}/t/$topicId/$number\n\n$raw"
    }

    companion object {
        @JvmStatic fun from(topic: TopicDetail?, categories: Map<Int, CategorySummary>, post: Post,
                            reader: String, selection: String?): MessageSource? {
            val number = post.postNumber ?: return null
            val author = post.authorUsername
            if (topic == null || topic.id <= 0 || topic.archetype != "regular" || topic.fromCache ||
                topic.categoryId <= 0 || post.fromCache || !post.visibleRegularPost || post.isDeleted ||
                post.canRevealHidden || post.yours || post.actionCode.isNotBlank() || number <= 0 || post.id <= 0 ||
                reader.isBlank() || author.equals(reader, true) || !author.matches(Regex("[\\p{L}\\p{N}_.-]+"))) return null
            var id: Int? = topic.categoryId
            val visited = mutableSetOf<Int>()
            while (id != null) {
                val category = categories[id] ?: return null
                if (!visited.add(id) || category.readRestricted != false) return null
                id = category.parentCategoryId
            }
            val text = selection ?: Jsoup.parse(post.cookedHtml).apply {
                select("details, .spoiler, .spoiled, [hidden], aside.quote").remove()
            }.text().take(300)
            if (text.isBlank()) return null
            return MessageSource(author, topic.title, number, text.trim(),
                topic.id, post.id, selection != null)
        }
    }
}
