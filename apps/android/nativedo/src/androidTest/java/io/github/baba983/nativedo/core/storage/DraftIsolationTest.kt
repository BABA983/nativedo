package io.github.baba983.nativedo.core.storage

import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.feature.chat.data.ChatDraft
import io.github.baba983.nativedo.feature.chat.data.ChatDraftKey
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraft
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraftKey
import io.github.baba983.nativedo.feature.topic.data.PostEditDraft
import io.github.baba983.nativedo.feature.topic.data.PostEditDraftKey
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraft
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraftKey
import io.github.baba983.nativedo.feature.topic.data.SharedPreferencesTopicReplyDraftPersistence
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraft
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What no single screen can show about the drafts: two sites side by side, a second container over
 * the same storage, and one accepted write clearing its own draft among all the others.
 */
internal class DraftIsolationTest {

    /** One place a draft can live, written and read through the container the screens use. */
    private class Slot(
        val name: String,
        val write: (AppContainer, String) -> Unit,
        val read: (AppContainer) -> String,
    )

    private val slots: List<Slot> =
        listOf("https://linux.do/", "https://other.example/").flatMap { site ->
            listOf("baba", "carol").flatMap { reader ->
                listOf(
                    reply(TopicReplyDraftKey(site, reader, 7)),
                    reply(TopicReplyDraftKey(site, reader, 8)),
                    reply(TopicReplyDraftKey(site, reader, 7, rootPostNumber = 8)),
                    chat(ChatDraftKey(site, reader, 7)),
                    chat(ChatDraftKey(site, reader, 8)),
                    edit(PostEditDraftKey(site, reader, 7)),
                    edit(PostEditDraftKey(site, reader, 8)),
                    newTopic(NewTopicDraftKey(site, reader)),
                    newTopic(NewTopicDraftKey(site, reader, siteDraft = "web_1")),
                    message(PrivateMessageDraftKey(site, reader)),
                    message(PrivateMessageDraftKey(site, reader, recipient = "alice")),
                    message(PrivateMessageDraftKey(site, reader, recipient = "alice", source = "42:3")),
                    message(PrivateMessageDraftKey(site, reader, recipient = "alice", source = "42:7")),
                    message(PrivateMessageDraftKey(site, reader, recipient = "bob")),
                    message(PrivateMessageDraftKey(site, reader, siteDraft = "web_1")),
                )
            }
        }

    @Test
    fun everyDraftSurvivesANewContainerAndClearsAlone() {
        val writer = container()
        slots.forEach { slot -> slot.write(writer, slot.name) }

        val reader = container()
        slots.forEach { slot -> assertEquals("read back by a new container", slot.name, slot.read(reader)) }

        val remaining = slots.toMutableList()
        while (remaining.isNotEmpty()) {
            val cleared = remaining.removeAt(0)
            cleared.write(reader, "")
            assertEquals("${cleared.name} is cleared", "", cleared.read(reader))
            remaining.forEach { slot ->
                assertEquals("clearing ${cleared.name} leaves its neighbours", slot.name, slot.read(reader))
            }
        }
    }

    @Test fun reorderedLegacyGroupDraftMovesOnceWithoutTakingAnotherReadersMessage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("legacy-group-test", 0)
        val old = "pm|https://linux.do|baba|to|carol,bob,alice"
        preferences.edit().clear().putString("$old.recipients", "Carol,bob,alice").putString("$old.raw", "group").apply()
        val store = SharedPreferencesTopicReplyDraftPersistence(preferences)
        val key = PrivateMessageDraftKey("https://linux.do/", "baba", "alice,bob,carol")
        assertEquals(PrivateMessageDraft(), store.loadPrivateMessage(key.copy(username = "other")))
        assertEquals(PrivateMessageDraft(), store.loadPrivateMessage(key.copy(recipient = "bob,alice")))
        assertEquals("group", store.loadPrivateMessage(key).raw)
        store.savePrivateMessage(key.copy(recipient = "bob,alice,carol"), PrivateMessageDraft())
        assertEquals(PrivateMessageDraft(), store.loadPrivateMessage(key))
    }

    private fun container() = AppContainer(InstrumentationRegistry.getInstrumentation().targetContext, "https://linux.do/")

    private fun reply(key: TopicReplyDraftKey) = Slot(
        key.toString(),
        { container, text -> container.topicReplyDraftStore.save(key, TopicReplyDraft(text)) },
        { container -> container.topicReplyDraftStore.load(key).raw },
    )

    private fun chat(key: ChatDraftKey) = Slot(
        key.toString(),
        { container, text -> container.chatDraftStore.save(key, ChatDraft(text)) },
        { container -> container.chatDraftStore.load(key).raw },
    )

    /** An edit is forgotten with null, so blank text stands for that here. */
    private fun edit(key: PostEditDraftKey) = Slot(
        key.toString(),
        { container, text ->
            container.topicReplyDraftStore.saveEdit(key, text.ifEmpty { null }?.let { PostEditDraft(it, "original") })
        },
        { container -> container.topicReplyDraftStore.loadEdit(key)?.raw.orEmpty() },
    )

    private fun newTopic(key: NewTopicDraftKey) = Slot(
        key.toString(),
        { container, text -> container.topicReplyDraftStore.saveNewTopic(key, NewTopicDraft(raw = text)) },
        { container -> container.topicReplyDraftStore.loadNewTopic(key).raw },
    )

    private fun message(key: PrivateMessageDraftKey) = Slot(
        key.toString(),
        { container, text -> container.topicReplyDraftStore.savePrivateMessage(key, PrivateMessageDraft(raw = text)) },
        { container -> container.topicReplyDraftStore.loadPrivateMessage(key).raw },
    )
}
