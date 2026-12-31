package io.github.baba983.nativedo.chat

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.media.VoiceRecording
import io.github.baba983.nativedo.feature.chat.data.ChatAttachmentState
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.hooks.NativeDoHooks
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The picker and recorder hand real files to the channel. Neither may send on its own. */
internal class ChatMediaTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val site = FakeDiscourseSite()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val accept = AtomicBoolean(false)
    private lateinit var activity: NativeDoActivity
    private val file = File(context.cacheDir, "fixture.m4a")

    @Before
    fun setUp() {
        site.start()
        site.serveBootstrap()
        site.serveJson("session/current.json", """{"current_user":{"id":7,"username":"baba"}}""")
        site.serveFixture("chat/api/channels/71.json", "chat-channel.json")
        site.serveFixture("chat/api/channels/71/messages.json", "chat-messages.json")
        site.serveFixture("chat/api/channels/71/read.json", "chat-read.json")
        site.serveJson("uploads.json", """{"id":5211,"url":"${site.url("uploads/chat/fixture.m4a")}",
            "original_filename":"fixture.m4a","extension":"m4a","short_url":"upload://fixture.m4a"}""")
        site.serveFor("chat/71.json") {
            if (accept.get()) MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"success":"OK","message_id":9004}""")
            else MockResponse().setResponseCode(422).setBody("""{"errors":["refused"]}""")
        }
        file.writeBytes(ByteArray(2048) { 17 })
        instrumentation.runOnMainSync {
            val container = site.authenticatedContainer(context, scope)
            NativeDo.setContainerFactory { container }
        }
        val intent = Intent(context, NativeDoActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse(site.url("chat/c/-/71"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as NativeDoActivity
        await { messageCount() == 3 && isComposerShown() }
    }

    @After
    fun tearDown() {
        if (::activity.isInitialized) {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
        file.delete()
        scope.cancel()
        NativeDo.setContainerFactory { AppContainer(it, NativeDo.SITE_URL) }
        site.stop()
    }

    @Test
    fun aNewReplyCannotRetargetThePreviousSendOrLoseItsDraft() {
        channel {
            replyTo(galleryMessages()[0])
            setComposerTextForTest("First")
            sendForTest()
            replyTo(galleryMessages()[1])
            setComposerTextForTest("Next")
        }
        await { site.requestBodiesFor("chat/71.json").isNotEmpty() }
        val fields = site.requestBodiesFor("chat/71.json").single().split('&')
        assertTrue("in_reply_to_id=9001" in fields)
        assertTrue("message=First" in fields)
        channel {
            assertEquals("Next", composerTextForTest())
            assertFalse(galleryCanReply(galleryMessages()[0]))
            assertTrue(galleryCanReply(galleryMessages()[1]))
        }
    }

    @Test
    fun attachmentRetryReusesTheUploadAndAFailedReadbackDoesNotSendAgain() {
        val released = AtomicBoolean(false)
        channel {
            attachMediaUri(Uri.fromFile(file)) { released.set(true) }
            assertFalse(canBeginSlide())
            assertFalse(visibleDialog?.isShowing == true)
        }
        await { released.get() && stagedAttachmentStateForTest(0) == ChatAttachmentState.Uploaded }
        assertTrue(site.requestBodiesFor("chat/71.json").isEmpty())
        lateinit var copy: File
        channel {
            copy = stagedAttachmentFileForTest(0)
            assertTrue(copy != file && copy.readBytes().contentEquals(file.readBytes()))
            assertFalse(canBeginSlide())
            setComposerTextForTest("caption")
            sendForTest()
        }
        await { site.requestBodiesFor("chat/71.json").size == 1 && isComposerShown() }
        assertTrue(copy.exists())
        site.serveResponse("chat/api/channels/71/messages.json") { MockResponse().setResponseCode(503) }
        accept.set(true)
        channel {
            visibleDialog?.dismiss() // The site's refusal.
            assertFalse(canBeginSlide())
            assertFalse(onBackPressed(true))
            val dialog = visibleDialog as org.telegram.ui.ActionBar.AlertDialog
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
            assertEquals("caption", composerTextForTest())
            assertTrue(isAttachmentStripShownForTest())
            sendForTest()
        }
        await {
            stagedAttachmentCountForTest() == 0 && !copy.exists() &&
                site.queriesFor("chat/api/channels/71/messages.json").any { "target_message_id=9004" in it }
        }
        assertSingleUploadAcrossRetry()
    }

    @Test
    fun aRefusedVoiceWriteKeepsTheRecordingUntilExplicitRetry() {
        channel {
            val voice = voiceControllerForTest()
            voice.attachPendingRecordingForTest(VoiceRecording(file, file.name, "audio/mp4", 1500))
            voice.send()
        }
        await { site.requestBodiesFor("chat/71.json").size == 1 && !voiceControllerForTest().isUploadingForTest() }
        assertTrue(file.exists())
        accept.set(true)
        channel { voiceControllerForTest().send() }
        await { voiceControllerForTest().pendingForTest() == null }
        assertFalse(file.exists())
        assertSingleUploadAcrossRetry()
    }

    private fun assertSingleUploadAcrossRetry() {
        assertEquals(1, site.requestPaths.count { it == "uploads.json" })
        val writes = site.requestBodiesFor("chat/71.json")
        assertEquals(2, writes.size)
        for (write in writes) {
            val ids = URLDecoder.decode(write, "UTF-8").split('&').filter { it.startsWith("upload_ids[]=") }
            assertEquals(listOf("upload_ids[]=5211"), ids)
        }
    }

    private fun channel(action: ChatChannelFragment.() -> Unit) {
        onMain { (NativeDoHooks.getSafeLastFragment(activity) as ChatChannelFragment).action() }
    }

    private fun <T> onMain(action: () -> T): T {
        val task = FutureTask<T> { action() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(condition: ChatChannelFragment.() -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < end) {
            if (onMain { (NativeDoHooks.getSafeLastFragment(activity) as? ChatChannelFragment)?.condition() == true }) return
            SystemClock.sleep(50)
        }
        error("Channel did not reach the expected media state")
    }
}
