package io.github.baba983.nativedo.feature.chat.data

import io.github.baba983.nativedo.core.model.ChatChannel
import io.github.baba983.nativedo.core.model.ChatChannelPage
import io.github.baba983.nativedo.core.model.ChatMembership
import io.github.baba983.nativedo.core.model.ChatMessagePage
import io.github.baba983.nativedo.core.model.ChatMyChannels
import io.github.baba983.nativedo.core.model.UploadedFile
import io.github.baba983.nativedo.core.network.DiscourseApiClient
import io.github.baba983.nativedo.core.network.DiscourseUploadType
import java.io.File

/**
 * The reader's chat channels - public category channels and direct messages - and their messages,
 * over the chat API routes (see `contracts/discourse/endpoints.md`). Once open, a direct message is
 * read and written exactly as a public channel is.
 *
 * <p>Every call carries the session - there is nothing public about a chat channel to a signed-out
 * app - and every failure is kept as the site's own distinction (a challenge, a refusal, an outage)
 * so a screen can say which one it was rather than showing a blank list.</p>
 */
class ChatRepository(
    private val client: DiscourseApiClient,
) {
    /**
     * One page of public channels from [offset]. The site sends a `loadMoreUrl` cursor on every
     * page, so the end of the list is a page with no new channel, not a missing cursor.
     *
     * <p>A failure keeps the session layer's own meaning (a challenge, a lost session, a refusal, a
     * rate limit, an outage) and additionally separates the two the reader can act on differently:
     * [ChatChannelsUnavailableException] when the site has no chat channel API at all, and
     * [ChatChannelsMalformedException] when the answer was not channel data.</p>
     */
    suspend fun channels(offset: Int, limit: Int = 25): Result<ChatChannelPage> =
        runCatching { client.fetchChatChannels(offset = offset, limit = limit) }
            .recoverCatching { error -> throw error.classifiedChatChannelFailure() }

    /** One channel, with the reader's membership and the live-update seeds. */
    suspend fun channel(channelId: Long): Result<ChatChannel> =
        runCatching { client.fetchChatChannel(channelId) }

    /**
     * One window of messages. With no [targetMessageId] the site answers the newest window;
     * a target without direction is included, whereas `past`/`future` exclude the target.
     */
    suspend fun messages(
        channelId: Long,
        pageSize: Int = 50,
        targetMessageId: Long? = null,
        direction: String? = null,
        fetchFromLastRead: Boolean? = null,
    ): Result<ChatMessagePage> = runCatching {
        client.fetchChatMessages(
            channelId = channelId,
            pageSize = pageSize,
            targetMessageId = targetMessageId,
            direction = direction,
            fetchFromLastRead = fetchFromLastRead,
        )
    }

    /** The reader's direct messages and followed channels, with their unread counts. */
    suspend fun myChannels(): Result<ChatMyChannels> =
        runCatching { client.fetchMyChatChannels() }

    /** The direct message with [username], the existing one when there is one. */
    suspend fun directMessage(username: String): Result<ChatChannel> =
        runCatching { client.openDirectMessage(username) }

    /** Joins the channel; the site decides whether this reader may. */
    suspend fun join(channelId: Long): Result<ChatMembership> =
        runCatching { client.joinChatChannel(channelId) }

    /**
     * Sends one message and answers the id the site accepted. The write is never replayed by this
     * repository: the caller reads the accepted id back through [messages]. [uploadIds] are uploads
     * this reader already sent to the site through [upload]; the site enforces that they belong to
     * this reader and that the channel allows uploads, and [message] may be blank when there are
     * uploads.
     */
    suspend fun react(channelId: Long, messageId: Long, emoji: String, add: Boolean): Result<Unit> =
        runCatching { client.reactChatMessage(channelId, messageId, emoji, add) }

    suspend fun edit(channelId: Long, messageId: Long, message: String): Result<Unit> =
        runCatching { client.editChatMessage(channelId, messageId, message) }

    suspend fun report(channelId: Long, messageId: Long, reasonId: Int, message: String?): Result<Unit> =
        runCatching { client.reportChatMessage(channelId, messageId, reasonId, message) }

    suspend fun delete(channelId: Long, messageId: Long): Result<Unit> =
        runCatching { client.deleteChatMessage(channelId, messageId) }

    suspend fun send(
        channelId: Long,
        message: String,
        inReplyToId: Long? = null,
        stagedId: String? = null,
        uploadIds: List<Long> = emptyList(),
    ): Result<Long> = runCatching {
        client.createChatMessage(
            channelId = channelId,
            message = message,
            inReplyToId = inReplyToId,
            stagedId = stagedId,
            uploadIds = uploadIds,
        )
    }

    /**
     * Uploads one file for a chat message (`upload_type=chat-composer`) and answers the upload the
     * site accepted. The id it carries is what [send] references through `upload_ids`; the site
     * checks ownership again on the message write, so an upload alone sends nothing.
     *
     * <p>[filename] is the name the site records for the upload. A picker's file is copied into the
     * cache under a name of our own making, so a caller that knows the reader's own name passes it
     * here rather than letting the copy's name become the file's name on the site.</p>
     */
    suspend fun upload(
        file: File,
        mimeType: String?,
        onProgress: (Float) -> Unit = {},
        filename: String = file.name,
    ): Result<UploadedFile> = runCatching {
        client.uploadFile(
            file = file,
            mimeType = mimeType,
            onProgress = onProgress,
            uploadType = DiscourseUploadType.ChatComposer,
            filename = filename,
        )
    }

    /** Mutes or unmutes the channel for this reader. */
    suspend fun mute(channelId: Long, muted: Boolean): Result<ChatMembership> =
        runCatching { client.muteChatChannel(channelId, muted) }

    /** Advances the reader's last-read position in the channel to [messageId]. */
    suspend fun markRead(channelId: Long, messageId: Long): Result<Unit> =
        runCatching { client.markChatChannelRead(channelId, messageId) }
}
