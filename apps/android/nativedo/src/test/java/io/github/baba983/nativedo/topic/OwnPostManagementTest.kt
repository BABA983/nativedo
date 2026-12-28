package io.github.baba983.nativedo.topic

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.session.SessionExpiredReason
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.clickMenuItem
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.contentRowCount
import io.github.baba983.nativedo.harness.latestItemOptionsMenu
import io.github.baba983.nativedo.harness.menuItemLabels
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
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.RecyclerListView
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Managing the reader's own posts: editing, deleting and recovering through the site's own
 * permissions.
 *
 * <p>The failures this pins, each one reachable from the reads/writes this screen performs:</p>
 * <ul>
 *   <li>a post menu that offers a write the site would refuse (a username guessed from, not the
 *       site's own `can_edit`/`can_delete`/`can_recover`);</li>
 *   <li>an editor that opens on the cooked HTML instead of the markdown the site stores, so saving
 *       silently mangles the post;</li>
 *   <li>an edit answer applied to the row without reading back what the site actually cooked;</li>
 *   <li>a failed edit that throws the reader's work away;</li>
 *   <li>a failed edit whose strip is not put back, leaving the reader still editing with no label
 *       and - because the strip's own close button is the only way out - no way to cancel;</li>
 *   <li>an edit that eats the reply draft the field was holding;</li>
 *   <li>an edit lost by leaving the topic, or by leaving while a refused one was on its way;</li>
 *   <li>a resumed edit written over a post somebody else changed meanwhile;</li>
 *   <li>a second press that sends a second write;</li>
 *   <li>a write the site refused that still changes the row;</li>
 *   <li>a delete whose 204 leaves the row claiming permissions the site never confirmed (a guessed
 *       `can_recover`), and a delete whose confirming readback fails being reported as a refusal or
 *       replayed;</li>
 *   <li>an edited body's picture not being downloaded for the rebuilt row;</li>
 *   <li>a recover whose answer is not drawn;</li>
 *   <li>a checklist tick written under another box's index (quoted, inline and permanent boxes
 *       miscounted), against a stale `raw`/`updated_at`, by a reader the site does not let edit,
 *       or left ticked after the site refused it;</li>
 *   <li>an answer that lands after the signed-in reader changed - by a different account, or by a
 *       logout and a login of the same name - and is drawn for the wrong session.</li>
 * </ul>
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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
internal class OwnPostManagementTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer

    /**
     * What `GET /posts/{id}.json` answers. It is the markdown an edit opens on and, after a delete,
     * the post the server actually keeps - its own permissions included.
     */
    @Volatile
    private var servedPost: JSONObject = JSONObject(harness.fixture("own-post.json"))

    /** What `PUT /posts/{id}.json` answers: the site's new cooked body, wrapped under `post`. */
    private var updateAnswer: JSONObject = updateResponse(
        postJson(cooked = "<p>Server <em>rewrote</em> this.</p>", raw = "Edited **markdown**."),
    )

    /**
     * What the site's deleted post keeps. The server owns `can_recover`; a client that guessed it
     * would offer a write the site refuses.
     */
    private var deleteAllowsRecover = true

    /**
     * What `DELETE /posts/{id}.json` answers. Discourse's own success is a bodyless 204, and this
     * dispatcher also leaves the post in the deleted state the confirming readback will find, the
     * way the site does. A test overrides it for a refusal or for a delete whose readback fails.
     */
    private var deleteAnswer: () -> MockResponse = {
        servedPost = deletedPost(canRecover = deleteAllowsRecover)
        MockResponse().setResponseCode(204)
    }

    /** What `PUT /posts/{id}/recover.json` answers: the recovered post, bare. */
    private var recoverAnswer: JSONObject =
        postJson(cooked = "<p>Recovered **body**.</p>", raw = "Recovered **body**.", version = 4)

    @Before
    fun setUp() {
        site.start()
        installRoutes()
        container = site.authenticatedContainer(harness.context)
        NativeDo.setContainerFactory { container }
    }

    @After
    fun tearDown() {
        site.stop()
    }

    /**
     * The menu is built from the site's own booleans, not from a name: a post the reader did not
     * write but may edit (a moderator's) offers 编辑/删除, and the reader's own post the site says is
     * not editable offers neither.
     */
    @Test
    fun theMenuFollowsTheSitesPermissionsNotTheAuthorsName() {
        // A post the reader did not author, but the site says they may edit and delete.
        servedPost = postJson(username = "someone-else", yours = false, canEdit = true, canDelete = true)
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Perms"))
        harness.await("the topic to load") { rowCount() == 1 }

        val labels = openMenuLabels()
        println("own-post: permitted menu = $labels")
        assertTrue("a post the site lets the reader edit offers it", labels.any { it == "编辑" })
        assertTrue("and delete", labels.any { it == "删除" })
        assertFalse("nothing deleted, so no recovery", labels.any { it == "恢复" })
        harness.renderComposite(".amp/in/artifacts/nativedo/own-post-menu.png")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The other direction: the reader's own post (`yours`) whose site permissions are all false
     * offers none of the writes - the name is not enough.
     */
    @Test
    fun theReadersOwnPostWithNoPermissionsOffersNoWrites() {
        servedPost = postJson(username = "baba", yours = true, canEdit = false, canDelete = false)
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Mine"))
        harness.await("the topic to load") { rowCount() == 1 }

        val labels = openMenuLabels()
        println("own-post: unpermitted own menu = $labels")
        assertFalse("no edit without can_edit", labels.any { it == "编辑" })
        assertFalse("no delete without can_delete", labels.any { it == "删除" })
        assertFalse("no recover without can_recover", labels.any { it == "恢复" })
        assertEquals("and the ordinary actions are untouched", ORDINARY_MENU_ITEMS, labels.size)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Opening the editor: it reads the post's own endpoint for `raw` and puts that markdown in the
     * field - the cooked HTML is never what the reader edits, or saving would store the markup.
     */
    @Test
    fun editingOpensOnTheStoredMarkdownNotTheCookedHtml() {
        servedPost = postJson(raw = "Hello from **Android**.", cooked = "<p>Hello from <strong>Android</strong>.</p>")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Edit"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("编辑")
        harness.await("the post's own read to open the editor") {
            composer().getFieldText()?.toString() == "Hello from **Android**."
        }
        println("own-post: edit field = " + composer().getFieldText())
        assertEquals(
            "the field holds the stored markdown",
            "Hello from **Android**.",
            composer().getFieldText()?.toString(),
        )
        assertTrue(
            "the post's own endpoint supplied it",
            site.recordedRequests.contains("GET /posts/$POST_ID.json"),
        )
        captureComposer("own-post-edit")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun swipingAnotherPostCannotRelabelAnEditAsAReply() {
        servedPost = postJson(raw = "Original")
        val topic = JSONObject(topicJson(servedPost)).put("posts_count", 2).put("highest_post_number", 2)
        val stream = topic.getJSONObject("post_stream")
        stream.getJSONArray("stream").put(POST_ID + 1)
        stream.getJSONArray("posts").put(postJson(raw = "Other").put("id", POST_ID + 1).put("post_number", 2))
        site.serveJsonFor("t/$TOPIC_ID.json") { topic.toString() }
        harness.bootApp()
        harness.await("the topic list") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Edit"))
        harness.await("both posts") { harness.layoutApp(); laidOutCells().size == 2 }
        fun swipeSecond() {
            val list = listView()!!
            val cell = laidOutCells().single { it.messageObject.id.toLong() == POST_ID + 1 }
            val down = android.os.SystemClock.uptimeMillis()
            for (i in 0..9) {
                val action = when (i) {
                    0 -> MotionEvent.ACTION_DOWN
                    9 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val event = MotionEvent.obtain(down, down + i * 16L, action,
                    list.width * (0.8f - i * 0.07f), cell.y + cell.height / 2f, 0)
                list.dispatchTouchEvent(event)
                event.recycle()
                harness.frame()
            }
            harness.idleClock(500)
        }
        startEditing("Original")
        composer().setFieldText("Edited **markdown**.")
        harness.idleClock(500)
        swipeSecond()
        assertEquals("取消编辑", findCloseButton(composer())!!.contentDescription.toString())
        editDone().performClick()
        harness.await("the edit finished") { composer().fieldText.isNullOrEmpty() }
        assertEquals(1, site.recordedRequests.count { it == "PUT /posts/$POST_ID.json" })
        assertFalse(site.recordedRequests.contains("POST /posts.json"))
        harness.idleClock(500)
        harness.layoutApp()
        swipeSecond()
        assertEquals("the same swipe can reply after editing", 2, storedTarget())
    }

    private fun captureComposer(name: String) {
        // The top strip, field height and send icon animate on different frames.
        repeat(25) { harness.frame(); harness.layoutApp(); harness.drawApp() }
        harness.renderApp(name)
    }

    /**
     * Sending the edit: the write carries the reader's markdown (not the cooked HTML), and the row
     * is rebuilt from the post the site answered - its own cooked body, not the text locally
     * translated.
     */
    @Test
    fun anEditSendsTheMarkdownAndTheRowShowsWhatTheSiteCooked() {
        servedPost = postJson(raw = "Hello from **Android**.", cooked = "<p>Hello from <strong>Android</strong>.</p>")
        updateAnswer = updateResponse(
            postJson(cooked = "<p>Server <em>rewrote</em> this.</p>", raw = "Edited **markdown**."),
        )
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Edit"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("编辑")
        harness.await("the editor to open on the markdown") {
            composer().getFieldText()?.toString() == "Hello from **Android**."
        }
        composer().setFieldText("Edited **markdown**.")
        harness.idle()
        composer().sendMessage()

        harness.await("the edit to reach the site") {
            site.recordedRequests.contains("PUT /posts/$POST_ID.json")
        }
        // The edit mode ends on success (the field is handed back to the reader's reply).
        harness.await("the edit to finish") { composer().getFieldText()?.toString().orEmpty().isEmpty() }

        val body = site.requestBodyFor("posts/$POST_ID.json")
        assertNotNull("the edit carried a body", body)
        val fields = formFields(body!!)
        println("own-post: edit body = $fields csrf=" + site.csrfHeaderFor("posts/$POST_ID.json"))
        assertEquals("the markdown went to the site, not the cooked body", "Edited **markdown**.", fields["post[raw]"])
        assertEquals("with the token the site asks writes for", "csrf-token-demo", site.csrfHeaderFor("posts/$POST_ID.json"))

        harness.await("the row to be rebuilt from the site's own cooked body") {
            harness.layoutApp()
            firstRowText()?.contains("Server rewrote this.") == true
        }
        assertTrue("the row shows the site's cooked body", firstRowText()?.contains("Server rewrote this.") == true)
        captureComposer("own-post-edited")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The site's own cook is what is drawn, and the picture it named is downloaded for the rebuilt
     * floor: a floor replaced from a write goes through the same media path every other row does, so
     * an edit that added a picture shows it rather than a placeholder.
     */
    @Test
    fun anEditedBodyWithANewPictureDownloadsItForTheRebuiltRow() {
        val imagePath = "uploads/edited-${System.nanoTime()}.png"
        servedPost = postJson(raw = "Hello from **Android**.", cooked = "<p>Hello from <strong>Android</strong>.</p>")
        updateAnswer = updateResponse(
            postJson(
                cooked = """<p>Edited with a picture.</p><p><div class="lightbox-wrapper"><a class="lightbox" href="${site.url(imagePath)}" title="edited"><img src="$imagePath" alt="edited" width="320" height="180"></a></div></p>""",
                raw = "Edited with a picture.\n\n![edited](upload://edited.png)",
            ),
        )
        site.serveImage(imagePath, onePixelPng())
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "EditMedia"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("编辑")
        harness.await("the editor to open on the markdown") {
            composer().getFieldText()?.toString() == "Hello from **Android**."
        }
        composer().setFieldText("Edited with a picture.\n\n![edited](upload://edited.png)")
        harness.idle()
        composer().sendMessage()

        harness.await("the edit to land") { site.recordedRequests.contains("PUT /posts/$POST_ID.json") }
        // The row is rebuilt from the site's cook; only the media refresh hands that cook's picture
        // to the downloader, so this GET is what proves the edited image actually loads.
        harness.await("the edited row's picture to be downloaded") {
            site.cookieHeaderFor(imagePath) != null
        }
        assertNotNull("the rebuilt row fetched the site's picture", site.cookieHeaderFor(imagePath))
        harness.renderApp("own-post-edited-image")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A refused edit keeps the reader's work: the field still holds it and only one write went out.
     */
    @Test
    fun aRefusedEditKeepsTheTextAndSendsOnce() {
        servedPost = postJson(raw = "Hello from **Android**.")
        site.serveFor("posts/$POST_ID.json") { method ->
            when (method) {
                "GET" -> jsonResponse(servedPost.toString())
                "PUT" -> MockResponse().setResponseCode(422)
                    .setHeader("Content-Type", "application/json")
                    .setBody(harness.fixture("error-422-post.json"))
                "DELETE" -> deleteAnswer()
                else -> MockResponse().setResponseCode(405)
            }
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Refused"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("编辑")
        harness.await("the editor to open on the markdown") {
            composer().getFieldText()?.toString() == "Hello from **Android**."
        }
        composer().setFieldText("still mine to send")
        harness.idle()
        val done = editDone()
        done.performClick()
        harness.await("the site to refuse the edit") {
            site.recordedRequests.contains("PUT /posts/$POST_ID.json")
        }
        val dialog = awaitDialog("编辑失败")
        assertTrue("the reader can correct and resubmit", done.isShown && done.isEnabled)
        assertTrue(composer().editField?.isEnabled == true)
        assertEquals("提交修改", done.contentDescription)
        println("own-post: refusal dialog = " + dialogButtonTexts(dialog))
        assertEquals("the reader's edit is kept", "still mine to send", composer().getFieldText()?.toString())
        // The enter view takes the strip down at the start of every send, and the strip's own close
        // button is the only way out of edit mode. A refusal has to put the strip back, or the reader
        // is left editing this post with no label and no cancel - and the next press re-sends it.
        harness.await("the edit strip to come back with the refused edit") {
            composer().isTopViewVisible()
        }
        val strip = findReplyStrip(composer())
            ?: throw AssertionError("the composer hosted no edit strip after the refusal")
        println("own-post: strip after a refusal, name=" + strip.current().name.text)
        assertTrue(
            "the strip still says what the reader is doing",
            strip.current().name.text.toString().contains("编辑"),
        )
        val close = findCloseButton(composer()) ?: throw AssertionError("the edit strip has no close button")
        assertEquals(
            "and its close is announced as cancelling the edit, not a reply",
            "取消编辑",
            close.contentDescription.toString(),
        )
        // The retained picture of the fixed state: the refused edit with its text and its strip.
        // The refusal dialog is its own window, so this draws the topic under it.
        captureComposer("own-post-edit-refused-strip")
        harness.idleClock(5_000)
        assertEquals(
            "one press sent one write",
            1,
            site.recordedRequests.count { it == "PUT /posts/$POST_ID.json" },
        )
        harness.renderComposite(".amp/in/artifacts/nativedo/own-post-edit-failed.png")
        // The strip's own close is the way out of edit mode; a refusal that put the strip back has
        // to leave that press working.
        close.performClick()
        harness.idleClock(400)
        harness.layoutApp()
        assertFalse("its close still cancels the edit", composer().isTopViewVisible())
        assertTrue(
            "and the reader is out of edit mode",
            composer().getFieldText().isNullOrEmpty(),
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Cancelling the edit hands the reply back untouched: the text, the reply target, and the
     * native strip that names it.
     */
    @Test
    fun cancellingAnEditRestoresTheReplyDraftAndItsTarget() {
        servedPost = postJson(raw = "The post's markdown.")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Cancel"))
        harness.await("the topic to load") { rowCount() == 1 }

        // The reader was answering floor 1.
        replyToFirstPost()
        composer().setFieldText("my reply in progress")
        harness.idle()
        assertEquals("the target is recorded with the draft", 1, storedTarget())

        openMenuItem("编辑")
        harness.await("the editor to open") { composer().getFieldText()?.toString() == "The post's markdown." }
        harness.await("the strip to say this is an edit") { composer().isTopViewVisible() }

        val close = findCloseButton(composer()) ?: throw AssertionError("the strip has no close button")
        close.performClick()
        harness.idleClock(400)
        harness.layoutApp()

        assertEquals("the reply text comes back", "my reply in progress", composer().getFieldText()?.toString())
        assertEquals("the target comes back", 1, storedTarget())
        assertTrue("and the reply strip is shown again", composer().isTopViewVisible())
        harness.renderApp("own-post-edit-cancelled")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Leaving with an edit open. The next edit of that post takes it up again, still against the
     * markdown it was written over; an accepted one leaves nothing to resume, and the reply the
     * reader had in the field is theirs throughout.
     */
    @Test
    fun anEditLeftOpenIsResumedAgainstTheMarkdownItWasWrittenOver() {
        servedPost = postJson(raw = "Hello from **Android**.")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        openTheTopic()
        composer().setFieldText("a reply in progress")
        startEditing("Hello from **Android**.")
        composer().setFieldText("a long rewrite")
        harness.idle()
        leaveTheTopic()
        harness.awaitNote("接着写")

        // The post changed on the site while the reader was away.
        servedPost = postJson(raw = "Changed by a moderator.")
        openTheTopic()
        assertEquals("the reply is untouched", "a reply in progress", composer().getFieldText()?.toString())
        startEditing("a long rewrite")
        harness.layoutApp()
        harness.renderApp("own-post-edit-resumed")
        composer().sendMessage()
        harness.await("the edit to finish") { composer().getFieldText()?.toString() == "a reply in progress" }
        assertEquals("Hello from **Android**.",
            formFields(site.requestBodyFor("posts/$POST_ID.json")!!)["post[original_text]"])

        startEditing("Changed by a moderator.")
        harness.assertNoTelegramSideEffects()
    }

    /** Leaving while the write is out: a refusal keeps the text, an acceptance does not offer it again. */
    @Test
    fun anEditRefusedAfterItsScreenLeftIsKept() {
        servedPost = postJson(raw = "Hello from **Android**.")
        var refuse = true
        val (arrived, release) = holdTheEditAnswer {
            if (refuse) MockResponse().setResponseCode(422).setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("error-422-post.json"))
            else jsonResponse(updateAnswer.toString())
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        openTheTopic()
        startEditing("Hello from **Android**.")
        composer().setFieldText("a long rewrite")
        harness.idle()
        composer().sendMessage()
        harness.await("the write to be out") { arrived.count == 0L }
        leaveTheTopic()
        release.countDown()
        harness.await("the refusal to be said on the list") { shownTexts().any { "修改没有提交" in it } }

        openTheTopic()
        startEditing("a long rewrite")
        refuse = false
        composer().sendMessage()
        leaveTheTopic()
        harness.await("the second write") {
            site.recordedRequests.count { it == "PUT /posts/$POST_ID.json" } == 2
        }
        harness.idleClock(300)
        openTheTopic()
        startEditing("Hello from **Android**.")
        harness.assertNoTelegramSideEffects()
    }

    private fun openTheTopic() {
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Edit"))
        harness.await("the topic to load") { rowCount() == 1 && laidOutCells().isNotEmpty() }
    }

    private fun leaveTheTopic() {
        harness.visibleFragment()!!.finishFragment(false)
        harness.await("the list to come back") { rowCount() == 2 }
        harness.idle()
    }

    /** Opens the editor and waits for the text it must open on. */
    private fun startEditing(text: String) {
        openMenuItem("编辑")
        harness.await("the editor to open on: $text") { composer().getFieldText()?.toString() == text }
    }

    private fun shownTexts(): List<String> = viewsUnder(harness.activity.window.decorView)
        .mapNotNull { (it as? android.widget.TextView)?.text?.toString() }

    private fun editDone() = viewsUnder(composer().textFieldContainer)
        .filterIsInstance<ChatActivityEnterView.SendButton>()
        .single { it.isShown && it.isOpen && it.contentDescription == "提交修改" }

    /** A slow edit must keep its checkmark slot, reject another send and return the original reply. */
    @Test
    fun theEditCheckmarkStaysBusyUntilTheReplyDraftReturns() {
        servedPost = postJson(raw = "Hello from **Android**.")
        val (arrived, release) = holdTheEditAnswer { jsonResponse(updateAnswer.toString()) }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        openTheTopic()
        composer().setFieldText("unsent reply")
        startEditing("Hello from **Android**.")
        val done = editDone()
        composer().setFieldText("   ")
        assertFalse("blank edits cannot be submitted", done.isEnabled)
        composer().setFieldText("Edited **markdown**.")
        harness.drawApp()
        assertTrue(done.isEnabled)
        assertFalse(composer().sendButtonContainer.isShown)
        try {
            done.performClick()
            harness.await("the edit to be pending") { arrived.count == 0L }
            done.performClick()
            composer().sendMessage()
            harness.drawApp()
            harness.idleClock(400)
            harness.renderApp("own-post-edit-submitting")
            assertTrue(done.isShown && done.width > 0 && !done.isEnabled)
            assertEquals("正在提交修改", done.contentDescription)
            assertEquals("Edited **markdown**.", composer().fieldText.toString())
        } finally {
            release.countDown()
        }
        harness.await("the original reply to return") { composer().fieldText.toString() == "unsent reply" }
        assertFalse(done.isShown)
        assertTrue(composer().sendButtonContainer.isShown && composer().editField?.isEnabled == true)
        assertEquals(1, site.recordedRequests.count { it == "PUT /posts/$POST_ID.json" })
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A second press while a write is out is refused: one press, one write.
     */
    @Test
    fun aSecondSendWhileAnEditIsOutGoesNowhere() {
        servedPost = postJson(raw = "Hello from **Android**.")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Once"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("编辑")
        harness.await("the editor to open") { composer().getFieldText()?.toString() == "Hello from **Android**." }
        composer().setFieldText("sent once")
        harness.idle()
        composer().sendMessage()
        composer().sendMessage()
        harness.await("the edit to reach the site") {
            site.recordedRequests.contains("PUT /posts/$POST_ID.json")
        }
        harness.idleClock(1_000)
        assertEquals(
            "two presses made one write",
            1,
            site.recordedRequests.count { it == "PUT /posts/$POST_ID.json" },
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Deleting goes through the confirmation dialog; confirming sends the delete and then reads the
     * post back - the 204 carries no permissions, so the row follows the site's own post rather than
     * a client's guess.
     */
    @Test
    fun deletingConfirmsThenRefreshesTheRowFromTheReadback() {
        servedPost = postJson()
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Delete"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("删除")
        val confirm = awaitDialog("删除帖子")
        harness.renderComposite(".amp/in/artifacts/nativedo/own-post-delete-confirm.png")
        println("own-post: delete dialog = " + dialogButtonTexts(confirm))
        confirm.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()

        harness.await("the delete to reach the site") {
            site.recordedRequests.contains("DELETE /posts/$POST_ID.json")
        }
        // The 204 is only the accepted write; the row follows the post's own read, which is a second
        // round trip. Wait for the state the reader sees - the menu - rather than a fixed drain.
        val labels = awaitMenuShowing("恢复")
        println("own-post: after delete = $labels")
        assertTrue(
            "the delete is refreshed by reading the post back",
            site.recordedRequests.contains("GET /posts/$POST_ID.json"),
        )
        assertFalse("edit is gone", labels.any { it == "编辑" })
        assertFalse("delete is gone", labels.any { it == "删除" })
        harness.layoutApp()
        assertTrue(
            "the words the reader wrote are kept",
            firstRowText()?.contains("Hello from Android.") == true,
        )
        harness.renderComposite(".amp/in/artifacts/nativedo/own-post-deleted.png")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The permissions after a delete are the server's: a post the server says cannot be recovered
     * offers no recovery, because the client never guesses `can_recover`.
     */
    @Test
    fun aDeletedPostTheServerSaysCannotRecoverOffersNoWrites() {
        servedPost = postJson()
        deleteAllowsRecover = false
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "NoRecover"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("删除")
        awaitDialog("删除帖子").getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.await("the delete to reach the site") {
            site.recordedRequests.contains("DELETE /posts/$POST_ID.json")
        }
        // The row follows the server's post; wait for the state the reader sees (no write offered).
        val labels = awaitMenu("the row's menu to drop the write actions") {
            !it.contains("编辑") && !it.contains("删除")
        }
        println("own-post: server-deleted menu = $labels")
        assertFalse("the site did not offer recovery", labels.any { it == "恢复" })
        assertEquals("and the ordinary actions are untouched", ORDINARY_MENU_ITEMS, labels.size)
        harness.renderComposite(".amp/in/artifacts/nativedo/own-post-deleted-no-recover.png")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A delete the site accepted but whose confirming readback failed: the row cannot be refreshed
     * from an answer nobody got, so it is not reported as a refusal and the delete is not replayed -
     * the reader is offered a reload of the topic instead.
     */
    @Test
    fun anAcceptedDeleteWhoseReadbackFailsSaysSoAndOffersAReload() {
        servedPost = postJson()
        site.serveFor("posts/$POST_ID.json") { method ->
            when (method) {
                "GET" -> MockResponse().setResponseCode(500)
                "PUT" -> jsonResponse(updateAnswer.toString())
                "DELETE" -> deleteAnswer()
                else -> MockResponse().setResponseCode(405)
            }
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "ReadbackFailed"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("删除")
        awaitDialog("删除帖子").getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.await("the delete to reach the site") {
            site.recordedRequests.contains("DELETE /posts/$POST_ID.json")
        }

        val dialog = awaitDialog("帖子已删除")
        val texts = dialogButtonTexts(dialog)
        println("own-post: readback-failure dialog = $texts")
        assertTrue("the failure names the reload", texts.any { it.contains("重新加载") })
        assertFalse("the delete is not reported as refused", texts.any { it.contains("删除失败") })
        assertTrue("the readback was attempted", site.recordedRequests.contains("GET /posts/$POST_ID.json"))
        harness.idleClock(5_000)
        assertEquals(
            "the accepted delete is not replayed",
            1,
            site.recordedRequests.count { it == "DELETE /posts/$POST_ID.json" },
        )
        harness.renderComposite(".amp/in/artifacts/nativedo/own-post-delete-refresh-failed.png")
        harness.assertNoTelegramSideEffects()
    }

    /** The dialog's negative button cancels: no delete leaves the device. */
    @Test
    fun cancellingTheDeleteConfirmationSendsNothing() {
        servedPost = postJson()
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "NoDelete"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("删除")
        val confirm = awaitDialog("删除帖子")
        confirm.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        harness.idleClock(400)

        assertFalse(
            "the cancelled confirmation sent nothing",
            site.recordedRequests.contains("DELETE /posts/$POST_ID.json"),
        )
        val labels = openMenuLabels()
        assertTrue("and the post is still editable", labels.any { it == "编辑" })
        harness.assertNoTelegramSideEffects()
    }

    /** A delete the site refuses changes nothing: the wording is shown and the row is as it was. */
    @Test
    fun aRefusedDeleteKeepsThePostAndShowsTheSitesReason() {
        servedPost = postJson()
        deleteAnswer = {
            MockResponse().setResponseCode(403)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"errors\":[\"不能删除该帖子\"]}")
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "RefusedDelete"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("删除")
        awaitDialog("删除帖子").getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        val dialog = awaitDialog("删除失败")
        println("own-post: refused delete dialog = " + dialogButtonTexts(dialog))
        assertTrue(
            "the site's own reason is shown",
            dialogButtonTexts(dialog).any { it.contains("不能删除该帖子") },
        )
        assertEquals(
            "one confirmation sent one delete",
            1,
            site.recordedRequests.count { it == "DELETE /posts/$POST_ID.json" },
        )
        val labels = openMenuLabels()
        assertTrue("the refused post is still editable", labels.any { it == "编辑" })
        assertTrue("and still deletable", labels.any { it == "删除" })
        harness.renderComposite(".amp/in/artifacts/nativedo/own-post-delete-refused.png")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A deleted post offers recovery and nothing else; recovering draws the post the site answered -
     * its cooked body and its refreshed permissions - over the floor.
     */
    @Test
    fun recoveringShowsTheSitesPostAndRestoresTheWriteActions() {
        servedPost = postJson(
            canEdit = false,
            canDelete = false,
            canRecover = true,
            deletedAt = "2026-04-05T09:30:00.000Z",
        )
        recoverAnswer = postJson(cooked = "<p>Recovered <strong>body</strong>.</p>", raw = "Recovered **body**.")
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Recover"))
        harness.await("the topic to load") { rowCount() == 1 }

        val before = openMenuLabels()
        println("own-post: deleted menu = $before")
        assertTrue("a deleted post offers recovery", before.any { it == "恢复" })
        assertFalse("not edit", before.any { it == "编辑" })

        clickMenuItem(latestItemOptionsMenu(harness.activity), "恢复")
        harness.idle()
        harness.await("the recover to reach the site") {
            site.recordedRequests.contains("PUT /posts/$POST_ID/recover.json")
        }
        harness.await("the row to show the recovered post") {
            harness.layoutApp()
            firstRowText()?.contains("Recovered body.") == true
        }
        val after = openMenuLabels()
        println("own-post: recovered menu = $after")
        assertTrue("the recovered post is editable again", after.any { it == "编辑" })
        assertTrue("and deletable", after.any { it == "删除" })
        assertFalse("recovery is no longer offered", after.any { it == "恢复" })
        harness.renderComposite(".amp/in/artifacts/nativedo/own-post-recovered.png")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A recover the site refuses leaves the post's own permission as it was: it is still the
     * recoverable post the row already showed, and only one write went out.
     */
    @Test
    fun aRefusedRecoverKeepsThePostsOriginalPermission() {
        servedPost = postJson(
            canEdit = false,
            canDelete = false,
            canRecover = true,
            deletedAt = "2026-04-05T09:30:00.000Z",
        )
        site.serveFor("posts/$POST_ID/recover.json") { _ ->
            MockResponse().setResponseCode(403)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"errors\":[\"不能恢复该帖子\"]}")
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "RefusedRecover"))
        harness.await("the topic to load") { rowCount() == 1 }

        val before = openMenuLabels()
        assertTrue("the deleted post offers recovery", before.any { it == "恢复" })

        clickMenuItem(latestItemOptionsMenu(harness.activity), "恢复")
        val dialog = awaitDialog("恢复失败")
        println("own-post: refused recover dialog = " + dialogButtonTexts(dialog))
        assertTrue(
            "the site's own reason is shown",
            dialogButtonTexts(dialog).any { it.contains("不能恢复该帖子") },
        )
        assertEquals(
            "one press sent one recover",
            1,
            site.recordedRequests.count { it == "PUT /posts/$POST_ID/recover.json" },
        )
        val after = openMenuLabels()
        println("own-post: after refused recover = $after")
        assertTrue("the refusal keeps the recovery permission", after.any { it == "恢复" })
        assertFalse("and offers nothing else", after.any { it == "编辑" })
        harness.assertNoTelegramSideEffects()
    }

    /**
     * An answer that arrives after the signed-in reader changed is not drawn: the row keeps what it
     * had, because the post the write touched belongs to the account that is no longer here.
     */
    @Test
    fun anEditAnswerLandingAfterTheAccountChangedIsNotDrawn() {
        servedPost = postJson(raw = "Hello from **Android**.")
        updateAnswer = updateResponse(
            postJson(cooked = "<p>SHOULD NOT APPEAR</p>", raw = "changed"),
        )
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Stale"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("编辑")
        harness.await("the editor to open") { composer().getFieldText()?.toString() == "Hello from **Android**." }
        composer().setFieldText("an edit for the old account")
        harness.idle()
        // The write has to be genuinely in flight before the reader changes: the field's draft
        // belongs to "baba", so a write dispatched after the store moved would not be sent at all.
        // The site holds the PUT's answer until the account has changed under it.
        val (arrived, release) = holdTheEditAnswer { jsonResponse(updateAnswer.toString()) }
        composer().sendMessage()
        harness.await("the edit to be in flight at the site") { arrived.count == 0L }
        container.sessionStore.save(container.sessionStore.snapshot()!!.copy(username = "other-reader"))
        release.countDown()
        // The answer now lands for the reader who sent it, not the one here now.
        settleReleasedAnswer()
        harness.layoutApp()
        val text = firstRowText()
        println("own-post: stale row text = $text")
        assertTrue("the row still shows the reader's own post", text?.contains("Hello from Android.") == true)
        assertFalse("the stale answer is not drawn", text?.contains("SHOULD NOT APPEAR") == true)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A refusal that lands after the reader changed is not shown either: the old reader's failure is
     * not the new reader's to see.
     */
    @Test
    fun aRefusedEditLandingAfterTheAccountChangedIsNotShown() {
        servedPost = postJson(raw = "Hello from **Android**.")
        // The refusal is held at the site until the account has changed, so it lands after the
        // write's own reader is gone and must not be shown to the one here now.
        val (arrived, release) = holdTheEditAnswer {
            MockResponse().setResponseCode(422)
                .setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("error-422-post.json"))
        }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "StaleRefusal"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("编辑")
        harness.await("the editor to open") { composer().getFieldText()?.toString() == "Hello from **Android**." }
        composer().setFieldText("an edit for the old account")
        harness.idle()
        composer().sendMessage()
        harness.await("the write to be in flight at the site") { arrived.count == 0L }
        container.sessionStore.save(container.sessionStore.snapshot()!!.copy(username = "other-reader"))
        release.countDown()
        settleReleasedAnswer()
        val shown = harness.visibleFragment()?.visibleDialog as? AlertDialog
        val texts = shown?.let(::dialogButtonTexts).orEmpty()
        println("own-post: stale refusal dialog = $texts")
        assertFalse("the old reader's refusal is not shown", texts.any { it == "编辑失败" })
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A logout and a fresh login of the same name: the username alone cannot tell the answer apart,
     * so the write's coordinator generation is what rejects it.
     */
    @Test
    fun anEditAnswerLandingAfterAReloginOfTheSameReaderIsNotDrawn() {
        servedPost = postJson(raw = "Hello from **Android**.")
        updateAnswer = updateResponse(
            postJson(cooked = "<p>SHOULD NOT APPEAR</p>", raw = "changed"),
        )
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Relogin"))
        harness.await("the topic to load") { rowCount() == 1 }

        openMenuItem("编辑")
        harness.await("the editor to open") { composer().getFieldText()?.toString() == "Hello from **Android**." }
        composer().setFieldText("an edit for the earlier session")
        harness.idle()
        // The write is genuinely in flight before the session moves on, so its answer really lands
        // after the change rather than racing it.
        val (arrived, release) = holdTheEditAnswer { jsonResponse(updateAnswer.toString()) }
        composer().sendMessage()
        harness.await("the edit to be in flight at the site") { arrived.count == 0L }
        // The name in the store is deliberately kept, so only the coordinator's generation can tell
        // this session apart from the write's own.
        runBlocking {
            container.sessionCoordinator.markExpired(SessionExpiredReason.RecoveryFailed)
        }
        assertEquals("the username is unchanged", "baba", container.sessionStore.snapshot()?.username)
        release.countDown()
        settleReleasedAnswer()
        harness.layoutApp()
        val text = firstRowText()
        println("own-post: relogin row text = $text")
        assertTrue("the row still shows the reader's own post", text?.contains("Hello from Android.") == true)
        assertFalse("the stale answer is not drawn", text?.contains("SHOULD NOT APPEAR") == true)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Ticking a checklist box writes the site's `PUT /checklist/toggle` the way the web client
     * does: the box by the index the site counts (boxes in an attributed quote are not counted;
     * inline and permanent ones are), by its `data-chk-src` when the cook wrote one, against the
     * `raw`/`updated_at` of the post's own fresh read - not the window's. The floor is redrawn
     * from the post read back after the write; a refusal puts the box back and says so; a
     * permanent box is never written.
     */
    @Test
    fun tickingAChecklistBoxWritesTheSitesBoxAndARefusalPutsItBack() {
        servedPost = postJson(cooked = checklistCooked(gammaChecked = false), raw = CHECKLIST_RAW)
        var toggleAnswer: () -> MockResponse = { jsonResponse("""{"revised":true}""") }
        site.serveFor("checklist/toggle") { _ -> toggleAnswer() }
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Checklist"))
        harness.await("the topic to load") { rowCount() == 1 && checkbox("Gamma") != null }
        harness.renderApp("checklist-before-toggle")
        // Someone else's edit moved the post on since the window was read: the write must be
        // checked against the post as the site has it now.
        servedPost = postJson(cooked = checklistCooked(gammaChecked = true), raw = CHECKLIST_RAW)
            .put("updated_at", "2026-04-05T09:20:00.123Z")

        val drawnGamma = checkbox("Gamma")!!.second
        tap("Gamma")
        // Upstream flips the drawn item on the tap itself; only a new item says the floor was
        // rebuilt from the post the site answered.
        harness.await("the floor to be redrawn from the site's post") {
            harness.layoutApp()
            val rebuilt = checkbox("Gamma")?.second
            rebuilt != null && rebuilt !== drawnGamma && checkedOf("Gamma") == true
        }
        assertEquals("one read for the baseline, one after the write", 2,
            site.recordedRequests.count { it == "GET /posts/$POST_ID.json" })
        val first = JSONObject(site.requestBodiesFor("checklist/toggle").single())
        println("own-post: checklist toggle = $first")
        assertEquals(POST_ID, first.getLong("post_id"))
        val gamma = first.getJSONArray("toggles").getJSONObject(0)
        assertEquals("the inline and permanent boxes are counted, the quoted one is not", 4, gamma.getInt("checkbox_index"))
        assertEquals(5, gamma.getInt("checkbox_count"))
        assertFalse("a box without data-chk-src has no source", gamma.has("checkbox_source"))
        assertTrue(gamma.getBoolean("checked"))
        assertEquals(CHECKLIST_RAW, first.getString("expected_raw"))
        assertEquals("2026-04-05T09:20:00.123Z", first.getString("expected_updated_at"))
        assertTrue(first.getString("mutation_id").isNotBlank())
        assertNotNull("the write carried the session's CSRF token", site.csrfHeaderFor("checklist/toggle"))
        harness.renderApp("checklist-after-toggle")

        toggleAnswer = {
            MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
                .setBody("""{"errors":["清单已被修改"],"retryable":false}""")
        }
        tap("Alpha")
        awaitDialog("勾选失败")
        harness.await("the refused box to be put back") { harness.layoutApp(); checkedOf("Alpha") == true }
        val alpha = JSONObject(site.requestBodiesFor("checklist/toggle")[1])
            .getJSONArray("toggles").getJSONObject(0)
        assertEquals(0, alpha.getInt("checkbox_index"))
        assertEquals("a sourced box is named by its source", "2:4", alpha.getString("checkbox_source"))
        assertFalse("and then no count is sent", alpha.has("checkbox_count"))
        assertFalse(alpha.getBoolean("checked"))
        (harness.visibleFragment()?.visibleDialog as? AlertDialog)?.dismiss()
        harness.idle()

        tap("Locked")
        harness.idleClock(500)
        harness.layoutApp()
        assertEquals("a permanent box is put back", true, checkedOf("Locked"))
        assertEquals("and never written", 2, site.requestBodiesFor("checklist/toggle").size)
        harness.assertNoTelegramSideEffects()
    }

    /** A post the site does not let the reader edit draws its boxes, but a tap neither flips nor writes. */
    @Test
    fun aChecklistTheReaderMayNotEditIsNotToggled() {
        servedPost = postJson(cooked = checklistCooked(gammaChecked = false), raw = CHECKLIST_RAW, canEdit = false)
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Checklist"))
        harness.await("the topic to load") { rowCount() == 1 && checkbox("Gamma") != null }

        tap("Gamma")
        harness.idleClock(500)
        harness.layoutApp()
        assertEquals("the box is not flipped", false, checkedOf("Gamma"))
        assertFalse("nothing is read or written", site.recordedRequests.any {
            it == "PUT /checklist/toggle" || it == "GET /posts/$POST_ID.json"
        })
        harness.assertNoTelegramSideEffects()
    }

    // ---- helpers ----

    private fun installRoutes() {
        // The topic body is built at request time so a test can change `servedPost` before the
        // screen reads it.
        site.serveJsonFor("t/$TOPIC_ID.json") { topicJson(servedPost) }
        site.serveFor("posts/$POST_ID.json") { method ->
            when (method) {
                "GET" -> jsonResponse(servedPost.toString())
                "PUT" -> jsonResponse(updateAnswer.toString())
                "DELETE" -> deleteAnswer()
                else -> MockResponse().setResponseCode(405)
            }
        }
        site.serveFor("posts/$POST_ID/recover.json") { _ -> jsonResponse(recoverAnswer.toString()) }
    }

    /**
     * Holds the edit route's `PUT` at the site until the test releases it, so a test can change the
     * session while the write is genuinely in flight rather than racing the send. The returned pair
     * is the latch that counts down when the write has entered the site ([arrived]) and the latch
     * that lets its answer out ([release]); the site's own `GET`/`DELETE` answers are unchanged.
     */
    private fun holdTheEditAnswer(answer: () -> MockResponse): Pair<CountDownLatch, CountDownLatch> {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        site.serveFor("posts/$POST_ID.json") { method ->
            when (method) {
                "GET" -> jsonResponse(servedPost.toString())
                "PUT" -> {
                    arrived.countDown()
                    // A bounded wait, not an unbounded one: a test that failed before releasing must
                    // not leave the dispatcher thread blocked forever.
                    release.await(4, TimeUnit.SECONDS)
                    answer()
                }
                "DELETE" -> deleteAnswer()
                else -> MockResponse().setResponseCode(405)
            }
        }
        return arrived to release
    }

    /** Wait for the write callback to settle before asserting that its stale body/refusal was dropped. */
    private fun settleReleasedAnswer() {
        val fragment = harness.visibleFragment() as TopicFragment
        val pending = TopicFragment::class.java.getDeclaredField("sendingEdit").apply { isAccessible = true }
        harness.await("the released edit callback to settle") { !pending.getBoolean(fragment) }
    }

    private fun jsonResponse(body: String): MockResponse =
        MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)

    private fun topicJson(post: JSONObject): String {
        val base = JSONObject(harness.fixture("topic-detail.json"))
        val stream = base.getJSONObject("post_stream")
        stream.put("posts", JSONArray().put(post))
        stream.put("stream", JSONArray().put(post.getLong("id")))
        base.put("posts_count", 1)
        base.put("highest_post_number", 1)
        base.put("last_read_post_number", 0)
        base.put("last_read_post_id", JSONObject.NULL)
        return base.toString()
    }

    private fun updateResponse(post: JSONObject): JSONObject = JSONObject().put("post", post)

    /** The post the site keeps after a delete: the words stay, and the permissions are the site's. */
    private fun deletedPost(canRecover: Boolean): JSONObject = postJson(
        canEdit = false,
        canDelete = false,
        canRecover = canRecover,
        deletedAt = "2026-04-05T09:30:00.000Z",
    )

    private fun postJson(
        id: Long = POST_ID,
        floor: Int = 1,
        username: String = "baba",
        name: String = "Baba",
        cooked: String = "<p>Hello from <strong>Android</strong>.</p>",
        raw: String = "Hello from **Android**.",
        yours: Boolean = true,
        canEdit: Boolean = true,
        canDelete: Boolean = true,
        canRecover: Boolean = false,
        deletedAt: String? = null,
        version: Int = 2,
    ): JSONObject = JSONObject().apply {
        put("id", id)
        put("post_number", floor)
        put("reply_to_post_number", JSONObject.NULL)
        put("reply_count", 0)
        put("username", username)
        put("name", name)
        put("avatar_template", "/user_avatar/linux.do/$username/{size}/1.png")
        put("created_at", "2026-04-05T09:07:00.000Z")
        put("updated_at", "2026-04-05T09:12:00.000Z")
        put("version", version)
        put("yours", yours)
        put("can_edit", canEdit)
        put("can_delete", canDelete)
        put("can_recover", canRecover)
        put("deleted_at", deletedAt ?: JSONObject.NULL)
        put("bookmarked", false)
        put("cooked", cooked)
        put("raw", raw)
        put("polls", JSONArray())
    }

    private fun formFields(body: String): Map<String, String> =
        body.split('&').associate { part ->
            URLDecoder.decode(part.substringBefore('='), "UTF-8") to
                URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
        }

    private fun rowCount(): Int = contentRowCount(harness)

    private fun laidOutCells(): List<ChatMessageCell> {
        val list = listView() ?: return emptyList()
        return (0 until list.childCount)
            .map { list.getChildAt(it) }
            .filterIsInstance<ChatMessageCell>()
    }

    private fun listView(): RecyclerListView? = contentListOf(harness.activity)

    private fun firstRowText(): String? =
        laidOutCells().firstOrNull()?.getMessageObject()?.richLayout?.joinedText?.toString()

    /** Long-presses the first row and returns the labels of the menu it opened. */
    private fun openMenuLabels(): List<String> {
        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idle()
        return latestItemOptionsMenu(harness.activity).let(::menuItemLabels)
    }

    /**
     * Waits for the first row's menu to satisfy [predicate] and returns the labels. The wait is on
     * the state the reader sees, not a fixed drain: a delete's own readback is a second round trip,
     * and a fixed idle either races it or over-waits. Each press replaces the previous menu (the
     * fragment dismisses the open one first), so the menu finally left up is the one the assertions
     * read.
     */
    private fun awaitMenu(what: String, predicate: (List<String>) -> Boolean): List<String> {
        var labels: List<String> = emptyList()
        harness.await(what) {
            labels = openMenuLabels()
            predicate(labels)
        }
        return labels
    }

    private fun awaitMenuShowing(label: String): List<String> =
        awaitMenu("the first row's menu to offer $label") { labels -> labels.any { it == label } }

    private fun openMenuItem(label: String) {
        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idle()
        clickMenuItem(latestItemOptionsMenu(harness.activity), label)
        harness.idle()
    }

    /** The post menu's 回复 on the first floor, exactly as the reader reaches it. */
    private fun replyToFirstPost() {
        val cell = laidOutCells().firstOrNull() ?: throw AssertionError("the topic drew no cell")
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idle()
        clickMenuItem(latestItemOptionsMenu(harness.activity), "回复")
        harness.idle()
    }

    private fun composer(): ChatActivityEnterView {
        val view = harness.visibleFragment()?.fragmentView ?: error("the screen has no view")
        return viewsUnder(view).filterIsInstance<ChatActivityEnterView>().lastOrNull()
            ?: error("the screen has no composer")
    }

    /** The native strip the composer hosts, reached the way the reader's own tap reaches it. */
    private fun findReplyStrip(view: View): org.telegram.ui.Components.ChatReplyContainer? = when (view) {
        is org.telegram.ui.Components.ChatReplyContainer -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findReplyStrip(view.getChildAt(it)) }
        else -> null
    }

    private fun findCloseButton(view: View): View? {
        if (view.contentDescription == "取消回复" || view.contentDescription == "取消编辑") return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findCloseButton(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun viewsUnder(root: View): List<View> {
        val found = mutableListOf<View>()
        fun walk(view: View) {
            found += view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
        }
        walk(root)
        return found
    }

    private fun storedTarget(): Int? =
        container.topicReplyDraftStore.load(replyKey(TOPIC_ID)).replyToPostNumber

    private fun replyKey(topicId: Long) = TopicReplyDraftKey(site.baseUrl, "baba", topicId)

    /** The drawn checklist block whose item reads [label], with that item. */
    private fun checkbox(label: String): Pair<org.telegram.messenger.RichMessageLayout.RichBlock, org.telegram.tgnet.TLObject>? {
        val field = org.telegram.messenger.RichMessageLayout.RichBlock::class.java
            .getDeclaredField("checkboxItem").apply { isAccessible = true }
        // A rebuilt floor's old cell animates out while still a child of the list; only a bound
        // row is the one the reader sees.
        val bound = laidOutCells().filter { listView()?.getChildAdapterPosition(it) != RecyclerView.NO_POSITION }
        for (cell in bound) {
            for (block in cell.getMessageObject()?.richLayout?.blocks.orEmpty()) {
                val item = field.get(block) as? org.telegram.tgnet.TLObject ?: continue
                val text = when (item) {
                    is org.telegram.tgnet.tl.TL_iv.TL_pageListItemText -> item.text
                    is org.telegram.tgnet.tl.TL_iv.TL_pageListOrderedItemText -> item.text
                    else -> null
                }
                if (org.telegram.messenger.RichMessageLayout.getString(text).toString().trim() == label) {
                    return block to item
                }
            }
        }
        return null
    }

    private fun checkedOf(label: String): Boolean? = when (val item = checkbox(label)?.second) {
        is org.telegram.tgnet.tl.TL_iv.PageListItem -> item.checked
        is org.telegram.tgnet.tl.TL_iv.PageListOrderedItem -> item.checked
        else -> null
    }

    /** Activates the box the way TalkBack does: upstream's own permission check and toggle run. */
    private fun tap(label: String) {
        val (block, _) = checkbox(label) ?: throw AssertionError("no drawn checkbox reads \"$label\"")
        block.onAccessibilityElementClick(0, listView())
        harness.idle()
    }

    /**
     * Five counted boxes (Alpha with a source, Beta, one inline, the permanent Locked, Gamma) and
     * one quoted from another post, which the site does not count.
     */
    private fun checklistCooked(gammaChecked: Boolean): String =
        "<ul><li><span class=\"chcklst-box checked fa fa-square-check-o\" data-chk-src=\"2:4\"></span>Alpha</li>" +
            "<li><span class=\"chcklst-box fa fa-square-o\"></span>Beta</li></ul>" +
            "<p>Inline <span class=\"chcklst-box fa fa-square-o\"></span> box</p>" +
            "<aside class=\"quote\" data-username=\"someone\" data-post=\"3\" data-topic=\"77\">" +
            "<blockquote><ul><li><span class=\"chcklst-box fa fa-square-o\"></span>Quoted</li></ul></blockquote></aside>" +
            "<ul><li><span class=\"chcklst-box permanent checked fa fa-square-check\"></span>Locked</li>" +
            "<li><span class=\"chcklst-box ${if (gammaChecked) "checked fa fa-square-check-o" else "fa fa-square-o"}\"></span>Gamma</li></ul>"

    private fun awaitDialog(title: String): AlertDialog {
        repeat(120) {
            harness.idleClock(100)
            harness.idle()
            val dialog = harness.visibleFragment()?.visibleDialog as? AlertDialog
            if (dialog != null && dialog.isShowing && title in dialogButtonTexts(dialog)) {
                return dialog
            }
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        throw AssertionError("the \"$title\" dialog was never shown")
    }

    private fun dialogButtonTexts(dialog: AlertDialog): List<String> {
        val out = mutableListOf<String>()
        collectText(dialog.window?.decorView, out)
        return out
    }

    private fun collectText(view: View?, out: MutableList<String>) {
        when (view) {
            is android.widget.TextView -> out += view.text.toString()
            is ViewGroup -> for (index in 0 until view.childCount) collectText(view.getChildAt(index), out)
        }
    }

    /** A 1x1 PNG: enough for the loader to have a picture to draw. */
    private fun onePixelPng(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(200, 120, 60))
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private companion object {
        const val TOPIC_ID = 991_001L
        const val POST_ID = 1001L
        const val CHECKLIST_RAW = "- [x] Alpha\n- [ ] Beta\n\nInline [ ] box\n\n- [X] Locked\n- [ ] Gamma"
        const val ORDINARY_MENU_ITEMS = 7
    }
}
