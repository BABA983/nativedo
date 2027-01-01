package io.github.baba983.nativedo.topic

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.media3.common.Player
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.media.VoiceRecorder
import io.github.baba983.nativedo.core.media.VoiceRecording
import io.github.baba983.nativedo.core.model.Tag
import io.github.baba983.nativedo.core.model.CategorySummary
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.TopicDetail
import io.github.baba983.nativedo.core.session.SessionSnapshot
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraft
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraftKey
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraft
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import java.io.File
import java.lang.reflect.Proxy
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
import org.telegram.messenger.MediaController
import org.telegram.messenger.VideoEditedInfo
import org.telegram.ui.ActionBar.ActionBarMenuSubItem
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Cells.GroupCreateUserCell
import org.telegram.ui.Components.ChatActivityEnterTopView
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.ChatReplyContainer
import org.telegram.ui.Components.GroupCreateSpan
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.SeekBarView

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

    private fun openPage(create: () -> BaseFragment): BaseFragment {
        val intent = Intent(instrumentation.targetContext, NativeDoActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val shell = instrumentation.startActivitySync(intent) as NativeDoActivity
        activity = shell
        await("signed-in home") { "latest.json" in site.requestPaths }
        val page = main { create().also { shell.present(it) } }
        await("composer laid out") { page.fragmentView?.isLaidOut == true }
        return page
    }

    private fun openComposer(create: () -> BaseFragment) {
        val page = openPage(create)
        composer = main { page.fragmentView.allViews.filterIsInstance<ChatActivityEnterView>().single() }
    }

    private val View.allViews: Sequence<View> get() = sequence {
        yield(this@allViews)
        if (this@allViews is ViewGroup) repeat(childCount) { yieldAll(getChildAt(it).allViews) }
    }

    private fun openReply() {
        openComposer { TopicFragment.forTopic(101, "Composer").also { topic = it } }
        await("topic loaded") { "t/101.json" in site.requestPaths && topic.voiceControllerForTest() != null }
    }

    private fun touch(view: View, down: Long, action: Int, x: Float, y: Float) = main {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        view.dispatchTouchEvent(event)
        event.recycle()
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun slidingPreviewCancelsOnReleaseAndInsertsOnlyThePinnedResult() {
        site.serveFixture("gifs/categories.json", "gif-categories.json")
        site.serveFixture("gifs/search.json", "gif-search.json")
        val image = File(cache, "preview.gif").apply {
            writeBytes(android.util.Base64.decode("R0lGODlhCAAIAPAAAP8AAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAKAAAACwAAAAACAAIAAACB4SPqcvtXQAAIfkEACgAAAAsAAAAAAgACACAAAD/AAAAAgeEj6nL7V0AADs=", 0))
        }
        openReply()
        val picker = main {
            composer.setFieldText("leftXright")
            composer.editField!!.setSelection(4, 5)
            composer.emojiButton.performClick()
            val views = topic.fragmentView.allViews
            val picker = views.filterIsInstance<DiscourseGifPicker>().single()
            picker.imageFetcher = { image }
            views.filterIsInstance<TextView>().first { it.text.toString() == "GIF" }.performClick()
            picker
        }
        await("categories") { picker.allViews.any { it.contentDescription == "Trending" } }
        main { picker.search.searchEditText.setText("trending") }
        val grid = main { picker.allViews.filterIsInstance<RecyclerListView>().single() }
        await("two loaded results") { grid.childCount >= 2 && grid.getChildAt(1).contentDescription == "Clapping" && !grid.isAnimating }
        fun label(text: String) = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
            .filterIsInstance<TextView>().firstOrNull { it.text.toString() == text && it.isShown }
        fun press(index: Int, down: Long, action: Int, dy: Float = 0f) {
            val cell = main { grid.getChildAt(index) }
            touch(grid, down, action, cell.x + cell.width / 2, cell.y + cell.height / 2 + dy)
        }
        var down = SystemClock.uptimeMillis()
        press(0, down, MotionEvent.ACTION_DOWN)
        await("hold opens preview") { label("上滑保留预览，松手取消") != null }
        press(0, down, MotionEvent.ACTION_UP)
        await("release cancels") { label("插入草稿") == null && composer.fieldText.toString() == "leftXright" }
        down = SystemClock.uptimeMillis()
        press(0, down, MotionEvent.ACTION_DOWN)
        await("second preview") { label("插入草稿") != null }
        press(1, down, MotionEvent.ACTION_MOVE)
        await("second title") { label("Clapping") != null }
        press(1, down, MotionEvent.ACTION_MOVE, -grid.height.toFloat())
        press(1, down, MotionEvent.ACTION_UP, -grid.height.toFloat())
        await("preview pinned") { label("插入草稿") != null && label("松手后可插入草稿") == null }
        main { label("插入草稿")!!.performClick() }
        await("only the selection replaced") {
            composer.fieldText.toString() == "left\n![Clapping|320x240](${site.url("gifs/clapping.gif")})\nright"
        }
        assertFalse("posts.json" in site.requestPaths)
    }

    @Test fun audioDragBeforePlayWaitsForDurationAndSeeksOnce() {
        site.serveSinglePost(101) { it.put("cooked", "<p><audio controls src='/voice.m4a'></audio></p>") }
        openReply()
        fun seek() = topic.fragmentView.allViews.filterIsInstance<PlaybackControls>().firstOrNull()
            ?.allViews?.filterIsInstance<SeekBarView>()?.firstOrNull()
        await("audio row") { (seek()?.width ?: 0) > 100 }
        val bar = main { seek()!! }
        val listeners = mutableListOf<Player.Listener>()
        val seeks = mutableListOf<Long>()
        var duration = -1L
        var starts = 0
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "addListener" -> listeners.add(args!![0] as Player.Listener)
                "removeListener" -> listeners.remove(args!![0] as Player.Listener)
                "getDuration" -> duration
                "getCurrentPosition" -> 0L
                "getBufferedPercentage", "getPlaybackState" -> 0
                "getPlayWhenReady" -> false
                "seekTo" -> seeks.add(args!![0] as Long)
                else -> null
            }
        } as Player
        main { SiteAudio.get().playerForTest = { starts++; player } }
        try {
            val down = SystemClock.uptimeMillis()
            touch(bar, down, MotionEvent.ACTION_DOWN, 10f, bar.height / 2f)
            touch(bar, down, MotionEvent.ACTION_MOVE, bar.width * .3f, bar.height / 2f)
            touch(bar, down, MotionEvent.ACTION_MOVE, bar.width * .7f, bar.height / 2f)
            touch(bar, down, MotionEvent.ACTION_UP, bar.width * .7f, bar.height / 2f)
            await("pending position after release") { !bar.isDragging && bar.progress in 0.60f..0.85f }
            main {
                assertEquals(0, starts)
                (bar.parent as PlaybackControls).togglePlayback()
                assertEquals(1, starts)
                assertTrue(seeks.isEmpty())
                duration = 10000
                repeat(2) { listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) } }
                assertTrue(seeks.single() in 6000L..8500L)
            }
        } finally {
            main { SiteAudio.get().stop(); SiteAudio.get().playerForTest = null }
        }
    }

    @Test fun privateRecipientsAreChosenBeforeWritingAndDropDeletedNames() {
        site.serveFixture("posts.json", "post-enqueued.json")
        val route = "u/search/users"
        site.serveJson(route, """{"users":[{"username":"alice","name":"Alice Doe","avatar_template":""}]}""")
        for (user in listOf("carol", "alice")) site.serveJson("u/$user.json",
            """{"user":{"username":"$user","can_send_private_message_to_user":true}}""")
        val message = openPage { NewTopicFragment.privateMessage(null) } as NewTopicFragment
        val layout = main { message.parentLayout }
        fun candidate() = message.fragmentView.allViews.filterIsInstance<GroupCreateUserCell>().singleOrNull()
        main {
            assertTrue(message.fragmentView.allViews.none { it is ChatActivityEnterView })
            message.recipientsField().requestFocus()
            message.recipientsField().setText("bob,carol,ali")
        }
        await("site user row") { candidate()?.statusTextView?.text.toString() == "@alice" }
        assertTrue(site.queriesFor(route).any { "term=ali" in it && "include_groups=false" in it })
        main {
            candidate()!!.performClick()
            val bob = message.fragmentView.allViews.filterIsInstance<GroupCreateSpan>()
                .single { it.contentDescription == "bob" }
            bob.performClick()
            assertTrue(bob.isDeleting)
            bob.performClick()
            message.recipientsField().onEditorAction(EditorInfo.IME_ACTION_NEXT)
        }
        await("addressed composer") { layout.lastFragment !== message && layout.lastFragment is NewTopicFragment &&
            layout.lastFragment.fragmentView?.isLaidOut == true && !layout.isTransitionAnimationInProgress }
        main {
            val form = layout.lastFragment as NewTopicFragment
            assertNull(form.recipientsField())
            assertEquals("给 @carol、@alice 的私信", form.titleField().text.toString())
            form.titleField().setText("Note")
            composer = form.fragmentView.allViews.filterIsInstance<ChatActivityEnterView>().single()
            composer.setFieldText("private draft")
            val key = PrivateMessageDraftKey(site.baseUrl, "baba", "carol,alice")
            assertEquals("private draft", container.topicReplyDraftStore.loadPrivateMessage(key).raw)
            composer.sendMessage()
        }
        await("private message submitted") { site.requestBodyFor("posts.json") != null }
        val form = URLDecoder.decode(site.requestBodyFor("posts.json")!!, "UTF-8").split('&')
        assertTrue("target_recipients=carol,alice" in form)
        assertTrue("archetype=private_message" in form)
        await("accepted message closes its picker and writer") { message.isFinished && layout.lastFragment !is NewTopicFragment }
    }

    @Test fun changingRecipientsAfterBackKeepsTheOldGroupDraftSeparate() {
        for (user in listOf("carol", "alice")) site.serveJson("u/$user.json",
            """{"user":{"username":"$user","can_send_private_message_to_user":true}}""")
        val picker = openPage { NewTopicFragment.privateMessage(null) } as NewTopicFragment
        val layout = main { picker.parentLayout }
        for ((names, expected) in listOf("carol,alice" to "", "alice" to "", "alice,carol" to "group note")) {
            await("picker available") { layout.lastFragment === picker && !layout.isTransitionAnimationInProgress }
            main {
                picker.fragmentView.allViews.filterIsInstance<GroupCreateSpan>().toList().forEach {
                    it.performClick(); it.performClick()
                }
                picker.recipientsField().setText(names)
                picker.recipientsField().onEditorAction(EditorInfo.IME_ACTION_NEXT)
            }
            await("writing to $names") { layout.lastFragment !== picker && !layout.isTransitionAnimationInProgress }
            main {
                val form = layout.lastFragment as NewTopicFragment
                val field = form.fragmentView.allViews.filterIsInstance<ChatActivityEnterView>().single()
                assertEquals(expected, field.fieldText?.toString().orEmpty())
                assertEquals("给 @${names.replace(",", "、@")} 的私信", form.titleField().text.toString())
                field.setFieldText(if (',' in names) "group note" else "only alice")
                form.finishFragment(false)
            }
        }
    }

    @Test fun lateAcceptanceAfterBackCannotCloseTheNextWriterOrItsPicker() {
        val gate = CountDownLatch(1)
        site.serveResponse("posts.json") {
            gate.await(20, TimeUnit.SECONDS)
            MockResponse().setBody(instrumentation.context.assets.open("discourse/post-enqueued.json")
                .bufferedReader().use { it.readText() })
        }
        val picker = openPage { NewTopicFragment.privateMessage(null) } as NewTopicFragment
        val layout = main { picker.parentLayout }
        fun write(name: String): NewTopicFragment {
            site.serveJson("u/$name.json", """{"user":{"username":"$name","can_send_private_message_to_user":true}}""")
            await("picker ready") { layout.lastFragment === picker && !layout.isTransitionAnimationInProgress }
            main {
                picker.recipientsField().setText(name)
                picker.recipientsField().onEditorAction(EditorInfo.IME_ACTION_NEXT)
            }
            await("writer ready") { layout.lastFragment !== picker && !layout.isTransitionAnimationInProgress }
            return main {
                val form = layout.lastFragment as NewTopicFragment
                composer = form.fragmentView.allViews.filterIsInstance<ChatActivityEnterView>().single()
                composer.setFieldText("for $name")
                form
            }
        }
        val next = try {
            val first = write("alice")
            main { composer.sendMessage() }
            await("first message in flight") { "posts.json" in site.requestPaths }
            main { first.finishFragment(false) }
            write("carol")
        } finally {
            gate.countDown()
        }
        val key = PrivateMessageDraftKey(site.baseUrl, "baba", "alice")
        await("submitted draft retired") { container.topicReplyDraftStore.loadPrivateMessage(key) == PrivateMessageDraft() }
        main {
            assertSame(next, layout.lastFragment)
            assertEquals("for carol", composer.fieldText.toString())
            next.finishFragment(false)
        }
        await("picker still available") { layout.lastFragment === picker }
    }

    @Test fun missingPermissionKeepsThePickerOpen() {
        site.serveJson("u/alice.json", """{"user":{"username":"alice"}}""")
        val picker = openPage { NewTopicFragment.privateMessage(null) } as NewTopicFragment
        await("picker ready") { !picker.parentLayout.isTransitionAnimationInProgress }
        main {
            picker.recipientsField().setText("alice")
            picker.recipientsField().onEditorAction(EditorInfo.IME_ACTION_NEXT)
        }
        await("permission refused") { picker.visibleDialog?.isShowing == true }
        main { assertSame(picker, picker.parentLayout.lastFragment) }
        assertFalse("posts.json" in site.requestPaths)
    }

    private fun messageSource(): MessageSource {
        val post = Post(1029, 23, authorUsername = "alice", cookedHtml = "<p>full text</p>", visibleRegularPost = true)
        val topic = TopicDetail(101, "Topic", posts = listOf(post), categoryId = 4, archetype = "regular")
        return requireNotNull(MessageSource.from(topic, mapOf(4 to CategorySummary(4, "Open", readRestricted = false)),
            post, "baba", "text"))
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun privateSourceMenuOpensItsFloorAndKeepsTheWriter() {
        lateinit var form: NewTopicFragment
        openComposer { NewTopicFragment.privateMessage("alice", messageSource()).also { form = it } }
        val layout = main { form.parentLayout }
        await("source ready") { composer.isTopViewVisible && !layout.isTransitionAnimationInProgress }
        main {
            composer.setFieldText("unsent")
            composer.allViews.filterIsInstance<ChatReplyContainer>().single().performClick()
        }
        fun option(label: String) = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
            .filterIsInstance<ActionBarMenuSubItem>().firstOrNull { it.isShown && it.textView.text.toString() == label }
        await("source options") { option("查看原楼层") != null && option("移除引用") != null }
        main { option("查看原楼层")!!.performClick() }
        await("floor opened") { layout.lastFragment is TopicFragment && !layout.isTransitionAnimationInProgress }
        main {
            assertEquals(23, layout.lastFragment.arguments.getInt("floor"))
            layout.lastFragment.finishFragment(false)
        }
        await("unsent message retained") { layout.lastFragment === form && composer.fieldText.toString() == "unsent" }
    }

    @Test fun emptyRemovalDoesNotSuppressTheNextQuoteAndWrittenRemovalCanBeRestored() {
        val source = messageSource()
        val key = PrivateMessageDraftKey(site.baseUrl, "baba", "alice", source = source.draftId)
        val store = container.topicReplyDraftStore
        store.savePrivateMessage(key, PrivateMessageDraft("给 @alice 的私信", "alice", "", true))
        lateinit var form: NewTopicFragment
        openComposer { NewTopicFragment.privateMessage("alice", source).also { form = it } }
        await("old empty removal ignored") { composer.isTopViewVisible && !form.parentLayout.isTransitionAnimationInProgress }
        main {
            composer.allViews.single { it.contentDescription == "移除引用" }.performClick()
            assertEquals(PrivateMessageDraft(), store.loadPrivateMessage(key))
            form.titleField().setText("My title")
            composer.setFieldText("my reply")
            form.finishFragment(false)
        }
        await("writer closed") { form.isFinished }
        main { form = NewTopicFragment.privateMessage("alice", source).also { activity!!.present(it) } }
        await("restore offered") { form.actionBar.allViews.any { it.contentDescription == "恢复引用" && it.isShown } }
        main {
            composer = form.fragmentView.allViews.filterIsInstance<ChatActivityEnterView>().single()
            assertFalse(composer.isTopViewVisible)
            form.actionBar.allViews.single { it.contentDescription == "恢复引用" }.performClick()
            assertEquals("My title", form.titleField().text.toString())
            assertEquals("my reply", composer.fieldText.toString())
            assertFalse(store.loadPrivateMessage(key).removedQuote)
        }
        await("source restored") { composer.isTopViewVisible }
    }

    @Test fun removingTheQuoteKeepsAnEditedTitleAndSendsOnlyTheBody() {
        val source = messageSource()
        lateinit var form: NewTopicFragment
        openComposer { NewTopicFragment.privateMessage("alice", source).also { form = it } }
        await("quote visible") { composer.allViews.any { it.contentDescription == "移除引用" && it.isShown } }
        main {
            form.titleField().setText("My title")
            composer.setFieldText("reply")
            composer.allViews.single { it.contentDescription == "移除引用" }.performClick()
            val key = PrivateMessageDraftKey(site.baseUrl, "baba", "alice", source = source.draftId)
            assertTrue(container.topicReplyDraftStore.loadPrivateMessage(key).removedQuote)
            composer.sendMessage()
        }
        await("unquoted message submitted") { site.requestBodyFor("posts.json") != null }
        val fields = URLDecoder.decode(site.requestBodyFor("posts.json")!!, "UTF-8").split('&')
        assertTrue("raw=reply" in fields && "title=My title" in fields)
    }

    @Test fun privateQuoteIsSentOnceAndNeverCopiedIntoTheEditableDraft() {
        site.serveResponse("posts.json") {
            MockResponse().setResponseCode(422).setBody("""{"errors":["refused"]}""")
        }
        val source = messageSource()
        val key = PrivateMessageDraftKey(site.baseUrl, "baba", "alice", source = source.draftId)
        openComposer { NewTopicFragment.privateMessage("alice", source) }
        main {
            composer.setFieldText("reply")
            assertEquals("reply", container.topicReplyDraftStore.loadPrivateMessage(key).raw)
            composer.sendMessage()
        }
        await("quoted message submitted") { site.requestBodyFor("posts.json") != null }
        await("refused draft still shows its removable source") {
            composer.fieldText?.toString() == "reply" && composer.isTopViewVisible &&
                composer.allViews.any { it.contentDescription == "移除引用" && it.isShown && it.isEnabled }
        }
        assertEquals(1, site.requestBodiesFor("posts.json").size)
        val fields = URLDecoder.decode(site.requestBodyFor("posts.json")!!, "UTF-8").split('&')
        assertTrue("raw=[quote=\"alice, post:23, topic:101\"]\ntext\n[/quote]\n\n${site.baseUrl.trimEnd('/')}/t/101/23\n\nreply" in fields)
        assertTrue("title=关于「Topic」第 23 楼" in fields)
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

    @Test fun postEditOpensAttachmentsFromTheTargetAndReturnsToTheReplyOnCancel() {
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        val reply = TopicReplyDraft("unsent reply", 1)
        container.topicReplyDraftStore.save(key, reply)
        site.serveSinglePost(101) {
            it.put("can_edit", true)
            site.serveJson("posts/1001.json", JSONObject(it.toString()).put("raw", "original").toString())
        }
        openComposer { TopicFragment.forTopic(101, "Composer").editing(1001).also { topic = it } }
        await("post edit shown") {
            composer.fieldText.toString() == "original" && !topic.parentLayout.isTransitionAnimationInProgress
        }
        val top = main { composer.allViews.filterIsInstance<ChatActivityEnterTopView>().single() }
        await("edit target laid out") { top.replyView.isShown && top.replyView.width > 0 }
        val x = main {
            composer.setFieldText("edited")
            val shown = topic.fragmentView.allViews.filter { it.isShown }.toList()
            assertFalse(shown.any { it.contentDescription == "添加图片或附件" })
            assertTrue(shown.single { it.contentDescription == "Markdown 预览" } in top.allViews)
            assertTrue(shown.single { it.contentDescription == "富文本" }.isEnabled)
            assertTrue(top.replyView.isLongClickable)
            top.replyView.x + top.replyView.width / 2f
        }
        val y = main { top.height / 2f }
        val down = SystemClock.uptimeMillis()
        touch(top, down, MotionEvent.ACTION_DOWN, x, y)
        touch(top, down, MotionEvent.ACTION_UP, x, y)
        await("edit gallery shown") { (topic.visibleDialog as? DiscourseAttachSheet)?.isShowing == true }
        main { topic.visibleDialog.dismiss() }
        await("back to edit") { topic.visibleDialog?.isShowing != true }
        main {
            assertEquals("edited", composer.fieldText.toString())
            top.allViews.single { it.contentDescription == "取消编辑" }.performClick()
            assertEquals("unsent reply", composer.fieldText.toString())
            assertEquals(reply, container.topicReplyDraftStore.load(key))
            assertFalse(top.isEditMode)
            assertFalse(top.replyView.isLongClickable)
        }
        assertFalse(site.recordedRequests.any { it.startsWith("PUT /posts/") })
    }

    @Test fun sendingWhileAnEditLoadsKeepsTheReplyTargetAndTheNextThought() {
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        container.topicReplyDraftStore.save(key, TopicReplyDraft("reply only", 1))
        val gate = CountDownLatch(1)
        lateinit var original: String
        site.serveSinglePost(101) {
            it.put("can_edit", true)
            original = JSONObject(it.toString()).put("raw", "original").toString()
        }
        site.serveResponse("posts/1001.json") {
            gate.await(8, TimeUnit.SECONDS)
            MockResponse().setBody(original)
        }
        site.serveFixture("posts.json", "post-enqueued.json")
        try {
            openComposer { TopicFragment.forTopic(101, "Composer").editing(1001) }
            await("editing original requested") { "posts/1001.json" in site.requestPaths }
            main {
                composer.sendMessage()
                gate.countDown()
                composer.setFieldText("next thought")
            }
            await("only the next thought remains") {
                "posts.json" in site.requestPaths && composer.fieldText.toString() == "next thought" &&
                    container.topicReplyDraftStore.load(key) == TopicReplyDraft("next thought")
            }
            assertEquals("reply only", form("posts.json")["raw"])
            assertEquals("1", form("posts.json")["reply_to_post_number"])
            assertFalse(site.recordedRequests.any { it.startsWith("PUT /posts/") })
        } finally {
            gate.countDown()
        }
    }

    @Test fun returningToAnEarlierComposerKeepsTheNewerPagesDraft() {
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        openReply()
        await("first page shown") { !topic.parentLayout.isTransitionAnimationInProgress }
        main { composer.setFieldText("first") }
        val next = main { TopicFragment.forTopic(101, "Again").also { activity!!.present(it) } }
        await("second page shown") { next.isLastFragment && !next.parentLayout.isTransitionAnimationInProgress }
        main {
            val field = next.fragmentView.allViews.filterIsInstance<ChatActivityEnterView>().single()
            field.setFieldText("first and second")
            next.finishFragment(false)
        }
        await("newer draft restored on return") {
            !topic.isPaused && composer.fieldText.toString() == "first and second" &&
                container.topicReplyDraftStore.load(key).raw == "first and second"
        }
    }

    @Test fun reopeningDuringSendKeepsIdenticalNewTextAfterAcceptance() = reopenDuringSend(false)

    @Test fun reopeningDuringSendKeepsTheRefusedTargetOffTheNewText() = reopenDuringSend(true)

    private fun reopenDuringSend(refused: Boolean) {
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        val sent = TopicReplyDraft("First", 1)
        container.topicReplyDraftStore.save(key, sent)
        val recovery = AppContainer(instrumentation.targetContext, site.baseUrl).topicReplyDraftStore
        val gate = CountDownLatch(1)
        site.serveResponse("posts.json") {
            gate.await(15, TimeUnit.SECONDS)
            if (refused) MockResponse().setResponseCode(422).setBody("""{"errors":["refused"]}""")
            else MockResponse().setBody(instrumentation.context.assets.open("discourse/post-enqueued.json")
                .bufferedReader().use { it.readText() })
        }
        val typed = if (refused) "Second" else "First"
        val expected = TopicReplyDraft(typed)
        openReply()
        await("first page shown") { !topic.parentLayout.isTransitionAnimationInProgress }
        val field = try {
            main { composer.sendMessage() }
            await("targeted reply in flight") { "posts.json" in site.requestPaths }
            val next = main { TopicFragment.forTopic(101, "Again").also { activity!!.present(it) } }
            await("new page shown") { next.isLastFragment && !next.parentLayout.isTransitionAnimationInProgress }
            main {
                val field = next.fragmentView.allViews.filterIsInstance<ChatActivityEnterView>().single()
                assertTrue(field.fieldText.isNullOrEmpty())
                assertEquals(TopicReplyDraft(), container.topicReplyDraftStore.load(key))
                assertEquals(sent, recovery.load(key))
                field.setFieldText(typed)
                field.editField!!.setSelection(2)
                assertEquals(expected, recovery.load(key))
                assertEquals(listOf(sent), recovery.savedReplies(key))
                assertTrue(container.topicReplyDraftStore.savedReplies(key).isEmpty())
                field
            }
        } finally {
            gate.countDown()
        }
        val saved = if (refused) listOf(sent) else emptyList()
        await("the active and recovery drafts agree after the callback") {
            field.fieldText.toString() == expected.raw && container.topicReplyDraftStore.load(key) == expected &&
                recovery.load(key) == expected && recovery.savedReplies(key) == saved &&
                container.topicReplyDraftStore.savedReplies(key) == saved
        }
        assertEquals(2, main { field.editField!!.selectionStart })
        assertEquals("1", form("posts.json")["reply_to_post_number"])
    }

    @Test fun outOfOrderRepliesKeepEachPressAndTheNewTargetAcrossRecreation() {
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        val store = container.topicReplyDraftStore
        val first = TopicReplyDraft("same", 3)
        val second = TopicReplyDraft("same")
        val third = first.copy()
        val next = TopicReplyDraft(replyToPostNumber = 4)
        for (draft in listOf(first, second, third)) store.beginSend(key, draft)
        store.save(key, next)
        val recovery = AppContainer(instrumentation.targetContext, site.baseUrl).topicReplyDraftStore
        assertEquals(next, recovery.load(key))
        assertEquals(listOf(first, second, third), recovery.savedReplies(key))
        store.settleSend(key, third, true)
        store.settleSend(key, second, true)
        store.settleSend(key, third, false)
        assertEquals(listOf(third, second, first), recovery.savedReplies(key))
        store.settleSend(key, first, false)
        assertEquals(next, recovery.load(key))
        assertEquals(listOf(third, second), recovery.savedReplies(key))
        recovery.restoreReply(key, third)
        assertEquals(third, store.load(key))
        assertEquals(listOf(second, next), store.savedReplies(key))
    }

    @Test fun aLateRefusalKeepsIdenticalNewTextAsASeparateReply() {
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
            main { composer.setFieldText("first thought") }
        } finally {
            gate.countDown()
        }
        val key = TopicReplyDraftKey(site.baseUrl, "baba", 101)
        val draft = TopicReplyDraft("first thought")
        await("one copy in the field and one available for recovery") {
            composer.fieldText.toString() == draft.raw && container.topicReplyDraftStore.load(key) == draft &&
                container.topicReplyDraftStore.savedReplies(key) == listOf(draft)
        }
        assertEquals(1, site.requestPaths.count { it == "posts.json" })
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

    @Test fun publicTopicHasOneArticleTargetEvenWhenSendAppears() {
        lateinit var form: NewTopicFragment
        openComposer { NewTopicFragment.create().also { form = it } }
        val label = org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.ArticleEditor)
        for (raw in listOf("", "first\nsecond\nthird")) {
            main { composer.setFieldText(raw) }
            await("topic field laid out") {
                !form.parentLayout.isTransitionAnimationInProgress && composer.editField!!.lineCount == (if (raw.isEmpty()) 1 else 3)
            }
            val root = main { form.fragmentView.rootView }
            val bounds = main {
                val target = root.allViews.single { it.isShown && it.contentDescription == label }
                assertTrue(target.isEnabled && target.isClickable)
                android.graphics.Rect().also { assertTrue(target.getGlobalVisibleRect(it)) }
            }
            val down = SystemClock.uptimeMillis()
            touch(root, down, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
            touch(root, down, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY())
            await("tap opens the article editor") {
                val pane = (form.visibleDialog as? DiscourseAttachSheet)?.currentAttachLayout
                pane is org.telegram.ui.iv.ChatAttachAlertRichLayout && pane.isLaidOut
            }
            main { (form.visibleDialog as DiscourseAttachSheet).onBackPressed() }
            await("back to topic") { form.visibleDialog == null }
            assertFalse("posts.json" in site.requestPaths)
        }
    }

    @Test fun thirdLineExpandsAndEditingTheMiddleLineKeepsBothBreaks() {
        openReply()
        val expand = main {
            val label = org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.ArticleEditor)
            composer.allViews.single { it.contentDescription == label }
        }
        val raw = "first\nsecond\nthird"
        main { composer.setFieldText("first\nsecond") }
        await("two lines") { composer.editField!!.lineCount == 2 }
        main {
            assertFalse(expand.isShown)
            composer.setFieldText(raw)
        }
        await("expand on the third line") { expand.isShown && expand.alpha == 1f }
        main {
            composer.editField!!.setSelection(raw.indexOf("cond"), raw.lastIndexOf('\n'))
            expand.performClick()
        }
        await("full article takes input without another tap") {
            val pane = (topic.visibleDialog as? DiscourseAttachSheet)?.currentAttachLayout
            pane is org.telegram.ui.iv.ChatAttachAlertRichLayout && pane.isLaidOut && pane.listTopPadding <= 0 &&
                pane.hasWindowFocus() && pane.findFocus() is org.telegram.ui.iv.RichEditText
        }
        main {
            val sheet = topic.visibleDialog as DiscourseAttachSheet
            val field = sheet.currentFocus as org.telegram.ui.iv.RichEditText
            field.onCreateInputConnection(EditorInfo())!!.commitText("ven", 1)
            assertEquals(raw, composer.fieldText.toString())
        }
        await("input replaces only the selection") {
            val sheet = topic.visibleDialog as DiscourseAttachSheet
            sheet.currentAttachLayout.allViews.filterIsInstance<org.telegram.ui.iv.RichEditText>()
                .any { it.text.toString() == "first\nseven\nthird" }
        }
        main { (topic.visibleDialog as DiscourseAttachSheet).onBackPressed() }
        await("back closes the editor") { topic.visibleDialog == null }
        main {
            assertEquals("first\nseven\nthird", composer.fieldText.toString())
            assertFalse("posts.json" in site.requestPaths)
            composer.setFieldText("first\nsecond")
        }
        await("collapse at two lines") { !expand.isShown }
    }

    @Test fun expandingALongDraftFocusesTheOffscreenParagraph() {
        openReply()
        val raw = (1..60).joinToString("\n\n") { "Paragraph $it" }
        val expand = main {
            composer.setFieldText(raw)
            val label = org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.ArticleEditor)
            composer.allViews.single { it.contentDescription == label }
        }
        await("article button ready after topic transition") {
            expand.isShown && expand.alpha == 1f && !topic.parentLayout.isTransitionAnimationInProgress
        }
        main {
            composer.editField!!.setSelection(raw.length - 1)
            expand.performClick()
        }
        await("last paragraph receives the original caret") {
            val field = topic.visibleDialog?.currentFocus as? org.telegram.ui.iv.RichEditText
            field != null && field.hasWindowFocus() && field.text.toString() == "Paragraph 60" &&
                field.selectionStart == "Paragraph 6".length && !field.hasSelection()
        }
        main { (topic.visibleDialog as DiscourseAttachSheet).onBackPressed() }
        await("back keeps all paragraphs") { topic.visibleDialog == null && composer.fieldText.toString() == raw }
    }

    @Test fun leavingAnUneditedArticleKeepsTheComposerTextStylesAndSelection() {
        openReply()
        val text = "Question\nParagraph\nDetails\n\n[poll]\n* yes\n* no\n[/poll]\n"
        val sheet = main {
            composer.setFieldText(text)
            val field = composer.editField!!
            field.setSelection(0, 8)
            field.makeSelectedBold()
            field.setSelection(9, 18)
            DiscourseAttachSheet(composer.context, topic, topic.resourceProvider, object : DiscourseAttachSheet.Listener {
                override fun onAttachAction(action: DiscourseAttachSheet.Action) = Unit
                override fun onAttachUris(uris: List<Uri>, release: Runnable?) = fail("unexpected attachment")
            }, { fail("unexpected poll") }, DiscourseComposerMarkdown.raw(field.text)).apply {
                bindComposer(composer) { true }
                open()
                openFullArticle()
            }
        }
        await("article takes the window without guessing Markdown offsets") {
            sheet.currentAttachLayout is org.telegram.ui.iv.ChatAttachAlertRichLayout &&
                sheet.currentAttachLayout.hasWindowFocus() && sheet.isFocusable &&
                sheet.currentFocus !is org.telegram.ui.iv.RichEditText
        }
        main {
            sheet.onBackPressed()
            val field = composer.editField!!
            assertEquals(text, field.text.toString())
            assertEquals("**Question**" + text.drop(8), DiscourseComposerMarkdown.raw(field.text))
            assertEquals(9, field.selectionStart)
            assertEquals(18, field.selectionEnd)
            sheet.dismiss()
        }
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

    @SdkSuppress(minSdkVersion = 29)
    @Test fun closingFilesProtectsTheHiddenPollAndCreatingItKeepsTheEditedOrder() {
        openReply()
        val polls = mutableListOf<String>()
        val sheet = main {
            DiscourseAttachSheet(composer.context, topic, topic.resourceProvider, object : DiscourseAttachSheet.Listener {
                override fun onAttachAction(action: DiscourseAttachSheet.Action) = Unit
                override fun onAttachUris(uris: List<Uri>, release: Runnable?) = fail("unexpected attachment")
            }, { polls.add(it) }, null).apply { open() }
        }
        fun fields() = sheet.currentAttachLayout.allViews.filterIsInstance<org.telegram.ui.Cells.PollEditTextCell>().toList()
        fun buttons(label: String) = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
            .filterIsInstance<TextView>().filter { it.isShown && it.text.toString() == label }
        await("gallery ready") { sheet.isShowing && sheet.photoLayout.isLaidOut }
        main { sheet.selectAction(DiscourseAttachSheet.Action.POLL) }
        await("poll ready") { fields().size == 3 }
        main {
            fields().first().textView.setText("Where")
            sheet.selectAction(DiscourseAttachSheet.Action.FILES)
        }
        await("files ready") { sheet.currentAttachLayout is org.telegram.ui.Components.ChatAttachAlertDocumentLayout }
        main {
            sheet.onBackPressed()
            sheet.dismiss()
            assertFalse(sheet.isDismissed)
        }
        await("one discard prompt") { buttons("放弃投票").count() == 1 }
        main { buttons("取消").single().performClick() }
        await("cancel keeps sheet") { buttons("放弃投票").none() && !sheet.isDismissed }
        main { sheet.selectAction(DiscourseAttachSheet.Action.POLL) }
        await("poll restored") { fields().size == 3 }
        main {
            val (question, first, second) = fields()
            assertEquals("Where", question.text)
            first.textView.setText("Here")
            second.textView.setText("There")
            val up = android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
            assertTrue(second.moveImageView.performAccessibilityAction(up.id, null))
            sheet.currentAttachLayout.onMenuItemClick(40)
            assertTrue(sheet.isDismissed)
            assertEquals(DiscoursePollComposer.raw("Where", listOf("There", "Here")), polls.single())
        }
    }

    @Test fun onlyAnExternalPickClosesTheFilesPaneAndKeepsItsSelectionAndCaption() {
        var launches = 0
        openComposer {
            object : TopicFragment(TopicFragment.forTopic(101, "Composer").arguments) {
                override fun startActivityForResult(intent: Intent, requestCode: Int) {
                    assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                    if (++launches == 1) throw android.content.ActivityNotFoundException()
                }
            }.also { topic = it }
        }
        val deliveries = mutableListOf<List<Uri>>()
        lateinit var sheet: DiscourseAttachSheet
        main {
            composer.setFieldText("draft")
            composer.editField!!.selectAll()
            sheet = DiscourseAttachSheet(composer.context, topic, topic.resourceProvider, object : DiscourseAttachSheet.Listener {
                override fun onAttachAction(action: DiscourseAttachSheet.Action) = sheet.openPicker(topic, 42, "*/*")
                override fun onAttachUris(uris: List<Uri>, release: Runnable?) { deliveries += uris }
            }, null, null)
            sheet.bindComposer(composer) { true }
            sheet.open()
        }
        await("gallery ready") { sheet.isShowing && sheet.photoLayout.isLaidOut }
        main { sheet.selectAction(DiscourseAttachSheet.Action.FILES) }
        await("files pane") { sheet.currentAttachLayout is org.telegram.ui.Components.ChatAttachAlertDocumentLayout }
        main {
            val pane = sheet.currentAttachLayout as org.telegram.ui.Components.ChatAttachAlertDocumentLayout
            val local = File(cache, "first.pdf").apply { writeText("first") }
            pane.selectedFilesOrder.add(local.path)
            sheet.commentView.setText("note")
            val external = Uri.parse("content://example.files/second")
            val privateFile = Uri.parse("content://0@${composer.context.packageName}.provider/private")
            sheet.startDocumentSelectActivity()
            sheet.startDocumentSelectActivity()
            sheet.takePickerResult(android.app.Activity.RESULT_CANCELED, Intent().setData(external))
            sheet.startDocumentSelectActivity()
            sheet.takePickerResult(android.app.Activity.RESULT_OK, Intent().setData(privateFile))
            assertTrue(sheet.isShowing && !sheet.isDismissed)
            assertSame(pane, sheet.currentAttachLayout)
            assertEquals(listOf(local.path), pane.selectedFilesOrder)
            assertEquals("draft", composer.editField!!.text.toString())
            assertTrue(deliveries.isEmpty())
            sheet.startDocumentSelectActivity()
            val result = Intent().setData(external).apply {
                clipData = android.content.ClipData.newRawUri("file", privateFile).apply {
                    addItem(android.content.ClipData.Item(Uri.fromFile(local)))
                    addItem(android.content.ClipData.Item(external))
                }
            }
            sheet.takePickerResult(android.app.Activity.RESULT_OK, result)
            sheet.takePickerResult(android.app.Activity.RESULT_OK, result)
            assertEquals(4, launches)
            assertEquals(listOf(Uri.fromFile(local), external), deliveries.single())
            assertEquals("draft\nnote\n", composer.editField!!.text.toString())
            assertTrue(sheet.isDismissed)
        }
    }

    @Test fun editedClipsAreDeliveredTogetherOnlyAfterEveryExportSucceeds() {
        openReply()
        val original = File(cache, "source.mp4")
        instrumentation.context.assets.open("trim.mp4").use { input -> original.outputStream().use { input.copyTo(it) } }
        fun clip(id: Int, mute: Boolean) = MediaController.PhotoEntry(0, id, 0L, original.path, 2, true, 320, 240, original.length()).apply {
            caption = "clip $id"
            editedInfo = VideoEditedInfo().apply {
                originalPath = original.path
                originalDuration = 2_000_000
                originalWidth = 320
                originalHeight = 240
                resultWidth = 320
                resultHeight = 240
                framerate = 25
                bitrate = if (mute) -1 else 400_000
                startTime = 600_000
                endTime = 1_600_000
                muted = mute
            }
        }
        val deliveries = mutableListOf<List<Uri>>()
        var cleanup: Runnable? = null
        val hasEncoder = try {
            android.media.MediaCodec.createEncoderByType("video/avc").release()
            true
        } catch (_: java.io.IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
        fun exports() = instrumentation.targetContext.cacheDir.listFiles()!!.filter {
            it.name.startsWith("clip-") && it.extension == "mp4"
        }.toSet()
        val before = exports()
        val sheet = main {
            composer.setFieldText("draft")
            DiscourseAttachSheet(composer.context, topic, topic.resourceProvider, object : DiscourseAttachSheet.Listener {
                override fun onAttachAction(action: DiscourseAttachSheet.Action) = Unit
                override fun onAttachUris(uris: List<Uri>, release: Runnable?) {
                    deliveries += uris
                    cleanup = release
                }
            }, null, null).apply { bindComposer(composer) { true }; open() }
        }
        fun send() {
            sheet.didPressedButton(7, true, true, 0, 0, 0, false, false, 0)
            assertTrue(sheet.exportingVideo())
        }
        fun assertRejected() {
            assertTrue(deliveries.isEmpty())
            assertEquals(before, exports())
            main {
                assertEquals("draft", composer.editField!!.text.toString())
                assertTrue(sheet.isShowing)
                assertEquals(listOf(2, 1), sheet.photoLayout.selectedPhotosOrder)
                assertTrue(sheet.photoLayout.selectedPhotos.keys.containsAll(listOf(2, 1)))
            }
        }
        main {
            val layout = sheet.photoLayout
            layout.selectedPhotosOrder.addAll(listOf(2, 1))
            layout.selectedPhotos[2] = clip(2, true)
            layout.selectedPhotos[1] = clip(1, false).apply { editedInfo.originalPath = null }
            send()
        }
        await("failed export") { !sheet.exportingVideo() }
        assertRejected()
        main {
            sheet.onPause()
            sheet.onResume()
            sheet.photoLayout.selectedPhotos[1] = clip(1, false)
            send()
            send()
        }
        await("export finished") { !sheet.exportingVideo() }
        if (!hasEncoder) {
            assertRejected()
            main { sheet.onPause(); sheet.dismiss() }
            return
        }
        assertEquals("draft\nclip 2\nclip 1\n", main { composer.editField!!.text.toString() })
        val clips = deliveries.single().map { File(it.path!!) }
        assertEquals(2, clips.distinct().size)
        clips.forEachIndexed { index, file ->
            assertNotEquals(original, file)
            val media = android.media.MediaMetadataRetriever()
            try {
                media.setDataSource(file.path)
                assertEquals(index == 1, media.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
                assertTrue(media.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toInt() in 900..1100)
            } finally { media.release() }
        }
        cleanup!!.run()
        assertTrue(clips.none { it.exists() } && original.exists())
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
            DiscourseAttachmentUpload.upload(composer.context, container, uris, { uris.forEach { File(it.path!!).delete() } }, progress,
                object : DiscourseAttachmentUpload.Sink {
                    override fun isActive() = true
                    override fun onUploadingChanged(uploading: Boolean) { busy += uploading }
                    override fun onUploaded(markup: String) { inserts += markup }
                    override fun onUploadFailed(error: Throwable) { failed = true }
                })
        }
        await("batch stopped") { failed }
        assertTrue(uris.none { File(it.path!!).exists() })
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
