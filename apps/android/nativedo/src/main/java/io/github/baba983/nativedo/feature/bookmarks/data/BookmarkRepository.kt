package io.github.baba983.nativedo.feature.bookmarks.data

import io.github.baba983.nativedo.core.model.Bookmark
import io.github.baba983.nativedo.core.network.DiscourseApiClient

/**
 * The reader's own bookmarks: `GET /u/{username}/bookmarks.json`, which the site answers for the
 * reader themselves and a page at a time.
 */
class BookmarkRepository(
    private val client: DiscourseApiClient,
) {
    private var changes: BookmarkChanges? = null

    fun changesFor(reader: String, generation: Int): BookmarkChanges =
        changes?.takeIf { it.reader == reader && it.generation == generation }
            ?: BookmarkChanges(reader, generation).also { changes = it }

    suspend fun load(username: String, page: Int): Result<List<Bookmark>> = runCatching {
        client.fetchBookmarks(username = username, page = page)
    }
}

/** Main-thread writes shared by the reader's lists, including the undo window. */
class BookmarkChanges(val reader: String, val generation: Int) {
    fun interface Listener {
        fun changed(id: Long, details: Bookmark?)
    }

    val listeners = mutableSetOf<Listener>()
    private val pending = mutableSetOf<Long>()

    fun busy(id: Long) = id in pending
    fun reserve(id: Long) = pending.add(id)
    fun release(id: Long) = pending.remove(id)

    fun committed(id: Long, details: Bookmark?) {
        if (!release(id)) return
        listeners.toList().forEach { it.changed(id, details) }
    }
}
