package io.github.baba983.nativedo.feature.chat.data

import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One channel's half-written message: the text and, when the writer was answering a message, that
 * message's id. A draft belongs to the site, the account **and** the channel, so two channels never
 * share a field and a draft never follows the reader to another account.
 */
data class ChatDraft(
    val raw: String = "",
    val inReplyToId: Long? = null,
) {
    val isEmpty: Boolean get() = raw.isBlank() && inReplyToId == null
}

/**
 * The key one chat draft is stored under: the site, the authenticated account and the channel. The
 * channel is the innermost scope exactly as a topic's own draft is per topic.
 */
data class ChatDraftKey(
    val baseUrl: String,
    val username: String,
    val channelId: Long,
) {
    internal fun preferencePrefix(): String = buildString {
        append("chat|")
        append(baseUrl.trim().trimEnd('/').lowercase())
        append('|')
        append(username.trim().lowercase())
        append('|')
        append(channelId)
    }
}

/** A channel's draft, kept while the screen is away and across a process restart. */
class ChatDraftStore(
    private val persistence: ChatDraftPersistence = NoOpChatDraftPersistence,
) {
    fun load(key: ChatDraftKey): ChatDraft = persistence.load(key)

    fun save(key: ChatDraftKey, draft: ChatDraft) = persistence.save(key, draft)
}

/**
 * A message the site has not confirmed. [id] is local and negative; [afterId] is the newest message
 * the writer had when sending, which is the message's place in the channel until it has an id.
 */
@Serializable
data class ChatOutgoing(
    val id: Long,
    val text: String,
    val inReplyToId: Long?,
    val afterId: Long,
    val sentAt: String,
)

/**
 * The messages on their way or refused, kept until the site takes them or the writer drops them,
 * whichever screen is open. One left over from an earlier process has no answer coming: it counts
 * as failed, and is only ever sent again by the writer. Used on the main thread.
 */
class ChatOutbox(
    private val persistence: ChatDraftPersistence = NoOpChatDraftPersistence,
) {
    fun interface Listener {
        /** The site took [item] as [acceptedId], or it failed with [error]. */
        fun onSettled(item: ChatOutgoing, acceptedId: Long?, error: Throwable?)
    }

    private val lists = HashMap<ChatDraftKey, List<ChatOutgoing>>()
    private val sending = HashSet<Pair<ChatDraftKey, Long>>()
    private val listeners = LinkedHashMap<Listener, ChatDraftKey>()

    fun list(key: ChatDraftKey): List<ChatOutgoing> = lists.getOrPut(key) { persistence.loadOutgoing(key) }

    fun isSending(key: ChatDraftKey, id: Long): Boolean = (key to id) in sending

    /** Keeps a message that is about to be sent. */
    fun add(key: ChatDraftKey, text: String, inReplyToId: Long?, afterId: Long): ChatOutgoing {
        val item = ChatOutgoing(
            id = minOf(0L, list(key).minOfOrNull(ChatOutgoing::id) ?: 0L) - 1L,
            text = text,
            inReplyToId = inReplyToId,
            afterId = afterId,
            sentAt = java.time.Instant.now().toString(),
        )
        sending += key to item.id
        store(key, list(key) + item)
        return item
    }

    fun remove(key: ChatDraftKey, id: Long) = store(key, list(key).filterNot { it.id == id })

    /** Records the answer; false when no open screen of that channel was there to show it. */
    fun settle(key: ChatDraftKey, item: ChatOutgoing, acceptedId: Long?, error: Throwable?): Boolean {
        sending -= key to item.id
        if (acceptedId != null) remove(key, item.id)
        val shown = listeners.filterValues { it == key }.keys
        shown.forEach { it.onSettled(item, acceptedId, error) }
        return shown.isNotEmpty()
    }

    /** A null [key] stops listening. */
    fun listen(listener: Listener, key: ChatDraftKey?) {
        if (key == null) listeners -= listener else listeners[listener] = key
    }

    private fun store(key: ChatDraftKey, items: List<ChatOutgoing>) {
        lists[key] = items
        persistence.saveOutgoing(key, items)
    }
}

interface ChatDraftPersistence {
    fun load(key: ChatDraftKey): ChatDraft

    fun save(key: ChatDraftKey, draft: ChatDraft)

    fun loadOutgoing(key: ChatDraftKey): List<ChatOutgoing>

    fun saveOutgoing(key: ChatDraftKey, items: List<ChatOutgoing>)
}

class SharedPreferencesChatDraftPersistence(
    private val preferences: SharedPreferences,
) : ChatDraftPersistence {
    override fun load(key: ChatDraftKey): ChatDraft {
        val prefix = key.preferencePrefix()
        val raw = preferences.getString("$prefix.raw", "").orEmpty()
        val replyKey = "$prefix.reply_to"
        val inReplyToId = preferences.takeIf { it.contains(replyKey) }
            ?.getLong(replyKey, 0L)
            ?.takeIf { it > 0L }
        return ChatDraft(raw = raw, inReplyToId = inReplyToId)
    }

    override fun save(key: ChatDraftKey, draft: ChatDraft) {
        val prefix = key.preferencePrefix()
        val editor = preferences.edit()
        if (draft.isEmpty) {
            editor.remove("$prefix.raw").remove("$prefix.reply_to").apply()
            return
        }
        editor.putString("$prefix.raw", draft.raw)
        draft.inReplyToId?.let { editor.putLong("$prefix.reply_to", it) }
            ?: editor.remove("$prefix.reply_to")
        editor.apply()
    }

    override fun loadOutgoing(key: ChatDraftKey): List<ChatOutgoing> =
        preferences.getString("${key.preferencePrefix()}.outgoing", null)
            ?.let { stored -> runCatching { Json.decodeFromString<List<ChatOutgoing>>(stored) }.getOrNull() }
            .orEmpty()

    override fun saveOutgoing(key: ChatDraftKey, items: List<ChatOutgoing>) {
        preferences.edit()
            .putString("${key.preferencePrefix()}.outgoing", if (items.isEmpty()) null else Json.encodeToString(items))
            .apply()
    }
}

private object NoOpChatDraftPersistence : ChatDraftPersistence {
    override fun load(key: ChatDraftKey): ChatDraft = ChatDraft()

    override fun save(key: ChatDraftKey, draft: ChatDraft) = Unit

    override fun loadOutgoing(key: ChatDraftKey): List<ChatOutgoing> = emptyList()

    override fun saveOutgoing(key: ChatDraftKey, items: List<ChatOutgoing>) = Unit
}
