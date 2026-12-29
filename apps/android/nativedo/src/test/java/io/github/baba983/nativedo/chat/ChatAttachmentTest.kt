package io.github.baba983.nativedo.chat

import io.github.baba983.nativedo.core.media.PickedMedia
import io.github.baba983.nativedo.core.media.PickedMediaResolver
import io.github.baba983.nativedo.feature.chat.data.ChatAttachmentStaging
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class ChatAttachmentTest {
    @Test
    fun localSpaceAllowsAnExactFitAndStopsAtTheFirstExcessByte() = runBlocking {
        for (budget in listOf(0, DEFAULT_BUFFER_SIZE, DEFAULT_BUFFER_SIZE + 1)) {
            val bytes = ByteArray(budget) { 42 }
            val exact = ByteArrayOutputStream()
            PickedMediaResolver.copyWithinSpace(ByteArrayInputStream(bytes), exact, budget.toLong())
            assertTrue(bytes.contentEquals(exact.toByteArray()))
            val longer = ByteArrayInputStream(bytes + byteArrayOf(1, 2))
            val partial = ByteArrayOutputStream()
            val failure = runCatching {
                PickedMediaResolver.copyWithinSpace(longer, partial, budget.toLong())
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(partial.size() <= budget)
            assertEquals("no more than one byte of lookahead", 1, longer.available())
        }
    }

    @Test
    fun slowCopiesKeepPickOrderAndOnlyRefusedUploadsNeedRetry() {
        val staging = ChatAttachmentStaging()
        val locks = mutableSetOf<String>()
        fun pick(name: String): PickedMedia {
            val file = File(name)
            locks.add(file.absolutePath)
            return PickedMedia(file, name, null, locks)
        }
        val first = staging.reserve()
        val second = staging.reserve()
        staging.stage(second, pick("second"))
        staging.markAccepted(second, 53)
        assertEquals(2, staging.occupied())
        assertTrue(staging.isPreparing())
        staging.stage(first, pick("first"))
        staging.markRefused(first)
        assertEquals(listOf(first), staging.awaitingUpload())
        staging.markUploading(first)
        staging.markAccepted(first, 91)
        assertFalse(staging.isPreparing())
        assertEquals(listOf(91L, 53L), staging.uploadIds())
        assertTrue(staging.awaitingUpload().isEmpty())
        assertEquals(2, locks.size)
        staging.remove(first)
        staging.markAccepted(first, 103)
        assertEquals(listOf(53L), staging.uploadIds())
        assertEquals(setOf(File("second").absolutePath), locks)
        staging.clear()
        assertTrue(locks.isEmpty())
        assertTrue(staging.isEmpty())
    }
}
