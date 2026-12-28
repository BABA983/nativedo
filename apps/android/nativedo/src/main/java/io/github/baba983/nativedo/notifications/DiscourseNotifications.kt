package io.github.baba983.nativedo.notifications

import android.net.Uri
import io.github.baba983.nativedo.core.model.NotificationItem
import io.github.baba983.nativedo.core.web.resolveSameOrigin
import java.time.Instant
import org.telegram.ui.Cells.DialogCell

/**
 * Maps the site's in-app notification onto the row upstream's list draws, the way
 * [io.github.baba983.nativedo.topic.DiscourseRows] maps a topic onto one: a list row is a title,
 * a line under it and a date, and once the site's fields are in those three places the row is
 * upstream's own cell and nothing of ours.
 *
 * <p>The site says who did it in the payload's `data`, not in `user_id` (which is the reader the
 * notification was addressed to) - the reader's own notification list is one page of "someone did
 * something in this topic", newest first.</p>
 */
object DiscourseNotifications {

    /** Whether a tap has somewhere to go. */
    fun hasDestination(item: NotificationItem): Boolean = sitePath(item, "") != null

    fun destination(item: NotificationItem, reader: String, baseUrl: String): String? =
        sitePath(item, reader)?.let { resolveSameOrigin(it, baseUrl)?.toString() }

    /**
     * The same target for a list row and a shade tap. Missing anchors mean the topic or channel.
     */
    private fun sitePath(item: NotificationItem, reader: String): String? = when {
        item.topicId > 0 -> "t/${item.topicId}" + (item.postNumber?.takeIf { it > 0 }?.let { "/$it" } ?: "")
        item.chatChannelId > 0 -> buildString {
            append("chat/c/-/${item.chatChannelId}")
            if (item.chatThreadId > 0) append("/t/${item.chatThreadId}")
            if (item.chatMessageId > 0) append("/${item.chatMessageId}")
        }
        item.type == 12 && item.badgeId > 0 ->
            "badges/${item.badgeId}/${item.badgeSlug.ifEmpty { "-" }}?username=$reader"
        item.type in FOLLOWS && item.actorUsername.isNotEmpty() -> "u/${item.actorUsername}"
        item.type == 19 -> "u/$reader/notifications/likes-received?acting_username=${item.actorUsername}"
        item.type == 39 -> "u/$reader/notifications/links?acting_username=${item.actorUsername}"
        item.type == 16 && item.groupName.isNotEmpty() ->
            "u/$reader/messages/group/${Uri.encode(item.groupName)}"
        item.type == 22 && item.groupName.isNotEmpty() -> "g/${Uri.encode(item.groupName)}"
        item.type == 23 -> "u/$reader/messages"
        // The site writes this one absolute or from its root.
        item.type == 24 && item.url.isNotEmpty() -> item.url.removePrefix("/")
        else -> null
    }

    /** Someone took an invitation, or started following the reader: the row is about the person. */
    private val FOLLOWS = setOf(8, 800)

    /**
     * The same notification, read. A row's read state is the single `unread_count` it draws, and
     * [NotificationItem] is immutable, so a success swaps the row for this copy rather than
     * mutating the one the list holds.
     */
    fun markedRead(item: NotificationItem): NotificationItem = item.copy(isRead = true)

    /**
     * One notification as a row: the topic it is about as the title, who did what under it, when the
     * site sent it, and the row's own unread badge while it is unread.
     */
    fun row(item: NotificationItem): DialogCell.CustomDialog {
        val what = action(item)
        val who = actor(item)
        val row = DialogCell.CustomDialog()
        // A row without a topic has no topic id to draw a picture for, and two rows still have to
        // differ: the notification's own id is what is left.
        row.id = ((if (item.topicId > 0) item.topicId else item.id) and 0x7fffffff).toInt()
        // The title is what it is about; a row about nothing but a person is named by them.
        row.name = item.title.ifEmpty { item.chatTitle.ifEmpty { who.ifEmpty { what } } }
        row.message = when {
            who.isNotEmpty() && who != row.name -> "$who · $what"
            what != row.name -> what
            else -> ""
        }
        row.date = epochSeconds(item.createdAt)
        row.unread_count = if (item.isRead) 0 else 1
        return row
    }

    /**
     * Who the notification is about, with the count when the site folded several people into one.
     * Some types name the reader themself, or nobody.
     */
    private fun actor(item: NotificationItem): String {
        if (item.type in NO_ACTOR) return ""
        val who = item.actorName.ifEmpty { item.actorUsername }
        return if (who.isNotEmpty() && item.count > 1 && item.type in COUNTS_PEOPLE) {
            "$who 等 ${item.count} 人"
        } else {
            who
        }
    }

    private val NO_ACTOR = setOf(12, 16, 18, 20, 21, 22, 23, 24, 26, 27, 37, 38, 41, 42)
    private val COUNTS_PEOPLE = setOf(5, 25, 43)

    /**
     * What happened, in the reader's own words. The site's notification types are its own numbers
     * (see contracts/discourse/endpoints.md); a type this client does not know - a plugin's - is
     * something happened rather than nothing.
     */
    private fun action(item: NotificationItem): String = when (item.type) {
        1 -> "提到了你"
        2 -> if (item.consolidatedCount > 1) "有 ${item.consolidatedCount} 条新回复" else "回复了你"
        3 -> "引用了你的帖子"
        4 -> "编辑了你的帖子"
        5 -> "赞了你的帖子"
        6 -> if (item.consolidatedCount > 1) "有 ${item.consolidatedCount} 条新私信" else "发来了私信"
        7 -> "邀请你加入私信"
        8 -> "接受了你的邀请"
        9 -> if (item.consolidatedCount > 1) "有 ${item.consolidatedCount} 条新回复" else "发了新回复"
        10 -> "移动了你的帖子"
        11 -> "链接了你的帖子"
        12 -> if (item.badgeName.isEmpty()) "获得了徽章" else "获得了徽章「${item.badgeName}」"
        13 -> "邀请你加入话题"
        14 -> when (item.message) {
            "solved.accepted_notification" -> "采纳了你的回复"
            "solved.topic_solved_notification" -> "话题有了解决方案"
            else -> "有新动态"
        }
        15 -> if (item.groupName.isEmpty()) "提到了你所在的群组" else "提到了 @${item.groupName}"
        16 -> if (item.groupName.isEmpty()) "有新的群组私信" else "${item.groupName} 的收件箱里有 ${item.count} 条私信"
        17, 801 -> "发了新话题"
        18 -> "话题提醒"
        19 -> "赞了你的 ${item.count} 个帖子"
        20 -> "你的帖子已通过审核"
        21 -> "你的提交已通过审核"
        22 -> if (item.groupName.isEmpty()) "你已加入群组" else "你已加入群组 ${item.groupName}"
        23 -> if (item.groupName.isEmpty()) "有人申请加入群组" else "${item.count} 人申请加入 ${item.groupName}"
        24 -> "书签提醒"
        25 -> "回应了你的帖子"
        26 -> "你在这个话题投的票已退回"
        27 -> "日程提醒"
        28 -> "邀请你参加日程"
        29 -> "在聊天里提到了你"
        32 -> "在聊天里提到了你所在的群组"
        30 -> "给你发了聊天消息"
        31 -> "邀请你加入频道"
        33 -> "在聊天里引用了你"
        34 -> "指派给你"
        35 -> "在你回答的问题下评论了"
        36, 802 -> "发了新帖子"
        37 -> "站点有新功能"
        38 -> "站点管理有新建议"
        39 -> "在 ${item.count} 处链接了你的帖子"
        40 -> "在你关注的聊天讨论里回复了"
        41, 42 -> "站点有功能变更"
        43 -> when {
            item.count > 1 -> "Boost 了你的帖子"
            item.boostRaw.isNotEmpty() -> "Boost 了你的帖子：${item.boostRaw}"
            else -> "Boost 了你的帖子"
        }
        44 -> "建议修改你的帖子"
        45 -> "采纳了你的修改建议"
        800 -> "关注了你"
        900 -> "圈子里有新动态"
        1000 -> "邀请你进入直播间"
        else -> "有新动态"
    }

    /** The site dates a notification with an ISO-8601 instant; an unreadable one is dated now. */
    private fun epochSeconds(timestamp: String): Int =
        runCatching { Instant.parse(timestamp).epochSecond.toInt() }
            .getOrDefault((System.currentTimeMillis() / 1000L).toInt())
}
