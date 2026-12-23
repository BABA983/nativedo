package io.github.baba983.nativedo.core.model

data class NotificationPage(
    val items: List<NotificationItem>,
    /**
     * The cursor the site issued for the next page in `load_more_notifications`, or null on the
     * last page. The site no longer answers offset pagination (it rejects an `offset`
     * parameter outright), so paging follows this cursor instead of counting rows.
     */
    val nextCursor: NotificationCursor?,
)

/** One page boundary in the site's own terms: the pair the next read must ask strictly after. */
data class NotificationCursor(
    val beforeCreatedAt: String,
    val beforeId: Long,
)

/**
 * One in-app notification, as the site sent it.
 *
 * [actorUsername] is the reader who caused it - the site's `data.display_username` and its
 * fallbacks, never `user_id`, which is the recipient. [count] is how many people the notification
 * stands for when the site consolidated several into one row, and [title] is the topic it is about,
 * empty for the types that have no topic (a badge, consolidated likes).
 */
data class NotificationItem(
    val id: Long,
    val type: Int,
    val isRead: Boolean,
    val createdAt: String,
    val topicId: Long = 0,
    val postNumber: Int? = null,
    val title: String = "",
    val actorUsername: String = "",
    val actorName: String = "",
    val actorAvatarTemplate: String = "",
    val secondUsername: String = "",
    val count: Int = 0,
    val badgeName: String = "",
    /** A boost notification's own text (discourse-boosts' `data.boost_raw`). */
    val boostRaw: String = "",
    val consolidatedCount: Int = 0,
    /** A plugin's own word for what happened, for the site's `custom` type. */
    val message: String = "",
    val groupName: String = "",
    val badgeId: Long = 0,
    val badgeSlug: String = "",
    /** The bookmarked thing's own page, for a reminder that is not about a topic. */
    val url: String = "",
    val chatChannelId: Long = 0,
    val chatMessageId: Long = 0,
    /** Set when the chat message is inside a thread, which its channel does not list. */
    val chatThreadId: Long = 0,
    /** Empty for a direct message, which the site names by its people instead. */
    val chatTitle: String = "",
)
