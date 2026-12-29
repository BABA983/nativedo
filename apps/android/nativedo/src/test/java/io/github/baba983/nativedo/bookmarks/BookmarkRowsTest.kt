package io.github.baba983.nativedo.bookmarks

import io.github.baba983.nativedo.core.network.UserBookmarksResponseDto
import io.github.baba983.nativedo.core.network.toModel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class BookmarkRowsTest {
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
