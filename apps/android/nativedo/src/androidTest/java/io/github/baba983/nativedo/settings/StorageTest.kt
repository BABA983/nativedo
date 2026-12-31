package io.github.baba983.nativedo.settings

import android.content.ContextWrapper
import android.system.Os
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.ShellFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.telegram.messenger.AutoDeleteMediaTask
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.SlideChooseView
import java.io.File

internal class StorageLimitsTest : ShellFixture() {
    @Test fun changingLimitsNeedsOneConfirmationAndCancelKeepsSavedValues() {
        launch()
        await("home") { "latest.json" in site.requestPaths }
        val screen = StorageFragment()
        scenario.onActivity { it.present(screen) }
        await("storage") { page === screen }
        val saved = StorageJanitor.keepDays(context)
        fun applyButton() = checkNotNull(screen.simpleActionBar).doneButton
        scenario.onActivity {
            val adapter = screen.listView.adapter
            val slider = (0 until adapter.itemCount).mapNotNull { adapter.getItem(it)?.view as? SlideChooseView }.first()
            assertFalse(applyButton().isActive)
            val forward = slider.selectedIndex == 0
            slider.performAccessibilityAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
        }
        await("measurement finished with pending limits") { applyButton().isActive }
        scenario.onActivity {
            val apply = applyButton()
            apply.performClick()
            val confirmation = screen.visibleDialog as AlertDialog
            apply.performClick()
            check(screen.visibleDialog === confirmation)
            confirmation.getButton(-2).performClick()
            assertEquals(saved, StorageJanitor.keepDays(context))
            assertTrue(apply.isActive)
        }
    }
}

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
