package io.github.baba983.nativedo.chat

import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.model.ChatChannel
import io.github.baba983.nativedo.core.model.ChatLastMessage
import io.github.baba983.nativedo.core.model.ChatMembership
import io.github.baba983.nativedo.core.model.ChatMessage
import io.github.baba983.nativedo.core.model.ChatReplyTarget
import io.github.baba983.nativedo.core.model.ChatUser
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.network.toEmojiCatalog
import org.telegram.ui.Cells.DialogCell
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Maps chat models onto the Telegram shapes the stock cells consume, exactly as
 * [io.github.baba983.nativedo.topic.DiscourseRows] maps a topic's. A channel is a
 * [DialogCell.CustomDialog] row and a message is a [Post] the shared post->bubble bridge
 * ([io.github.baba983.nativedo.topic.DiscourseRows.postMessage]) turns into a `ChatMessageCell`.
 *
 * <p>Nothing here decides what the UI does; both sides are plain data holders, so this is a
 * translation and not a seam.</p>
 */
object ChatRows {

    /**
     * One channel as a chat-list row: its title, its last message's own text, when that message
     * arrived and the reader's unread count. A direct message is named after the people in it; a
     * channel the reader has not joined says so in the second line rather than pretending to be an
     * ongoing conversation.
     */
    @JvmStatic
    fun channelRow(channel: ChatChannel): DialogCell.CustomDialog {
        val row = DialogCell.CustomDialog()
        row.id = (channel.id and 0x7fffffffL).toInt()
        row.name = title(channel)
        row.message = lastMessageLine(channel)
        row.date = epochSeconds(channel.lastMessage?.createdAt)
        row.unread_count = channel.unreadCount
        row.pinned = false
        row.muted = channel.currentUserMembership?.muted == true
        return row
    }

    /**
     * [channel] with [message] as its newest message, the way a live arrival moves its row; an
     * older or repeated message (a replay after a reconnect) leaves it as it was.
     */
    @JvmStatic
    fun withLastMessage(channel: ChatChannel, message: ChatMessage): ChatChannel {
        val current = channel.lastMessage
        if (current != null && message.id <= current.id) return channel
        return channel.copy(
            lastMessage = ChatLastMessage(
                id = message.id,
                message = message.message,
                cooked = message.cooked,
                createdAt = message.createdAt,
                user = message.user,
            ),
        )
    }

    /** [channel] with [other]'s newest message when that one is newer: two reads of one channel. */
    @JvmStatic
    fun withNewerMessageOf(channel: ChatChannel, other: ChatChannel): ChatChannel {
        val message = other.lastMessage ?: return channel
        val current = channel.lastMessage
        return if (current != null && message.id <= current.id) channel else channel.copy(lastMessage = message)
    }

    @JvmStatic
    fun withMembership(channel: ChatChannel, membership: ChatMembership): ChatChannel =
        channel.copy(currentUserMembership = membership)

    /** A direct message's title is its people, display names first; a public channel keeps its own. */
    @JvmStatic
    fun title(channel: ChatChannel): String {
        if (!channel.isDirectMessage || channel.directMessageUsers.isEmpty()) return channel.title
        return channel.directMessageUsers.joinToString("、") { it.name.ifBlank { it.username } }
    }

    /**
     * Whose photo the row draws: the other person in a direct message. A public channel has no
     * photo of its own here, so it draws its title's initials, as Telegram draws a group without one.
     */
    @JvmStatic
    fun avatarUser(channel: ChatChannel): ChatUser? =
        if (channel.isDirectMessage && !channel.isGroupMessage && channel.membershipsCount <= 2) {
            channel.directMessageUsers.singleOrNull()?.takeIf { it.username.isNotBlank() }
        } else {
            null
        }

    private fun lastMessageLine(channel: ChatChannel): String {
        val last = channel.lastMessage
        if (last != null) {
            // In a direct message the row is already named after the other person.
            val who = if (channel.isDirectMessage) "" else last.user?.username.orEmpty()
            val text = last.message.ifBlank { last.excerpt.ifBlank { plainText(last.cooked) } }
            return when {
                who.isNotEmpty() && text.isNotEmpty() -> "$who: $text"
                text.isNotEmpty() -> text
                else -> joinedLine(channel)
            }
        }
        return joinedLine(channel)
    }

    private fun joinedLine(channel: ChatChannel): String = when {
        channel.isJoined -> "已加入"
        channel.canJoin -> "未加入，点一下加入"
        else -> channel.status.ifBlank { "频道" }
    }

    private fun plainText(cooked: String): String =
        cooked.replace(Regex("<[^>]+>"), "").replace("&nbsp;", " ").trim()

    /**
     * One message as the [Post] the shared bubble bridge reads: its own cooked body, its author and
     * when the site says it arrived. Nothing is derived from the raw markdown.
     */
    @JvmStatic
    fun post(message: ChatMessage): Post = Post(
        id = message.id,
        authorUsername = message.user?.username.orEmpty(),
        authorDisplayName = message.user?.name.orEmpty(),
        authorAvatarTemplate = message.user?.avatarTemplate.orEmpty(),
        createdAt = message.createdAt,
        cookedHtml = message.cooked,
        reactions = message.reactions,
        currentUserReaction = message.reactions.firstOrNull { it.reacted }?.id,
    )

    /** The site's emoji pictures by name, from the catalog the app already keeps. */
    @JvmStatic
    fun emojiCatalog(container: AppContainer): Map<String, String> =
        container.emojiCatalogStore.groups.value.toEmojiCatalog()

    /** The message [message] answers, as the snapshot the reply preview draws. */
    @JvmStatic
    fun replyTarget(target: ChatReplyTarget): Post = Post(
        id = target.id,
        authorUsername = target.user?.username.orEmpty(),
        authorDisplayName = target.user?.name.orEmpty(),
        authorAvatarTemplate = target.user?.avatarTemplate.orEmpty(),
        cookedHtml = target.cooked,
    )

    /** Discourse sends ISO-8601; upstream's cells want whole seconds. */
    @JvmStatic
    fun epochSeconds(isoDate: String?): Int {
        if (isoDate.isNullOrEmpty()) {
            return (System.currentTimeMillis() / 1000L).toInt()
        }
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        val parsed: Date? = format.parse(isoDate, ParsePosition(0))
        return if (parsed == null) {
            (System.currentTimeMillis() / 1000L).toInt()
        } else {
            (parsed.time / 1000L).toInt()
        }
    }
}
