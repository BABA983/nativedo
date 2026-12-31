package io.github.baba983.nativedo.bookmarks

import io.github.baba983.nativedo.core.model.Bookmark
import io.github.baba983.nativedo.core.network.UserBookmarksResponseDto
import io.github.baba983.nativedo.core.network.discourseClient
import io.github.baba983.nativedo.core.network.toModel
import io.github.baba983.nativedo.feature.bookmarks.data.BookmarkChanges
import io.github.baba983.nativedo.feature.bookmarks.data.BookmarkRepository
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkRowsTest {
    @Test fun listsShareConfirmedWritesAndUndoReservationsOnlyWithinTheSameSession() {
        MockWebServer().use { server ->
            val repository = BookmarkRepository(server.discourseClient())
            val profile = repository.changesFor("baba", 7)
            val saved = repository.changesFor("baba", 7)
            val seen = mutableListOf<Pair<Long, Bookmark?>>()
            profile.listeners += BookmarkChanges.Listener { id, row -> seen += id to row }
            assertTrue(saved.reserve(42))
            assertFalse(profile.reserve(42))
            saved.release(42) // undo
            assertTrue(seen.isEmpty())
            val edited = Bookmark(42, 300, 901, 2, "First", name = "Note", reminderAt = "2032-01-10T12:00:00Z")
            assertTrue(saved.reserve(42))
            saved.committed(42, edited)
            assertTrue(saved.reserve(42))
            val next = repository.changesFor("baba", 8)
            assertTrue(next.reserve(42))
            next.listeners += BookmarkChanges.Listener { _, _ -> error("old session leaked") }
            saved.committed(42, null)
            assertEquals(listOf(42L to edited, 42L to null), seen)
            assertTrue(next.busy(42))
            assertTrue(repository.changesFor("another", 8).reserve(42))
        }
    }

    @Test fun bookmarkIdentityIsSeparateFromItsTargetAndNoteChangesKeepTheReminder() {
        val rows = Json.decodeFromString<UserBookmarksResponseDto>("""
            {"user_bookmark_list":{"bookmarks":[
              {"id":42,"bookmarkable_id":9004,"topic_id":101,"linked_post_number":2,
               "title":"Original","fancy_title":"Rendered","excerpt":"<b>A &amp; B</b>",
               "name":"Read later","reminder_at":"2032-01-10T12:00:00Z"},
              {"id":41,"topic_id":202,"title":"Thread","name":null,"reminder_at":null}
            ]}}
        """).toModel()
        val edited = rows.first().withDetails("", rows.first().reminderAt)
        assertEquals(42L, edited.id)
        assertEquals(9004L, edited.postId)
        assertEquals(101L, edited.topicId)
        assertEquals(2, edited.postNumber)
        assertEquals("Rendered", edited.title)
        assertEquals("A & B", edited.excerpt)
        assertEquals("", edited.name)
        assertEquals("2032-01-10T12:00:00Z", edited.reminderAt)
        assertEquals("Thread", rows.last().title)
        assertEquals(0, rows.last().postNumber)
        assertEquals("", rows.last().reminderAt)
    }
}
