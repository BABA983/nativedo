package io.github.baba983.nativedo.chat

import io.github.baba983.nativedo.core.network.ChatChannelResponseDto
import io.github.baba983.nativedo.core.network.toModel
import io.github.baba983.nativedo.feature.chat.data.ChatDraftKey
import io.github.baba983.nativedo.feature.chat.data.ChatOutbox
import java.io.IOException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The channel's pending writes outlive its screen. See scripts/emulator/inbox.py for
 * live delivery and Android's ChatMediaTest for readback after an accepted upload. */
internal class ChatChannelTest {
    @Test
    fun aGroupWithOnlyOneVisibleMemberStillHasNoProfileTarget() {
        fun channel(group: Boolean) = Json.decodeFromString<ChatChannelResponseDto>(
            """{"channel":{"id":302,"title":"carol","chatable_type":"DirectMessage","memberships_count":2,
                "chatable":{"group":$group,"users":[{"id":13,"username":"carol","name":"Carol"}]}}}""",
        ).toModel()!!
        val direct = channel(false)
        assertEquals("Carol", ChatRows.title(direct))
        assertEquals("carol", ChatRows.avatarUser(direct)?.username)
        assertNull(ChatRows.avatarUser(channel(true)))
        assertNull(ChatRows.avatarUser(direct.copy(membershipsCount = 3)))
        assertNull(ChatRows.avatarUser(direct.copy(directMessageUsers = direct.directMessageUsers +
            direct.directMessageUsers.single().copy(username = "bob"))))
    }

    @Test
    fun leavingTheChannelKeepsOnlyUnconfirmedMessagesAndNeverNotifiesAnotherReader() {
        val box = ChatOutbox()
        val key = ChatDraftKey("https://linux.do/", "alice", 71)
        val other = key.copy(username = "bob")
        val sent = box.add(key, "first", null, 9002)
        val failed = box.add(key, "second", 8999, 9002)
        val unrelated = box.add(other, "private", null, 9002)
        val listener = ChatOutbox.Listener { _, _, _ -> error("wrong reader or channel") }
        box.listen(listener, other)
        assertFalse(box.settle(key, sent, 9010, null))
        assertTrue(box.isSending(other, unrelated.id))
        box.listen(listener, key.copy(channelId = 72))
        assertFalse(box.settle(key, failed, null, IOException()))
        assertFalse(box.isSending(key, failed.id))
        assertEquals(listOf(failed), box.list(key))
        assertEquals(listOf(unrelated), box.list(other))
        assertTrue(box.list(key.copy(channelId = 72)).isEmpty())
    }
}
