package io.github.baba983.nativedo.harness

import android.app.Activity
import android.graphics.Paint
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_SECURE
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
import org.telegram.messenger.MessagesController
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
        val post = DiscourseRows.messageObject(local, HashMap())
        val other = DiscourseRows.messageObject(foreign, HashMap())
        assertFalse(NativeDoHooks.messageMaySecureWindow(post))
        assertTrue(NativeDoHooks.messageMaySecureWindow(other))

        val secure = FLAG_LAYOUT_IN_SCREEN or FLAG_SECURE
        assertEquals(FLAG_LAYOUT_IN_SCREEN, NativeDoHooks.photoWindowFlags(FLAG_LAYOUT_IN_SCREEN, 0, post))
        assertTrue(local.noforwards)
        assertEquals(secure, NativeDoHooks.photoWindowFlags(FLAG_LAYOUT_IN_SCREEN, 0, other))
        assertEquals(secure, NativeDoHooks.photoWindowFlags(FLAG_LAYOUT_IN_SCREEN, 0, null))
        val chats = MessagesController.getInstance(0).chats
        val chat = TLRPC.TL_chat().apply { id = 42L; noforwards = true }
        local.dialog_id = -chat.id
        val previous = chats.put(chat.id, chat)
        try {
            assertEquals(secure, NativeDoHooks.photoWindowFlags(FLAG_LAYOUT_IN_SCREEN, 0, post))
        } finally {
            if (previous == null) chats.remove(chat.id) else chats[chat.id] = previous
            local.dialog_id = 42L
        }
        local.media.extended_media.add(TLRPC.TL_messageExtendedMedia())
        assertEquals(secure, NativeDoHooks.photoWindowFlags(FLAG_LAYOUT_IN_SCREEN, 0, post))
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
