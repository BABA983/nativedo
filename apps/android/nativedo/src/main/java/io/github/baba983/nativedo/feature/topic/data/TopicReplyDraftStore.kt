package io.github.baba983.nativedo.feature.topic.data

import android.content.SharedPreferences
import io.github.baba983.nativedo.core.model.Tag
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class TopicReplyDraft(
    val raw: String = "",
    val replyToPostNumber: Int? = null,
)

/**
 * The key one reply draft is stored under.
 *
 * <p>[rootPostNumber] is the optional second scope: the discussion page opened from a floor's reply
 * footer keeps its own draft, so the text written while answering a floor's thread never lands in
 * the topic's own field and two different threads of one topic never share a field either. It is
 * null for a normal topic read, and the prefix is then byte-for-byte the one that key always had,
 * so every draft written before threads existed still resolves.</p>
 */
data class TopicReplyDraftKey(
    val baseUrl: String,
    val username: String,
    val topicId: Long,
    val rootPostNumber: Int? = null,
) {
    internal fun preferencePrefix(): String = buildString {
        append(baseUrl.trim().trimEnd('/').lowercase())
        append('|')
        append(username.trim().lowercase())
        append('|')
        append(topicId)
        if (rootPostNumber != null && rootPostNumber > 0) {
            append("|thread|")
            append(rootPostNumber)
        }
    }
}

/**
 * A topic that is being started but has not been posted: the title, the chosen category and tags and
 * the body. There is no topic id yet - the site assigns it - so the key is the account alone, the way
 * the site's own composer keeps one new-topic draft per reader.
 */
data class NewTopicDraft(
    val title: String = "",
    val categoryId: Int? = null,
    val raw: String = "",
    val tags: List<Tag> = emptyList(),
)

/** [siteDraft] is the key of the web draft the form continues; blank for the phone's own. */
data class NewTopicDraftKey(
    val baseUrl: String,
    val username: String,
    val siteDraft: String = "",
) {
    internal fun preferencePrefix(): String = buildString {
        append("new|")
        append(baseUrl.trim().trimEnd('/').lowercase())
        append('|')
        append(username.trim().lowercase())
        if (siteDraft.isNotEmpty()) append("|site|").append(siteDraft)
    }
}

/**
 * A private message that is being written but has not been sent: the title, its recipients and the
 * body. It is kept apart from [NewTopicDraft] on purpose - a half-written public topic and a
 * half-written private message are different pieces of work, and the recipients belong to one of
 * them only.
 */
data class PrivateMessageDraft @JvmOverloads constructor(
    val title: String = "",
    val recipients: String = "",
    val raw: String = "",
    val removedQuote: Boolean = false,
)

/**
 * There is no topic id yet, so the key is the site, the account and [recipient], the person the form
 * was opened for. A form opened for nobody keeps the prefix this key always had.
 */
data class PrivateMessageDraftKey @JvmOverloads constructor(
    val baseUrl: String,
    val username: String,
    val recipient: String = "",
    /** The key of the web draft the form continues, as in [NewTopicDraftKey]. */
    val siteDraft: String = "",
    val source: String = "",
) {
    companion object {
        private fun audience(names: String) = names.split(',').map { it.trim().removePrefix("@").lowercase() }
            .filter { it.isNotEmpty() }.toSortedSet().joinToString(",")

        @JvmStatic fun sameRecipients(first: String, second: String) = audience(first) == audience(second)
    }

    internal fun preferencePrefix(): String = buildString {
        append("pm|")
        append(baseUrl.trim().trimEnd('/').lowercase())
        append('|')
        append(username.trim().lowercase())
        if (recipient.isNotBlank()) {
            append("|to|")
            append(audience(recipient))
        }
        if (source.isNotEmpty()) append("|source|").append(source)
        if (siteDraft.isNotEmpty()) append("|site|").append(siteDraft)
    }
}

/**
 * An edit the site has not taken: the reader's [raw], and the post's own markdown it was written
 * over ([original]), which is what the site compares to refuse an edit over somebody else's.
 */
data class PostEditDraft(
    val raw: String,
    val original: String,
)

data class PostEditDraftKey(
    val baseUrl: String,
    val username: String,
    val postId: Long,
) {
    internal fun preferencePrefix(): String =
        "edit|${baseUrl.trim().trimEnd('/').lowercase()}|${username.trim().lowercase()}|$postId"
}

class TopicReplyDraftStore(
    private val persistence: TopicReplyDraftPersistence = NoOpTopicReplyDraftPersistence,
) {
    // UI thread. All pages share the editable field; only a new process reads unanswered
    // sends back as drafts. The recovery copy is never used to infer which press finished.
    private class Pending(var saved: List<TopicReplyDraft>) {
        var field = TopicReplyDraft()
        val sends = mutableListOf<TopicReplyDraft>()
    }

    private val pending = mutableMapOf<String, Pending>()
    private val refusalListeners = mutableMapOf<Runnable, String>()

    fun observeRefusals(key: TopicReplyDraftKey, listener: Runnable) {
        refusalListeners[listener] = key.preferencePrefix()
    }

    fun stopObservingRefusals(listener: Runnable) {
        refusalListeners.remove(listener)
    }

    fun load(key: TopicReplyDraftKey): TopicReplyDraft = pending[key.preferencePrefix()]?.field ?: persistence.load(key)

    fun savedReplies(key: TopicReplyDraftKey): List<TopicReplyDraft> =
        pending[key.preferencePrefix()]?.saved ?: persistence.savedReplies(key)

    fun beginSend(key: TopicReplyDraftKey, sent: TopicReplyDraft) {
        pending.getOrPut(key.preferencePrefix()) { Pending(persistence.savedReplies(key)) }.sends.add(sent)
        save(key, TopicReplyDraft())
    }

    fun settleSend(key: TopicReplyDraftKey, sent: TopicReplyDraft, refused: Boolean) {
        val prefix = key.preferencePrefix()
        val active = pending[prefix] ?: return
        if (!active.sends.removeAll { it === sent }) return
        if (refused) {
            if (active.field == TopicReplyDraft()) active.field = sent else active.saved += sent
        }
        persist(key, active)
        if (active.sends.isEmpty()) pending.remove(prefix)
        if (refused) refusalListeners.filterValues { it == prefix }.keys.forEach { it.run() }
    }

    fun restoreReply(key: TopicReplyDraftKey, selected: TopicReplyDraft) {
        // Another refusal may have arrived while the picker was open. Take just one copy.
        val remaining = savedReplies(key).toMutableList()
        if (!remaining.remove(selected)) return
        val current = load(key)
        if (current != TopicReplyDraft()) remaining.add(current)
        val active = pending[key.preferencePrefix()]
        if (active == null) {
            persistence.save(key, selected, remaining)
        } else {
            active.saved = remaining
            save(key, selected)
        }
    }

    fun save(key: TopicReplyDraftKey, draft: TopicReplyDraft) {
        val active = pending[key.preferencePrefix()] ?: return persistence.save(key, draft)
        active.field = draft
        persist(key, active)
    }

    // A fresh process has no callbacks. Offer one interrupted reply in an idle field only.
    private fun persist(key: TopicReplyDraftKey, active: Pending) {
        if (active.field == TopicReplyDraft() && active.sends.isNotEmpty()) {
            persistence.save(key, active.sends.first(), active.saved + active.sends.drop(1))
        } else {
            persistence.save(key, active.field, active.saved + active.sends)
        }
    }

    fun loadNewTopic(key: NewTopicDraftKey): NewTopicDraft = persistence.loadNewTopic(key)

    fun saveNewTopic(key: NewTopicDraftKey, draft: NewTopicDraft) {
        persistence.saveNewTopic(key, draft)
    }

    fun loadPrivateMessage(key: PrivateMessageDraftKey): PrivateMessageDraft =
        persistence.loadPrivateMessage(key)

    fun savePrivateMessage(key: PrivateMessageDraftKey, draft: PrivateMessageDraft) {
        persistence.savePrivateMessage(key, draft)
    }

    fun loadEdit(key: PostEditDraftKey): PostEditDraft? = persistence.loadEdit(key)

    /** Null forgets the edit. */
    fun saveEdit(key: PostEditDraftKey, draft: PostEditDraft?) {
        persistence.saveEdit(key, draft)
    }
}

interface TopicReplyDraftPersistence {
    fun load(key: TopicReplyDraftKey): TopicReplyDraft

    fun savedReplies(key: TopicReplyDraftKey): List<TopicReplyDraft>

    /** Null leaves the saved replies untouched on ordinary keystrokes. */
    fun save(key: TopicReplyDraftKey, draft: TopicReplyDraft, saved: List<TopicReplyDraft>? = null)

    fun loadNewTopic(key: NewTopicDraftKey): NewTopicDraft

    fun saveNewTopic(key: NewTopicDraftKey, draft: NewTopicDraft)

    fun loadPrivateMessage(key: PrivateMessageDraftKey): PrivateMessageDraft

    fun savePrivateMessage(key: PrivateMessageDraftKey, draft: PrivateMessageDraft)

    fun loadEdit(key: PostEditDraftKey): PostEditDraft?

    fun saveEdit(key: PostEditDraftKey, draft: PostEditDraft?)
}

class SharedPreferencesTopicReplyDraftPersistence(
    private val preferences: SharedPreferences,
) : TopicReplyDraftPersistence {
    override fun load(key: TopicReplyDraftKey): TopicReplyDraft {
        val prefix = key.preferencePrefix()
        val raw = preferences.getString("$prefix.raw", "").orEmpty()
        val replyKey = "$prefix.reply_to"
        val replyToPostNumber = preferences.takeIf { it.contains(replyKey) }?.getInt(replyKey, 0)?.takeIf { it > 0 }
        return TopicReplyDraft(raw = raw, replyToPostNumber = replyToPostNumber)
    }

    override fun savedReplies(key: TopicReplyDraftKey): List<TopicReplyDraft> =
        preferences.getString("${key.preferencePrefix()}.saved", null)?.let { Json.decodeFromString(it) } ?: emptyList()

    override fun save(key: TopicReplyDraftKey, draft: TopicReplyDraft, saved: List<TopicReplyDraft>?) {
        val prefix = key.preferencePrefix()
        val editor = preferences.edit()
        if (saved != null) {
            if (saved.isEmpty()) editor.remove("$prefix.saved")
            else editor.putString("$prefix.saved", Json.encodeToString(saved))
        }
        if (draft.raw.isEmpty() && draft.replyToPostNumber == null) {
            editor.remove("$prefix.raw").remove("$prefix.reply_to").apply()
            return
        }
        editor.putString("$prefix.raw", draft.raw)
        draft.replyToPostNumber?.let { editor.putInt("$prefix.reply_to", it) }
            ?: editor.remove("$prefix.reply_to")
        editor.apply()
    }

    override fun loadNewTopic(key: NewTopicDraftKey): NewTopicDraft {
        val prefix = key.preferencePrefix()
        val title = preferences.getString("$prefix.title", "").orEmpty()
        val raw = preferences.getString("$prefix.raw", "").orEmpty()
        val categoryKey = "$prefix.category"
        val categoryId = preferences.takeIf { it.contains(categoryKey) }?.getInt(categoryKey, 0)?.takeIf { it > 0 }
        // One tag a line, "id name": the site allows no whitespace in a tag's name.
        val tags = preferences.getString("$prefix.tags", "").orEmpty().lines().mapNotNull { line ->
            line.substringBefore(' ').toLongOrNull()
                ?.let { id -> Tag(id = id, name = line.substringAfter(' '), slug = "$id-tag") }
        }
        return NewTopicDraft(title = title, categoryId = categoryId, raw = raw, tags = tags)
    }

    override fun saveNewTopic(key: NewTopicDraftKey, draft: NewTopicDraft) {
        val prefix = key.preferencePrefix()
        val editor = preferences.edit()
        if (draft.title.isBlank() && draft.raw.isBlank() && draft.categoryId == null && draft.tags.isEmpty()) {
            editor.remove("$prefix.title").remove("$prefix.raw").remove("$prefix.category")
                .remove("$prefix.tags").apply()
            return
        }
        editor.putString("$prefix.title", draft.title)
        editor.putString("$prefix.raw", draft.raw)
        draft.categoryId?.let { editor.putInt("$prefix.category", it) }
            ?: editor.remove("$prefix.category")
        editor.putString("$prefix.tags", draft.tags.joinToString("\n") { "${it.id} ${it.name}" })
        editor.apply()
    }

    override fun loadPrivateMessage(key: PrivateMessageDraftKey): PrivateMessageDraft {
        val prefix = key.preferencePrefix()
        // Older pickers saved names in selection order. Move only a matching ordinary message,
        // in one edit, so clearing the sent draft cannot bring its old copy back.
        if (',' in key.recipient && key.source.isEmpty() && key.siteDraft.isEmpty() &&
            !preferences.contains("$prefix.recipients")) {
            val start = key.copy(recipient = "").preferencePrefix() + "|to|"
            val old = preferences.all.keys.asSequence()
                .filter { it.startsWith(start) && it.endsWith(".recipients") }
                .map { it.removeSuffix(".recipients") }
                .filter { '|' !in it.removePrefix(start) && PrivateMessageDraftKey.sameRecipients(key.recipient, it.removePrefix(start)) }
                .filter { PrivateMessageDraftKey.sameRecipients(key.recipient, preferences.getString("$it.recipients", "").orEmpty()) }
                .minOrNull()
            if (old != null) {
                val editor = preferences.edit()
                for (field in listOf("title", "recipients", "raw")) {
                    editor.putString("$prefix.$field", preferences.getString("$old.$field", "")).remove("$old.$field")
                }
                editor.remove("$old.removedQuote").apply()
            }
        }
        return PrivateMessageDraft(
            title = preferences.getString("$prefix.title", "").orEmpty(),
            recipients = preferences.getString("$prefix.recipients", "").orEmpty(),
            raw = preferences.getString("$prefix.raw", "").orEmpty(),
            removedQuote = preferences.getBoolean("$prefix.removedQuote", false),
        )
    }

    override fun savePrivateMessage(key: PrivateMessageDraftKey, draft: PrivateMessageDraft) {
        val prefix = key.preferencePrefix()
        val editor = preferences.edit()
        if (draft.title.isBlank() && draft.recipients.isBlank() && draft.raw.isBlank()) {
            editor.remove("$prefix.title").remove("$prefix.recipients").remove("$prefix.raw")
                .remove("$prefix.removedQuote").apply()
            return
        }
        editor.putBoolean("$prefix.removedQuote", draft.removedQuote)
        editor.putString("$prefix.title", draft.title)
        editor.putString("$prefix.recipients", draft.recipients)
        editor.putString("$prefix.raw", draft.raw)
        editor.apply()
    }

    override fun loadEdit(key: PostEditDraftKey): PostEditDraft? {
        val prefix = key.preferencePrefix()
        return PostEditDraft(
            raw = preferences.getString("$prefix.raw", null) ?: return null,
            original = preferences.getString("$prefix.original", null) ?: return null,
        )
    }

    override fun saveEdit(key: PostEditDraftKey, draft: PostEditDraft?) {
        val prefix = key.preferencePrefix()
        preferences.edit()
            .putString("$prefix.raw", draft?.raw)
            .putString("$prefix.original", draft?.original)
            .apply()
    }
}

private object NoOpTopicReplyDraftPersistence : TopicReplyDraftPersistence {
    override fun load(key: TopicReplyDraftKey): TopicReplyDraft = TopicReplyDraft()

    override fun savedReplies(key: TopicReplyDraftKey): List<TopicReplyDraft> = emptyList()

    override fun save(key: TopicReplyDraftKey, draft: TopicReplyDraft, saved: List<TopicReplyDraft>?) = Unit

    override fun loadNewTopic(key: NewTopicDraftKey): NewTopicDraft = NewTopicDraft()

    override fun saveNewTopic(key: NewTopicDraftKey, draft: NewTopicDraft) = Unit

    override fun loadPrivateMessage(key: PrivateMessageDraftKey): PrivateMessageDraft = PrivateMessageDraft()

    override fun savePrivateMessage(key: PrivateMessageDraftKey, draft: PrivateMessageDraft) = Unit

    override fun loadEdit(key: PostEditDraftKey): PostEditDraft? = null

    override fun saveEdit(key: PostEditDraftKey, draft: PostEditDraft?) = Unit
}
