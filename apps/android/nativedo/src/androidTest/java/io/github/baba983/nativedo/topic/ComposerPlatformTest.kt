package io.github.baba983.nativedo.topic

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.media.VoiceRecorder
import io.github.baba983.nativedo.core.media.VoiceRecording
import io.github.baba983.nativedo.core.model.Tag
import io.github.baba983.nativedo.core.session.SessionSnapshot
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.ChatActivityEnterView

class ComposerPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer
    private var activity: NativeDoActivity? = null
    private lateinit var topic: TopicFragment
    private lateinit var composer: ChatActivityEnterView
    private val cache = File(instrumentation.targetContext.cacheDir, "composer-test")

    @Before fun start() {
        site.start()
        site.serveSinglePost(101) {}
        site.serveFixture("categories.json", "categories.json")
        site.serveJson("session/current.json", """{"current_user":{"id":7,"username":"baba","name":"Baba"}}""")
        container = site.authenticatedContainer(instrumentation.targetContext)
        NativeDo.setContainerFactory { container }
        cache.mkdirs()
    }

    @After fun stop() {
        activity?.let { shell ->
            main { shell.finish() }
            await("composer activity destroyed") { shell.isDestroyed }
        }
        NativeDo.setContainerFactory { AppContainer(it, NativeDo.SITE_URL, null, null) }
        site.stop()
        cache.deleteRecursively()
    }

    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10000
        while (!main(condition)) {
            if (SystemClock.elapsedRealtime() >= deadline) fail(description)
            SystemClock.sleep(40)
        }
    }

    private fun openComposer(create: () -> BaseFragment) {
        val intent = Intent(instrumentation.targetContext, NativeDoActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val shell = instrumentation.startActivitySync(intent) as NativeDoActivity
        activity = shell
        await("signed-in home") { "latest.json" in site.requestPaths }
        val page = main { create().also { shell.present(it) } }
        await("composer laid out") { page.fragmentView?.isLaidOut == true }
        fun views(view: View): List<View> = buildList {
            add(view)
            if (view is ViewGroup) repeat(view.childCount) { addAll(views(view.getChildAt(it))) }
        }
        composer = main { views(page.fragmentView).filterIsInstance<ChatActivityEnterView>().single() }
    }

    private fun openReply() {
        openComposer { TopicFragment.forTopic(101, "Composer").also { topic = it } }
        await("topic loaded") { "t/101.json" in site.requestPaths && topic.voiceControllerForTest() != null }
    }

    @Test fun switchingAccountsCannotSendAnotherReadersPrivateDraft() {
        lateinit var message: NewTopicFragment
        openComposer { NewTopicFragment.privateMessage("alice").also { message = it } }
        main {
            assertNotNull(message.voiceControllerForTest())
            message.titleField().setText("Note")
            composer.setFieldText("private draft")
            container.sessionStore.save(container.sessionStore.snapshot()!!.copy(username = "other"))
            composer.sendMessage()
        }
        await("send refused and private draft retained") {
            message.visibleDialog?.isShowing == true && composer.fieldText.toString() == "private draft"
        }
        assertFalse("posts.json" in site.requestPaths)
    }

    @Test fun aLateRefusalRestoresTheSentTextBeforeTheNextThought() {
        val gate = CountDownLatch(1)
        site.serveResponse("posts.json") {
            gate.await(8, TimeUnit.SECONDS)
            MockResponse().setResponseCode(422).setBody("""{"errors":["refused"]}""")
        }
        openReply()
        try {
            main {
                composer.setFieldText("first thought")
                composer.sendMessage()
            }
            await("reply in flight") { "posts.json" in site.requestPaths }
            main { composer.setFieldText("next thought") }
        } finally {
            gate.countDown()
        }
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        val combined = "first thought\n\nnext thought"
        await("both thoughts visible and persisted") {
            composer.fieldText.toString() == combined && container.topicReplyDraftStore.load(key).raw == combined
        }
        assertEquals("first thought", form("posts.json")["raw"])
    }

    @Test fun spanOnlyEditPersistsAndTheSendCallbackUsesMarkdown() {
        site.serveFixture("posts.json", "post-enqueued.json")
        openReply()
        main {
            composer.setFieldText("**raw** hello")
            composer.editField!!.apply {
                setSelection(8, 13)
                makeSelectedBold()
            }
        }
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        val expected = "**raw** **hello**"
        await("formatting saved") { container.topicReplyDraftStore.load(key).raw == expected }
        main { composer.sendMessage() }
        await("moderation queue accepted the draft") {
            "posts.json" in site.requestPaths && container.topicReplyDraftStore.load(key).raw.isEmpty()
        }
        assertEquals(expected, form("posts.json").getValue("raw"))
    }

    @Test fun challengeOffersVerificationWithoutLoggingOutOrResending() {
        site.serveResponse("posts.json") {
            MockResponse().setResponseCode(403).setHeader("Content-Type", "text/html")
                .setHeader("cf-mitigated", "challenge").setBody("<title>Just a moment...</title>")
        }
        openReply()
        main {
            composer.setFieldText("keep this reply")
            composer.sendMessage()
        }
        await("manual recovery offered") { topic.visibleDialog?.isShowing == true }
        main {
            val dialog = topic.visibleDialog as org.telegram.ui.ActionBar.AlertDialog
            assertNotNull(dialog.getButton(-2))
            dialog.getButton(-2).performClick()
        }
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        await("draft kept after cancelling verification") {
            composer.editField!!.text.toString() == "keep this reply" &&
                container.topicReplyDraftStore.load(key).raw == "keep this reply"
        }
        assertEquals("baba", container.sessionStore.snapshot()?.username)
        assertTrue(container.cookieJar.hasAuthenticatedCookies())
        assertEquals(1, site.requestBodiesFor("posts.json").size)
    }

    @Test fun richPasteReplacesOnlyTheSelectionAndKeepsTheCaret() {
        openReply()
        main {
            composer.setFieldText("before old after")
            val field = composer.editField!!
            field.setSelection(7, 10)
            DiscourseRichText.pasteHtml(field, "<p><strong>new</strong></p>")
            assertEquals("before **new** after", field.text.toString())
            field.onCreateInputConnection(EditorInfo())!!.commitText("!", 1)
            assertEquals("before **new**! after", field.text.toString())
        }
        assertFalse("posts.json" in site.requestPaths)
    }

    @Test fun aBusyComposerReleasesTheSecondGrantAndOnlyInsertsTheFirstUpload() {
        site.serveFixture("uploads.json", "upload-response.json")
        openReply()
        val first = File(cache, "first.png").apply { writeText("first-file-bytes") }
        val second = File(cache, "second.png").apply { writeText("other-file-bytes") }
        val released = AtomicInteger()
        val refused = AtomicInteger()
        main {
            composer.setFieldText("draft")
            topic.attachMediaUri(Uri.fromFile(first)) { released.incrementAndGet(); first.delete() }
            topic.attachMediaUri(Uri.fromFile(second)) { refused.incrementAndGet() }
        }
        await("the accepted upload in the field") {
            composer.editField!!.text.toString() == "draft\n![screenshot.png|1080x720](upload://9d5a2f6f0a1b2c3d4e5f60718293a4b5c6d7e8f9.png)\n"
        }
        assertEquals(1, released.get())
        assertEquals(1, refused.get())
        assertTrue(site.requestBodiesFor("uploads.json").single().contains("first-file-bytes"))
        assertFalse("posts.json" in site.requestPaths)
    }

    @Test fun aBatchKeepsAcceptedFilesAndStopsAtTheFirstRefusal() {
        val calls = AtomicInteger()
        site.serveResponse("uploads.json") {
            if (calls.incrementAndGet() == 1) {
                MockResponse().setBody("""{"id":42,"url":"/one.png","short_url":"upload://one.png"}""")
            } else {
                MockResponse().setResponseCode(422).setBody("""{"errors":["refused"]}""")
            }
        }
        openReply()
        val uris = (1..3).map { index ->
            val dir = File(cache, "source$index").apply { mkdirs() }
            Uri.fromFile(File(dir, "same.png").apply { writeText("bytes-of-file-$index") })
        }
        val inserts = mutableListOf<String>()
        val busy = mutableListOf<Boolean>()
        var failed = false
        main {
            val progress = DiscourseComposerDelegate.UploadProgress(composer.context)
            DiscourseAttachmentUpload.upload(composer.context, container, uris, null, progress,
                object : DiscourseAttachmentUpload.Sink {
                    override fun isActive() = true
                    override fun onUploadingChanged(uploading: Boolean) { busy += uploading }
                    override fun onUploaded(markup: String) { inserts += markup }
                    override fun onUploadFailed(error: Throwable) { failed = true }
                })
        }
        await("batch stopped") { failed }
        assertEquals(listOf(true, false), busy)
        assertEquals(listOf("![same.png](upload://one.png)"), inserts)
        val uploads = site.requestBodiesFor("uploads.json")
        assertEquals(2, uploads.size)
        assertTrue("bytes-of-file-1" in uploads[0] && "bytes-of-file-2" in uploads[1])
        assertFalse("posts.json" in site.requestPaths)
    }

    private fun take(duration: Long = 1500): VoiceRecording {
        val file = File(cache, "voice.m4a").apply { writeBytes(ByteArray(64)) }
        return VoiceRecording(file, file.name, "audio/mp4", duration, byteArrayOf(1, 2, 3))
    }

    @Test fun aRefusedRecordingStaysInReviewUntilOneExplicitRetry() {
        val attempts = AtomicInteger()
        site.serveResponse("uploads.json") {
            if (attempts.incrementAndGet() == 1) {
                MockResponse().setResponseCode(422).setBody("""{"errors":["拒绝上传"]}""")
            } else {
                MockResponse().setBody("""{"id":42,"url":"/voice.m4a","original_filename":"voice.m4a","short_url":"upload://x.m4a"}""")
            }
        }
        openReply()
        val recording = take()
        val voice = main { topic.voiceControllerForTest()!! }
        main {
            voice.attachPendingRecordingForTest(recording)
            assertFalse(topic.canBeginSlide())
            voice.send()
            voice.send()
        }
        await("refused upload returned to review") { attempts.get() > 0 && !voice.isUploadingForTest() }
        assertEquals(1, attempts.get())
        assertTrue(recording.file.exists())
        main {
            assertTrue(composer.hasAudioToSend())
            assertTrue(composer.editField!!.text.isEmpty())
            voice.send()
        }
        await("audio embedded, not posted") {
            composer.editField!!.text.toString() == "![voice.m4a|audio](upload://x.m4a)\n" && !composer.hasAudioToSend()
        }
        assertEquals(2, attempts.get())
        assertTrue(site.requestBodiesFor("uploads.json").all { "composer" in it && "chat-composer" !in it })
        assertFalse(recording.file.exists())
        assertFalse("posts.json" in site.requestPaths)
    }

    @Test fun captureCannotRestartOrCrossAccountsAndDiscardDeletesTheFile() {
        openReply()
        main {
            val voice = topic.voiceControllerForTest()!!
            val host = voice.boundRecordHostForTest()
            var recording = take(699)
            voice.recorderFactoryForTest = {
                object : VoiceRecorder {
                    override val isRecording = true
                    override fun start() = true
                    override fun stop() = recording
                    override fun abort() { recording.file.delete() }
                    override fun release() = Unit
                }
            }
            assertTrue(host.onComposerRecordStart(0, 0))
            assertFalse(host.onComposerRecordStart(0, 0))
            host.onComposerRecordStop(1)
            assertFalse(recording.file.exists())
            assertFalse(voice.hasTake)
            recording = take(700)
            assertTrue(host.onComposerRecordStart(0, 0))
            host.onComposerRecordTogglePause()
            assertTrue(host.isComposerRecordingPaused())
            assertTrue(voice.hasTake)
            voice.cancel()
            assertFalse(recording.file.exists())
            recording = take()
            assertTrue(host.onComposerRecordStart(0, 0))
            container.sessionStore.save(SessionSnapshot("other", "Other", "", System.currentTimeMillis()))
            host.onComposerRecordStop(1)
            assertFalse(voice.hasTake)
            assertFalse(recording.file.exists())
        }
        assertFalse("uploads.json" in site.requestPaths)
    }

    private fun form(path: String) = site.requestBodiesFor(path).single().split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    @Test fun webDraftSavePreservesSequenceAndUnknownFieldsAndDoesNotDelete() = runBlocking {
        site.serveFixture("drafts.json", "drafts.json")
        val api = container.discourseApiClient
        val draft = api.fetchDrafts(0, 20).first { it.isNewTopic }
        site.serveJson("drafts.json", "{}")
        api.saveDraft(draft.copy(raw = "new & revised"))
        val sent = form("drafts.json")
        assertEquals("new_topic_1766400000000", sent["draft_key"])
        assertEquals("3", sent["sequence"])
        val data = JSONObject(sent.getValue("data"))
        assertEquals("new & revised", data.getString("reply"))
        assertEquals(61000, data.getInt("composerTime"))
        assertEquals(13, data.getJSONArray("tags").getJSONObject(0).getInt("id"))
        assertFalse(site.recordedRequests.any { it.startsWith("DELETE /drafts/") })
    }

    @Test fun topicEditSendsOriginalTitleAndTagsWithoutMovingCategories() = runBlocking {
        site.serveJson("t/101.json", """{"basic_topic":{"id":101,"title":"Normalized","fancy_title":"Normalized","slug":"t","posts_count":1}}""")
        val tags = listOf(Tag(13, "docker", "docker"), Tag(21, "linux", "linux"))
        assertEquals("Normalized", container.discourseApiClient.updateTopic(101, "Old", "New", null, tags, tags.take(1)))
        val sent = JSONObject(site.requestBodiesFor("t/101.json").single())
        assertEquals("Old", sent.getString("original_title"))
        assertEquals("New", sent.getString("title"))
        assertFalse(sent.has("category_id"))
        assertEquals(2, sent.getJSONArray("original_tags").length())
        assertEquals(21, sent.getJSONArray("original_tags").getJSONObject(1).getInt("id"))
        assertEquals(1, sent.getJSONArray("tags").length())
        assertEquals(13, sent.getJSONArray("tags").getJSONObject(0).getInt("id"))
    }
}
