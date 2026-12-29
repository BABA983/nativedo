package io.github.baba983.nativedo.chat

import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.textsOf
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.clickMenuItem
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
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.NotificationCenter
import org.telegram.ui.ActionBar.SimpleTextView
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.ChatActionCell
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.ChatAvatarContainer
import org.telegram.ui.Components.ChatReplyContainer
import org.telegram.ui.Components.TypingDotsDrawable
import io.github.baba983.nativedo.topic.DiscourseEmojiPicker
import io.github.baba983.nativedo.topic.DiscourseMentionsPanel
import android.view.MotionEvent
import android.view.View

/**
 * One public chat channel's conversation: the messages, the composer, joining and sending.
 *
 * <p>The failure modes pinned here: a channel the reader has not joined must offer to join rather
 * than send; a send's acknowledgement is an id, not the cooked message, so the screen reads it back
 * (and must not invent or replay the message when the readback fails); a refused write must keep the
 * reader's text rather than drop it; and a channel the site will not answer is its own state.</p>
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
internal class ChatChannelTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun theChannelHeaderShowsOtherReadersTypingAndRestoresItsStatusOnPause() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveJson("presence/get", """{"/chat-reply/71":{"users":[{"id":8,"username":"alice","name":"Alice","avatar_template":""}],"count":1,"last_message_id":0}}""")
        val fragment = openChannel(71L, "站点反馈")
        val capsule = capsule(fragment)
        harness.await("typing in the channel header") {
            subtitleView(capsule).text?.toString() == "正在输入：alice"
        }
        val dots = subtitleView(capsule).leftDrawable
        assertTrue(
            "Telegram's typing dots precede the header line: $dots",
            dots is TypingDotsDrawable,
        )
        assertTrue(
            "and they run while someone is typing",
            (dots as TypingDotsDrawable).isStarted,
        )
        harness.renderApp("chat-typing-header")
        fragment.onPause()
        harness.idleClock(100)
        assertFalse(subtitleView(capsule).text?.toString().orEmpty().contains("正在输入"))
        assertNull("the dots go with the line", subtitleView(capsule).leftDrawable)
        assertFalse("and stop animating", dots.isStarted)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The header is the chat's floating capsule, not a strip across the screen: the channel's name
     * and status sit in the glass capsule over the list, its actions are the overflow's rows, and
     * the list keeps its first message clear of the bar. The failure this pins: the bar left in the
     * fragment container (a full-width strip) or a floating bar whose height the list ignores (the
     * first message drawn underneath it).
     */
    @Test
    fun theHeaderIsTheFloatingCapsuleAboveTheList() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        val capsule = capsule(fragment)
        harness.await("the channel's status line") {
            subtitleView(capsule).text?.toString() == "42 人"
        }
        harness.layoutApp()
        harness.idleClock(200)

        assertFalse("the header floats over the list", fragment.actionBar.shouldAddToContainer())
        assertEquals(
            "the capsule names the channel",
            "站点反馈",
            capsule.titleTextView.text?.toString(),
        )
        assertTrue(
            "the list starts below the floating bar: padding="
                + fragment.listViewForTest().paddingTop
                + " bar=" + fragment.actionBar.measuredHeight,
            fragment.listViewForTest().paddingTop >= fragment.actionBar.measuredHeight,
        )
        harness.renderApp("chat-header-capsule")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The header's actions are the overflow's rows, not icons beside the title: the only menu icon
     * is the overflow, and its 刷新 row re-reads the newest window.
     */
    @Test
    fun theHeadersOverflowCarriesTheReload() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        harness.layoutApp()

        fragment.actionBar.createMenu().getItem(1).performClick()
        harness.idle()
        val rows = latestItemOptionsMenu(harness.activity)
        assertEquals("the overflow's one action", listOf("刷新"), menuItemLabels(rows))
        harness.renderComposite(".amp/in/artifacts/nativedo/chat-header-overflow.png")

        val reads = site.requestPaths.count { it == "chat/api/channels/71/messages.json" }
        clickMenuItem(rows, "刷新")
        harness.await("the reload") {
            site.requestPaths.count { it == "chat/api/channels/71/messages.json" } > reads
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun theConversationShowsTheSitesMessagesAndAComposer() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        assertTrue("a joined, open channel offers the composer", fragment.isComposerShown())

        harness.layoutApp()
        harness.idleClock(400)
        val composer = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        assertTrue("a loaded writable channel exposes the empty field's microphone", composer.sendButton.isShown)
        composer.setFieldText("device-visible send")
        harness.idleClock(400)
        harness.layoutApp()
        assertTrue("typing exposes the actual send button, not only an editable field", composer.sendButtonInternal.isShown)
        composer.setFieldText("")
        harness.idleClock(400)
        harness.layoutApp()
        assertTrue("clearing text restores the microphone", composer.sendButton.isShown)
        harness.renderApp("chat-conversation-light")

        val original = Theme.getCurrentTheme()
        val toDark = !Theme.isCurrentThemeDark()
        NotificationCenter.getGlobalInstance().postNotificationName(
            NotificationCenter.needSetDayNightTheme,
            Theme.getTheme(if (toDark) "Dark Blue" else "Blue"),
            false, null, -1, toDark, null, null, null, true,
        )
        try {
            harness.await("the theme to switch") {
                harness.idleClock(60)
                Theme.isCurrentThemeDark() == toDark
            }
            harness.idleClock(400)
            harness.layoutApp()
            harness.renderApp("chat-conversation-night")
        } finally {
            Theme.applyTheme(original, false, false)
            org.telegram.ui.DialogsActivity.switchingTheme = false
        }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A channel the reader is not in offers to join, not to send: the composer stays away until the
     * site answers the join - the site, not the client, decides who may join.
     */
    @Test
    fun joiningAChannelBringsTheComposer() {
        val joined = AtomicBoolean(false)
        site.serveJsonFor("chat/api/channels/72.json") { _ ->
            if (joined.get()) joinedLoungeFixture() else harness.fixture("chat-channel-unjoined.json")
        }
        site.serveJson("chat/api/channels/72/messages.json", harness.fixture("chat-messages.json"))
        site.serveJson(
            "chat/api/channels/72/memberships/me.json",
            harness.fixture("chat-membership.json"),
        )
        site.serveJson("chat/api/channels/72/read.json", harness.fixture("chat-read.json"))

        val fragment = openChannel(72L, "闲聊")
        harness.await("the channel") { fragment.channelForTest() != null }
        assertFalse("a channel the reader has not joined offers no composer", fragment.isComposerShown())
        harness.await("the read-only messages") { fragment.messageCount() == 3 }
        harness.drawApp()
        messageAction(fragment, 9002, "选择")
        assertTrue(fragment.actionBar.isActionModeShowed)
        assertFalse(fragment.onBackPressed(true))
        assertFalse("leaving selection cannot grant posting", fragment.isComposerShown())

        // The site answers the join with a membership; the re-read then carries it, and the
        // composer follows the site's answer rather than the tap.
        joined.set(true)
        fragment.joinForTest()
        harness.await("the composer after joining") { fragment.isComposerShown() }
        assertTrue(
            "joining is the site's own membership route",
            site.requestPaths.contains("chat/api/channels/72/memberships/me.json"),
        )
        harness.layoutApp()
        harness.idleClock(400)
        harness.renderApp("chat-join")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A send's acknowledgement carries an id, not the cooked message: without a live channel to
     * deliver the cooked copy, the screen reads the accepted id back through the messages route.
     */
    @Test
    fun sendingAMessageReadsTheAcceptedIdBack() {
        serveJoinedChannel()
        site.serveJsonFor("chat/api/channels/71/messages.json") { path ->
            // Discourse's past cursor excludes its anchor. Only an around-target read includes
            // the accepted message; returning it for direction=past would mask a wire bug.
            if (path.contains("target_message_id=9004") && !path.contains("direction=")) {
                harness.fixture("chat-messages-sent.json")
            } else {
                harness.fixture("chat-messages.json")
            }
        }
        site.serveJson("chat/71.json", harness.fixture("chat-message-sent.json"))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the first window") { fragment.messageCount() == 3 }

        fragment.setComposerTextForTest("这条是我刚发的")
        fragment.sendForTest("这条是我刚发的")
        harness.await("the accepted message read back") {
            fragment.messageCount() == 4 && fragment.chatMessageForTest(3)?.id == 9004L &&
                site.queriesFor("chat/api/channels/71/messages.json").any { it.contains("target_message_id=9004") }
        }
        assertEquals(
            "the write went to the chat controller route, once",
            1,
            site.requestPaths.count { it == "chat/71.json" },
        )
        assertTrue(
            "the readback asked for the accepted id",
            site.queriesFor("chat/api/channels/71/messages.json").any { it.contains("target_message_id=9004") },
        )
        assertEquals("an accepted message is not left ready to send again", "", fragment.composerTextForTest())
        harness.layoutApp()
        harness.idleClock(400)
        harness.renderApp("chat-send")
        harness.assertNoTelegramSideEffects()
    }

    private fun openDraft(): ChatChannelFragment {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 && fragment.isComposerShown() }
        harness.drawApp()
        fragment.setComposerTextForTest("原草稿")
        return fragment
    }

    private fun messageAction(fragment: ChatChannelFragment, id: Long, label: String) {
        val cell = checkNotNull(cellOf(fragment, id))
        cell.delegate.didLongPress(cell, 20f, 20f)
        clickMenuItem(latestItemOptionsMenu(harness.activity), label)
        harness.idleClock(400)
        harness.drawApp()
    }

    private fun openEditOverDraft(): ChatChannelFragment {
        val fragment = openDraft()
        messageAction(fragment, 9001L, "编辑")
        assertEquals("欢迎来到站点反馈", fragment.composerTextForTest())
        fragment.setComposerTextForTest("修改中的消息")
        return fragment
    }

    private fun editDone(composer: ChatActivityEnterView) = descendants(composer.textFieldContainer)
        .filterIsInstance<ChatActivityEnterView.SendButton>()
        .single { it.isShown && it.isOpen && it.contentDescription == "提交修改" }

    @Test
    fun onlyChangingBetweenReplyAndEditSwapsTheVisibleLayout() {
        val fragment = openDraft()
        val panel = descendants(fragment.fragmentView).filterIsInstance<ChatReplyContainer>().single()
        val reply = panel.current()
        messageAction(fragment, 9001L, "回复")
        assertSame(reply, panel.current())
        messageAction(fragment, 9002L, "回复")
        assertSame(reply, panel.current())
        assertEquals("回复 alice", reply.name.text.toString())
        messageAction(fragment, 9001L, "编辑")
        val edit = panel.current()
        assertTrue(edit !== reply && edit.isShown)
        assertEquals("编辑消息", edit.name.text.toString())
        messageAction(fragment, 9003L, "编辑")
        assertSame(edit, panel.current())
        assertEquals("好的，我看看", fragment.composerTextForTest())
        descendants(fragment.fragmentView).single { it.contentDescription == "取消编辑" }.performClick()
        harness.idleClock(400)
        assertSame(reply, panel.current())
        assertTrue(reply.isShown)
        assertEquals("回复 alice", reply.name.text.toString())
        assertEquals("原草稿", fragment.composerTextForTest())
        showKeyboard(fragment, 245)
        val list = fragment.listViewForTest()
        val editor = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        val preview = descendants(fragment.fragmentView).single { it.contentDescription == "Markdown 预览" }
        val padding = list.paddingBottom
        assertTrue(yOnScreen(list) + list.height - padding <= yOnScreen(preview))
        assertTrue(yOnScreen(preview) + preview.height <= yOnScreen(reply))
        editor.emojiButton.performClick()
        showKeyboard(fragment, 0)
        assertFalse(editor.isKeyboardVisible)
        assertEquals("same-height panel keeps the list anchored", padding, list.paddingBottom)
        assertEquals("回复 alice", reply.name.text.toString())
        harness.renderApp("chat-reply-emoji")
        assertFalse(fragment.onBackPressed(true))
        harness.idleClock(500)
        assertTrue(reply.isShown)
        assertEquals("原草稿", fragment.composerTextForTest())
        assertEquals(padding - AndroidUtilities.dp(245f) + AndroidUtilities.dp(23f), list.paddingBottom)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun pendingEditStaysVisibleAndLockedAndRefusalKeepsTheEdit() {
        val path = "chat/api/channels/71/messages/9001.json"
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponse(path) {
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse().setResponseCode(422).setBody("""{"errors":["refused"]}""")
        }
        val fragment = openEditOverDraft()
        val composer = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        val close = descendants(fragment.fragmentView).single { it.contentDescription == "取消编辑" }
        val done = editDone(composer)
        composer.setFieldText("   ")
        assertFalse(done.isEnabled)
        composer.setFieldText("修改中的消息")
        assertTrue(done.isEnabled)
        try {
            done.performClick()
            harness.await("the pending edit") { "PUT /$path" in site.recordedRequests }
            done.performClick()
            composer.sendMessage()
            close.performClick()
            assertFalse(fragment.onBackPressed(true))
            harness.drawApp()
            harness.idleClock(400)
            harness.renderApp("chat-edit-submitting")
            assertFalse(composer.sendButtonContainer.isShown)
            assertTrue(done.isShown && done.width > 0 && !done.isEnabled)
            assertEquals("正在提交修改", done.contentDescription)
            assertTrue(close.isShown && !close.isEnabled)
            assertFalse(composer.editField!!.isEnabled || composer.emojiButton.isEnabled || composer.attachButton.isEnabled)
            assertEquals("修改中的消息", fragment.composerTextForTest())
        } finally {
            release.countDown()
        }
        harness.await("the refused edit to be editable again") { done.isEnabled }
        assertSame(done, editDone(composer))
        assertTrue(close.isEnabled && composer.editField!!.isEnabled && composer.emojiButton.isEnabled && composer.attachButton.isEnabled)
        assertEquals("修改中的消息", fragment.composerTextForTest())
        assertEquals(1, site.recordedRequests.count { it == "PUT /$path" })
        assertFalse(site.requestPaths.contains("chat/71.json"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun rebuildingTheChannelKeepsTheEditSeparateFromTheDraftAndDetachesTheOldField() {
        val fragment = openEditOverDraft()
        val old = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        old.editField!!.setSelection(1, 3)
        val layout = fragment.parentLayout
        repeat(2) {
            fragment.clearViews()
            layout.showLastFragment()
            harness.await("the recreated field") { fragment.isComposerShown() }
            harness.layoutApp()
        }
        val fresh = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        assertTrue(fresh !== old)
        val observers = NotificationCenter.getGlobalInstance().getObservers(NotificationCenter.emojiLoaded)
        assertFalse("the destroyed composer stopped observing", observers.contains(old))
        assertTrue("the replacement composer is observing", observers.contains(fresh))
        assertEquals("修改中的消息", fragment.composerTextForTest())
        assertEquals(1, fresh.editField!!.selectionStart)
        assertEquals(3, fresh.editField!!.selectionEnd)
        assertFalse(fragment.onBackPressed(false))
        assertEquals("修改中的消息", fragment.composerTextForTest())
        assertFalse(fragment.onBackPressed(true))
        assertEquals("原草稿", fragment.composerTextForTest())
        assertFalse(site.recordedRequests.any { it.startsWith("PUT /chat/api/channels/71/messages/") })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun theRebuiltEditOnlyWritesItsOriginalMessageOnExplicitSend() {
        site.serveJson("chat/api/channels/71/messages/9001.json", """{"success":"OK","message_id":9001}""")
        val fragment = openEditOverDraft()
        val layout = fragment.parentLayout
        fragment.clearViews()
        layout.showLastFragment()
        harness.await("the channel after rebuilding") { fragment.isComposerShown() }
        harness.idleClock(400)
        harness.layoutApp()
        val composer = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        assertFalse(site.recordedRequests.any { it.startsWith("PUT /chat/api/channels/71/messages/") })
        val done = editDone(composer)
        assertTrue(done.performClick())
        harness.await("the accepted edit restores the reply draft") { fragment.composerTextForTest() == "原草稿" }
        assertFalse(done.isShown)
        assertTrue(composer.sendButtonContainer.isShown && composer.editField!!.isEnabled)
        assertEquals(1, site.recordedRequests.count { it == "PUT /chat/api/channels/71/messages/9001.json" })
        assertFalse(site.requestPaths.contains("chat/71.json"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aDifferentReaderCannotInheritAnEditWhileTheChannelHasNoViews() {
        val fragment = openEditOverDraft()
        val layout = fragment.parentLayout
        fragment.clearViews()
        val container = NativeDo.container(harness.context)
        kotlinx.coroutines.runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged("carol", "Carol") }
        layout.showLastFragment()
        harness.await("the new reader's channel") { fragment.isComposerShown() }
        assertEquals("", fragment.composerTextForTest())
        assertTrue("no old edit to cancel", fragment.onBackPressed(false))
        assertEquals("原草稿", container.chatDraftStore.load(
            io.github.baba983.nativedo.feature.chat.data.ChatDraftKey(site.baseUrl, "baba", 71L),
        ).raw)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun theHeaderBackClosesThePickerBeforeCancellingAnEdit() {
        site.serveJson("emojis.json", siteEmojiCatalog())
        site.serveImage("emoji/site-wave.png", siteEmojiTile())
        val fragment = openEditOverDraft()
        val composer = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        composer.emojiButton.performClick()
        val picker = descendants(fragment.fragmentView).filterIsInstance<DiscourseEmojiPicker>().single()
        harness.await("the picker over an edit") { picker.isOpen() }
        assertFalse(fragment.onBackPressed(false))
        assertTrue(picker.isOpen())
        fragment.actionBar.actionBarMenuOnItemClick.onItemClick(-1)
        harness.idleClock(400)
        assertFalse(picker.isOpen())
        assertEquals("修改中的消息", fragment.composerTextForTest())
        fragment.actionBar.actionBarMenuOnItemClick.onItemClick(-1)
        assertEquals("原草稿", fragment.composerTextForTest())
        assertSame(fragment, harness.visibleFragment())
        assertTrue(fragment.onBackPressed(false))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun losingTheSessionHidesTheComposerWithoutDroppingItsOwnersDraft() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        fragment.setComposerTextForTest("只属于旧账号的草稿")
        val container = NativeDo.container(harness.context)
        kotlinx.coroutines.runBlocking {
            container.sessionCoordinator.markExpired(
                io.github.baba983.nativedo.core.session.SessionExpiredReason.CookieMissing,
            )
        }
        harness.await("the expired-session screen") { fragment.stateForTest() != null }
        assertFalse("the old account's send field is hidden", fragment.isComposerShown())
        assertEquals("old private draft text is not displayed", "", fragment.composerTextForTest())
        assertEquals("the original owner can still restore the draft", "只属于旧账号的草稿",
            container.chatDraftStore.load(io.github.baba983.nativedo.feature.chat.data.ChatDraftKey(
                site.baseUrl, "baba", 71L,
            )).raw)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aDraftStaysWithItsAccountAndItsChannel() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveJson(
            "chat/api/channels/72.json",
            harness.fixture("chat-channel.json").replace("\"id\": 71", "\"id\": 72"),
        )
        site.serveJson("chat/api/channels/72/messages.json", harness.fixture("chat-messages.json"))
        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        fragment.setComposerTextForTest("baba 的草稿")
        val container = NativeDo.container(harness.context)

        // The account changes under the open channel, and changes back.
        kotlinx.coroutines.runBlocking {
            container.sessionCoordinator.completeLoginFromWebViewStaged("carol", "Carol")
        }
        harness.await("the channel for the next account") { fragment.messageCount() == 3 }
        assertEquals("the next account starts with an empty field", "", fragment.composerTextForTest())
        fragment.setComposerTextForTest("carol 的草稿")
        kotlinx.coroutines.runBlocking {
            container.sessionCoordinator.completeLoginFromWebViewStaged("baba", "Baba")
        }
        harness.await("the first account's own draft") { fragment.composerTextForTest() == "baba 的草稿" }

        val other = ChatChannelFragment.forChannel(72L, "另一个频道")
        harness.present(other)
        harness.await("the other channel") { other.messageCount() == 3 }
        assertEquals("another channel never sees this draft", "", other.composerTextForTest())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aSessionLostDuringCsrfAcquisitionNeverPostsTheOldDraft() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        harness.idleClock(200)
        val container = NativeDo.container(harness.context)
        val expired = AtomicBoolean(false)
        site.serveJsonFor("session/csrf") {
            kotlinx.coroutines.runBlocking {
                container.sessionCoordinator.markExpired(
                    io.github.baba983.nativedo.core.session.SessionExpiredReason.CookieMissing,
                )
            }
            expired.set(true)
            """{"csrf":"old-session-token"}"""
        }
        site.serveJson("chat/71.json", harness.fixture("chat-message-sent.json"))
        fragment.setComposerTextForTest("不能用下一会话发送")
        fragment.sendForTest("不能用下一会话发送")
        harness.await("the session lost during csrf") { expired.get() && fragment.stateForTest() != null }
        harness.idleClock(300)
        assertFalse("no write follows a stale csrf response", site.requestPaths.contains("chat/71.json"))
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A readback that failed must not make the client resend the message: the write already landed,
     * and replaying it would post a second copy. The screen keeps what it had. The hint's retry is
     * the readback again - around the accepted id - not the older cursor: the reader's next tap has
     * to be able to bring the sent message back.
     */
    @Test
    fun aReadbackThatFailsDoesNotResendTheMessageAndItsRetryAsksForItAgain() {
        serveJoinedChannel()
        val refuseReadback = AtomicBoolean(true)
        site.serveResponseByQuery("chat/api/channels/71/messages.json") { path ->
            if (path.contains("target_message_id=9004")) {
                if (refuseReadback.get()) {
                    MockResponse().setResponseCode(500).setBody("""{"errors":["boom"]}""")
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(harness.fixture("chat-messages-sent.json"))
                }
            } else {
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(harness.fixture("chat-messages.json"))
            }
        }
        site.serveJson("chat/71.json", harness.fixture("chat-message-sent.json"))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the first window") { fragment.messageCount() == 3 }
        harness.layoutApp()

        fragment.setComposerTextForTest("这条不能发两次")
        fragment.sendForTest("这条不能发两次")

        harness.await("the failed readback") {
            site.queriesFor("chat/api/channels/71/messages.json").any { it.contains("target_message_id=9004") }
        }
        val hint = harness.awaitNote()

        assertEquals(
            "the failed readback never replays the write",
            1,
            site.requestPaths.count { it == "chat/71.json" },
        )
        assertEquals("the sent message stays as written, once", 4, fragment.messageCount())
        assertEquals("under the id the site accepted", 9004L, fragment.chatMessageForTest(3)?.id)

        val button = retryButtonOf(hint) as? org.telegram.ui.Components.Bulletin.UndoButton
            ?: throw AssertionError("the failed readback carries no retry: ${textsOf(hint.layout)} ${hint.layout.javaClass}")
        assertEquals("the hint's action is the retry", "重试", textsOf(button).joinToString(" "))

        refuseReadback.set(false)
        val readsBefore = site.queriesFor("chat/api/channels/71/messages.json").size
        button.performClick()
        harness.await("the retried read to be asked") {
            site.queriesFor("chat/api/channels/71/messages.json").size > readsBefore
        }
        val retried = site.queriesFor("chat/api/channels/71/messages.json").last()
        println("chat-readback-retry: $retried")
        assertTrue(
            "the retry asks for the accepted message again: $retried",
            retried.contains("target_message_id=9004"),
        )
        assertFalse(
            "the retry is not older history: $retried",
            retried.contains("direction=past"),
        )
        harness.await("the accepted message read back") { fragment.messageCount() == 4 }
        assertEquals(
            "the retry still never replays the write",
            1,
            site.requestPaths.count { it == "chat/71.json" },
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A failed message stays where it was written, marked, through a reload and through leaving the
     * channel, until the reader sends it again or drops it. The failures: the text is gone; it is
     * resent without being asked; or it is drawn as still on its way.
     */
    @Test
    fun aFailedMessageStaysMarkedUntilTheReaderResendsIt() {
        serveJoinedChannel()
        val accepted = AtomicBoolean(false)
        site.serveJsonFor("chat/api/channels/71/messages.json") {
            harness.fixture(if (accepted.get()) "chat-messages-sent.json" else "chat-messages.json")
        }
        site.serveFor("chat/71.json") {
            if (accepted.get()) MockResponse().setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("chat-message-sent.json"))
            else MockResponse().setResponseCode(422).setBody("""{"errors":["消息太长"]}""")
        }
        var fragment = openChannel(71L, "站点反馈")
        harness.await("the first window") { fragment.messageCount() == 3 }
        fragment.sendForTest("这条会被拒")
        harness.await("the mark") { failedTexts(fragment) == listOf("这条会被拒") }
        assertEquals("the field is free for the next message", "", fragment.composerTextForTest())
        org.robolectric.shadows.ShadowDialog.getLatestDialog()?.dismiss()
        harness.idleClock(400)
        harness.layoutApp()
        harness.renderApp("chat-send-failed")

        fragment.refreshForTest()
        harness.idleClock(400)
        assertEquals("a reload keeps it", listOf("这条会被拒"), failedTexts(fragment))

        fragment.finishFragment(false)
        harness.idle()
        fragment = ChatChannelFragment.forChannel(71L, "站点反馈")
        harness.present(fragment)
        harness.await("the message in the reopened channel") { failedTexts(fragment) == listOf("这条会被拒") }
        assertEquals("nothing was resent", 1, site.requestPaths.count { it == "chat/71.json" })

        harness.layoutApp()
        val list = fragment.listViewForTest()
        val cell = (0 until list.childCount).map { list.getChildAt(it) }
            .filterIsInstance<org.telegram.ui.Cells.ChatMessageCell>().single { it.messageObject.isSendError }
        val time = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            list.dispatchTouchEvent(MotionEvent.obtain(time, time + 20, action, list.width * 0.8f, cell.top + cell.height / 2f, 0))
        }
        harness.idleClock(300)
        val menu = io.github.baba983.nativedo.harness.latestItemOptionsMenu(harness.activity)
        assertEquals(listOf("重新发送", "复制", "删除"), io.github.baba983.nativedo.harness.menuItemLabels(menu))
        harness.renderComposite(".amp/in/artifacts/nativedo/chat-send-failed-menu.png")
        accepted.set(true)
        io.github.baba983.nativedo.harness.clickMenuItem(menu, "重新发送")
        harness.await("the accepted message") {
            fragment.messageCount() == 4 && fragment.chatMessageForTest(3)?.id == 9004L
        }
        assertEquals(emptyList<String>(), failedTexts(fragment))
        harness.assertNoTelegramSideEffects()
    }

    /**
     * An answer lost after the site took the message. The failure: the reader sees their message
     * twice, one marked failed, and sends it again. An older message with the same words is no proof.
     */
    @Test
    fun aMessageThatLandedWithoutAnAnswerIsNotLeftMarkedFailed() {
        serveJoinedChannel()
        val landed = AtomicBoolean(false)
        val sent = org.json.JSONObject(harness.fixture("chat-messages-sent.json")).getJSONArray("messages")
        val text = sent.getJSONObject(sent.length() - 1).getString("message")
        site.serveJsonFor("chat/api/channels/71/messages.json") {
            harness.fixture(if (landed.get()) "chat-messages-sent.json" else "chat-messages.json")
        }
        site.serveFor("chat/71.json") {
            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
        }
        val fragment = openChannel(71L, "站点反馈")
        harness.await("the first window") { fragment.messageCount() == 3 }
        fragment.sendForTest(text)
        harness.await("the mark") { failedTexts(fragment) == listOf(text) }
        fragment.refreshForTest()
        harness.idleClock(400)
        assertEquals("not on the site yet", listOf(text), failedTexts(fragment))

        landed.set(true)
        val reads = site.queriesFor("chat/api/channels/71/messages.json").size
        harness.await("a read after the first one is answered") {
            fragment.refreshForTest()
            site.queriesFor("chat/api/channels/71/messages.json").size > reads
        }
        harness.await("the site's copy alone") {
            fragment.messageCount() == 4 && fragment.chatMessageForTest(3)?.id == 9004L
        }
        harness.assertNoTelegramSideEffects()
    }

    /** Leaving while the write is out: the reader hears it failed, and the message waits for them. */
    @Test
    fun aMessageThatFailsAfterItsScreenLeftWaitsInTheChannel() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveFor("chat/71.json") {
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            MockResponse().setResponseCode(422).setBody("""{"errors":["消息太长"]}""")
        }
        var fragment = openChannel(71L, "站点反馈")
        harness.await("the first window") { fragment.messageCount() == 3 }
        fragment.sendForTest("走了以后才失败")
        harness.await("the write to be out") { site.requestPaths.contains("chat/71.json") }
        fragment.finishFragment(false)
        harness.idle()
        release.countDown()
        harness.await("the failure to be said on the list") {
            descendants(harness.activity.window.decorView).any {
                (it as? android.widget.TextView)?.text?.contains("消息没有发出") == true
            }
        }
        fragment = ChatChannelFragment.forChannel(71L, "站点反馈")
        harness.present(fragment)
        harness.await("the message, marked") { failedTexts(fragment) == listOf("走了以后才失败") }
        harness.assertNoTelegramSideEffects()
    }

    private fun failedTexts(fragment: ChatChannelFragment): List<String> {
        @Suppress("UNCHECKED_CAST")
        val bubbles = ChatChannelFragment::class.java.getDeclaredField("bubbles").apply { isAccessible = true }
            .get(fragment) as List<org.telegram.messenger.MessageObject>
        return bubbles.indices.filter { bubbles[it].isSendError }.map { fragment.chatMessageForTest(it)!!.message!! }
    }

    /** A channel the site will not answer is its own state, not a blank conversation. */
    @Test
    fun aChannelTheSiteRefusesSaysSo() {
        site.serveResponse("chat/api/channels/71.json") {
            MockResponse().setResponseCode(403).setBody("""{"errors":["forbidden"]}""")
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the refusal to be its own state") { fragment.stateForTest() != null }
        assertEquals("nothing is drawn as a message", 0, fragment.messageCount())
        harness.layoutApp()
        harness.idleClock(400)
        harness.renderApp("chat-channel-error")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A plain refresh is not a jump to the newest: a reader who is in history keeps their place, and
     * the refresh must not credit the unseen tail as read. The failure this pins is a refresh that
     * rebuilds the window and scrolls to the bottom, losing the reader's place.
     */
    @Test
    fun aRefreshKeepsAHistoryReadersPlaceAndDoesNotMarkTheTailRead() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(25))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.idleClock(200)
        harness.layoutApp()
        harness.await("the initial visible tail to be marked read") {
            site.requestPaths.contains("chat/api/channels/71/read.json")
        }
        fragment.listViewForTest().scrollToPosition(0)
        harness.layoutApp()
        harness.idleClock(200)
        assertEquals("the reader is in history", 0, firstVisiblePosition(fragment))

        val readWrites = site.requestPaths.count { it == "chat/api/channels/71/read.json" }
        site.serveJson("chat/api/channels/71/messages.json",
            messagesFixture(25).replace("消息 9001", "刷新后的旧消息"))
        fragment.refreshForTest()
        harness.await("the refreshed content to be applied") {
            fragment.chatMessageForTest(0)?.message == "刷新后的旧消息"
        }
        harness.idleClock(400)
        harness.layoutApp()

        assertEquals("a refresh never yanks a history reader to the newest", 0, firstVisiblePosition(fragment))
        assertEquals(
            "a refresh does not credit the unseen tail as read",
            readWrites,
            site.requestPaths.count { it == "chat/api/channels/71/read.json" },
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The first window can land before the list has a size. No row is visible then, which is not the
     * reader standing at the top: opening a channel must not read history nobody scrolled to.
     */
    @Test
    fun aWindowThatLandsBeforeTheListIsLaidOutAsksForNoOlderPage() {
        serveJoinedChannel()
        val sizeless = java.util.concurrent.CountDownLatch(1)
        site.serveJsonFor("chat/api/channels/71/messages.json") {
            sizeless.await(10, java.util.concurrent.TimeUnit.SECONDS)
            window(9001L, 25, past = true, future = false)
        }
        val fragment = openChannel(71L, "站点反馈")
        val list = fragment.listViewForTest()
        val height = list.layoutParams.height
        list.layoutParams = list.layoutParams.apply { this.height = 0 }
        harness.layoutApp()
        assertEquals("the list has no size yet", 0, list.height)
        sizeless.countDown()
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.idleClock(300)
        assertFalse("a zero-height tail is not visible", "chat/api/channels/71/read.json" in site.requestPaths)

        list.layoutParams = list.layoutParams.apply { this.height = height }
        harness.await("the newest message on screen") { cellOf(fragment, 9025L) != null }
        harness.await("credit after layout") { "chat/api/channels/71/read.json" in site.requestPaths }
        harness.idleClock(300)
        assertEquals(
            "only the newest window was asked for",
            emptyList<String>(),
            site.queriesFor("chat/api/channels/71/messages.json").filter { it.contains("direction=past") },
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A scroll into history whose older page is refused for the lost session must end in the login,
     * not in silence. The failure this pins: the older page's failure was dropped while rows were on
     * screen, so the reader kept scrolling a conversation that could not load further and was never
     * told the session is what it needs.
     */
    @Test
    fun anOlderPageThatNeedsTheSessionSaysSoAndOffersLogin() {
        serveJoinedChannel()
        site.serveResponseByQuery("chat/api/channels/71/messages.json") { path ->
            if (path.contains("target_message_id")) {
                MockResponse().setResponseCode(401)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"errors":["您需要登录才能执行此操作"]}""")
            } else {
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        messagesFixture(25).replace(
                            "\"can_load_more_past\":false",
                            "\"can_load_more_past\":true",
                        ),
                    )
            }
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.idleClock(300)
        harness.layoutApp()

        // Up the history: the older window is asked for and refused for the lost session.
        val list = fragment.listViewForTest()
        list.scrollBy(0, -list.height * 20)
        harness.await("the older page to be asked for") {
            site.queriesFor("chat/api/channels/71/messages.json").any { it.contains("direction=past") }
        }
        harness.await("the lost session to be said") { fragment.stateForTest() != null }
        harness.idleClock(300)
        harness.layoutApp()

        val row = fragment.listViewForTest().findViewHolderForAdapterPosition(0)?.itemView
            ?: throw AssertionError("the screen says nothing where the conversation was")
        val shown = textsOf(row).joinToString(" ")
        assertTrue("the screen names the session: $shown", shown.contains("登录"))
        row.performClick()
        harness.idle()

        val shell = harness.activity as io.github.baba983.nativedo.app.NativeDoActivity
        val layoutField = shell.javaClass.getDeclaredField("actionBarLayout").apply { isAccessible = true }
        val layout = layoutField.get(shell) as org.telegram.ui.ActionBar.INavigationLayout
        harness.await("the login page from the conversation") {
            layout.fragmentStack.last().javaClass.simpleName == "LoginWebViewFragment"
        }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * An older page that failed for an outage is said in passing and can be asked for again, from the
     * same older cursor. The failure this pins: the rows stay but the reader is never told why the
     * history stopped, and has no way to ask again.
     */
    @Test
    fun aFailedOlderPageIsSaidAndCanBeRetried() {
        serveJoinedChannel()
        val refuseOlder = java.util.concurrent.atomic.AtomicBoolean(true)
        site.serveResponseByQuery("chat/api/channels/71/messages.json") { path ->
            if (refuseOlder.get() && path.contains("target_message_id")) {
                MockResponse().setResponseCode(503).setBody("")
            } else {
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        messagesFixture(25).replace(
                            "\"can_load_more_past\":false",
                            "\"can_load_more_past\":true",
                        ),
                    )
            }
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.idleClock(300)
        harness.layoutApp()
        org.telegram.ui.Components.Bulletin.hideVisible()
        harness.idle()

        val list = fragment.listViewForTest()
        list.scrollBy(0, -list.height * 20)
        val bulletin = harness.awaitNote()
        val button = retryButtonOf(bulletin) as? org.telegram.ui.Components.Bulletin.UndoButton
            ?: throw AssertionError("the hint carries no action")
        assertEquals("the hint's action is the retry", "重试", textsOf(button).joinToString(" "))

        refuseOlder.set(false)
        val olderBefore = site.queriesFor("chat/api/channels/71/messages.json")
            .count { it.contains("direction=past") }
        button.performClick()
        harness.await("the retried older window") {
            site.queriesFor("chat/api/channels/71/messages.json")
                .count { it.contains("direction=past") } > olderBefore
        }
        harness.idleClock(400)
        harness.layoutApp()
        assertNull("a loaded older page leaves no state", fragment.stateForTest())
        assertTrue("the rows are still the conversation", fragment.messageCount() >= 25)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Tapping a reply whose original is outside the window opens the conversation around the
     * original, as ChatActivity does, and the page-down button brings the reader back. The failures
     * this pins: the original shown in a detached dialog instead of in its conversation; the jump
     * crediting newer messages as read; a live arrival appended below the older window, leaving a
     * gap; a window that cannot be scrolled forward; and no way back to the reply.
     */
    @Test
    fun aReplysOriginalOutsideTheWindowOpensAroundItAndTheButtonReturns() {
        serveJoinedChannel()
        site.serveResponseByQuery("chat/api/channels/71/messages.json") { path ->
            val body = when {
                path.contains("direction=future") -> window(9021, 10, past = true, future = true)
                path.contains("target_message_id=9010") -> window(9000, 21, past = true, future = true)
                path.contains("target_message_id=9125") -> window(9101, 25, past = true, future = false)
                else -> window(9101, 25, past = true, future = false)
            }
            MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
        }
        site.serveBootstrap()
        val gate = java.util.concurrent.CountDownLatch(1)
        site.serveMessageBusPoll {
            gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            busBatch(busMessage("/chat/71", 5301L, chatSent(9200L, "原消息之后才到的新消息")))
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the latest window") { fragment.messageCount() == 25 }
        harness.idleClock(300)
        harness.layoutApp()
        // Opening at the tail credits the newest as read, asynchronously; count from after it lands.
        harness.await("the opening read") {
            site.requestPaths.count { it == "chat/api/channels/71/read.json" } >= 1
        }
        val readsBefore = site.requestPaths.count { it == "chat/api/channels/71/read.json" }

        val reply = cellOf(fragment, 9125L) ?: throw AssertionError("the reply is not on screen")
        reply.delegate.didPressReplyMessage(reply, 0, 0f, 0f, false)
        harness.await("the window around the original") {
            harness.layoutApp()
            cellOf(fragment, 9010L) != null && fragment.messageCount() >= 21
        }
        assertTrue("read around the original, with no direction", site.queriesFor("chat/api/channels/71/messages.json")
            .any { it.contains("target_message_id=9010") && !it.contains("direction=") })
        assertTrue("the way back is offered", fragment.isPendingShownForTest())
        // Near the window's end the next newer page is read, from its last message.
        harness.await("the newer window to be appended") {
            harness.layoutApp()
            fragment.messageCount() == 31 && site.queriesFor("chat/api/channels/71/messages.json")
                .any { it.contains("target_message_id=9020") && it.contains("direction=future") }
        }
        harness.idleClock(300)
        harness.layoutApp()
        assertTrue("the original stays in view", cellOf(fragment, 9010L) != null)
        harness.renderApp("chat-reply-original-in-context")

        val shown = fragment.messageCount()
        gate.countDown()
        harness.await("the arrival to be counted") { fragment.pendingCountForTest() == 1 }
        assertEquals("an arrival is not appended below an older window", shown, fragment.messageCount())
        assertEquals(
            "neither the jump nor the arrival credits anything as read",
            readsBefore,
            site.requestPaths.count { it == "chat/api/channels/71/read.json" },
        )

        pageDownButton(fragment).performClick()
        // Back at the tail, the arrival the older window only counted is drawn in its place.
        harness.await("the reader back at the reply") {
            harness.layoutApp()
            cellOf(fragment, 9125L) != null && (0 until fragment.messageCount())
                .none { fragment.chatMessageForTest(it).id == 9010L }
        }
        assertTrue("read around the reply", site.queriesFor("chat/api/channels/71/messages.json")
            .any { it.contains("target_message_id=9125") && !it.contains("direction=") })
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A reader who scrolled up into the channel's history must not be yanked to the newest message
     * when one arrives live: the incoming message is appended below the viewport and announced,
     * never allowed to move the reader's place. The failure this pins is the current behaviour -
     * every arrival scrolls the list to the bottom - which loses the reader's place in the middle of
     * a channel they are reading.
     */
    @Test
    @Config(qualifiers = "w320dp-h780dp-xhdpi")
    fun anIncomingMessageDoesNotPullAHistoryReaderToTheNewest() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(25))
        site.serveBootstrap()
        val gate = java.util.concurrent.CountDownLatch(1)
        site.serveMessageBusPoll {
            gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            busBatch(busMessage("/chat/71", 5001L, chatSent(9100L, "刚到的新消息")))
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.layoutApp()
        // The reader scrolls up into history: the first row the viewport holds is the first message.
        fragment.listViewForTest().scrollToPosition(0)
        harness.layoutApp()
        harness.idleClock(200)
        assertEquals(
            "the reader is in history, away from the newest message",
            0,
            firstVisiblePosition(fragment),
        )

        gate.countDown()
        harness.await("the live arrival") { fragment.messageCount() == 26 }
        harness.idleClock(300)
        harness.layoutApp()

        assertEquals(
            "an arrival below the viewport never moves the history reader",
            0,
            firstVisiblePosition(fragment),
        )
        assertTrue("the unseen arrival is announced", fragment.isPendingShownForTest())
        assertEquals("the button counts the arrivals the reader has not seen", 1, fragment.pendingCountForTest())
        harness.idleClock(200)
        harness.layoutApp()
        harness.renderApp("chat-history-arrival-pending")
        val draft = "第一行\n[很长的链接标题重复很多次直到需要省略文字](https://example.org/path)"
        fragment.setComposerTextForTest(draft)
        harness.drawApp()
        showKeyboard(fragment, 245)
        val preview = descendants(fragment.fragmentView).single { it.contentDescription == "Markdown 预览" }
        val button = pageDownButton(fragment)
        fun checkBoundary() {
            harness.drawApp()
            val list = fragment.listViewForTest()
            assertTrue("counter ends at ${yOnScreen(button) + button.height}, preview at ${yOnScreen(preview)}",
                yOnScreen(button) + button.height <= yOnScreen(preview))
            assertTrue(yOnScreen(list) + list.height - list.paddingBottom <= yOnScreen(preview))
        }
        harness.renderApp("input-channel-link")
        checkBoundary()
        site.serveJson("uploads.json", """{"id":5211,"url":"https://linux.do/uploads/chat/test.txt","original_filename":"test.txt","extension":"txt","short_url":"upload://test.txt"}""")
        val uri = android.net.Uri.parse("content://io.github.baba983.nativedo.test/test.txt")
        org.robolectric.Shadows.shadowOf(harness.activity.contentResolver).registerInputStream(uri, byteArrayOf(1).inputStream())
        fragment.attachMediaUri(uri, null)
        harness.await("staged file") { fragment.isAttachmentStripShownForTest() }
        harness.idleClock(500)
        harness.renderApp("input-channel-file")
        checkBoundary()
        assertTrue(yOnScreen(preview) + preview.height <= yOnScreen(fragment.attachmentStripForTest()))
        fun press(view: View, holdMs: Long) {
            val bounds = android.graphics.Rect()
            assertTrue(view.getGlobalVisibleRect(bounds))
            val x = if (view is org.telegram.ui.Cells.ChatMessageCell) {
                bounds.left + (view.backgroundDrawableLeft + view.backgroundDrawableRight) / 2f
            } else bounds.exactCenterX()
            val down = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action,
                    x, bounds.exactCenterY(), 0)
                harness.activity.dispatchTouchEvent(event)
                event.recycle()
                if (action == MotionEvent.ACTION_DOWN) harness.idleClock(holdMs)
            }
        }
        press(button, 30)
        harness.idleClock(600)
        harness.drawApp()
        assertFalse(fragment.isPendingShownForTest())
        assertTrue(bottomOf(fragment, 25) <= yOnScreen(preview))
        harness.renderApp("input-channel-tail")
        val tail = cellOf(fragment, fragment.chatMessageForTest(25)!!.id)!!
        press(tail, 750)
        harness.idleClock(500)
        assertTrue(fragment.actionBar.isActionModeShowed)
        assertFalse(fragment.isAttachmentStripShownForTest())
        assertFalse(preview.isShown)
        repeat(2) { harness.drawApp(); harness.frame() }
        harness.renderApp("channel-hold")
        assertFalse(fragment.onBackPressed(true))
        harness.idleClock(500)
        repeat(2) { harness.drawApp(); harness.frame() }
        assertTrue(fragment.isAttachmentStripShownForTest())
        assertTrue(preview.isShown)
        press(tail, 30)
        harness.idleClock(700)
        assertTrue("回复" in menuItemLabels(latestItemOptionsMenu(harness.activity)))
        harness.renderComposite(".amp/in/artifacts/nativedo/channel-tap.png")
        assertEquals(draft, fragment.composerTextForTest())
        harness.assertNoTelegramSideEffects()
    }

    /**
     * Reading up through a channel offers the way back down, as ChatActivity does. The failures: no
     * button until something arrives, so a long way up is a long way back; and a button that stays
     * over the newest message once the reader is there.
     */
    @Test
    fun aReaderAwayFromTheNewestIsOfferedTheWayDown() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(25))
        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.idleClock(300)
        harness.layoutApp()
        assertFalse("nothing is below the newest message", fragment.isPendingShownForTest())

        scrollList(fragment, -1500)
        harness.idleClock(400)
        assertTrue("the newest message is out of sight", fragment.isPendingShownForTest())
        harness.renderApp("chat-page-down")

        val row = descendants(fragment.listViewForTest()).filterIsInstance<org.telegram.ui.Cells.ChatMessageCell>()
            .first { it.y > fragment.listViewForTest().paddingTop }
        row.delegate.didLongPress(row, 20f, 20f)
        clickMenuItem(latestItemOptionsMenu(harness.activity), "选择")
        harness.idleClock(400)
        assertFalse(fragment.isPendingShownForTest())
        assertFalse(fragment.onBackPressed(true))
        harness.idleClock(400)
        assertTrue(fragment.isPendingShownForTest())

        pageDownButton(fragment).performClick()
        assertTrue(fragment.listViewForTest().fastScrollAnimationRunning)
        harness.layoutApp()
        harness.idleClock(100)
        harness.renderAppFrame("chat-page-down-moving", 0)
        harness.idleClock(700)
        assertFalse(fragment.listViewForTest().fastScrollAnimationRunning)
        assertFalse("the reader is there", fragment.listViewForTest().canScrollVertically(1))
        assertFalse("and is offered nothing more", fragment.isPendingShownForTest())
        harness.renderApp("chat-page-down-landed")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun pageDownFromAnOlderLinkSlidesOnlyWhenTheLatestWindowArrives() {
        serveJoinedChannel()
        site.serveResponseByQuery("chat/api/channels/71/messages.json") { path ->
            MockResponse().setBody(if ("target_message_id=9010" in path) {
                window(9000, 40, past = false, future = true)
            } else {
                window(9101, 25, past = false, future = false)
            })
        }
        harness.bootApp()
        harness.await("home") { harness.visibleFragmentName() == "TopicListFragment" }
        val fragment = ChatChannelFragment.forMessage(71L, "站点反馈", 9010L)
        harness.present(fragment)
        harness.await("linked message") { cellOf(fragment, 9010L) != null }
        val list = fragment.listViewForTest()
        assertFalse(list.fastScrollAnimationRunning)
        pageDownButton(fragment).performClick()
        harness.await("latest window") { fragment.messageCount() == 25 }
        assertTrue(list.fastScrollAnimationRunning)
        harness.layoutApp()
        harness.idleClock(700)
        assertFalse(list.canScrollVertically(1))
        assertTrue(cellOf(fragment, 9125L) != null)
        harness.assertNoTelegramSideEffects()
    }

    /** An arrival follows a reader already at the newest, instead of creating an unseen badge. */
    @Test
    fun aReaderAtTheNewestFollowsAnIncomingMessageWithoutPendingBadge() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(25))
        site.serveBootstrap()
        val gate = java.util.concurrent.CountDownLatch(1)
        site.serveMessageBusPoll {
            gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            busBatch(busMessage("/chat/71", 5002L, chatSent(9101L, "在底部收到的新消息", "baba", 7L)
                .replace("T10:00:00", "T09:25:00")))
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the initial newest message") { fragment.messageCount() == 25 }
        harness.idleClock(300)
        harness.layoutApp()
        val manager = fragment.listViewForTest().layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        assertEquals("the reader starts at the newest", 24, manager.findLastCompletelyVisibleItemPosition())
        val previous = manager.findViewByPosition(24) as org.telegram.ui.Cells.ChatMessageCell
        assertFalse("the previous tail has no following bubble yet", previous.isPinnedBottom)

        gate.countDown()
        harness.await("the live arrival") { fragment.messageCount() == 26 }
        harness.idleClock(300)
        harness.layoutApp()
        assertEquals("the new tail remains visible to a reader who was at bottom", 25, manager.findLastCompletelyVisibleItemPosition())
        assertFalse("a seen arrival does not create a pending badge", fragment.isPendingShownForTest())
        val grouped = manager.findViewByPosition(24) as org.telegram.ui.Cells.ChatMessageCell
        assertSame("grouping does not replace the preceding visible cell", previous, grouped)
        assertTrue("successive messages by one author join the preceding bubble", grouped.isPinnedBottom)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A plain send is drawn at once, as ChatActivity draws a message it is still sending, and the
     * live channel's copy of it replaces that bubble rather than adding a second one. Failure modes:
     * nothing on screen until the site answers; a composer hidden while the write is in flight; the
     * bubble left with the clock after the site accepted it; the pushed copy drawn as a duplicate;
     * and a readback asked for when the push already carries the cooked message.
     */
    @Test
    fun aSentMessageShowsAtOnceAndThePushedCopyReplacesIt() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveBootstrap()
        val write = java.util.concurrent.CountDownLatch(1)
        site.serveJsonFor("chat/71.json") {
            write.await(5, java.util.concurrent.TimeUnit.SECONDS)
            harness.fixture("chat-message-sent.json")
        }
        val push = java.util.concurrent.CountDownLatch(1)
        site.serveMessageBusPoll {
            push.await(5, java.util.concurrent.TimeUnit.SECONDS)
            busBatch(busMessage("/chat/71", 5401L, chatSent(9004L, "站点渲染后的内容", "baba", 7L)))
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        harness.await("the live channel") { site.requestPaths.any { it.startsWith("message-bus/") } }
        harness.idleClock(300)
        harness.layoutApp()

        fragment.setComposerTextForTest("马上就能看到")
        fragment.sendForTest("马上就能看到")
        harness.idleClock(100)
        harness.layoutApp()
        assertEquals("the message is drawn before the site answers", 4, fragment.messageCount())
        val bubble = fragment.bubbleForTest(3)!!
        assertTrue("as the reader's own outgoing bubble", bubble.isOutOwner)
        assertTrue("with upstream's sending clock", bubble.isSending)
        assertTrue("the composer stays open for the next message", fragment.isComposerShown())
        assertEquals("and is cleared", "", fragment.composerTextForTest())
        harness.renderApp("chat-send-optimistic")

        write.countDown()
        harness.await("the accepted id") { fragment.chatMessageForTest(3)?.id == 9004L }
        harness.layoutApp()
        assertSame("the bubble keeps its row", bubble, fragment.bubbleForTest(3))
        assertFalse("and its clock gives way to the sent check", bubble.isSending)
        assertTrue(bubble.isSent)

        push.countDown()
        harness.await("the pushed copy applied") {
            fragment.chatMessageForTest(3)?.cooked?.contains("站点渲染后的内容") == true
        }
        harness.idleClock(300)
        assertEquals("the pushed copy is not a second message", 4, fragment.messageCount())
        assertEquals("the write was made once", 1, site.requestPaths.count { it == "chat/71.json" })
        assertFalse("the push made a readback unnecessary", site.queriesFor("chat/api/channels/71/messages.json")
            .any { it.contains("target_message_id=9004") })
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The keyboard takes the bottom of the screen, and the conversation ends above the composer that
     * rides on it. Failure modes: the reader's own message drawn behind the keyboard; a reader at the
     * newest left looking at older messages once the keyboard is up; the space kept after it closes.
     */
    @Test
    fun aMessageSentWithTheKeyboardOpenStaysAboveTheComposer() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(25))
        val write = java.util.concurrent.CountDownLatch(1)
        site.serveJsonFor("chat/71.json") {
            write.await(20, java.util.concurrent.TimeUnit.SECONDS)
            harness.fixture("chat-message-sent.json")
        }
        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 25 }
        harness.idleClock(300)
        showKeyboard(fragment, 0)
        val restingTop = composerTop(fragment)

        showKeyboard(fragment, 289)
        val composer = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        assertTrue("the editor knows the IME is open", composer.isKeyboardVisible)
        assertTrue("the composer rides on the keyboard", composerTop(fragment) < restingTop - AndroidUtilities.dp(200f))
        assertAboveComposer(fragment, 24)

        fragment.setComposerTextForTest("键盘开着发的")
        fragment.sendForTest("键盘开着发的")
        harness.idleClock(500)
        harness.layoutApp()
        assertEquals(26, fragment.messageCount())
        assertAboveComposer(fragment, 25)
        harness.renderApp("chat-send-keyboard")

        showKeyboard(fragment, 0)
        assertFalse(composer.isKeyboardVisible)
        assertAboveComposer(fragment, 25)
        val gap = composerTop(fragment) - bottomOf(fragment, 25)
        assertTrue("the keyboard's space goes with it; gap=$gap", gap < AndroidUtilities.dp(40f))
        write.countDown()
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A reader in the history keeps the message above the composer above it while the keyboard is up,
     * and is back at the same place once it closes, near the newest message too. Failure modes: the
     * messages being read covered; a place that drifts; the page-down button behind the keyboard.
     */
    @Test
    fun theKeyboardCarriesTheHistoryUpAndBack() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(25))
        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 25 }
        harness.idleClock(300)
        showKeyboard(fragment, 0)
        for (up in listOf(-300, -500)) {
            scrollList(fragment, up)
            harness.idleClock(700)
            val index = (0 until 25).last {
                cellOf(fragment, fragment.chatMessageForTest(it)!!.id) != null && bottomOf(fragment, it) <= composerTop(fragment)
            }
            assertTrue("the reader is in the history", index < 24)
            val gap = composerTop(fragment) - bottomOf(fragment, index)
            val place = bottomOf(fragment, index)
            val button = pageDownButton(fragment)
            val lift = composerTop(fragment) - yOnScreen(button)

            showKeyboard(fragment, 289)
            assertEquals("the same message above the composer", gap, composerTop(fragment) - bottomOf(fragment, index))
            assertEquals("no date capsule for a move the reader did not make", 0f, pill(fragment).alpha, 0.01f)
            assertTrue(fragment.isPendingShownForTest())
            assertEquals("the button rides with the composer", lift, composerTop(fragment) - yOnScreen(button))
            if (up == -500) harness.renderApp("chat-history-keyboard")

            showKeyboard(fragment, 0)
            assertEquals("the reader's place", place, bottomOf(fragment, index))
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test fun aPastPageUpdatesOverlappingContentWithoutReplacingUnchangedBubbles() {
        serveJoinedChannel()
        site.serveJsonFor("chat/api/channels/71/messages.json") { path ->
            if (path.contains("direction=past")) {
                // Use the same timestamps for the overlap: the fixture clock restarts each page.
                window(8953, 50, false, false).replace("09:48:", "09:00:").replace("09:49:", "09:01:")
                    .replace("消息 9001", "修改后的消息")
            } else window(9001, 50, true, false)
        }
        val fragment = openChannel(71, "站点反馈")
        harness.await("latest page") { fragment.messageCount() == 50 }
        harness.idleClock(400)
        val unchanged = fragment.bubbleForTest(1)
        val old = fragment.bubbleForTest(0)
        fragment.listViewForTest().scrollToPosition(0)
        harness.await("past page") { harness.layoutApp(); fragment.messageCount() == 98 }
        assertEquals("修改后的消息", fragment.chatMessageForTest(48).message)
        assertTrue(old !== fragment.bubbleForTest(48))
        assertSame(unchanged, fragment.bubbleForTest(49))
        assertSame(unchanged, cellOf(fragment, 9002)?.messageObject)
    }

    @Test
    @Config(qualifiers = "sw800dp-w1280dp-h800dp-land-xhdpi")
    fun wideChannelKeepsHistoryAndDraftAcrossPauseAndViewRebuild() {
        serveJoinedChannel()
        site.serveJsonFor("chat/api/channels/71/messages.json") { path ->
            if (path.contains("target_message_id=9016")) window(8991, 50, true, true)
            else window(9001, 50, false, false)
        }
        val fragment = openChannel(71, "站点反馈")
        harness.await("latest page") { fragment.messageCount() == 50 }
        harness.idleClock(400)
        fragment.setComposerTextForTest("未发送")
        val list = fragment.listViewForTest()
        assertTrue(list.width >= AndroidUtilities.dp(800f))
        (list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).scrollToPositionWithOffset(15, -17)
        harness.layoutApp()
        val top = cellOf(fragment, 9016)!!.top - list.paddingTop
        fragment.onPause()
        fragment.onResume()
        harness.layoutApp()
        assertEquals(top, cellOf(fragment, 9016)!!.top - list.paddingTop)
        val layout = fragment.parentLayout
        fragment.clearViews()
        layout.showLastFragment()
        harness.await("reloaded history") { fragment.chatMessageForTest(0)?.id == 8991L }
        harness.idleClock(400)
        harness.layoutApp()
        assertEquals(top, cellOf(fragment, 9016)!!.top - fragment.listViewForTest().paddingTop)
        assertEquals("未发送", fragment.composerTextForTest())
        assertFalse("chat/71.json" in site.requestPaths)
    }

    @Test fun unreadInsideLatestWindow() = unreadBoundary(49)
    @Test fun unreadAtPageSeam() = unreadBoundary(50)
    @Test fun unreadOneBeforePageSeam() = unreadBoundary(51)
    @Test fun unreadBeforeAnOwnMessageAtPageSeam() = unreadBoundary(80)

    // A page beginning with our own message does not prove the following one is the first unread.
    private fun unreadBoundary(count: Int) {
        val lastRead = 9050L - count
        serveJoinedChannel(lastRead)
        site.serveResponseByQuery("chat/api/channels/71/messages.json") { query ->
            val past = query.contains("direction=past")
            val page = org.json.JSONObject(window(if (past) 8951 else 9001, 50, past = !past, future = false))
            val messages = page.getJSONArray("messages")
            val alice = messages.getJSONObject(1).getJSONObject("user")
            for (i in 0 until messages.length()) {
                if (past || count != 80 || i != 0) messages.getJSONObject(i).put("user", alice)
            }
            MockResponse().setHeader("Content-Type", "application/json").setBody(page.toString())
        }
        val fragment = openChannel(71, "站点反馈")
        val list = fragment.listViewForTest()
        val manager = list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        harness.await("latest window") { fragment.messageCount() >= 50 }
        harness.idleClock(500)
        harness.layoutApp()
        if (count >= 50) {
            assertNotNull("unknown boundary keeps the latest entry", cellOf(fragment, 9050))
            manager.scrollToPositionWithOffset(0, 0)
        }
        harness.await("past window") { harness.layoutApp(); fragment.messageCount() == 100 }
        harness.idleClock(300)
        harness.layoutApp()
        val bar = AndroidUtilities.dp(40f)
        if (count == 49) {
            assertEquals("prepending preserves the bar's offset", list.paddingTop + bar, cellOf(fragment, 9002)!!.top)
            assertFalse("tail unseen", "chat/api/channels/71/read.json" in site.requestPaths)
        } else {
            assertEquals("prepending preserves the message pixel", list.paddingTop, cellOf(fragment, 9001)!!.top)
        }
        manager.scrollToPositionWithOffset((lastRead + 1 - 8951).toInt(), 0)
        harness.layoutApp()
        val first = cellOf(fragment, lastRead + 1)!!
        val divider = manager.findViewByPosition(manager.getPosition(first) - 1) as org.telegram.ui.Cells.ChatUnreadCell
        assertEquals("bar on the real boundary", divider.bottom, first.top)
        assertEquals(bar, divider.height)
        assertFalse("the unread bar breaks a run", first.isPinnedTop)
        if (count == 49) {
            fun checkOneAvatar(name: String) {
                harness.renderApp(name)
                val faces = (0 until list.childCount).mapNotNull {
                    (list.getChildAt(it) as? org.telegram.ui.Cells.ChatMessageCell)?.avatarImage
                }.filter { it.visible && it.imageY >= list.paddingTop && it.imageY < list.height - list.paddingBottom }
                assertEquals("one face follows the visible run", 1, faces.size)
                assertTrue(faces.single().imageY + faces.single().imageHeight <= list.height - list.paddingBottom)
            }
            assertNull(cellOf(fragment, 9050))
            checkOneAvatar("channel-group-scrolled")
            list.scrollToPosition(manager.itemCount - 1)
            harness.await("group tail") { cellOf(fragment, 9050) != null }
            checkOneAvatar("channel-group-tail")
            harness.await("visible tail credited") { "chat/api/channels/71/read.json" in site.requestPaths }
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test fun consecutiveMessagesRespectFiveMinutesAndLocalMidnight() {
        serveJoinedChannel()
        val page = org.json.JSONObject(messagesFixture(6))
        val messages = page.getJSONArray("messages")
        val alice = messages.getJSONObject(1).getJSONObject("user")
        val local = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        val utc = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
        utc.timeZone = java.util.TimeZone.getTimeZone("UTC")
        listOf("02 23:44:59", "02 23:49:58", "02 23:54:58", "02 23:59:59", "03 00:00:01", "03 00:00:02")
            .forEachIndexed { i, time ->
                val row = messages.getJSONObject(i).put("created_at", utc.format(local.parse("2026-10-$time")!!))
                if (i < 5) row.put("user", alice) else row.put("user", org.json.JSONObject("""{"id":9,"username":"bob"}"""))
            }
        site.serveJson("chat/api/channels/71/messages.json", page.toString())
        val fragment = openChannel(71, "站点反馈")
        harness.await("grouped messages") { cellOf(fragment, 9006) != null }
        harness.idleClock(400)
        harness.renderApp("chat-group-boundaries")
        val midnight = cellOf(fragment, 9005)!!
        val manager = fragment.listViewForTest().layoutManager!!
        val date = manager.findViewByPosition(manager.getPosition(midnight) - 1) as org.telegram.ui.Cells.ChatActionCell
        assertEquals(midnight.top, date.bottom)
        assertEquals(cellOf(fragment, 9004)!!.bottom, date.top)
        assertEquals(midnight.messageObject.messageOwner.date, date.customDate)
        for ((i, joined) in listOf(true, true, false, false, false).withIndex()) {
            assertEquals("bottom of ${9001 + i}", joined, cellOf(fragment, 9001L + i)!!.isPinnedBottom)
            assertEquals("top of ${9002 + i}", joined, cellOf(fragment, 9002L + i)!!.isPinnedTop)
        }
    }

    /**
     * A channel with more unread messages than a screen opens on Telegram's unread bar, above the
     * first one, as ChatActivity does. Failure modes: opening at the newest and skipping what the
     * reader came for; the bar above the reader's own message; landing on the bar crediting the
     * unseen newest as read; and reaching the newest afterwards never crediting it.
     */
    @Test
    fun aChannelWithUnreadMessagesOpensOnTheUnreadBar() {
        // The first unread message, alice's 9012, also opens a new day.
        serveJoinedChannel(lastRead = 9010L)
        site.serveJson("chat/api/channels/71/messages.json", datedMessagesFixture(40, 11, isoDaysAgo(2), isoDaysAgo(1)))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 40 }
        harness.idleClock(300)
        harness.layoutApp()
        val list = fragment.listViewForTest()
        val manager = list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        val first = manager.findFirstVisibleItemPosition()
        assertTrue(manager.findViewByPosition(first) is org.telegram.ui.Cells.ChatUnreadCell)
        val firstUnread = cellOf(fragment, 9012)!!
        assertEquals(first + 1, manager.getPosition(firstUnread))
        assertTrue(
            "the bar takes the space above it: top=${firstUnread.top} padding=${list.paddingTop}",
            firstUnread.top - list.paddingTop >= org.telegram.messenger.AndroidUtilities.dp(40f),
        )
        assertTrue("the newest is below the reader", list.canScrollVertically(1))
        harness.renderApp("chat-unread-bar")
        harness.idleClock(500)
        assertEquals(
            "landing on the bar credits nothing as read",
            0,
            site.requestPaths.count { it == "chat/api/channels/71/read.json" },
        )

        list.scrollToPosition(manager.itemCount - 1)
        harness.idleClock(300)
        harness.layoutApp()
        list.scrollBy(0, 10_000)
        harness.await("the newest credited once the reader reaches it") {
            harness.layoutApp()
            site.requestPaths.count { it == "chat/api/channels/71/read.json" } == 1
        }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * An edit updates only the edited row: every other message keeps the MessageObject the reader was
     * already looking at, so the list is not rebuilt around the one message that changed. The
     * failure this pins is the current whole-bubble reconstruction ({@code rebuildBubbles} on every
     * edit/delete), which replaces every row's object and can drop the reader's place.
     */
    @Test
    fun anEditedRowKeepsUnrelatedMessagesAndTheirObjects() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(6))
        site.serveBootstrap()
        val gate = java.util.concurrent.CountDownLatch(1)
        site.serveMessageBusPoll {
            gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            busBatch(busMessage("/chat/71", 5101L, chatEdit(9002L, "被编辑后的内容")))
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 6 }
        harness.layoutApp()
        val untouchedObject = fragment.bubbleForTest(0)
        val untouchedMessage = fragment.chatMessageForTest(0)
        val neighbourObject = fragment.bubbleForTest(3)

        gate.countDown()
        harness.await("the edit") { fragment.chatMessageForTest(1)?.message == "被编辑后的内容" }
        harness.idleClock(300)
        harness.layoutApp()

        assertSame("an unrelated row keeps its own MessageObject", untouchedObject, fragment.bubbleForTest(0))
        assertSame("and the model behind it", untouchedMessage, fragment.chatMessageForTest(0))
        assertSame("a neighbouring row is not rebuilt either", neighbourObject, fragment.bubbleForTest(3))
        harness.assertNoTelegramSideEffects()
    }

    @Test fun deletingTheUnreadBoundarySkipsOurOwnMessages() {
        serveJoinedChannel(lastRead = 9001)
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(6))
        site.serveBootstrap()
        val gate = java.util.concurrent.CountDownLatch(1)
        site.serveMessageBusPoll {
            gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            busBatch(busMessage("/chat/71", 5201L, """{"type":"delete","deleted_id":9002}"""))
        }
        val fragment = openChannel(71, "站点反馈")
        val manager = fragment.listViewForTest().layoutManager!!
        fun followsUnread(id: Long) = manager.findViewByPosition(manager.getPosition(cellOf(fragment, id)!!) - 1) is
            org.telegram.ui.Cells.ChatUnreadCell
        harness.await("first unread") { cellOf(fragment, 9002) != null }
        assertTrue(followsUnread(9002))
        gate.countDown()
        harness.await("boundary removed") { fragment.messageCount() == 5 }
        harness.idleClock(500)
        harness.layoutApp()
        assertFalse(followsUnread(9003))
        assertTrue(followsUnread(9004))
    }

    /** A deletion removes its own row; every other message keeps its object and place. */
    @Test
    fun aDeletedRowLeavesUnrelatedMessagesAndTheirObjectsStanding() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(6))
        site.serveBootstrap()
        val gate = java.util.concurrent.CountDownLatch(1)
        site.serveMessageBusPoll {
            gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            busBatch(busMessage("/chat/71", 5201L, """{"type":"delete","deleted_id":9003}"""))
        }

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 6 }
        harness.layoutApp()
        val surviving = fragment.bubbleForTest(0)
        val removedId = fragment.chatMessageForTest(2)?.id

        gate.countDown()
        harness.await("the deletion") { fragment.messageCount() == 5 }
        harness.idleClock(200)
        harness.layoutApp()

        assertEquals("the deleted message was the one named", 9003L, removedId)
        assertSame("an unrelated row keeps its own MessageObject", surviving, fragment.bubbleForTest(0))
        assertNull("the deleted message no longer has a bubble", fragment.bubbleForTest(5))
        val manager = fragment.listViewForTest().layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        val preceding = manager.findViewByPosition(1) as org.telegram.ui.Cells.ChatMessageCell
        val following = manager.findViewByPosition(2) as org.telegram.ui.Cells.ChatMessageCell
        assertTrue("deleting the intervening author joins the preceding bubble", preceding.isPinnedBottom)
        assertTrue("the following bubble joins the same author above", following.isPinnedTop)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The channel's composer carries the site's own input tools: the smile opens the linux.do emoji
     * catalog, and Back closes that catalog before it closes the channel. The failure this pins is a
     * composer with no tools installed, where the smile does nothing and Back leaves the screen.
     */
    @Test
    fun theSmileOpensTheSiteCatalogAndBackClosesItBeforeTheChannel() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveJson("emojis.json", siteEmojiCatalog())
        site.serveImage("emoji/site-wave.png", siteEmojiTile())

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        harness.await("the composer") { fragment.isComposerShown() }
        harness.layoutApp()

        val composer = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        composer.emojiButton.performClick()
        harness.await("the site's own emoji catalog") { site.requestPaths.contains("emojis.json") }
        harness.idleClock(600)
        harness.idleUpstreamQueues()
        harness.layoutApp()

        val picker = descendants(fragment.fragmentView).filterIsInstance<DiscourseEmojiPicker>().firstOrNull()
        assertNotNull("the smile opens the site picker", picker)
        assertTrue("the site catalog panel is open", picker!!.isOpen())
        harness.renderApp("chat-site-emoji")

        assertFalse("predictive Back is claimed without closing the panel", fragment.onBackPressed(false))
        assertTrue("a predictive probe has no side effect", picker.isOpen())
        assertFalse("invoked Back closes the panel, not the channel", fragment.onBackPressed(true))
        harness.idleClock(400)
        assertFalse(picker.isOpen())
        assertSame("the channel is still the screen", fragment, harness.visibleFragment())

        // A paused screen's Back belongs to the screen again: the tools let go on pause.
        fragment.onPause()
        harness.idleClock(200)
        assertTrue("a paused screen's Back is not swallowed by the tools", fragment.onBackPressed(true))
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The same tools carry the site @mention list over the channel's composer; the channel's own
     * authors answer locally, and Back closes the panel before the channel.
     */
    @Test
    fun theComposerOffersTheSitesMentionList() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", harness.fixture("chat-messages.json"))
        site.serveJson("u/search/users", """{"users":[],"groups":[]}""")

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the messages") { fragment.messageCount() == 3 }
        harness.await("the composer") { fragment.isComposerShown() }
        harness.layoutApp()

        val composer = descendants(fragment.fragmentView).filterIsInstance<ChatActivityEnterView>().single()
        val field = composer.editField!!
        field.setText("@ba")
        field.setSelection(field.text.length)
        harness.idleClock(400)
        harness.layoutApp()

        val panel = descendants(fragment.fragmentView).filterIsInstance<DiscourseMentionsPanel>().firstOrNull()
        assertNotNull("the @mention panel is part of the channel composer", panel)
        assertTrue("the channel's own authors are offered", panel!!.isShowing())
        harness.renderApp("chat-site-mention")

        assertFalse("Back is claimed by the panel first", fragment.onBackPressed(false))
        assertTrue("a predictive probe leaves the panel open", panel.isShowing())
        assertFalse("Back closes the panel, not the channel", fragment.onBackPressed(true))
        harness.idleClock(300)
        assertFalse("the panel is closed", panel.isShowing())
        assertSame("the channel is still the screen", fragment, harness.visibleFragment())
        harness.assertNoTelegramSideEffects()
    }

    // ------------------------------------------------------------------ floating date

    /**
     * The floating date capsule names the chat date of the message at the top of the viewport. The
     * failure this pins: a capsule that names a fixed date, a message that is not on top, or one that
     * keeps its label after the reader has scrolled somewhere else. Scrolling with the list's own
     * scroll path takes the top message across a day boundary and back.
     */
    @Test
    fun theFloatingDateNamesTheTopMessagesDayAndFadesWhenTheScrollSettles() {
        serveJoinedChannel()
        val olderDay = isoDaysAgo(400)
        val newerDay = isoDaysAgo(2)
        site.serveJson(
            "chat/api/channels/71/messages.json",
            datedMessagesFixture(count = 25, olderCount = 6, olderIso = olderDay, newerIso = newerDay),
        )

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.layoutApp()
        harness.idleClock(300)

        val pill = pill(fragment)
        assertEquals("the capsule is away at rest", 0f, pill.alpha, 0.01f)
        assertEquals("and invisible", View.INVISIBLE, pill.visibility)

        // Up the history: the top message is on the older day.
        scrollList(fragment, -100_000)
        assertEquals("the reader is at the top of the window", 0, firstVisiblePosition(fragment))
        assertEquals(
            "the capsule names the chat date the top message itself carries",
            ChatRows.epochSeconds(fragment.chatMessageForTest(0)!!.createdAt),
            pill.customDate,
        )
        val olderYear = olderDay.substring(0, 4)
        val olderLabel = pillText(pill)
        assertTrue("an older year is named in the capsule ($olderLabel)", olderLabel?.contains(olderYear) == true)
        assertTrue("the capsule is up while the scroll is fresh", pill.alpha > 0.5f)
        assertEquals(View.VISIBLE, pill.visibility)
        harness.renderApp("chat-date-visible")

        // The scroll settles: the capsule fades out.
        harness.idleClock(700)
        assertEquals("the capsule leaves once the scroll settles", 0f, pill.alpha, 0.01f)
        assertTrue("and it is not shown", pill.visibility != View.VISIBLE)
        harness.renderApp("chat-date-faded")

        // The new day's row pushes the older capsule away, then hands its date to the capsule.
        val list = fragment.listViewForTest()
        val manager = list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        manager.scrollToPositionWithOffset(6, pill.height)
        harness.layoutApp()
        scrollList(fragment, pill.height / 2)
        val divider = manager.findViewByPosition(6) as ChatActionCell
        assertEquals(1f, divider.alpha, .01f)
        assertEquals(divider.y, pill.y + pill.height, 1f)
        harness.renderAppFrame("chat-date-push", 0)
        scrollList(fragment, divider.top - list.paddingTop + 1)
        harness.idleClock(700)
        assertEquals(0f, divider.alpha, .01f)
        assertEquals(1f, pill.alpha, .01f)
        assertEquals(ChatRows.epochSeconds(newerDay), pill.customDate)
        harness.renderAppFrame("chat-date-handoff", 0)

        // Down to the newest: the top message is on the newer day, a different label.
        scrollList(fragment, 100_000)
        val newerTop = firstVisiblePosition(fragment)
        assertTrue("the reader moved down the window", newerTop > 0)
        assertEquals(
            "the capsule follows the newer day",
            ChatRows.epochSeconds(newerDay),
            pill.customDate,
        )
        assertTrue(
            "the day really changed between the two tops",
            pill.customDate != ChatRows.epochSeconds(olderDay),
        )
        val newerLabel = pillText(pill)
        assertTrue("a message inside the year drops the year ($newerLabel)", newerLabel?.contains(olderYear) == false)
        harness.renderAppFrame("chat-date-changed", 0)
        val tap = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            pill.dispatchTouchEvent(MotionEvent.obtain(tap, tap + action * 40, action, pill.width / 2f, pill.height / 2f, 0))
        }
        harness.layoutApp()
        val firstMessage = cellOf(fragment, 9007)!!
        val landed = manager.findViewByPosition(manager.getPosition(firstMessage) - 1) as ChatActionCell
        assertTrue(landed.top in list.paddingTop..list.paddingTop + landed.height)
        assertEquals(landed.bottom, firstMessage.top)
        assertEquals(0f, pill.alpha, .01f)
        harness.renderAppFrame("chat-date-landed", 0)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The capsule belongs to the conversation: when the screen stops being one (the session is lost),
     * the last date must not stand. The failure this pins: a stale timestamp left floating over a
     * state that has no messages.
     */
    @Test
    fun theFloatingDateDoesNotOutliveTheContent() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(25))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.layoutApp()
        harness.idleClock(200)
        scrollList(fragment, -100_000)
        val pill = pill(fragment)
        assertTrue("the capsule is up after a scroll", pill.alpha > 0.5f)

        val container = NativeDo.container(harness.context)
        kotlinx.coroutines.runBlocking {
            container.sessionCoordinator.markExpired(
                io.github.baba983.nativedo.core.session.SessionExpiredReason.CookieMissing,
            )
        }
        harness.await("the expired-session state") { fragment.stateForTest() != null }
        harness.idleClock(200)
        assertEquals("a lost session takes the capsule with it", 0f, pill.alpha, 0.01f)
        assertTrue("and it is not shown", pill.visibility != View.VISIBLE)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A real finger on the shipped list: the capsule arrives with the drag and leaves once the drag
     * settles - the show/hide a chat's floating date has. The failure this pins: a capsule driven by
     * something other than the list's own scrolling.
     */
    @Test
    fun theFloatingDateArrivesOnARealDragAndLeavesWhenItSettles() {
        serveJoinedChannel()
        site.serveJson("chat/api/channels/71/messages.json", messagesFixture(25))

        val fragment = openChannel(71L, "站点反馈")
        harness.await("the window") { fragment.messageCount() == 25 }
        harness.layoutApp()
        harness.idleClock(200)
        val list = fragment.listViewForTest()
        val before = firstVisiblePosition(fragment)

        val x = list.width / 2f
        val startY = list.height * 0.30f
        val endY = list.height * 0.85f
        val downTime = android.os.SystemClock.uptimeMillis()
        list.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, startY, 0))
        val steps = 20
        for (i in 1..steps) {
            val y = startY + (endY - startY) * i / steps
            list.dispatchTouchEvent(
                MotionEvent.obtain(downTime, downTime + i * 16L, MotionEvent.ACTION_MOVE, x, y, 0),
            )
        }
        // Let the 150 ms fade-in finish; the finger is still down, so nothing has settled yet.
        runClockTo(downTime + 200)
        assertTrue("the finger moved the list", firstVisiblePosition(fragment) < before)
        val pill = pill(fragment)
        assertNotNull("the drag raised the capsule", pill.tag)
        assertTrue("and it is drawn while the finger is down", pill.alpha > 0.5f)
        // ChatActionCell caches its date within an hour; the visible contract is the day,
        // not a fresh epoch second for every message the finger passes.
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
        assertEquals(
            "and it names the top message's day",
            day.format(java.util.Date(ChatRows.epochSeconds(
                fragment.chatMessageForTest(firstVisiblePosition(fragment))!!.createdAt,
            ) * 1000L)),
            day.format(java.util.Date(pill.customDate * 1000L)),
        )
        harness.renderApp("chat-date-drag-visible")

        // Let the finger go and the drag settle: the capsule fades.
        list.dispatchTouchEvent(
            MotionEvent.obtain(downTime, downTime + (steps + 1) * 16L, MotionEvent.ACTION_UP, x, endY, 0),
        )
        list.stopScroll()
        harness.idleClock(900)
        assertNull("the settled drag lowers the capsule", pill.tag)
        assertEquals(0f, pill.alpha, 0.01f)
        harness.assertNoTelegramSideEffects()
    }

    // ------------------------------------------------------------------ helpers

    private fun descendants(view: android.view.View?): List<android.view.View> = buildList {
        if (view == null) return@buildList
        add(view)
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) addAll(descendants(view.getChildAt(index)))
        }
    }

    /** Dispatches the system's insets with a keyboard [heightDp] tall; 0 closes it. */
    private fun showKeyboard(fragment: ChatChannelFragment, heightDp: Int) {
        val bars = androidx.core.graphics.Insets.of(0, 0, 0, AndroidUtilities.dp(23f))
        val navigation = androidx.core.view.WindowInsetsCompat.Type.navigationBars()
        val insets = androidx.core.view.WindowInsetsCompat.Builder()
            .setInsets(navigation, bars)
            .setInsetsIgnoringVisibility(navigation, bars)
            .setInsets(
                androidx.core.view.WindowInsetsCompat.Type.ime(),
                androidx.core.graphics.Insets.of(0, 0, 0, AndroidUtilities.dp(heightDp.toFloat())),
            )
            .build()
        androidx.core.view.ViewCompat.dispatchApplyWindowInsets(fragment.fragmentView, insets)
        harness.idleClock(500)
        harness.layoutApp()
    }

    private fun yOnScreen(view: View): Int = IntArray(2).also(view::getLocationInWindow)[1]

    /** Where the composer's island begins, in the window. */
    private fun composerTop(fragment: ChatChannelFragment): Int {
        val input = descendants(fragment.fragmentView)
            .filterIsInstance<org.telegram.ui.Components.chat.ChatInputViewsContainer>().single()
        return yOnScreen(input) + input.inputBubbleTop.toInt()
    }

    private fun bottomOf(fragment: ChatChannelFragment, index: Int): Int {
        val cell = cellOf(fragment, fragment.chatMessageForTest(index)!!.id)
            ?: throw AssertionError("message $index is not on screen")
        return yOnScreen(cell) + cell.height
    }

    private fun assertAboveComposer(fragment: ChatChannelFragment, index: Int) {
        val bottom = bottomOf(fragment, index)
        assertTrue("message $index ends at $bottom, the composer starts at ${composerTop(fragment)}",
            bottom <= composerTop(fragment))
    }

    /** The first row the channel's list is showing, for a reader whose place must not move. */
    private fun firstVisiblePosition(fragment: ChatChannelFragment): Int =
        (fragment.listViewForTest().layoutManager as androidx.recyclerview.widget.LinearLayoutManager)
            .findFirstVisibleItemPosition()

    /** The floating date capsule the channel floats over its rows. */
    private fun pill(fragment: ChatChannelFragment): ChatActionCell =
        fragment.floatingDateForTest() ?: throw AssertionError("the channel has no floating date capsule")

    /** The cell's own label, where the chat date is drawn from (ChatActionCell.customText). */
    private fun pillText(pill: ChatActionCell): CharSequence? {
        val field = ChatActionCell::class.java.getDeclaredField("customText").apply { isAccessible = true }
        return field.get(pill) as CharSequence?
    }

    /** The hint's own explicit action, when the Bulletin carries a button. */
    private fun retryButtonOf(bulletin: org.telegram.ui.Components.Bulletin): android.view.View? {
        val layout = bulletin.getLayout()
        if (layout !is org.telegram.ui.Components.Bulletin.ButtonLayout) return null
        return layout.getButton()
    }

    /**
     * Scrolls the shipped list with its own scroll path (the same one a finger drives) and then lets
     * the 150 ms fade-in finish, so the capsule is fully up when a caller asserts on it.
     */
    private fun scrollList(fragment: ChatChannelFragment, dy: Int) {
        val start = android.os.SystemClock.uptimeMillis()
        fragment.listViewForTest().scrollBy(0, dy)
        harness.layoutApp()
        runClockTo(start + 200)
    }

    /**
     * Runs the main looper until the clock reads [until]. Every frame of an animation moves the
     * paused clock, so a full drain can outlast the capsule's own 500 ms.
     */
    private fun runClockTo(until: Long) {
        harness.idleClock(until - android.os.SystemClock.uptimeMillis())
    }

    /** An ISO-8601 instant [days] before now, at [time]; the chat mapper reads the seconds. */
    private fun isoDaysAgo(days: Long, time: String = "09:00:00"): String {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        format.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val day = format.format(java.util.Date(System.currentTimeMillis() - days * 86_400_000L))
        return "${day}T${time}.000Z"
    }

    /**
     * [count] messages, the first [olderCount] on [olderIso] and the rest on [newerIso]: enough to
     * overflow the viewport, so the top message crosses a day boundary as the reader scrolls.
     */
    private fun datedMessagesFixture(count: Int, olderCount: Int, olderIso: String, newerIso: String): String {
        val messages = (0 until count).joinToString(",") { index ->
            val id = 9001L + index
            val username = if (index % 2 == 0) "baba" else "alice"
            val userId = if (index % 2 == 0) 7 else 8
            val iso = if (index < olderCount) olderIso else newerIso
            """{"id":$id,"message":"消息 $id","cooked":"<p>消息 $id</p>","created_at":"$iso","chat_channel_id":71,"user":{"id":$userId,"username":"$username","name":"$username","avatar_template":"/user_avatar/linux.do/$username/{size}/1.png"}}"""
        }
        return """{"messages":[$messages],"meta":{"can_load_more_past":false,"can_load_more_future":false}}"""
    }

    private fun siteEmojiCatalog(): String =
        """{"custom":[{"name":"site_wave","url":"${site.url("emoji/site-wave.png")}"}]}"""

    /** A small tile image so the site emoji's picture really can be fetched and drawn. */
    private fun siteEmojiTile(): ByteArray {
        val image = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.rgb(245, 170, 30))
        return java.io.ByteArrayOutputStream().also {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
    }

    /** [count] messages, authored alternately, enough to overflow the viewport and scroll. */
    private fun messagesFixture(count: Int, startId: Long = 9001L): String {
        val messages = (0 until count).joinToString(",") { index ->
            val id = startId + index
            val username = if (index % 2 == 0) "baba" else "alice"
            val userId = if (index % 2 == 0) 7 else 8
            val seconds = (index % 60).toString().padStart(2, '0')
            """{"id":$id,"message":"消息 $id","cooked":"<p>消息 $id</p>","created_at":"2026-10-02T09:$seconds:00.000Z","chat_channel_id":71,"user":{"id":$userId,"username":"$username","name":"$username","avatar_template":"/user_avatar/linux.do/$username/{size}/1.png"}}"""
        }
        return """{"messages":[$messages],"meta":{"can_load_more_past":false,"can_load_more_future":false}}"""
    }

    /** A window of messages with the site's paging flags; 9125 replies to 9010. */
    private fun window(startId: Long, count: Int, past: Boolean, future: Boolean): String =
        messagesFixture(count, startId)
            .replace("\"can_load_more_past\":false", "\"can_load_more_past\":$past")
            .replace("\"can_load_more_future\":false", "\"can_load_more_future\":$future")
            .replace(
                "{\"id\":9125,",
                "{\"id\":9125,\"in_reply_to\":{\"id\":9010,\"message\":\"消息 9010\",\"cooked\":\"<p>消息 9010</p>\"," +
                    "\"user\":{\"id\":7,\"username\":\"baba\",\"name\":\"baba\",\"avatar_template\":\"/user_avatar/linux.do/baba/{size}/1.png\"}},",
            )

    /** The laid-out row drawing message [id], if the viewport holds it. */
    private fun cellOf(fragment: ChatChannelFragment, id: Long): org.telegram.ui.Cells.ChatMessageCell? {
        val list = fragment.listViewForTest()
        val index = (0 until fragment.messageCount()).firstOrNull { fragment.chatMessageForTest(it).id == id } ?: return null
        val bubble = fragment.bubbleForTest(index)
        return (0 until list.childCount).map { list.getChildAt(it) }
            .filterIsInstance<org.telegram.ui.Cells.ChatMessageCell>()
            .firstOrNull { it.messageObject === bubble && it.top < list.height && it.bottom > 0 }
    }

    private fun pageDownButton(fragment: ChatChannelFragment): android.view.View =
        (ChatChannelFragment::class.java.getDeclaredField("pendingButtons").apply { isAccessible = true }
            .get(fragment) as android.view.ViewGroup).getChildAt(0) as android.view.View

    private fun busMessage(channel: String, messageId: Long, data: String): String =
        """{"global_id":$messageId,"message_id":$messageId,"channel":"$channel","data":$data}"""

    private fun busBatch(vararg messages: String): String =
        messages.joinToString(",", prefix = "[", postfix = "]")

    private fun chatSent(id: Long, text: String, username: String = "alice", userId: Long = 8): String =
        """{"type":"sent","chat_message":{"id":$id,"message":"$text","cooked":"<p>$text</p>","created_at":"2026-10-02T10:00:00.000Z","chat_channel_id":71,"user":{"id":$userId,"username":"$username","name":"$username","avatar_template":"/user_avatar/linux.do/$username/{size}/1.png"}}}"""

    private fun chatEdit(id: Long, text: String): String =
        """{"type":"edit","chat_message":{"id":$id,"message":"$text","cooked":"<p>$text</p>","created_at":"2026-10-02T09:02:00.000Z","chat_channel_id":71,"user":{"id":8,"username":"alice","name":"alice","avatar_template":"/user_avatar/linux.do/alice/{size}/1.png"}}}"""

    /**
     * The joined 站点反馈 channel. By default the reader has read everything any window here holds,
     * so the channel opens at the newest; [lastRead] places the reader's last read message.
     */
    private fun serveJoinedChannel(lastRead: Long = 99_999L) {
        site.serveJson(
            "chat/api/channels/71.json",
            harness.fixture("chat-channel.json")
                .replace("\"last_read_message_id\": 9002", "\"last_read_message_id\": $lastRead"),
        )
        site.serveJson("chat/api/channels/71/read.json", harness.fixture("chat-read.json"))
    }

    /** The header capsule the screen builds; it owns the channel's title, status and typers line. */
    private fun capsule(fragment: ChatChannelFragment): ChatAvatarContainer =
        ChatChannelFragment::class.java.getDeclaredField("avatarContainer").apply {
            isAccessible = true
        }.get(fragment) as ChatAvatarContainer

    /** The capsule's subtitle view, where the status/typers line and the dots live. */
    private fun subtitleView(capsule: ChatAvatarContainer): SimpleTextView =
        capsule.getSubtitleTextView() as SimpleTextView

    private fun openChannel(channelId: Long, title: String): ChatChannelFragment {
        harness.bootApp()
        harness.await("the topic list to load") { harness.visibleFragmentName() == "TopicListFragment" }
        val fragment = ChatChannelFragment.forChannel(channelId, title)
        harness.present(fragment)
        return fragment
    }

    /** The unjoined 闲聊 channel with the reader's own membership spliced in, as its re-read answers. */
    private fun joinedLoungeFixture(): String =
        harness.fixture("chat-channel-unjoined.json").replace(
            "\"meta\":",
            "\"current_user_membership\": {\"following\": true, \"last_read_message_id\": 8001},\n    \"meta\":",
        )
}
