package io.github.baba983.nativedo.chat

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.media.VoiceRecorder
import io.github.baba983.nativedo.core.media.VoiceRecording
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.clickMenuItem
import io.github.baba983.nativedo.harness.latestItemOptionsMenu
import io.github.baba983.nativedo.harness.shadows.ShadowAnimatedFileNative
import io.github.baba983.nativedo.harness.shadows.ShadowConnectionsManager
import io.github.baba983.nativedo.harness.shadows.ShadowIntro
import io.github.baba983.nativedo.harness.shadows.ShadowMediaController
import io.github.baba983.nativedo.harness.shadows.ShadowMrzRecognizer
import io.github.baba983.nativedo.harness.shadows.ShadowNativeByteBuffer
import io.github.baba983.nativedo.harness.shadows.ShadowRLottieNative
import io.github.baba983.nativedo.harness.shadows.ShadowSQLiteCursor
import io.github.baba983.nativedo.harness.shadows.ShadowSQLiteDatabase
import io.github.baba983.nativedo.harness.shadows.ShadowSQLitePreparedStatement
import io.github.baba983.nativedo.harness.shadows.ShadowUtilities
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLDecoder
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.Components.MediaActionDrawable
import org.telegram.ui.Components.RadialProgress2

/**
 * The chat screen's voice flow: a finished local take uploaded as the site's `chat-composer` kind
 * and referenced on the message write by `upload_ids[]`, its retry when the site refuses, and the
 * playback of a received voice message through the session-aware cache.
 *
 * <p>The failure modes pinned here (a JVM has no microphone, so the take is injected the way a
 * completed capture would produce it; everything downstream is the real wire):</p>
 * <ul>
 *   <li>the clip is uploaded with `upload_type=chat-composer` and no `channel_id`, and the message
 *       write carries `upload_ids[]` with a blank `message` - the site validates `message` only when
 *       there are no uploads;</li>
 *   <li>an upload the site refuses keeps the take and offers a retry, and writes no message;</li>
 *   <li>a message write the site refuses after an accepted upload reuses the upload id on the retry
 *       (the clip is never uploaded twice) and never resends a write the site already took;</li>
 *   <li>a session change cancels the pending take rather than letting a stale one land in a new
 *       draft;</li>
 *   <li>a received voice message is classified from its upload metadata and played by fetching the
 *       upload with the session - never an unsupported-content block or an invisible recording.</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = ApplicationLoader::class,
    instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowConnectionsManager::class,
        ShadowNativeByteBuffer::class,
        ShadowUtilities::class,
        ShadowWaveform::class,
        ShadowMediaController::class,
        ShadowIntro::class,
        ShadowMrzRecognizer::class,
        ShadowRLottieNative::class,
        ShadowAnimatedFileNative::class,
        ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class,
        ShadowSQLitePreparedStatement::class,
    ],
)
internal class ChatVoiceTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        io.github.baba983.nativedo.topic.SiteAudio.get().stop()
        io.github.baba983.nativedo.topic.SiteAudio.get().playerForTest = null
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun lockedRecordingProtectsTheConversationButNotPauseOrReview() {
        shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        val fragment = openChannel()
        harness.await("the messages") { fragment.messageCount() == 3 }
        harness.idleClock(600)
        harness.layoutApp()
        val root = fragment.fragmentView
        val composer = descendants(root).filterIsInstance<org.telegram.ui.Components.ChatActivityEnterView>().single()
        val voice = fragment.voiceControllerForTest()
        val take = pendingTake()
        voice.recorderFactoryForTest = {
            object : VoiceRecorder {
                override var isRecording = false
                override fun start(): Boolean { isRecording = true; return true }
                override fun stop(): VoiceRecording { isRecording = false; return take }
                override fun abort() { isRecording = false; take.file.delete() }
                override fun release() = Unit
            }
        }
        fun touch(target: View, action: Int, x: Float, y: Float) {
            val now = android.os.SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            try { target.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        fun tap(x: Float, y: Float) {
            touch(root, MotionEvent.ACTION_DOWN, x, y)
            touch(root, MotionEvent.ACTION_UP, x, y)
            harness.idleClock(350)
        }
        fun tapPauseOrResume() {
            val controls = composer.controlsView
            val bounds = android.graphics.Rect()
            controls.accessibilityNodeProvider.createAccessibilityNodeInfo(2)!!.getBoundsInParent(bounds)
            assertFalse(bounds.isEmpty)
            val origin = IntArray(2).also(root::getLocationInWindow)
            val location = IntArray(2).also(controls::getLocationInWindow)
            tap(location[0] - origin[0] + bounds.exactCenterX(), location[1] - origin[1] + bounds.exactCenterY())
        }
        val mic = composer.audioVideoButtonContainer
        touch(mic, MotionEvent.ACTION_DOWN, mic.width / 2f, mic.height / 2f)
        harness.idleClock(800)
        touch(mic, MotionEvent.ACTION_MOVE, mic.width / 2f, mic.height / 2f)
        val up = mic.height / 2f - org.telegram.messenger.AndroidUtilities.dp(80f)
        touch(mic, MotionEvent.ACTION_MOVE, mic.width / 2f, up)
        touch(mic, MotionEvent.ACTION_UP, mic.width / 2f, up)
        harness.idleClock(800)
        assertTrue(composer.isRecordLocked)
        var touchedList = false
        fragment.listViewForTest().addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchedList = true
                return false
            }
        })
        tap(root.width / 2f, root.height / 2f)
        assertFalse("the locked gesture cannot reach messages", touchedList)
        val prompt = fragment.visibleDialog as org.telegram.ui.ActionBar.AlertDialog
        harness.idleClock(350)
        harness.renderComposite(".amp/in/artifacts/nativedo/chat-voice-guard.png")
        prompt.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        harness.idleClock(350)
        assertTrue(composer.isRecordLocked && voice.hasTake)

        tapPauseOrResume()
        harness.idleClock(650)
        assertTrue(composer.hasAudioToSend() && !composer.isRecordLocked)
        harness.renderApp("chat-voice-paused")
        tap(root.width / 2f, root.height / 2f)
        assertTrue("review gives the conversation back its touches", touchedList)
        assertNull(fragment.visibleDialog)
        tapPauseOrResume()
        harness.idleClock(650)
        assertTrue(composer.isRecordLocked)
        tap(root.width / 2f, root.height / 2f)
        (fragment.visibleDialog as org.telegram.ui.ActionBar.AlertDialog)
            .getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.idleClock(800)
        assertFalse(voice.hasTake || take.file.exists() || composer.isRecordLocked)
        assertTrue(fragment.canBeginSlide())
        assertFalse(site.requestPaths.contains("uploads.json"))
        assertFalse(site.requestPaths.contains("chat/71.json"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aFinishedTakeIsUploadedAsChatComposerThenReferencedByUploadIds() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveJson("uploads.json", audioUploadResponse())
        site.serveJson("chat/71.json", """{"success":"OK","message_id":4711}""")
        site.serveJsonFor("chat/api/channels/71/messages.json") { path ->
            if (path.contains("target_message_id=4711")) harness.fixture("chat-messages-audio.json")
            else harness.fixture("chat-messages.json")
        }

        val fragment = openChannel()
        harness.await("the messages") { fragment.messageCount() == 3 }

        val take = pendingTake()
        val voice = fragment.voiceControllerForTest()
        assertTrue(fragment.canBeginSlide())
        voice.attachPendingRecordingForTest(take)
        assertFalse("a swipe would discard the unsent voice message", fragment.canBeginSlide())
        assertFalse("Back must not silently discard it either", fragment.onBackPressed(false))
        val composer = descendants(fragment.fragmentView).filterIsInstance<org.telegram.ui.Components.ChatActivityEnterView>().single()
        assertTrue("the finished take enters the composer editor", composer.hasAudioToSend())
        harness.idleClock(500)
        harness.layoutApp()
        harness.renderApp("chat-voice-review")
        assertTrue("the composer sends the reviewed take", composer.sendButtonInternal.performClick())
        harness.await("the accepted voice write and its targeted readback") {
            voice.pendingForTest() == null &&
                fragment.chatMessageForTest(0)?.let { it.id == 4711L && it.uploads.singleOrNull()?.extension == "m4a" } == true
        }
        assertTrue("the accepted take no longer blocks swiping", fragment.canBeginSlide())

        val uploadBody = site.requestBodyFor("uploads.json")
        assertNotNull("the clip was uploaded", uploadBody)
        assertTrue("as the site's chat-composer kind", uploadBody!!.contains("chat-composer"))
        assertFalse("an upload carries no channel_id", uploadBody.contains("channel_id"))

        val fields = formFields(site.requestBodyFor("chat/71.json"))
        assertEquals("the message may be blank when an upload is attached", "", fields["message"]?.single())
        assertEquals("the upload is referenced by id", "4211", fields["upload_ids[]"]?.single())
        assertTrue("the readback asked for the accepted id",
            site.queriesFor("chat/api/channels/71/messages.json").any { it.contains("target_message_id=4711") })
        assertFalse("the take is spent", take.file.exists())
        assertNull("no take is kept after an accepted write", voice.pendingForTest())
        assertFalse("the editor is away", composer.hasAudioToSend())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aRefusedUploadKeepsTheTakeAndWritesNothing() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveResponse("uploads.json") {
            MockResponse().setResponseCode(422).setBody("""{"errors":["不允许上传音频"]}""")
        }

        val fragment = openChannel()
        harness.await("the messages") { fragment.messageCount() == 3 }

        val take = pendingTake()
        val voice = fragment.voiceControllerForTest()
        voice.attachPendingRecordingForTest(take)
        voice.send()
        harness.await("the refused upload") {
            site.requestPaths.contains("uploads.json") && !voice.isUploadingForTest()
        }

        assertTrue("the take is kept for a retry", take.file.exists())
        assertNotNull("the take is still pending", voice.pendingForTest())
        harness.idleClock(300)
        harness.renderApp("chat-voice-refused")
        assertFalse("no message follows a refused upload", site.requestPaths.contains("chat/71.json"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aRefusedMessageWriteReusesTheUploadIdAndNeverResends() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveJson("uploads.json", audioUploadResponse())
        val accepted = java.util.concurrent.atomic.AtomicBoolean(false)
        site.serveFor("chat/71.json") { _ ->
            if (accepted.get()) {
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"success":"OK","message_id":4711}""")
            } else {
                MockResponse().setResponseCode(422).setBody("""{"errors":["频道不允许上传"]}""")
            }
        }

        val fragment = openChannel()
        harness.await("the messages") { fragment.messageCount() == 3 }

        val take = pendingTake()
        val voice = fragment.voiceControllerForTest()
        voice.attachPendingRecordingForTest(take)
        voice.send()
        harness.await("the refused message write") {
            site.requestPaths.contains("chat/71.json") && !voice.isUploadingForTest()
        }

        assertEquals("the clip was uploaded once", 1, site.requestPaths.count { it == "uploads.json" })
        assertEquals("the refused write is not replayed by itself", 1,
            site.requestPaths.count { it == "chat/71.json" })
        assertNotNull("the take is kept", voice.pendingForTest())

        // The site accepts the retry: the same upload id is referenced, and the clip is not uploaded
        // a second time.
        accepted.set(true)
        voice.send()
        harness.await("the accepted retry") {
            site.requestPaths.count { it == "chat/71.json" } == 2 && voice.pendingForTest() == null
        }

        assertEquals("the retry does not upload the clip twice", 1,
            site.requestPaths.count { it == "uploads.json" })
        val fields = formFields(site.requestBodiesFor("chat/71.json").last())
        assertEquals("the retry references the accepted upload", "4211", fields["upload_ids[]"]?.single())
        assertFalse("the accepted take is spent", take.file.exists())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aSessionChangeCancelsThePendingTake() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))

        val fragment = openChannel()
        harness.await("the messages") { fragment.messageCount() == 3 }

        val take = pendingTake()
        val voice = fragment.voiceControllerForTest()
        voice.attachPendingRecordingForTest(take)
        assertTrue("the take exists before the change", take.file.exists())

        val container = NativeDo.container(harness.context)
        kotlinx.coroutines.runBlocking {
            container.sessionCoordinator.markExpired(
                io.github.baba983.nativedo.core.session.SessionExpiredReason.CookieMissing,
            )
        }
        harness.await("the expired-session state") { fragment.stateForTest() != null }
        harness.idleClock(200)

        assertNull("a stale take is dropped on a session change", voice.pendingForTest())
        assertFalse("its private file goes with it", take.file.exists())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aReceivedVoiceMessageIsPlayedThroughTheSessionAwareCache() {
        serveJoinedChannel()
        site.serveImage("uploads/default/original/2X/9/voice-1.m4a", ByteArray(2048) { 0x22 }, "audio/mp4")
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages-audio.json"))

        val fragment = openChannel()
        harness.await("the audio message") { fragment.messageCount() == 1 }
        harness.layoutApp()
        harness.idleClock(200)

        assertNotNull("the audio message drew a bubble", fragment.bubbleForTest(0))
        harness.drawApp()
        val row = ArrayList<View>().also { fragment.fragmentView.findViewsWithText(it, "播放", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION) }.single()
        assertTrue(row.performClick())
        fragment.onPause()
        harness.await("the clip to be fetched with the session") {
            site.requestPaths.contains("uploads/default/original/2X/9/voice-1.m4a")
        }
        harness.idleClock(500)
        assertEquals("a late download cannot start after pause", "播放", row.contentDescription)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun cancellingAReceivedVoiceLoadRestoresPlayWithoutStartingTheLateClip() {
        serveJoinedChannel()
        val path = "uploads/default/original/2X/9/voice-1.m4a"
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponse(path) {
            release.await(15, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse().setHeader("Content-Type", "audio/mp4").setBody("clip")
        }
        io.github.baba983.nativedo.topic.SiteAudio.get().playerForTest = ::ClockPlayer
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages-audio.json"))
        val fragment = openChannel()
        harness.await("the audio message") { fragment.messageCount() == 1 }
        harness.layoutApp()
        harness.drawApp()
        val button = rowButton(fragment, "播放")
        val ring = org.robolectric.util.ReflectionHelpers.getField<RadialProgress2>(button, "ring")
        val row = button.parent as io.github.baba983.nativedo.topic.PlaybackControls
        val time = descendants(row).filterIsInstance<android.widget.TextView>().single { it.text == "--:--" }
        try {
            button.performClick()
            harness.await("the outstanding voice request") { path in site.requestPaths }
            assertEquals(MediaActionDrawable.ICON_CANCEL, ring.icon)
            assertEquals("取消播放", button.contentDescription)
            assertEquals("加载中", time.text.toString())
            harness.renderApp("audio-loading-cancel")
            button.performClick()
            assertEquals(MediaActionDrawable.ICON_PLAY, ring.icon)
            assertEquals("播放", button.contentDescription)
            assertEquals("--:--", time.text.toString())
            harness.renderApp("audio-cancelled")
        } finally {
            release.countDown()
        }
        val cache = org.telegram.messenger.FileLoader.getDirectory(org.telegram.messenger.FileLoader.MEDIA_DIR_CACHE)
        harness.await("the cancelled request to finish caching") {
            File(cache, "chat-audio").listFiles()?.any { it.name.endsWith("-voice-1.m4a") && it.length() == 4L } == true
        }
        harness.idleClock(500)
        assertNull(row.player)
        assertFalse(rowButton(fragment, "音频选项").isShown)
        assertNull(strip())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun onlyTheCompletedClipCanBeSavedAndCancellingThePickerWritesNothing() {
        val fragment = playReceivedClip()
        val activity = shadowOf(harness.activity)
        val cancelled = Uri.parse("content://documents/cancelled.m4a")
        val discarded = ByteArrayOutputStream()
        shadowOf(harness.context.contentResolver).registerOutputStream(cancelled, discarded)
        activity.receiveResult(audioPicker(fragment), Activity.RESULT_CANCELED, Intent().setData(cancelled))
        harness.idleClock(400)
        val destination = Uri.parse("content://documents/voice.m4a")
        val saved = ByteArrayOutputStream()
        shadowOf(harness.context.contentResolver).registerOutputStream(destination, saved)
        activity.receiveResult(audioPicker(fragment), Activity.RESULT_OK, Intent().setData(destination))
        harness.awaitNote("附件已保存")
        assertEquals(0, discarded.size())
        org.junit.Assert.assertArrayEquals(ByteArray(2048) { 0x22 }, saved.toByteArray())
        assertEquals(1, site.requestPaths.count { it.endsWith("/voice-1.m4a") })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun expiryWhileChoosingADestinationCannotExportAudio() = rejectedAudioSave {
        NativeDo.container(harness.context).sessionCoordinator.markExpired(
            io.github.baba983.nativedo.core.session.SessionExpiredReason.CookieMissing,
        )
    }

    @Test
    fun switchingReaderWhileChoosingADestinationCannotExportAudio() = rejectedAudioSave {
        NativeDo.container(harness.context).sessionCoordinator.completeLoginFromWebViewStaged("carol", "Carol")
    }

    @Test
    fun aTruncatedCacheFileIsNotExported() = rejectedAudioSave {
        val cache = org.telegram.messenger.FileLoader.getDirectory(org.telegram.messenger.FileLoader.MEDIA_DIR_CACHE)
        val clips = File(cache, "chat-audio").listFiles().orEmpty().filter { it.name.endsWith("-voice-1.m4a") }
        assertTrue(clips.isNotEmpty())
        clips.forEach { it.writeBytes(byteArrayOf(1)) }
    }

    private fun rejectedAudioSave(invalidate: suspend () -> Unit) {
        val picker = audioPicker(playReceivedClip())
        val destination = Uri.parse("content://documents/rejected.m4a")
        val output = ByteArrayOutputStream()
        shadowOf(harness.context.contentResolver).registerOutputStream(destination, output)
        kotlinx.coroutines.runBlocking { invalidate() }
        shadowOf(harness.activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(destination))
        val drained = java.util.concurrent.atomic.AtomicBoolean()
        org.telegram.messenger.Utilities.globalQueue.postRunnable { drained.set(true) }
        harness.await("the save queue to drain") { drained.get() }
        assertEquals(0, output.size())
        harness.assertNoTelegramSideEffects()
    }

    private fun playReceivedClip(): ChatChannelFragment {
        serveJoinedChannel()
        servePlayableClip()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages-audio.json"))
        val fragment = openChannel()
        harness.await("the audio message") { fragment.messageCount() == 1 }
        harness.layoutApp()
        harness.drawApp()
        assertFalse(rowButton(fragment, "音频选项").isShown)
        rowButton(fragment, "播放").performClick()
        harness.await("the downloaded clip") { descendants(fragment.fragmentView).any { it.contentDescription == "音频选项" && it.isShown } }
        harness.layoutApp()
        harness.idleClock(500)
        return fragment
    }

    private fun audioPicker(fragment: ChatChannelFragment): Intent {
        rowButton(fragment, "音频选项").performClick()
        harness.idleClock(300)
        clickMenuItem(latestItemOptionsMenu(harness.activity), "另存为…")
        val activity = shadowOf(harness.activity)
        harness.await("the audio document picker") { activity.peekNextStartedActivityForResult() != null }
        val picker = activity.nextStartedActivityForResult.intent
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
        assertEquals("audio/mp4", picker.type)
        assertEquals("voice-1.m4a", picker.getStringExtra(Intent.EXTRA_TITLE))
        return picker
    }

    @Test
    fun previewingASeekDoesNotMoveThePlayerUntilRelease() {
        serveJoinedChannel()
        servePlayableClip()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages-audio.json"))
        val fragment = openChannel()
        harness.await("the audio message") { fragment.messageCount() == 1 }
        harness.layoutApp()
        harness.drawApp()
        val row = descendants(fragment.fragmentView).filterIsInstance<io.github.baba983.nativedo.topic.PlaybackControls>().single()
        val seek = descendants(row).filterIsInstance<org.telegram.ui.Components.SeekBarView>().single()
        assertFalse(seek.isEnabled)
        rowButton(fragment, "播放").performClick()
        harness.await("known duration") { harness.layoutApp(); seek.isEnabled }
        val player = checkNotNull(row.player)
        player.pause()
        harness.idleClock(500)
        val start = player.currentPosition
        fun touch(action: Int, fraction: Float) {
            val event = android.view.MotionEvent.obtain(0, 0, action, seek.width * fraction, seek.height / 2f, 0)
            seek.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(android.view.MotionEvent.ACTION_DOWN, .05f)
        touch(android.view.MotionEvent.ACTION_MOVE, .3f)
        touch(android.view.MotionEvent.ACTION_MOVE, .7f)
        assertEquals(start, player.currentPosition)
        val spoken = seek.createAccessibilityNodeInfo().text.toString()
        assertTrue(spoken, "共 60 分 0 秒" in spoken && "已播放 0 分" !in spoken)
        harness.renderApp("audio-seek-preview")
        touch(android.view.MotionEvent.ACTION_UP, .7f)
        harness.idle()
        assertTrue(player.currentPosition in 2_160_000L..3_060_000L)
        // Feed an incomplete group of eight samples through the real chunk callback. A tap
        // must not seek, and a cancelled drag must not commit the preview.
        row.waveform(java.io.File(harness.activity.cacheDir, "voice.ogg"))
        val loader = row.javaClass.getDeclaredField("loader").apply { isAccessible = true }.get(row)
        @Suppress("UNCHECKED_CAST")
        val chunk = loader.javaClass.getDeclaredField("onChunkReceived").apply { isAccessible = true }
            .get(loader) as org.telegram.messenger.Utilities.Callback2<ShortArray, Int>
        chunk.run(ShortArray(39) { (it + 1).toShort() }, 39)
        harness.renderApp("audio-waveform-loaded")
        val before = player.currentPosition
        touch(android.view.MotionEvent.ACTION_DOWN, .8f)
        assertTrue("the waveform captures the press before the drag threshold", seek.isDragging)
        touch(android.view.MotionEvent.ACTION_MOVE, .6f)
        touch(android.view.MotionEvent.ACTION_MOVE, .35f)
        touch(android.view.MotionEvent.ACTION_CANCEL, .35f)
        assertEquals(before, player.currentPosition)
        touch(android.view.MotionEvent.ACTION_DOWN, .8f)
        touch(android.view.MotionEvent.ACTION_MOVE, .6f)
        touch(android.view.MotionEvent.ACTION_MOVE, .35f)
        assertEquals(before, player.currentPosition)
        touch(android.view.MotionEvent.ACTION_UP, .35f)
        assertTrue(player.currentPosition < before - 1_000_000L)
        val after = player.currentPosition
        assertFalse(player.playWhenReady)
        touch(android.view.MotionEvent.ACTION_DOWN, .9f)
        touch(android.view.MotionEvent.ACTION_UP, .9f)
        assertTrue("tap should resume at $after, now ${player.currentPosition}", player.playWhenReady)
        assertEquals(after, player.currentPosition)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Audio belongs to the app once it plays. The failure modes: leaving the channel cuts it off; the
     * strip on the next screen missing, naming the wrong thing or driving nothing; its tap opening
     * Telegram's chat, or the channel at the wrong message; the row on return starting a second player;
     * the list left with the strip's gap after it closes; and playing on behind other apps.
     */
    @Test
    fun audioKeepsPlayingInTheStripAfterLeavingTheChannel() {
        serveJoinedChannel()
        servePlayableClip()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages-audio.json"))
        val fragment = openChannel()
        harness.await("the audio message") { fragment.messageCount() == 1 }
        harness.layoutApp()
        harness.idleClock(200)
        harness.drawApp()
        assertNull("no strip before anything plays", strip())
        rowButton(fragment, "播放").performClick()
        harness.await("the strip in the channel") { harness.layoutApp(); strip() != null }
        harness.idleClock(600)
        assertEquals("alice 站点反馈", stripTitle())
        repeat(20) { harness.drawApp(); harness.idleClock(20) }
        harness.renderApp("audio-strip-channel")

        fragment.finishFragment(false)
        harness.await("the home list") { harness.visibleFragmentName() == "TopicListFragment" }
        harness.layoutApp()
        harness.idleClock(600)
        assertEquals("the strip follows the reader home", "alice 站点反馈", stripTitle())
        assertFalse("and the audio plays on", org.telegram.messenger.MediaController.getInstance().isMessagePaused)
        val playing = org.telegram.messenger.MediaController.getInstance().playingMessageObject
        assertTrue("its progress moves: ${playing.audioProgress}", playing.audioProgress > 0f)
        harness.renderApp("audio-strip-home")

        stripButton("playButton").performClick()
        harness.idle()
        assertTrue("the strip pauses it", org.telegram.messenger.MediaController.getInstance().isMessagePaused)
        stripButton("playButton").performClick()
        assertFalse("and resumes it", org.telegram.messenger.MediaController.getInstance().isMessagePaused)

        assertTrue(strip()!!.performClick())
        harness.await("the channel the audio is from") {
            (harness.visibleFragment() as? ChatChannelFragment)?.messageCount() == 1
        }
        val again = harness.visibleFragment() as ChatChannelFragment
        assertTrue("opened at the message itself",
            site.queriesFor("chat/api/channels/71/messages.json").last().contains("target_message_id=4711"))
        harness.layoutApp()
        harness.idleClock(300)
        harness.drawApp()
        rowButton(again, "暂停").performClick()
        assertTrue("the row drives the same player", org.telegram.messenger.MediaController.getInstance().isMessagePaused)
        assertTrue(org.telegram.messenger.MediaController.getInstance().playingMessageObject === playing)
        rowButton(again, "播放").performClick()

        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any?>(harness.activity, "onStop")
        assertTrue("it does not play behind other apps", org.telegram.messenger.MediaController.getInstance().isMessagePaused)

        val list = descendants(again.fragmentView).filterIsInstance<org.telegram.ui.Components.RecyclerListView>().first { it.layoutManager is androidx.recyclerview.widget.LinearLayoutManager && it.childCount > 0 }
        val withStrip = list.paddingTop
        stripButton("closeButton").performClick()
        harness.await("the strip to leave") { harness.idleClock(50); harness.layoutApp(); strip() == null }
        harness.idleClock(600)
        assertEquals("the list takes the strip's room back",
            org.telegram.messenger.AndroidUtilities.dp(43f), withStrip - list.paddingTop)
        assertNull(org.telegram.messenger.MediaController.getInstance().playingMessageObject)
        rowButton(again, "播放")
        harness.assertNoTelegramSideEffects()
    }

    /** Audio fetched with one account's session must not outlive that session. */
    @Test
    fun aSessionChangeStopsTheAudio() {
        serveJoinedChannel()
        servePlayableClip()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages-audio.json"))
        val fragment = openChannel()
        harness.await("the audio message") { fragment.messageCount() == 1 }
        harness.layoutApp()
        harness.idleClock(200)
        harness.drawApp()
        rowButton(fragment, "播放").performClick()
        harness.await("playback") { org.telegram.messenger.MediaController.getInstance().playingMessageObject != null }
        fragment.finishFragment(false)
        harness.await("the home list") { harness.visibleFragmentName() == "TopicListFragment" }
        kotlinx.coroutines.runBlocking {
            NativeDo.container(harness.context).sessionCoordinator.markExpired(
                io.github.baba983.nativedo.core.session.SessionExpiredReason.CookieMissing,
            )
        }
        harness.await("the audio to stop") { org.telegram.messenger.MediaController.getInstance().playingMessageObject == null }
        harness.assertNoTelegramSideEffects()
    }

    // ------------------------------------------------------------------ helpers

    private fun rowButton(fragment: ChatChannelFragment, label: String): View {
        harness.idle()
        val row = descendants(fragment.fragmentView).single { it.javaClass.simpleName == "PlaybackControls" }
        return descendants(row).single { it.contentDescription == label }
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        ((view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).flatMap { descendants(group.getChildAt(it)) } }
            ?: emptyList())

    /** The player strip the reader can see on the screen in front. */
    private fun strip(): org.telegram.ui.Components.FragmentContextView? =
        descendants(harness.visibleFragment()!!.fragmentView)
            .filterIsInstance<io.github.baba983.nativedo.topic.AudioBar>().single()
            .takeIf { it.occupiedHeight() > 0 }
            ?.let { bar -> descendants(bar).filterIsInstance<org.telegram.ui.Components.FragmentContextView>().single() }

    private fun stripField(name: String): Any =
        org.telegram.ui.Components.FragmentContextView::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.get(strip()!!)!!

    private fun stripButton(name: String) = stripField(name) as View

    private fun stripTitle(): String =
        (stripField("titleTextView") as org.telegram.ui.Components.AudioPlayerAlert.ClippingTextViewSwitcher)
            .textView.text.toString()

    /** The clip's bytes are not audio, and a JVM decodes none: a clock stands in for ExoPlayer. */
    private fun servePlayableClip() {
        site.serveImage("uploads/default/original/2X/9/voice-1.m4a", ByteArray(2048) { 0x22 }, "audio/mp4")
        io.github.baba983.nativedo.topic.SiteAudio.get().playerForTest = ::ClockPlayer
    }

    private fun pendingTake(): VoiceRecording {
        val file = File(File(harness.activity.cacheDir, "voice-recordings").apply { mkdirs() }, "voice-test.m4a")
        file.writeBytes(ByteArray(2048) { 0x11 })
        return VoiceRecording(file, file.name, "audio/mp4", 1_500L)
    }

    private fun audioUploadResponse(): String = """
        {"id":4211,
         "url":"https://linux.do/uploads/default/original/2X/9/voice-1.m4a",
         "original_filename":"voice-1.m4a",
         "extension":"m4a",
         "short_url":"upload://9d5a.m4a",
         "human_filesize":"12.3 KB"}
    """.trimIndent()

    private fun formFields(body: String?): Map<String, List<String>> {
        if (body.isNullOrEmpty()) return emptyMap()
        val fields = linkedMapOf<String, MutableList<String>>()
        for (pair in body.split('&')) {
            if (pair.isEmpty()) continue
            val index = pair.indexOf('=')
            val key = URLDecoder.decode(if (index < 0) pair else pair.substring(0, index), "UTF-8")
            val value = if (index < 0) "" else URLDecoder.decode(pair.substring(index + 1), "UTF-8")
            fields.getOrPut(key) { mutableListOf() }.add(value)
        }
        return fields
    }

    private fun serveJoinedChannel() {
        site.serveJson("chat/api/channels/71.json", harness.fixture("chat-channel.json"))
        site.serveJson("chat/api/channels/71/read.json", harness.fixture("chat-read.json"))
    }

    private fun openChannel(): ChatChannelFragment {
        harness.bootApp()
        harness.await("the topic list to load") { harness.visibleFragmentName() == "TopicListFragment" }
        val fragment = ChatChannelFragment.forChannel(71L, "站点反馈")
        harness.present(fragment)
        return fragment
    }
}


@org.robolectric.annotation.Implements(org.telegram.ui.Stories.recorder.FfmpegAudioWaveformLoader::class, isInAndroidSdk = false)
internal class ShadowWaveform {
    @org.robolectric.annotation.Implementation
    fun init(path: String, count: Int) = Unit
}

/** A long track (the harness's clock leaps while it idles) whose position follows the clock while it plays. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ClockPlayer : androidx.media3.common.SimpleBasePlayer(android.os.Looper.getMainLooper()) {
    private var current = State.Builder()
        .setAvailableCommands(androidx.media3.common.Player.Commands.Builder().addAllCommands().build()).build()

    override fun getState() = current

    private fun update(change: State.Builder.() -> Unit): com.google.common.util.concurrent.ListenableFuture<*> {
        val position = contentPosition
        current = current.buildUpon().apply {
            if (!current.timeline.isEmpty) setContentPositionMs(position)
            change()
        }.build()
        return com.google.common.util.concurrent.Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(items: MutableList<androidx.media3.common.MediaItem>, index: Int, positionMs: Long) =
        update { setPlaylist(listOf(MediaItemData.Builder("clip").setMediaItem(items.single()).setDurationUs(3_600_000_000).build())) }

    override fun handlePrepare() = update { setPlaybackState(androidx.media3.common.Player.STATE_READY) }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) =
        update { setContentPositionMs(positionMs) }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) =
        update { setPlayWhenReady(playWhenReady, androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }

    override fun handleSetPlaybackParameters(parameters: androidx.media3.common.PlaybackParameters) =
        update { setPlaybackParameters(parameters) }

    override fun handleSetAudioAttributes(attributes: androidx.media3.common.AudioAttributes, handleAudioFocus: Boolean) =
        update { setAudioAttributes(attributes) }

    var released = false
        private set

    override fun handleRelease() = update { released = true }
}
