package io.github.baba983.nativedo.topic

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.MessageObject
import org.telegram.tgnet.TLRPC
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.PollEditTextCell
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.UniversalRecyclerView

/**
 * A floor that carries a poll, end to end: the site's `polls` payload becomes the poll cell upstream
 * draws, inside the floor's run of bubbles, and a tap on an answer votes on the site and updates the
 * floor from the site's answer.
 *
 * <p>The failure this pins: upstream decides what a message is once, from its media
 * (`MessageObject.setType()` reads `rich_message` before it ever looks at a poll), so a body that
 * has both text and a poll cannot be one message - a client that built one bubble would show the
 * text and silently drop the poll. The other half is the vote: the counts and the reader's own
 * choice come from the post's `polls`/`polls_votes`, not from the cooked HTML, and the answer to a
 * vote is the only place the new counts are known.</p>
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
internal class PollTest {
    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.servePostFixture(TOPIC_ID, "post-polls.json")
        site.serveFixture("polls/vote", "poll-vote-response.json")
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun onlyAFailedVotersReadCanRetryAndItNeverCastsAVote() {
        val path = "polls/voters.json"
        site.serveResponse(path) { okhttp3.mockwebserver.MockResponse().setResponseCode(503) }
        openTopic()
        val cell = laidOutCells().single { it.messageObject.type == MessageObject.TYPE_POLL }
        cell.delegate.didPressInstantButton(cell, ChatMessageCell.INSTANT_BUTTON_TYPE_VIEW_VOTES_PUBLIC_LIST)
        harness.await("voters failure") { "加载失败，点击重试" in sheetText() }
        val retry = sheetViews().filterIsInstance<org.telegram.ui.Components.EmptyTextProgressView>().single()
        site.serveResponse(path) { okhttp3.mockwebserver.MockResponse()
            .setHeader("Content-Type", "application/json").setBody("""{"voters":{}}""") }
        retry.tapRetry()
        harness.await("no voters") { "还没有人投票" in sheetText() }
        assertFalse(retry.isClickable)
        assertEquals(2, site.queriesFor(path).size)
        assertEquals(1, site.queriesFor(path).distinct().size)
        assertFalse("polls/vote" in site.requestPaths)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun publicVotersPageByOptionAndKeepTheirRowsAfterARefusal() {
        val path = "polls/voters.json"
        val detail = org.json.JSONObject(harness.fixture("topic-detail.json"))
        val post = org.json.JSONObject(harness.fixture("post-polls.json"))
        val poll = post.getJSONArray("polls").getJSONObject(0).put("voters", 57)
        poll.getJSONArray("options").getJSONObject(0).put("votes", 52)
        detail.getJSONObject("post_stream").put("posts", org.json.JSONArray().put(post))
            .put("stream", org.json.JSONArray().put(2001))
        site.serveJson("t/$TOPIC_ID.json", detail.toString())
        fun page(ids: IntRange) = ids.joinToString(prefix = """{"voters":{"$OPTION_A":[""", postfix = "]}}") {
            """{"id":$it,"username":"voter$it"}"""
        }
        site.serveJson(path, page(1..50))
        openTopic()
        val cell = laidOutCells().single { it.messageObject!!.type == MessageObject.TYPE_POLL }
        cell.delegate.didPressInstantButton(cell, ChatMessageCell.INSTANT_BUTTON_TYPE_VIEW_VOTES_PUBLIC_LIST)
        harness.await("first fifty voters and a continuation") {
            sheetViews().filterIsInstance<RecyclerListView>().any { it.adapter?.itemCount == 52 }
        }
        val list = sheetViews().filterIsInstance<RecyclerListView>().single { it.adapter?.itemCount == 52 }
        list.scrollToPosition(51)
        fun more() = list.findViewHolderForAdapterPosition(51)?.itemView as? org.telegram.ui.Cells.TextCell
        harness.await("more voters") { more()?.textView?.text?.toString() == "查看更多投票人" }
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-more.png")
        site.serveResponse(path) { okhttp3.mockwebserver.MockResponse().setResponseCode(503) }
        list.onItemClickListener.onItemClick(more()!!, 51)
        harness.await("retry on the same row") { more()?.textView?.text?.toString() == "加载失败，点击重试" }
        site.serveResponse(path) { okhttp3.mockwebserver.MockResponse()
            .setHeader("Content-Type", "application/json").setBody(page(50..52)) }
        list.onItemClickListener.onItemClick(more()!!, 51)
        harness.await("one heading, 52 unique voters and no continuation") {
            list.adapter?.itemCount == 53 && list.findViewHolderForAdapterPosition(51)?.itemView is org.telegram.ui.Cells.UserCell
        }
        assertEquals(3, site.queriesFor(path).size)
        assertTrue(site.queriesFor(path).drop(1).all { "option_id=$OPTION_A" in it && "page=2" in it })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun theTextAroundThePollIsItsOwnBubblesAndThePollIsUpstreamsPollCell() {
        openTopic()

        val cells = laidOutCells()
        assertEquals("the body around the poll and the poll itself", 3, cells.size)
        assertTrue("the first bubble is the body's own text", isRichText(cells[0].messageObject!!))
        assertTrue("the last bubble is the body's own text", isRichText(cells[2].messageObject!!))
        assertEquals(
            "the middle bubble is the poll",
            MessageObject.TYPE_POLL,
            cells[1].messageObject!!.type,
        )

        val media = MessageObject.getMedia(cells[1].messageObject!!.messageOwner) as TLRPC.TL_messageMediaPoll
        assertEquals(
            "the site's own poll title is the bubble's question",
            "1. Frontend work",
            media.poll.question.text,
        )
        assertEquals("the site's options", 2, media.poll.answers.size)
        assertEquals(
            "Tool A",
            media.poll.answers[0]
                .text.text,
        )
        assertEquals(
            "Tool B",
            media.poll.answers[1]
                .text.text,
        )
        assertEquals("the digest the site votes by travels as the option", OPTION_A, digestOf(media.poll.answers[0]))
        assertEquals("the counts come from polls[].options[].votes", 12, media.results.results[0].voters)
        assertEquals(5, media.results.results[1].voters)
        assertEquals("and the poll's own total", 17, media.results.total_voters)
        assertEquals("a public poll, as the site declared it", true, media.poll.public_voters)
        assertFalse("nothing has been voted yet", cells[1].messageObject!!.isVoted())
        assertFalse(
            "a poll bubble offers no forward arrow",
            cells.any { it.messageObject!!.needDrawShareButton() },
        )

        // The run of one author's bubbles, the way upstream's own chat groups them: a bubble joined
        // to the one above it is pinned (upstream's own flag) on top, one joined to the one below is
        // pinned at the bottom, and only the run's first and last keep their rounded ends.
        assertFalse("the first bubble starts the run", cells[0].isPinnedTop)
        assertTrue("and is joined to the one below", cells[0].isPinnedBottom)
        assertTrue("the poll is joined to the bubble above", cells[1].isPinnedTop)
        assertTrue("and to the one below", cells[1].isPinnedBottom)
        assertTrue("the last bubble is joined to the one above", cells[2].isPinnedTop)
        assertFalse("and ends the run", cells[2].isPinnedBottom)

        harness.drawApp()
        harness.renderApp("poll-group")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The site has no cap on a poll's options, and Telegram's cell sizes its answer checkboxes from
     * its own cap (12). A poll with more options than that must still draw every option and keep
     * every answer tappable; the crash this pins is the cell indexing its shorter array.
     */
    @Test
    fun aPollWithMoreAnswersThanTelegramsCapStillDrawsEveryAnswer() {
        site.servePostFixture(TOPIC_ID, "post-polls-many.json")
        openTopic()

        val pollCell = laidOutCells().firstOrNull { it.messageObject?.type == MessageObject.TYPE_POLL }
            ?: throw AssertionError("the poll drew no cell")
        val media = MessageObject.getMedia(pollCell.messageObject!!.messageOwner) as TLRPC.TL_messageMediaPoll
        assertEquals("every option the site sent is drawn", MANY_ANSWERS, media.poll.answers.size)
        assertEquals("and each one has its own answer button", MANY_ANSWERS, pollCell.pollButtons.size)
        harness.drawApp()
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun tappingAnAnswerVotesOnTheSiteAndTheAnswerUpdatesTheFloor() {
        openTopic()
        harness.drawApp()
        harness.renderApp("poll-before-vote")

        val pollCell = laidOutCells().first { it.messageObject!!.type == MessageObject.TYPE_POLL }
        tapFirstAnswer(pollCell)

        val reached =
            runCatching {
                harness.await("the vote to reach the site") {
                    site.recordedRequests.any { it.startsWith("PUT /polls/vote") }
                }
            }
        println("poll: requests = " + site.recordedRequests)
        reached.exceptionOrNull()?.let { throw it }

        val body = site.requestBodyFor("polls/vote").orEmpty()
        assertTrue("the vote names the post", body.contains("post_id=2001"))
        assertTrue("and the poll", body.contains("poll_name=frontend"))
        assertTrue("and the option's digest, not its label", body.contains("options%5B%5D=$OPTION_A"))
        assertEquals("the write carries the session's CSRF token", "csrf-token-demo", site.csrfHeaderFor("polls/vote"))

        // The site's answer is the poll's new state, and the floor is rebuilt from it: a new row
        // carries the new counts and the reader's own choice, without the topic being read again.
        val voted =
            runCatching {
                harness.await("the answer to reach the floor") {
                    val cell = laidOutCells().firstOrNull { it.messageObject!!.type == MessageObject.TYPE_POLL }
                    cell?.messageObject?.isVoted() == true
                }
            }
        voted.exceptionOrNull()?.let { throw it }

        val votedCell = laidOutCells().first { it.messageObject!!.type == MessageObject.TYPE_POLL }
        val media = MessageObject.getMedia(votedCell.messageObject!!.messageOwner) as TLRPC.TL_messageMediaPoll
        assertEquals("the chosen answer's new count", 13, media.results.results[0].voters)
        assertEquals("the poll's new total", 18, media.results.total_voters)
        assertEquals(
            "the reader's own choice is what the site answered with",
            OPTION_A,
            digestOf(media.poll.answers[0]),
        )
        assertTrue("and it is marked as chosen", media.results.results[0].chosen)
        assertTrue("the row was rebuilt, not just refreshed", votedCell !== pollCell)

        harness.drawApp()
        harness.renderApp("poll-after-vote")
        assertFalse("a complete vote needs no readback", "posts/2001.json" in site.requestPaths)
        harness.assertNoTelegramSideEffects()
    }

    /** A missing poll must not leave the cell spinning, guess the selection or replay the write. */
    @Test
    fun anEmptyVoteReadsThePostOnceAndBlocksAnotherVoteUntilItReturns() {
        val response = org.json.JSONObject(harness.fixture("poll-vote-response.json"))
        val post = org.json.JSONObject(harness.fixture("post-polls.json"))
            .put("polls", org.json.JSONArray().put(response.getJSONObject("poll")))
            .put("polls_votes", org.json.JSONObject().put("frontend", response.getJSONArray("vote")))
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveJson("polls/vote", "{}")
        site.serveJsonFor("posts/2001.json") {
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            post.toString()
        }
        openTopic()
        harness.drawApp()
        val cell = laidOutCells().single { it.messageObject!!.type == MessageObject.TYPE_POLL }
        val poll = MessageObject.getMedia(cell.messageObject!!.messageOwner) as TLRPC.TL_messageMediaPoll
        try {
            tapFirstAnswer(cell)
            harness.await("the missing poll to trigger a post read") { "posts/2001.json" in site.requestPaths }
            assertFalse(cell.messageObject!!.isVoted())
            cell.delegate.didPressVoteButtons(cell, arrayListOf(poll.poll.answers.first()), 0, 0, 0)
        } finally {
            release.countDown()
        }
        harness.await("the readback to show the site's selection") { laidOutCells().any { it.messageObject!!.isVoted() } }
        val voted = laidOutCells().single { it.messageObject!!.isVoted() }
        val updated = MessageObject.getMedia(voted.messageObject!!.messageOwner) as TLRPC.TL_messageMediaPoll
        assertEquals("1. Frontend work", updated.poll.question.text)
        harness.renderApp("poll-vote-readback")
        assertEquals(1, site.requestPaths.count { it == "posts/2001.json" })
        assertEquals(1, site.requestPaths.count { it == "polls/vote" })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun failedVoteReadbackOffersOnlyAReloadAndKeepsTheLastKnownPoll() {
        site.serveJson("polls/vote", "{}")
        site.serveResponse("posts/2001.json") { okhttp3.mockwebserver.MockResponse().setResponseCode(503) }
        openTopic()
        harness.drawApp()
        val cell = laidOutCells().single { it.messageObject!!.type == MessageObject.TYPE_POLL }
        val before = cell.messageObject
        tapFirstAnswer(cell)
        harness.await("a reload and a rebound poll rather than a write retry") {
            "重新加载" in sheetText() && laidOutCells().any {
                it.messageObject !== before && it.messageObject!!.type == MessageObject.TYPE_POLL && !it.messageObject!!.isVoted()
            }
        }
        assertTrue("未能刷新投票" in sheetText())
        assertEquals(1, site.requestPaths.count { it == "polls/vote" })
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-vote-readback-failed.png")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun keyboardEditingStaysWithinTheSitesOptionLimits() {
        openTopic()
        val composer = under(harness.activity.window.decorView).filterIsInstance<ChatActivityEnterView>().first()
        composer.getAttachButton().performClick()
        harness.idleClock(500)
        val sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog() as DiscourseAttachSheet
        sheet.selectAction(DiscourseAttachSheet.Action.POLL)
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-min.png")
        val pane = sheetViews().filterIsInstance<DiscoursePollLayout>().single()
        fun cells() = under(pane).filterIsInstance<PollEditTextCell>()
        cells().last().textView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL))
        harness.idleClock(500)
        assertEquals(3, cells().size)
        val add = under(pane).first { it.contentDescription == "添加选项" }
        repeat(18) { add.performClick() }
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-max.png")
        assertEquals(21, cells().size)
        cells().last().textView.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT)
        harness.idleClock(500)
        assertEquals(21, cells().size)
        assertTrue(composer.fieldText.isNullOrEmpty())
    }

    /** Moving a draft must not swap strings between editors, lose the cursor, or post the draft. */
    @Test
    fun movingPollEditorsKeepsFocusAndCreatesOnlyTheReorderedDraft() {
        openTopic()
        val composer = under(harness.activity.window.decorView).filterIsInstance<ChatActivityEnterView>().first()
        composer.getAttachButton().performClick()
        harness.idleClock(500)
        val sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog() as DiscourseAttachSheet
        sheet.selectAction(DiscourseAttachSheet.Action.POLL)
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-create-empty.png")
        val pane = sheetViews().filterIsInstance<DiscoursePollLayout>().single()
        under(pane).first { it.contentDescription == "添加选项" }.performClick()
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-create-added.png")
        val cells = under(pane).filterIsInstance<PollEditTextCell>()
        assertEquals(4, cells.size)
        cells.zip(listOf("去哪儿？", "上海", "北京", "苏州")).forEach { (cell, text) -> cell.textView.setText(text) }
        val editor = cells[1].textView
        assertTrue(editor.requestFocus())
        editor.setSelection(1)
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-create-before-move.png")
        dragDown(cells[1].moveImageView)
        assertEquals("移动选项 2", cells[1].moveImageView.contentDescription)
        moveByAction(cells[1].moveImageView, "下移")
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-create-reordered.png")
        assertTrue(editor.isFocused)
        assertEquals(1, editor.selectionStart)
        cells[2].textView.requestFocus()
        cells[2].textView.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT)
        assertTrue(cells[3].textView.isFocused)
        editor.requestFocus()
        editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT)
        harness.idleClock(500)
        val added = under(pane).filterIsInstance<PollEditTextCell>().single { it !in cells }
        assertTrue(added.textView.isFocused)
        added.textView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL))
        harness.idleClock(500)
        assertEquals(4, under(pane).filterIsInstance<PollEditTextCell>().size)
        assertTrue(composer.fieldText.isNullOrEmpty())
        sheet.simpleActionBar.doneButton.performClick()
        harness.idleClock(500)
        assertEquals("[poll type=regular results=always chartType=bar]\n# 去哪儿？\n* 北京\n* 苏州\n* 上海\n[/poll]\n",
            composer.fieldText.toString())
        assertTrue(site.recordedRequests.none { it.startsWith("POST /posts") || "/polls/vote" in it })
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A ranked poll takes an order, not a tap. The failures: a tap sent as an ordinary vote, which
     * the site refuses; an option left out of the request, which it refuses too; and a vote it took
     * shown as failed, because its answer writes each option's rank as a list.
     */
    @Test
    fun aRankedPollSendsTheReadersOrderAndTakesItBack() {
        site.servePostFixture(TOPIC_ID, "post-poll-ranked.json")
        val voted = harness.fixture("poll-vote-ranked-response.json")
        site.serveFor("polls/vote") { method ->
            val poll = if (method == "DELETE") {
                org.json.JSONObject().put("poll", org.json.JSONObject(harness.fixture("post-poll-ranked.json"))
                    .getJSONArray("polls").getJSONObject(0)).toString()
            } else voted
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json").setBody(poll)
        }
        openTopic(bubbles = 2)
        fun pollCell() = laidOutCells().first { it.messageObject!!.type == MessageObject.TYPE_POLL }
        fun question() = (MessageObject.getMedia(pollCell().messageObject!!.messageOwner) as TLRPC.TL_messageMediaPoll)
            .poll.question.text
        assertTrue(question(), "排序投票" in question() && "乙方案" in question())
        harness.drawApp()
        harness.renderApp("poll-ranked")

        tapFirstAnswer(pollCell())
        harness.await("the order sheet") { "先选最想要的" in sheetText() }
        assertTrue("a tap votes for nothing by itself", site.recordedRequests.none { "/polls/vote" in it })
        fun assertOrder(vararg labels: String) {
            val rows = sheetViews().filter { it.isClickable && it.contentDescription?.contains("方案，") == true }
            assertEquals(labels.toList(), rows.map { it.contentDescription.toString() })
            rows.forEach { row ->
                val node = row.createAccessibilityNodeInfo()
                assertTrue(node.isCheckable)
                assertEquals("，未选" !in row.contentDescription.toString(), node.isChecked)
            }
        }
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-ranked-empty.png")
        assertOrder("甲方案，未选", "乙方案，未选", "丙方案，未选")
        press("乙方案")
        press("丙方案")
        press("甲方案")
        press("丙方案") // changed their mind: what follows moves up
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-ranked-order.png")
        assertOrder("乙方案，第 1", "甲方案，第 2", "丙方案，未选")
        val abstention = sheetViews().single { it.contentDescription == "丙方案，未选" }
        assertFalse(abstention.isLongClickable)
        assertFalse(abstention.createAccessibilityNodeInfo().actionList.any { it.label == "上移" })
        val first = sheetViews().single { it.contentDescription == "乙方案，第 1" }
        moveByAction(first, "下移")
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-ranked-accessible.png")
        assertOrder("甲方案，第 1", "乙方案，第 2", "丙方案，未选")
        dragDown(sheetViews().single { it.contentDescription == "甲方案，第 1" })
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-ranked-dragged.png")
        assertOrder("乙方案，第 1", "甲方案，第 2", "丙方案，未选")
        assertTrue(site.recordedRequests.none { "/polls/vote" in it })
        press("投票")
        harness.await("the order to reach the site") { site.recordedRequests.any { it.startsWith("PUT /polls/vote") } }
        val sent = java.net.URLDecoder.decode(site.requestBodyFor("polls/vote")!!, "UTF-8").split('&')
        assertEquals(
            setOf("post_id=2003", "poll_name=order", "options[0][digest]=aaaa539a9df8700d0d05c69356a07b76",
                "options[0][rank]=2", "options[1][digest]=bbbb522c5ed85034f29f63059eacce87", "options[1][rank]=1",
                "options[2][digest]=cccc522c5ed85034f29f63059eacce87", "options[2][rank]=0"),
            sent.toSet(),
        )
        harness.await("the floor to show the order") {
            laidOutCells().any { it.messageObject!!.isVoted() }
        }
        harness.idleClock(500)
        harness.renderApp("poll-ranked-voted")
        val answers = (MessageObject.getMedia(pollCell().messageObject!!.messageOwner) as TLRPC.TL_messageMediaPoll)
            .poll.answers.map { it.text.text }
        assertEquals(listOf("② 甲方案", "① 乙方案", "丙方案"), answers)

        tapFirstAnswer(pollCell())
        harness.await("the order sheet with the vote in it") { "撤回投票" in sheetText() }
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/poll-ranked-reopen.png")
        assertOrder("乙方案，第 1", "甲方案，第 2", "丙方案，未选")
        press("撤回投票")
        harness.await("the vote to be taken back") {
            site.recordedRequests.any { it.startsWith("DELETE /polls/vote") } &&
                laidOutCells().any { it.messageObject!!.type == MessageObject.TYPE_POLL && !it.messageObject!!.isVoted() }
        }
        assertEquals(1, site.recordedRequests.count { it.startsWith("PUT /polls/vote") })
        assertEquals(1, site.recordedRequests.count { it.startsWith("DELETE /polls/vote") })
        harness.renderApp("poll-ranked-retracted")
        harness.assertNoTelegramSideEffects()
    }

    /** A poll its author closed names who closed it, as a person: that must not cost the whole topic. */
    @Test
    fun aPollSomeoneClosedStillOpensWithItsTopic() {
        val post = org.json.JSONObject(harness.fixture("post-polls.json"))
        post.getJSONArray("polls").getJSONObject(0).put("status", "closed")
            .put("closed_at", "2026-04-06T09:07:00.000Z")
            .put("closed_by", org.json.JSONObject("""{"id":2,"username":"baba","name":"Baba","avatar_template":"/a/{size}.png"}"""))
        site.serveTopic(TOPIC_ID) { shown ->
            for (key in listOf("cooked", "polls", "polls_votes")) shown.put(key, post.get(key))
        }
        openTopic()
        val media = laidOutCells().first { it.messageObject!!.type == MessageObject.TYPE_POLL }
            .messageObject!!.messageOwner.let { MessageObject.getMedia(it) as TLRPC.TL_messageMediaPoll }
        assertTrue(media.poll.closed)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The site's own title travels in two places: `polls[].title` (which the bubble draws above the
     * options) and a `div.poll-title` in the body's markup. Discourse's own cook puts that markup
     * inside the poll, and a payload that carries it next to the poll instead must not end up
     * saying the title twice - while a poll the site left untitled must keep whatever the body has.
     */
    @Test
    fun aTitledPollIsDrawnWithItsTitleAndTheBodyDoesNotSayItAgain() {
        val body = """<p>Before.</p>
            <div class="poll-title">Which tool?</div>
            <div class="poll" data-poll-name="tools"><div class="poll-container"><ul>
            <li data-poll-option-id="d">A</li></ul></div></div>
            <p>After.</p>"""

        val titled = DiscoursePostBody.segments(body, mapOf("tools" to "Which tool?"))
        assertEquals("text, poll, text", 3, titled.size)
        assertFalse("the body does not say the title again", titled[0].html.contains("Which tool?"))
        assertTrue("and keeps the rest of its text", titled[0].html.contains("Before."))
        assertTrue("and the text after the poll", titled[2].html.contains("After."))

        val untitled = DiscoursePostBody.segments(body)
        assertTrue(
            "a poll with no site title keeps whatever the body carries",
            untitled[0].html.contains("Which tool?"),
        )
    }

    /** One tap on the first answer of a poll cell, the way a finger reaches the cell's own button. */
    private fun tapFirstAnswer(cell: ChatMessageCell) {
        harness.idle()
        val button = cell.pollButtons.firstOrNull() ?: throw AssertionError("the poll drew no answers")
        val x = (button.x + AndroidUtilities.dp(10f)).toFloat()
        val y = (button.y + cell.namesOffset - AndroidUtilities.dp(13f) + AndroidUtilities.dp(6f)).toFloat()
        val downTime = SystemClock.uptimeMillis()
        cell.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0))
        harness.idle()
        cell.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, x, y, 0))
        harness.idle()
    }

    private fun moveByAction(control: View, label: String) {
        val action = control.createAccessibilityNodeInfo().actionList.single { it.label == label }
        assertTrue(control.performAccessibilityAction(action.id, null))
    }

    private fun dragDown(control: View) {
        val list = generateSequence(control.parent) { it.parent }.filterIsInstance<UniversalRecyclerView>().first()
        val row = list.findContainingViewHolder(control)!!.itemView
        val bounds = android.graphics.Rect()
        control.getDrawingRect(bounds)
        list.offsetDescendantRectToMyCoords(control, bounds)
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, offset: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY() + offset, 0)
            list.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        assertTrue(control.performLongClick())
        assertTrue(list.isReordering)
        send(MotionEvent.ACTION_MOVE, row.height * 0.1f)
        send(MotionEvent.ACTION_MOVE, row.height * 1.15f)
        send(MotionEvent.ACTION_UP, row.height * 1.15f)
        harness.idleClock(500)
        assertFalse(list.isReordering)
    }

    private fun under(view: View?): List<View> = when (view) {
        null -> emptyList()
        is ViewGroup -> listOf(view) + (0 until view.childCount).flatMap { under(view.getChildAt(it)) }
        else -> listOf(view)
    }

    private fun sheetViews() =
        under(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView)

    private fun textOf(view: android.view.View): String = (view as? android.widget.TextView)?.text?.toString()
        .orEmpty()

    private fun sheetText() = sheetViews().joinToString("\n", transform = ::textOf)

    /** Presses the innermost clickable the text sits in, as a finger on the words would. */
    private fun press(label: String) {
        var view: android.view.View? = sheetViews().first { textOf(it).substringAfter(' ') == label }
        while (view != null && !view.hasOnClickListeners()) view = view.parent as? android.view.View
        view!!.performClick()
        harness.idle()
    }

    private fun openTopic(bubbles: Int = 3) {
        harness.bootApp()
        harness.await("the topic list to load") { rowCount() == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Poll"))
        // The list's rows include the day's own date row; what the screen draws for the floor is
        // the run of bubbles, so the wait is on those.
        harness.await("the topic to load") { laidOutCells().size == bubbles }
    }

    private fun digestOf(answer: TLRPC.PollAnswer): String = String(answer.option, java.nio.charset.StandardCharsets.UTF_8)

    /** A rich body drew as its own bubble, not as a poll: the article upstream imports for it. */
    private fun isRichText(message: MessageObject): Boolean =
        message.type == MessageObject.TYPE_ARTICLE && message.messageOwner.rich_message != null

    private fun rowCount(): Int = contentRowCount(harness)

    private fun laidOutCells(): List<ChatMessageCell> {
        val list = listView() ?: return emptyList()
        return (0 until list.childCount)
            .map { list.getChildAt(it) }
            .filterIsInstance<ChatMessageCell>()
    }

    private fun listView(): RecyclerListView? = contentListOf(harness.activity)

    private companion object {
        const val TOPIC_ID = 2001L
        const val OPTION_A = "e539a9df8700d0d05c69356a07b768cf"

        /** The options of the many-answer poll fixture: more than Telegram's 12-answer cap. */
        const val MANY_ANSWERS = 13
    }
}
