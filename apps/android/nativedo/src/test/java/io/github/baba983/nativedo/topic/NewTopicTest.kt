package io.github.baba983.nativedo.topic

import android.app.Activity
import android.app.AppOpsManager
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.view.View
import android.view.ViewGroup
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraft
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraftKey
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.contentRowCount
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowEnvironment
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.ChatAttachAlertDocumentLayout
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.FragmentFloatingButton
import org.telegram.ui.Components.RecyclerListView
import java.net.URLDecoder

/**
 * Starting a topic from the topic list.
 *
 * <p>The failure this pins: a client that can read a forum but not write to it is a viewer. The
 * list's own floating button - upstream's, the one its chat list starts a chat with - opens the
 * site's way of starting a topic (a title, a category, a body), and what reaches the site is
 * {@code POST /posts.json} carrying the title, the category's id and the body, with the session's
 * CSRF token. A topic missing any of the three is never posted.</p>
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
internal class NewTopicTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serveFixture("categories.json", "categories.json")
        site.serveJson("posts.json", harness.fixture("new-topic-post.json"))
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun theListsOwnButtonStartsATopicAndTheSiteGetsItsTitleCategoryAndBody() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's categories to arrive") { site.requestPaths.contains("categories.json") }
        harness.layoutApp()
        harness.renderApp("topic-list-start-topic")

        startTopic()
        harness.await("the composer of a new topic") { composer() != null }
        val composer = composer() ?: throw AssertionError("the screen has no composer")
        println("new topic: composer = " + composer.javaClass.name)
        harness.layoutApp()
        harness.renderApp("new-topic-empty")
        assertEquals(
            "an empty form offers this client's own microphone, not a hidden button",
            View.VISIBLE,
            composer.getSendButton()?.visibility,
        )

        titleField()?.setText(TITLE)
        composer.setFieldText(BODY)
        harness.idle()
        assertEquals(
            "a body is what the composer's own send button stands for, the same as on a reply",
            View.VISIBLE,
            composer.getSendButton()?.visibility,
        )

        val offered = openCategorySheet()
        println("new topic: the picker offers " + offered.map { it.second })
        assertEquals(
            "every top-level category of the site, in the site's own order, and nothing else",
            listOf("● 运营反馈", "● 开发调优", "● 搞七捻三", "● 国内吹水"),
            offered.map { (_, label) -> label },
        )
        harness.idleClock(600)
        harness.renderComposite(".amp/in/artifacts/nativedo/new-topic-category-sheet.png")
        pickRow(offered.first { (_, label) -> label.contains(CATEGORY) }.first)

        assertEquals(
            "with all three the topic can be sent",
            View.VISIBLE,
            composer.getSendButton()?.visibility,
        )
        harness.layoutApp()
        harness.renderApp("new-topic")

        composer.sendMessage()
        harness.idleClock(400)
        println("new topic: requests = " + site.recordedRequests)
        harness.await("the topic to reach the site") {
            site.recordedRequests.contains("POST /posts.json")
        }

        val body = site.requestBodyFor("posts.json")
        println("new topic: body = $body csrf = " + site.csrfHeaderFor("posts.json"))
        assertNotNull("the topic carried a body", body)
        val fields = body!!.split('&').associate { field -> field.substringBefore('=') to field.substringAfter('=') }
        assertEquals("the title travels as the site's own field", TITLE, URLDecoder.decode(fields["title"], "UTF-8"))
        assertEquals("the category travels as its id", "4", fields["category"])
        assertEquals("and the body as raw", BODY, URLDecoder.decode(fields["raw"], "UTF-8"))
        assertNull("the site is making the topic, so there is no topic_id", fields["topic_id"])
        assertEquals(
            "and with the token the site asks its writes for",
            "csrf-token-demo",
            site.csrfHeaderFor("posts.json"),
        )

        harness.await("the composer to close itself") { composer() == null }
        harness.await("the list to be read again, with the new topic on it") {
            site.queriesFor("latest.json").size >= 2
        }
        val container = NativeDo.container(harness.activity)
        assertEquals("a successful post stays cleared after the form's destroy callback",
            io.github.baba983.nativedo.feature.topic.data.NewTopicDraft(),
            container.topicReplyDraftStore.loadNewTopic(
                io.github.baba983.nativedo.feature.topic.data.NewTopicDraftKey(site.baseUrl, "baba")))
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A topic the site refuses. A reader who typed a title the site will not take has to be told
     * what the site said - its own message is the only thing that says what to change - and nothing
     * may be left behind thinking a topic exists.
     */
    @Test
    fun aTitleTheSiteRefusesIsWhatTheReaderIsTold() {
        site.serveResponse("posts.json") {
            okhttp3.mockwebserver.MockResponse()
                .setResponseCode(422)
                .setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("error-422-post.json"))
        }

        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's categories to arrive") { site.requestPaths.contains("categories.json") }

        startTopic()
        harness.await("the composer of a new topic") { composer() != null }
        val composer = composer() ?: throw AssertionError("the screen has no composer")
        titleField()?.setText("太短")
        composer.setFieldText(BODY)
        harness.idle()
        pickRow(openCategorySheet().first { (_, label) -> label.contains(CATEGORY) }.first)

        composer.sendMessage()
        harness.idleClock(400)
        harness.await("the site to refuse the topic") {
            site.recordedRequests.contains("POST /posts.json")
        }
        harness.await("the reader to be told what the site said") {
            shownText().any { text -> text.contains("标题过短") }
        }
        println("new topic: the reader is told " + shownText().filter { it.contains("标题过短") })

        // The screen is still the composer: there is no topic, so there is nothing to go back to.
        assertNotNull("the composer stays for the reader to fix the title", composer())
        assertEquals("a rejected title does not discard the body", BODY,
            composer.getFieldText()?.toString())
        harness.assertNoTelegramSideEffects()
    }

    @Test fun aPostedTopicDoesNotCloseTheNextDraft() = keepNextTopic(200, reopen = false)
    @Test fun aRefusalDoesNotRestoreTheOldBodyOverTheNextDraft() = keepNextTopic(422, reopen = false)
    @Test fun aPostedTopicDoesNotClearAReopenedDraft() = keepNextTopic(200, reopen = true)
    @Test fun aRefusalLeavesAReopenedDraftAlone() = keepNextTopic(422, reopen = true)

    private fun keepNextTopic(status: Int, reopen: Boolean) {
        val gate = java.util.concurrent.CountDownLatch(1)
        val next = NewTopicDraft("另一个标题", 4, "下一篇帖子的内容")
        val fixture = if (status == 200) "new-topic-post.json" else "error-422-post.json"
        sendATopicThenHold(gate, status, harness.fixture(fixture))
        val sender = harness.topFragment() as NewTopicFragment
        val current = try {
            if (reopen) {
                sender.finishFragment(false)
                harness.idleClock(600)
                startTopic()
                harness.await("the composer again") { composer() != null }
            }
            titleField()!!.setText(next.title)
            composer()!!.setFieldText(next.raw)
            harness.topFragment() as NewTopicFragment
        } finally {
            gate.countDown()
        }
        val sending = NewTopicFragment::class.java.getDeclaredField("sending").apply { isAccessible = true }
        harness.await("the first topic's response") { !sending.getBoolean(sender) }
        harness.idleClock(600)
        assertEquals(current, harness.topFragment())
        assertEquals(next.title, titleField()!!.text.toString())
        assertEquals(next.raw, composer()!!.fieldText.toString())
        assertEquals(next, NativeDo.container(harness.context).topicReplyDraftStore
            .loadNewTopic(NewTopicDraftKey(site.baseUrl, "baba")))
        assertEquals(1, site.recordedRequests.count { it == "POST /posts.json" })
        harness.assertNoTelegramSideEffects()
    }

    /** The enter view empties its field as it sends, so a form left mid-write has only this copy. */
    @Test
    fun aTopicRefusedAfterTheWriterLeftKeepsItsBody() {
        val gate = java.util.concurrent.CountDownLatch(1)
        sendATopicThenHold(gate, 422, harness.fixture("error-422-post.json"))
        harness.topFragment()!!.finishFragment(false)
        harness.idleClock(600)
        gate.countDown()
        harness.awaitNote("帖子没有发出")

        startTopic()
        harness.await("the composer again") { composer() != null }
        assertEquals("the body is still there", BODY, composer()?.getFieldText()?.toString())
        assertEquals("and the title", TITLE, titleField()?.text?.toString())
        harness.assertNoTelegramSideEffects()
    }

    /** The site took it: no failure, no form to send a second time, and a word on why it is not listed. */
    @Test
    fun aTopicHeldForReviewClosesTheComposerAndSaysSo() {
        sendATopicThenHold(java.util.concurrent.CountDownLatch(0), 200, harness.fixture("post-enqueued.json"))
        harness.awaitNote("等待审核")
        assertNull("the composer closed itself", composer())
        startTopic()
        harness.await("the composer again") { composer() != null }
        assertTrue("nothing is left to send twice", composer()?.getFieldText().isNullOrEmpty())
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Some categories refuse a topic without a tag, and only the site knows which tags one may take.
     * The failures: tags that never reach the site, or reach it by name; a sheet that offers what
     * the site will refuse, forgets the category or the tags already chosen, or loses them to a
     * search; a draft that comes back without them.
     */
    @Test
    fun theTagsTheSiteAllowsHereAreChosenKeptAndSentById() {
        site.serveJsonFor("tags/filter/search.json") { path ->
            val asked = URLDecoder.decode(path, "UTF-8")
            when {
                "q=zzz" in asked -> """{"results": []}"""
                "selected_tag_ids[]=13" in asked ->
                    """{"results": [{"id": 21, "name": "纯水", "slug": "21-tag", "count": 5120}]}"""
                else -> harness.fixture("tag-search.json")
            }
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's categories to arrive") { site.requestPaths.contains("categories.json") }
        startTopic()
        harness.await("the composer of a new topic") { composer() != null }
        titleField()?.setText(TITLE)
        composer()!!.setFieldText(BODY)
        pickRow(openCategorySheet().first { (_, label) -> label.contains(CATEGORY) }.first)

        val sheet = openTagSheet()
        harness.await("the tags the site offers") { tagRows(sheet).size == 2 }
        assertEquals("a tag the site would refuse is not offered",
            listOf("#docker" to false, "#纯水" to false), tagRows(sheet))
        assertTrue("the tags are asked for this category",
            site.queriesFor("tags/filter/search.json").all { "categoryId=4" in it })
        assertEquals("the category's rule is said", "至少选 1 个「开发类型」标签", tagHint(sheet))
        harness.idleClock(600)
        harness.renderComposite(".amp/in/artifacts/nativedo/new-topic-tags-required.png")

        pickRow(tagCells(sheet).first())
        harness.await("the rule to be met") { tagHint(sheet) == "标签" }
        harness.idleClock(600)
        assertEquals("the chosen one leads and stays checked",
            listOf("#docker" to true, "#纯水" to false), tagRows(sheet))
        harness.idleClock(600)
        harness.renderComposite(".amp/in/artifacts/nativedo/new-topic-tags-chosen.png")
        viewsUnder(sheet.window!!.decorView).filterIsInstance<org.telegram.ui.Components.EditTextBoldCursor>()
            .first().setText("zzz")
        harness.idleClock(400)
        harness.await("the search") { site.queriesFor("tags/filter/search.json").any { "q=zzz" in it } }
        harness.await("its empty answer") { tagRows(sheet).size == 1 }
        assertEquals("a search that finds nothing keeps the choice", listOf("#docker" to true), tagRows(sheet))
        sheet.dismiss()
        harness.idleClock(400)
        harness.layoutApp()
        harness.renderApp("new-topic-with-tags")

        harness.topFragment()!!.finishFragment(false)
        harness.idleClock(600)
        startTopic()
        harness.await("the composer again") { composer() != null }
        fun chosen() = viewsUnder(harness.activity.findViewById(android.R.id.content))
            .filterIsInstance<org.telegram.ui.Components.AnimatedTextView>().map { it.text.toString() }
        assertTrue("the draft keeps its tags: ${chosen()}", "#docker" in chosen())
        harness.await("the category to be named again") { chosen().any { CATEGORY in it } }
        composer()!!.sendMessage()
        harness.idleClock(400)
        harness.await("the topic to reach the site") { site.recordedRequests.contains("POST /posts.json") }
        val fields = site.requestBodyFor("posts.json")!!.split('&').map { URLDecoder.decode(it, "UTF-8") }
        assertEquals("tags travel by id", listOf("tags[][id]=13"), fields.filter { it.startsWith("tags") })
        harness.assertNoTelegramSideEffects()
    }

    private fun openTagSheet(): TopicTagsSheet {
        viewsUnder(harness.activity.findViewById(android.R.id.content))
            .filterIsInstance<org.telegram.ui.Cells.TextSettingsCell>()[1].performClick()
        harness.idle()
        return ShadowDialog.getLatestDialog() as TopicTagsSheet
    }

    private fun tagCells(sheet: TopicTagsSheet): List<org.telegram.ui.Cells.CheckBoxCell> {
        val decor = sheet.window!!.decorView
        val root = harness.activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        harness.idle()
        return viewsUnder(decor).filterIsInstance<org.telegram.ui.Cells.CheckBoxCell>()
            .filter { (it.parent as? org.telegram.ui.Components.RecyclerListView)?.getChildAdapterPosition(it) ?: -1 >= 0 }
            .sortedBy { (it.parent as org.telegram.ui.Components.RecyclerListView).getChildAdapterPosition(it) }
    }

    private fun tagRows(sheet: TopicTagsSheet): List<Pair<String, Boolean>> =
        tagCells(sheet).map { cell -> cell.animatedTextView.text.toString() to cell.isChecked }

    private fun tagHint(sheet: TopicTagsSheet): String =
        viewsUnder(sheet.window!!.decorView).filterIsInstance<org.telegram.ui.Cells.GraySectionCell>()
            .first().text.toString()

    private fun sendATopicThenHold(gate: java.util.concurrent.CountDownLatch, status: Int, body: String) {
        site.serveResponse("posts.json") {
            gate.await(20, java.util.concurrent.TimeUnit.SECONDS)
            okhttp3.mockwebserver.MockResponse().setResponseCode(status)
                .setHeader("Content-Type", "application/json").setBody(body)
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's categories to arrive") { site.requestPaths.contains("categories.json") }
        startTopic()
        harness.await("the composer of a new topic") { composer() != null }
        titleField()?.setText(TITLE)
        composer()!!.setFieldText(BODY)
        harness.idle()
        pickRow(openCategorySheet().first { (_, label) -> label.contains(CATEGORY) }.first)
        composer()!!.sendMessage()
        harness.idleClock(400)
        harness.await("the topic to be on its way") { site.recordedRequests.contains("POST /posts.json") }
    }

    /** Every piece of text the screen shows, dialogs included. */
    private fun shownText(): List<String> {
        val content = harness.activity.findViewById<ViewGroup>(android.R.id.content) ?: return emptyList()
        val out = mutableListOf<String>()
        collectText(content, out)
        (ShadowDialog.getLatestDialog() as? android.app.Dialog)?.window?.decorView?.let { dialog ->
            collectText(dialog, out)
        }
        return out
    }

    private fun collectText(view: View?, out: MutableList<String>) {
        when (view) {
            is android.widget.TextView -> out += view.text.toString()
            is ViewGroup -> for (index in 0 until view.childCount) collectText(view.getChildAt(index), out)
        }
    }

    /**
     * A press with a body but no title. The composer knows the body and nothing else, so the button
     * is there - and what a topic needs beyond it is said when the reader presses, not by a button
     * that never appears.
     */
    @Test
    fun aPressWithoutATitleSaysWhatIsStillMissing() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.await("the site's categories to arrive") { site.requestPaths.contains("categories.json") }

        startTopic()
        harness.await("the composer of a new topic") { composer() != null }
        val composer = composer() ?: throw AssertionError("the screen has no composer")
        composer.setFieldText(BODY)
        harness.idle()

        composer.sendMessage()
        harness.idleClock(400)
        harness.await("the reader to be told what is missing") {
            shownText().any { text -> text.contains("请先填写标题") }
        }
        println("new topic: the reader is told " + shownText().filter { it.contains("请先填写") })
        assertEquals(
            "and nothing was posted",
            0,
            site.recordedRequests.count { it == "POST /posts.json" },
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The new-topic paperclip opens the same attachment sheet a reply does, and a file it uploads
     * lands in the body field as the site's own markdown. This is the sharing the sheet exists for:
     * the reply, new-topic and private-message forms all attach through one path.
     */
    @Test
    fun thePaperclipOpensTheSharedSheetAndUploadsIntoTheBody() {
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponse("uploads.json") {
            release.await(20, java.util.concurrent.TimeUnit.SECONDS)
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("upload-response.json"))
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(NewTopicFragment.create())
        harness.await("the composer of a new topic") { composer() != null }
        val composer = composer() ?: throw AssertionError("the screen has no composer")
        composer.getAttachButton().performClick()
        harness.idle()

        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
        ShadowEnvironment.addExternalDir(Environment.getExternalStorageDirectory().absolutePath)
        shadowOf(harness.context.getSystemService(AppOpsManager::class.java)).setMode(
            "android:manage_external_storage", harness.context.applicationInfo.uid,
            harness.context.packageName, AppOpsManager.MODE_ERRORED,
        )
        val sheet = ShadowDialog.getLatestDialog() as? DiscourseAttachSheet
            ?: throw AssertionError("the paperclip opened no sheet")
        sheet.selectAction(DiscourseAttachSheet.Action.FILES)
        harness.idleClock(500)
        val pane = viewsUnder(sheet.window!!.decorView).filterIsInstance<ChatAttachAlertDocumentLayout>().single()
        val list = ChatAttachAlertDocumentLayout::class.java.getDeclaredField("listView")
            .apply { isAccessible = true }.get(pane) as RecyclerListView
        val adapter = list.adapter!!
        val getItem = adapter.javaClass.getMethod("getItem", Integer.TYPE).apply { isAccessible = true }
        val storagePosition = (0 until adapter.itemCount).first { position ->
            val item = getItem.invoke(adapter, position) ?: return@first false
            val icon = item.javaClass.getField("icon").apply { isAccessible = true }.getInt(item)
            icon == org.telegram.messenger.R.drawable.files_storage ||
                icon == org.telegram.messenger.R.drawable.files_internal
        }
        list.clickItem(null, storagePosition)
        harness.idleClock(500)

        val activity = harness.activity
        val requested = shadowOf(activity).nextStartedActivityForResult
            ?: throw AssertionError("the file tab opened no picker")
        val uri = Uri.parse("content://io.github.baba983.nativedo.test/screenshot.png")
        shadowOf(activity.contentResolver).registerInputStream(uri, transparentPng().inputStream())
        val progress = viewsUnder(composer.textFieldContainer)
            .filterIsInstance<DiscourseComposerDelegate.UploadProgress>().single()
        try {
            shadowOf(activity).receiveResult(requested.intent, Activity.RESULT_OK, Intent().setData(uri))
            harness.await("the selected image sent but not yet accepted") {
                site.requestPaths.contains("uploads.json") &&
                    progress.contentDescription.toString().contains("1/1，100%，等待网站确认")
            }
            harness.renderApp("new-topic-upload-empty-busy")
            assertTrue(composer.fieldText.isNullOrEmpty() && progress.isShown && progress.width > 0)
            assertTrue(!composer.sendButtonContainer.isShown)
        } finally {
            release.countDown()
        }

        harness.await("the body to hold the upload") { !composer.getFieldText().isNullOrEmpty() }
        assertTrue(!progress.isShown && composer.sendButtonContainer.isShown)
        println("new topic: body after upload = " + composer.fieldText)
        assertTrue(
            "the body carries the site's own upload handle",
            composer.fieldText.toString().contains("upload://"),
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The new-topic paperclip, the same shared sheet, and the poll tab: the inline form is filled
     * and its Create pressed, and the site's own poll raw lands in the body field. This pins the
     * new-topic form's own poll wiring, the second host the shared sheet feeds.
     */
    @Test
    fun thePollTabKeepsItsFormInlineAndWritesIntoTheBody() {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(NewTopicFragment.create())
        harness.await("the composer of a new topic") { composer() != null }
        val composer = composer() ?: throw AssertionError("the screen has no composer")
        composer.getAttachButton().performClick()
        harness.idle()
        // The sheet opens with upstream's own animation; run the simulated clock to its end.
        harness.idleClock(400)

        val sheet = ShadowDialog.getLatestDialog() as? DiscourseAttachSheet
            ?: throw AssertionError("the paperclip opened no sheet")
        sheet.selectAction(DiscourseAttachSheet.Action.POLL)
        harness.idleClock(500)

        val pane = viewsUnder(sheet.window!!.decorView).filterIsInstance<DiscoursePollLayout>().single()
        val fields = viewsUnder(pane).filterIsInstance<EditTextBoldCursor>()
        assertEquals("a question field and at least two option fields", 3, fields.size)
        fields[0].setText("新帖投票")
        fields[1].setText("甲")
        fields[2].setText("乙")
        sheet.simpleActionBar.doneButton.performClick()
        harness.idle()

        val body = composer.fieldText.toString()
        assertTrue(site.recordedRequests.none { it.startsWith("POST /posts") || "/polls/vote" in it })
        assertEquals(
            "the poll raw lands in the body field, the site's own syntax",
            "[poll type=regular results=always chartType=bar]\n# 新帖投票\n* 甲\n* 乙\n[/poll]\n",
            body,
        )
        harness.assertNoTelegramSideEffects()
    }

    /** A 1x1 PNG: the uploader sends the file's bytes, and any real image would do. */
    private fun transparentPng(): ByteArray = android.util.Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFAAH/q842iQAAAABJRU5ErkJggg==",
        android.util.Base64.DEFAULT,
    )

    /** The list's own floating button, which is upstream's. */
    private fun startTopic() {
        val content = harness.activity.findViewById<ViewGroup>(android.R.id.content)
            ?: throw AssertionError("the shell has no content view")
        val button = viewsUnder(content).filterIsInstance<FragmentFloatingButton>().firstOrNull()
            ?: throw AssertionError("the topic list carries no floating button")
        println("new topic: the button is " + button.contentDescription)
        harness.layoutApp()
        button.performClick()
        harness.idle()
    }

    private fun composer(): ChatActivityEnterView? {
        val content = harness.activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        return viewsUnder(content).filterIsInstance<ChatActivityEnterView>().firstOrNull()
    }

    /** The title, in upstream's own field for one, and the row the category is chosen on. */
    private fun titleField(): EditTextBoldCursor? {
        val content = harness.activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        return viewsUnder(content).filterIsInstance<EditTextBoldCursor>().firstOrNull()
    }

    private fun categoryRow(): View? {
        val content = harness.activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        return viewsUnder(content).filterIsInstance<org.telegram.ui.Cells.TextSettingsCell>().firstOrNull()
    }

    /** Opens the category sheet from the form's row and reads its rows, laid out at the screen's size. */
    private fun openCategorySheet(): List<Pair<View, String>> {
        categoryRow()?.performClick()
        harness.idle()
        val sheet = ShadowDialog.getLatestDialog() as? SearchPickerSheet
            ?: throw AssertionError("the category row offers no categories")
        val decor = sheet.window!!.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(harness.activity.window.decorView.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(harness.activity.window.decorView.height, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        harness.idle()
        return viewsUnder(decor).filterIsInstance<org.telegram.ui.Cells.DialogRadioCell>().map { cell ->
            cell as View to viewsUnder(cell).filterIsInstance<android.widget.TextView>()
                .first().text.toString()
        }
    }

    private fun pickRow(cell: View) {
        val list = cell.parent as org.telegram.ui.Components.RecyclerListView
        list.clickItem(cell, list.getChildAdapterPosition(cell))
        harness.idle()
    }

    private fun viewsUnder(root: View): List<View> {
        val found = mutableListOf<View>()
        fun walk(view: View) {
            found += view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))
                }
            }
        }
        walk(root)
        return found
    }

    private fun rowCount(): Int = contentRowCount(harness)

    private companion object {
        const val TITLE = "构建脚本大家都是怎么组织的"
        const val BODY = "第一次在这里发帖，先问一下大家怎么组织自己的构建脚本。"
        const val CATEGORY = "开发调优"
    }
}
