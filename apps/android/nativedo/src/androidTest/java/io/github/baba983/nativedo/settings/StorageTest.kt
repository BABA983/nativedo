package io.github.baba983.nativedo.settings

import android.content.ContextWrapper
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.telegram.messenger.AutoDeleteMediaTask
import java.io.File

class StorageTest {
    @Test fun sweepSkipsDraftsLinksAndBusyUploadsAndCountsOnlyDeletedBytes() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "cleanup-${System.nanoTime()}")
        val isolated = object : ContextWrapper(target) {
            override fun getCacheDir() = root
        }
        val cutoff = System.currentTimeMillis() - 86_400_000L
        fun stale(path: String) = File(root, path).apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(123))
            assertTrue(setLastModified(cutoff - 60_000))
        }
        val busy = stale("reply-media/pending")
        AutoDeleteMediaTask.lockFile(busy)
        try {
            val expired = stale("reply-media/expired")
            val abandoned = stale("voice-recordings/nested/recording")
            val draft = stale("updates/drafts/keep")
            val marker = stale("updates/.nomedia")
            val fresh = File(root, "reply-media/new").apply { writeText("new") }
            val outside = stale("session/data")
            Os.symlink(outside.parent, File(root, "updates/link").path)
            assertEquals(246L, StorageJanitor.sweepTemp(isolated, cutoff))
            assertFalse(expired.exists())
            assertFalse(abandoned.exists())
            assertTrue(listOf(busy, draft, marker, fresh, outside).all { it.exists() })
            AutoDeleteMediaTask.unlockFile(busy)
            assertEquals(123L, StorageJanitor.sweepTemp(isolated, cutoff))
            assertFalse(busy.exists())
            assertEquals(0L, StorageJanitor.sweepTemp(isolated, cutoff))
        } finally {
            AutoDeleteMediaTask.unlockFile(busy)
            File(root, "updates/link").delete()
            root.deleteRecursively()
        }
    }
}
