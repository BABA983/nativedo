package io.github.baba983.nativedo.core.model

/**
 * One Discourse chat channel (see `contracts/discourse/endpoints.md`): a public category channel
 * from `GET /chat/api/channels.json`, or one of the reader's direct-message channels from
 * `GET /chat/api/me/channels.json`. Both read, write and track the same way; a direct message
 * names its other members in [directMessageUsers] and has no category behind it.
 *
 * <p>[status] is the site's own `open` / `read_only` / `closed` / `archived`. Only `open` accepts a
 * new message, and only a channel the site says the reader may join ([canJoin]) offers to join -
 * everything else is a state the screen says out loud rather than a message that silently fails.</p>
 */
data class ChatChannel(
    val id: Long,
    val title: String,
    val slug: String = "",
    val description: String = "",
    /** The site's own channel status: `open`, `read_only`, `closed` or `archived`. */
    val status: String = "open",
    val membershipsCount: Int = 0,
    val lastMessage: ChatLastMessage? = null,
    /** The reader's own membership, or null when they have not joined. */
    val currentUserMembership: ChatMembership? = null,
    /** `meta.can_join_chat_channel`: the site's answer to whether this reader may join. */
    val canJoin: Boolean = false,
    /** `meta.message_bus_last_ids.channel_message_bus_last_id`, the live-update seed. */
    val channelMessageBusLastId: Long? = null,
    /** `meta.message_bus_last_ids.new_messages`, the new-messages channel seed. */
    val newMessagesBusLastId: Long? = null,
    /** `chatable_type == "DirectMessage"`: a private conversation rather than a category channel. */
    val isDirectMessage: Boolean = false,
    /** A group can still have just one other visible member. */
    val isGroupMessage: Boolean = false,
    /** A direct message's other members (the site leaves the reader out unless they are alone). */
    val directMessageUsers: List<ChatUser> = emptyList(),
    /** The reader's unread and mention counts, from `me/channels`' own `tracking`; zero when unknown. */
    val unreadCount: Int = 0,
    val mentionCount: Int = 0,
    /** `meta.can_delete_self` / `can_delete_others` / `user_silenced`; the write re-checks each. */
    val canDeleteSelf: Boolean = false,
    val canDeleteOthers: Boolean = false,
    val userSilenced: Boolean = false,
    /** `meta.can_flag`: whether messages here may be reported at all. */
    val canFlag: Boolean = false,
) {
    /** Whether the reader is a member; the site's own membership is the only source of this. */
    val isJoined: Boolean get() = currentUserMembership != null

    /** Whether the channel accepts new messages at all. */
    val isOpen: Boolean get() = status == "open"

    /**
     * Whether a message may be sent now: the reader is a member and the channel is open. The site
     * re-checks both on the write, so this only decides whether the composer is offered.
     */
    val canPost: Boolean get() = isJoined && isOpen

    /** Whether the channel is visible but not writable, which the composer explains rather than hides. */
    val isReadOnly: Boolean get() = isJoined && !isOpen
}

/** The channel's last message, as its own preview serializer answers it. */
data class ChatLastMessage(
    val id: Long,
    val message: String = "",
    val cooked: String = "",
    val createdAt: String = "",
    val user: ChatUser? = null,
    /** The site's own plain-text excerpt: what a list row shows when [message] is only a link. */
    val excerpt: String = "",
)

/** A chat participant, as the message and channel serializers carry one. */
data class ChatUser(
    val id: Long = 0L,
    val username: String,
    val name: String = "",
    val avatarTemplate: String = "",
)

/** The reader's own membership of one channel. */
data class ChatMembership(
    val following: Boolean = false,
    val lastReadMessageId: Long? = null,
    val muted: Boolean = false,
)

/**
 * The reader's own channels, from `GET /chat/api/me/channels.json`: the direct messages, newest
 * first, and the public channels they belong to, each with its unread and mention counts. The two
 * bus positions seed the list's live updates: `/chat/new-channel` and the reader's own
 * `/chat/user-tracking-state/{userId}`.
 */
data class ChatMyChannels(
    val directMessages: List<ChatChannel>,
    val publicChannels: List<ChatChannel>,
    val newChannelBusLastId: Long? = null,
    val userTrackingBusLastId: Long? = null,
)

/** One page of public channels plus the site's own `load_more_url` cursor. */
data class ChatChannelPage(
    val channels: List<ChatChannel>,
    val loadMoreUrl: String? = null,
)

/**
 * One chat message, from `GET /chat/api/channels/{id}/messages.json`. [cooked] is the site's own
 * rendered HTML - the client never cooks [message] itself - and [inReplyTo] carries the target's
 * excerpt and author when the message answers another one.
 */
data class ChatMessage @JvmOverloads constructor(
    val id: Long,
    val message: String = "",
    val cooked: String = "",
    val createdAt: String = "",
    val channelId: Long = 0L,
    val user: ChatUser? = null,
    val inReplyTo: ChatReplyTarget? = null,
    /**
     * The files attached to this message, from the message serializer's `has_many :uploads`. A
     * recorded voice message arrives here as one upload whose [ChatMessageUpload.extension] is an
     * audio extension; the screen renders an audio row and downloads it with the
     * session-aware client for local playback.
     */
    val uploads: List<ChatMessageUpload> = emptyList(),
    /** The site's own reaction groups, with whether the reader is among them. */
    val reactions: List<PostReaction> = emptyList(),
    val edited: Boolean = false,
    /**
     * `available_flags`: the [ReportReason.key]s this reader may report it for. Only a read of the
     * messages route knows them; a live push is serialized for nobody and leaves them empty.
     */
    val reportKeys: List<String> = emptyList(),
)

/**
 * One attachment on a chat message (`UploadSerializer`): where it points, its original name and
 * extension, and the site's human size. [extension] is how the site's own kind test classifies it -
 * an audio extension means a voice/audio message.
 */
data class ChatMessageUpload(
    val id: Long = 0L,
    val url: String = "",
    val filename: String = "",
    val extension: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val shortUrl: String? = null,
    val humanSize: String? = null,
)

/** The message [ChatMessage.inReplyTo] answers, as its own preview serializer carries it. */
data class ChatReplyTarget(
    val id: Long,
    val cooked: String = "",
    val excerpt: String = "",
    val user: ChatUser? = null,
)

/**
 * One page of messages plus the site's own window metadata: whether an older or newer window
 * follows, and the message the window was anchored at (`target_message_id`).
 */
data class ChatMessagePage(
    val messages: List<ChatMessage>,
    val canLoadMorePast: Boolean = false,
    val canLoadMoreFuture: Boolean = false,
    val targetMessageId: Long? = null,
)
