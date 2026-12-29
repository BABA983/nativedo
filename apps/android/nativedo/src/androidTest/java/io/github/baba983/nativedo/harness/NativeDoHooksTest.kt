package io.github.baba983.nativedo.harness

import android.app.Activity
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.hooks.NativeDoHooks
import io.github.baba983.nativedo.topic.DiscourseRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.telegram.messenger.FileLoader
import org.telegram.messenger.ImageLocation
import org.telegram.messenger.MediaDataController
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheetTabs
import org.telegram.ui.ActionBar.BottomSheetTabsOverlay
import org.telegram.ui.ActionBar.INavigationLayout
import org.telegram.ui.Components.AnimatedEmojiSpan

class NativeDoHooksTest {
    @Test fun applicationStartsWithTelegramServicesDisabled() {
        // telegram_probe.py checks the actual JNI boundaries, including negative controls.
        assertFalse(NativeDoHooks.mtprotoEnabled())
        assertFalse(NativeDoHooks.telegramStorageEnabled())
    }

    private fun onMain(block: () -> Unit) {
        val task = java.util.concurrent.FutureTask(block, Unit)
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task)
        task.get()
    }

    @Test fun aDestroyedShellClearsOnlyItsOwnHost() = onMain {
        val first = Activity()
        val second = Activity()
        val firstHost = FakeBrowserHost()
        val secondHost = FakeBrowserHost()
        val replacement = FakeBrowserHost()
        try {
            NativeDoHooks.setBrowserHost(first, firstHost)
            NativeDoHooks.setBrowserHost(second, secondHost)
            assertTrue(NativeDoHooks.browserHostPresent(first))
            NativeDoHooks.clearBrowserHost(first, firstHost)
            assertFalse(NativeDoHooks.browserHostPresent(first))
            assertTrue(NativeDoHooks.browserHostPresent(second))
            NativeDoHooks.setBrowserHost(first, replacement)
            NativeDoHooks.clearBrowserHost(first, firstHost)
            assertTrue(NativeDoHooks.browserHostPresent(first))
        } finally {
            NativeDoHooks.clearBrowserHost(first, null)
            NativeDoHooks.clearBrowserHost(second, secondHost)
        }
    }

    @Test fun onlyClientBuiltMessagesSkipTheWindowSecureGate() = onMain {
        val local = DiscourseRows.localMessage(1, 0, 42L, 7L, TLRPC.TL_messageMediaEmpty())
        val foreign = TLRPC.TL_message().apply { id = 2; noforwards = true }
        assertFalse(NativeDoHooks.messageMaySecureWindow(DiscourseRows.messageObject(local, HashMap())))
        assertTrue(NativeDoHooks.messageMaySecureWindow(DiscourseRows.messageObject(foreign, HashMap())))
    }

    @Test fun renderingHooksWorkWithoutAnActivity() = onMain {
        val document = TLRPC.TL_document().apply {
            mime_type = "image/png"
            localPath = "/reaction.png"
        }
        val png = ImageLocation.getForPath(document.localPath)
        val tgs = ImageLocation.getForPath("/reaction.tgs")
        val reactions = MediaDataController.getInstance(0).reactionsMap
        val key = "nativedo-canary"
        try {
            NativeDoHooks.setNativeDoApp(false)
            assertEquals(FileLoader.IMAGE_TYPE_LOTTIE, NativeDoHooks.pathImageType(png, FileLoader.IMAGE_TYPE_LOTTIE))
            assertEquals(tgs.path, NativeDoHooks.documentImageLocation(document, tgs)?.path)
            NativeDoHooks.setNativeDoApp(true)
            assertEquals(0, NativeDoHooks.pathImageType(png, FileLoader.IMAGE_TYPE_LOTTIE))
            assertEquals(document.localPath, NativeDoHooks.documentImageLocation(document, tgs)?.path)
            reactions[key] = TLRPC.TL_availableReaction().apply { reaction = key; appear_animation = document }
            assertFalse(NativeDoHooks.hasReactionEnterAnimation(0, key, true))
            val span = AnimatedEmojiSpan(1L, 1.2f, null)
            val paint = Paint().apply { textSize = 32f }
            NativeDoHooks.inlineEmojiSpanForBody(span, paint, false)
            val metrics = paint.fontMetricsInt
            assertEquals(Math.round((metrics.descent - metrics.ascent) / 1.2f), span.size.toInt())
        } finally {
            NativeDoHooks.setNativeDoApp(true)
            reactions.remove(key)
        }
    }

    private class FakeBrowserHost : NativeDoHooks.BrowserHost {
        override fun getBottomSheetTabs(): BottomSheetTabs? = null
        override fun getBottomSheetTabsOverlay(): BottomSheetTabsOverlay? = null
        override fun getLastFragment(): BaseFragment? = null
        override fun getSafeLastFragment(): BaseFragment? = null
        override fun checkSystemBarColors() {}
        override fun getSheetFragmentsStack(): ArrayList<INavigationLayout>? = null
        override fun createBrowserSettings(viewer: org.telegram.ui.ArticleViewer): BaseFragment? = null
    }
}
