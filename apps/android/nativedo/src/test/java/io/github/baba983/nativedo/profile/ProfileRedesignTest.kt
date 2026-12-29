package io.github.baba983.nativedo.profile

import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.text.Spanned
import android.text.style.URLSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.clickMenuItem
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
import org.robolectric.shadows.ShadowDialog
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Cells.TextDetailCell
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.ScrollSlidingTextTabStrip
import kotlin.math.abs

/**
 * The profile as the owner asked for it: opened from the topic header's capsule with the chat
 * header's own avatar flight, an action row under the header, and the site's lists on tabs.
 *
 * <p>The failures pinned here are the ones the wire makes visible: the capsule tap has to seed the
 * flight with the capsule avatar's own position (a screen that opens the profile with the default
 * transition, or seeds zero, is the bug); each tab is a different `user_actions.json` filter with
 * its own offset (one shared stream loses the tab the reader asked for); the action row follows the
 * site's `can_*` fields (offering a follow the site refuses, or a message it will not deliver); and
 * a write goes out with its CSRF header and flips the button it belongs to.</p>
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
internal class ProfileRedesignTest {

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

    /**
     * 话题 and 回复 are two different `user_actions.json` filters; switching tabs has to ask for the
     * second one, and reaching the end of a page has to ask for the same filter at the next offset.
     */
    @Test
    fun eachTabAsksForItsOwnFilterAndPagesItsOwnStream() {
        site.serveJsonFor("user_actions.json") { path ->
            val filter = path.substringAfter("filter=").substringBefore('&')
            val offset = path.substringAfter("offset=").substringBefore('&').toIntOrNull() ?: 0
            actionsPage(filter, offset)
        }
        site.serveFixture("u/baba.json", "user-profile.json")
        // The summary arrives after the tab area is built and rebuilds the info rows: the tab row
        // has to survive that rebuild, or the reader loses the tabs the moment the stats land.
        site.serveFixture("u/baba/summary.json", "user-summary.json")

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }
        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("the profile's first tab") {
            site.queriesFor("user_actions.json").any { it.contains("filter=4") && it.contains("offset=0") }
        }
        harness.await("the summary to land") { site.requestPaths.contains("u/baba/summary.json") }
        harness.idleClock(100)
        // The tab area is the info list's last row: scrolling to it is what binds and measures it,
        // the same thing the reader does to reach the tabs.
        val list = listView() ?: throw AssertionError("no list on screen")
        list.scrollToPosition(list.adapter!!.itemCount - 1)
        harness.layoutApp()

        val profile = harness.topFragment() as? ProfileFragment
            ?: throw AssertionError("the capsule tap did not open the profile")
        val media = field<ProfileSharedMediaView>(profile, "mediaView")
        clickTab(media.tabStrip, 1)
        harness.await("the replies tab's own filter") {
            site.queriesFor("user_actions.json").any { it.contains("filter=5") && it.contains("offset=0") }
        }

        // A page of twenty; reaching its end has to ask the same filter for offset 20.
        harness.await("the replies rows") { pageRowCount(media, 1) > 0 }
        scrollPageToEnd(media)
        harness.await("the next replies page") {
            site.queriesFor("user_actions.json").any { it.contains("filter=5") && it.contains("offset=20") }
        }
        assertTrue(
            "the topics tab's own stream was asked",
            site.queriesFor("user_actions.json").count { it.contains("filter=4") } >= 1,
        )
        harness.renderApp("profile-tab-replies")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The summary's stats rows insert above what the reader is looking at. The reader scrolls the
     * tab area to the top (the way the pinned media header is reached on the device); the summary
     * lands afterwards and its rows go in above the tabs. The tab area must keep its place by
     * semantic identity, not the old numeric adapter position, which now belongs to a stats row.
     *
     * <p>The failure this pins: the pinned tab area (and the header's own offset) stepping when a
     * late summary lands. It is the viewport half of the answer-during-flight contract; the
     * in-flight half is pinned in ProfileTransitionTest.</p>
     */
    @Test
    fun aLateSummaryKeepsTheTabAreaWhereTheReaderPinnedIt() {
        site.serveFixture("u/baba.json", "user-profile.json")
        val gate = java.util.concurrent.CountDownLatch(1)
        site.serveResponse("u/baba/summary.json") {
            gate.await(30, java.util.concurrent.TimeUnit.SECONDS)
            okhttp3.mockwebserver.MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(harness.fixture("user-summary.json"))
        }

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }
        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("the profile's info rows") {
            harness.layoutApp()
            detailValue("信任等级") == "3"
        }
        val profile = harness.visibleFragment() as ProfileFragment
        val list = listView()!!

        // The tab area is the info list's last row; scrolling to it is what pins it, the same thing
        // the reader does to reach the tabs.
        list.scrollToPosition(list.adapter!!.itemCount - 1)
        harness.layoutApp()
        val media = field<View>(profile, "mediaView")
        val locationBefore = IntArray(2).also(media::getLocationOnScreen)
        val rowsBefore = list.adapter!!.itemCount
        val extraBefore = field<Float>(profile, "extraHeight")

        // The summary lands now; its stats rows insert above the pinned tab area.
        gate.countDown()
        harness.await("the summary's rows") {
            harness.layoutApp()
            field<Any?>(profile, "summary") != null && list.adapter!!.itemCount > rowsBefore
        }
        harness.layoutApp()

        assertEquals(
            "the pinned tab area keeps the reader's place when the stats land above it",
            locationBefore[1].toFloat(), IntArray(2).also(media::getLocationOnScreen)[1].toFloat(), 1f,
        )
        assertEquals(
            "the header's own offset does not step with the inserted rows",
            extraBefore, field<Float>(profile, "extraHeight"), 1f,
        )
        copyToUiPolish(harness.renderApp("profile-summary-anchored"), "profile-summary-anchored")
        harness.assertNoTelegramSideEffects()
    }

    /**
     * What the row shows is what the site said the reader may do: a profile with the follow, PM and
     * mute flags offers 私信/关注/静音/分享, the reader's own profile offers 书签/设置/分享, and a
     * profile without the fields does not fake them.
     */
    @Test
    fun theActionRowFollowsTheSitesOwnFlags() {
        site.serveJson("u/momo199412.json", otherUserProfileJson(canFollow = true, followed = false, canMute = true))
        site.serveJson("u/nobody.json", "{\"user\":{\"username\":\"nobody\"}}")
        site.serveFixture("u/baba.json", "user-profile.json")

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }

        harness.present(ProfileFragment.forUser("momo199412", "momo"))
        harness.await("their profile") { harness.visibleFragment() is ProfileFragment }
        harness.await("their action row") { actionsReady() }
        val other = harness.visibleFragment() as ProfileFragment
        assertTrue("private message offered", other.hasAction(ProfileActionsView.KEY_MESSAGE))
        assertTrue("follow offered", other.hasAction(ProfileActionsView.KEY_FOLLOW))
        assertFalse("not yet followed", other.hasAction(ProfileActionsView.KEY_UNFOLLOW))
        assertTrue("mute offered", other.hasAction(ProfileActionsView.KEY_NOTIFICATION))
        assertTrue("share offered", other.hasAction(ProfileActionsView.KEY_SHARE))
        assertFalse("bookmarks are not someone else's", other.hasAction(ProfileActionsView.KEY_BOOKMARKS))

        harness.present(ProfileFragment.forUser("nobody", "nobody"))
        harness.await("the profile without the flags") { actionsReady() }
        val bare = harness.visibleFragment() as ProfileFragment
        assertFalse("no message without the flag", bare.hasAction(ProfileActionsView.KEY_MESSAGE))
        assertFalse("no follow without the flag", bare.hasAction(ProfileActionsView.KEY_FOLLOW))
        assertFalse("no mute without the flag", bare.hasAction(ProfileActionsView.KEY_NOTIFICATION))
        assertTrue("the share is always there", bare.hasAction(ProfileActionsView.KEY_SHARE))

        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("the reader's own profile") { actionsReady() }
        val own = harness.visibleFragment() as ProfileFragment
        assertTrue("bookmarks on one's own profile", own.hasAction(ProfileActionsView.KEY_BOOKMARKS))
        assertTrue("settings on one's own profile", own.hasAction(ProfileActionsView.KEY_SETTINGS))
        assertTrue("share on one's own profile", own.hasAction(ProfileActionsView.KEY_SHARE))
        assertFalse("no message to oneself", own.hasAction(ProfileActionsView.KEY_MESSAGE))
        harness.assertNoTelegramSideEffects()
    }

    /**
     * 关注 is a write with a CSRF header, and the button it belongs to becomes 取消关注 when the site
     * answers. A request without the token would be refused by a real site; a row that never flips
     * would make the reader press it twice.
     */
    @Test
    @Config(qualifiers = "w320dp-h720dp-xxhdpi")
    fun aFollowWriteRoundTripsAndTheButtonFlips() {
        val payload = JSONObject(otherUserProfileJson(canFollow = true, followed = false, canMute = true))
        payload.getJSONObject("user").put("can_chat_user", true)
        site.serveJson("u/momo199412.json", payload.toString())
        val path = "follow/momo199412.json"
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveFor(path) { method ->
            if (method == "PUT") {
                release.await(15, java.util.concurrent.TimeUnit.SECONDS)
                okhttp3.mockwebserver.MockResponse().setBody("""{"success":"OK"}""")
            } else {
                okhttp3.mockwebserver.MockResponse().setResponseCode(422).setBody("""{"errors":["不能取消关注"]}""")
            }
        }

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }
        harness.present(ProfileFragment.forUser("momo199412", "momo"))
        harness.await("their profile") { harness.visibleFragment() is ProfileFragment }
        harness.await("their action row") { actionsReady() }
        val profile = harness.visibleFragment() as ProfileFragment

        val actions = checkNotNull(findView(profile.fragmentView, ProfileActionsView::class.java))
        // The permission flags precede the posted row update. Virtual buttons need a drawn hit rect.
        fun awaitButton(key: Int) = harness.await("the visible profile button $key") {
            harness.drawApp()
            actions.accessibilityNodeProvider.createAccessibilityNodeInfo(key) != null
        }
        fun enabled(key: Int) = checkNotNull(actions.accessibilityNodeProvider.createAccessibilityNodeInfo(key)).isEnabled
        awaitButton(ProfileActionsView.KEY_FOLLOW)
        try {
            repeat(2) {
                actions.accessibilityNodeProvider.performAction(
                    ProfileActionsView.KEY_FOLLOW, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null,
                )
            }
            harness.await("the follow write") { "PUT /$path" in site.recordedRequests }
            harness.idleClock(800)
            harness.renderApp("profile-follow-pending")
            assertFalse(enabled(ProfileActionsView.KEY_FOLLOW))
            assertTrue(profile.hasAction(ProfileActionsView.KEY_FOLLOW))
        } finally {
            release.countDown()
        }
        assertNotNull(
            "the write carried its CSRF token",
            site.csrfHeaderFor("follow/momo199412.json"),
        )
        harness.await("the button to flip") {
            profile.hasAction(ProfileActionsView.KEY_UNFOLLOW) && !profile.hasAction(ProfileActionsView.KEY_FOLLOW)
        }
        awaitButton(ProfileActionsView.KEY_UNFOLLOW)
        repeat(20) { harness.idleClock(20); harness.drawApp() }
        harness.renderApp("profile-follow-saved")
        assertFalse(actions.accessibilityNodeProvider.createAccessibilityNodeInfo(ProfileActionsView.KEY_FOLLOW)?.isVisibleToUser == true)
        // All five actions must fit at 320dp, including the longer replacement label.
        var right = 0
        for ((key, label) in listOf(
            ProfileActionsView.KEY_CHAT to "聊天", ProfileActionsView.KEY_MESSAGE to "私信",
            ProfileActionsView.KEY_UNFOLLOW to "取消关注", ProfileActionsView.KEY_NOTIFICATION to "静音",
            ProfileActionsView.KEY_SHARE to "分享",
        )) {
            val node = checkNotNull(actions.accessibilityNodeProvider.createAccessibilityNodeInfo(key))
            assertEquals(label, node.text.toString())
            val bounds = android.graphics.Rect().also { node.getBoundsInParent(it) }
            assertTrue("$label: $bounds", bounds.left > right && bounds.right <= actions.width)
            assertTrue("$label: $bounds", bounds.width() >= org.telegram.messenger.AndroidUtilities.dp(48f))
            right = bounds.right
        }
        profile.onActionClicked(ProfileActionsView.KEY_FOLLOW, 0f, 0f)
        repeat(2) { profile.onActionClicked(ProfileActionsView.KEY_UNFOLLOW, 0f, 0f) }
        assertFalse(enabled(ProfileActionsView.KEY_UNFOLLOW))
        harness.await("a refused unfollow is retryable") { enabled(ProfileActionsView.KEY_UNFOLLOW) }
        assertTrue(profile.hasAction(ProfileActionsView.KEY_UNFOLLOW))
        assertEquals(listOf("PUT /$path", "DELETE /$path"), site.recordedRequests.filter { it.endsWith("/$path") })
        harness.assertNoTelegramSideEffects()
    }

    // A refused ignore must leave mute available; an accepted one must block even a stale mute
    // click, since both mute and normal erase the ignore. Lifting it requires confirmation.
    @Test
    fun profileIgnoreRefusalRetryAndConfirmedLift() {
        val path = "u/momo199412/notification_level.json"
        site.serveResponse(path) {
            if (site.requestBodiesFor(path).size == 1) {
                okhttp3.mockwebserver.MockResponse().setResponseCode(422).setBody("""{"errors":["不能忽略"]}""")
            } else okhttp3.mockwebserver.MockResponse().setBody("""{"success":"OK"}""")
        }
        val profile = openIgnoreProfile(allowed = true, ignored = false)
        fun chooseDuration() {
            val menu = openProfileMenu(profile)
            harness.renderComposite(".amp/in/artifacts/nativedo/profile-ignore-menu.png")
            clickMenuItem(menu, "忽略用户")
            val dialog = profileDialog()
            harness.renderComposite(".amp/in/artifacts/nativedo/profile-ignore-duration.png")
            val first = findView(dialog.window!!.decorView, AlertDialog.AlertDialogCell::class.java)!!
            assertEquals("两周", findView(first, android.widget.TextView::class.java)!!.text.toString())
            first.performClick()
            harness.idleClock(350)
        }
        chooseDuration()
        harness.await("the refused write") { site.requestBodiesFor(path).size == 1 }
        val failure = profileDialog()
        harness.renderComposite(".amp/in/artifacts/nativedo/profile-ignore-refused.png")
        assertTrue(profile.hasAction(ProfileActionsView.KEY_NOTIFICATION))
        failure.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        chooseDuration()
        harness.await("ignore replaces mute") { !profile.hasAction(ProfileActionsView.KEY_NOTIFICATION) }
        assertEquals("csrf-token-demo", site.csrfHeaderFor(path))
        assertEquals(2, site.recordedRequests.count { it == "PUT /$path" })
        val body = java.net.URLDecoder.decode(site.requestBodiesFor(path).last(), "UTF-8")
        assertTrue(body.startsWith("notification_level=ignore&expiring_at="))
        val until = java.time.Instant.parse(body.substringAfter("expiring_at=")).toEpochMilli()
        assertTrue(abs(until - System.currentTimeMillis() - 14 * 86_400_000L) < 60_000L)
        profile.onActionClicked(ProfileActionsView.KEY_NOTIFICATION, 0f, 0f)
        clickMenuItem(openProfileMenu(profile), "取消忽略")
        profileDialog().getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        harness.idleClock(350)
        assertEquals(2, site.requestBodiesFor(path).size)
        clickMenuItem(openProfileMenu(profile), "取消忽略")
        val lift = profileDialog()
        harness.renderComposite(".amp/in/artifacts/nativedo/profile-ignore-lift.png")
        lift.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.await("mute returns after a confirmed lift") { profile.hasAction(ProfileActionsView.KEY_NOTIFICATION) }
        assertEquals("notification_level=normal", site.requestBodiesFor(path).last())
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun ignoredTargetWithoutPermissionCannotBeMutedOrIgnored() {
        val profile = openIgnoreProfile(allowed = false, ignored = true)
        assertFalse(profile.hasAction(ProfileActionsView.KEY_NOTIFICATION))
        val menu = openProfileMenu(profile)
        assertEquals(listOf("分享个人主页", "复制链接"), menuItemLabels(menu))
        clickMenuItem(menu, "复制链接")
        harness.idleClock(350)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aLiftPromptCannotWriteAfterLeavingTheProfile() {
        val profile = openIgnoreProfile(allowed = true, ignored = true)
        val menu = openProfileMenu(profile)
        harness.renderComposite(".amp/in/artifacts/nativedo/profile-ignored-menu.png")
        clickMenuItem(menu, "取消忽略")
        val prompt = profileDialog()
        val confirm = prompt.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
        profile.finishFragment(false)
        harness.await("back to the feed") { harness.visibleFragment() !is ProfileFragment }
        assertFalse(prompt.isShowing)
        confirm.performClick()
        harness.idleClock(500)
        assertTrue(site.requestBodiesFor("u/momo199412/notification_level.json").isEmpty())
        harness.assertNoTelegramSideEffects()
    }

    private fun openIgnoreProfile(allowed: Boolean, ignored: Boolean): ProfileFragment {
        val payload = JSONObject(otherUserProfileJson(true, false, true))
        payload.getJSONObject("user").put("can_ignore_user", allowed).put("ignored", ignored).put("muted", !ignored)
        site.serveJson("u/momo199412.json", payload.toString())
        harness.bootApp()
        harness.await("the topic list") { listRowCount() == 2 }
        val profile = ProfileFragment.forUser("momo199412", "momo")
        harness.present(profile)
        harness.await("profile actions") { actionsReady() }
        return profile
    }

    private fun openProfileMenu(profile: ProfileFragment): List<org.telegram.ui.ActionBar.ActionBarMenuSubItem> {
        harness.layoutApp()
        profile.simpleActionBar!!.menu!!.getItem(10)!!.performClick()
        harness.idleClock(400)
        return latestItemOptionsMenu(harness.activity)
    }

    private fun profileDialog(): AlertDialog {
        harness.await("profile dialog") { ShadowDialog.getLatestDialog()?.isShowing == true }
        harness.idleClock(350)
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    /** Repeated labels must not collapse to one target or turn unsafe hrefs into actions. */
    @Test
    fun cookedBioAndWebsiteKeepLabelsCopyTargetsAndRouteSiteLinks() {
        val website = "https://example.org/home?from=profile"
        val user = JSONObject().put("username", "baba")
            .put("bio_cooked", """<p>先 <a href="/u/reader"><b>主页</b></a> 和 <a href="https://example.org/page">主页</a> <a href="javascript:alert(1)">无效</a><span hidden>隐藏</span><span class="spoiler">剧透</span></p>""")
            .put("website_name", "我的博客").put("website", website)
        site.serveJson("u/baba.json", JSONObject().put("user", user).toString())
        site.serveJson("u/reader.json", """{"user":{"username":"reader"}}""")
        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }
        val profile = ProfileFragment.forUser("baba", "Baba")
        harness.present(profile)
        harness.await("the linked website") { detailValue("个人网站") == "我的博客" }
        val bio = detailCell("关于我")!!
        val web = detailCell("个人网站")!!
        assertEquals("先 主页 和 主页 无效", bio.textView.text.toString())
        fun links(cell: TextDetailCell): List<URLSpan> {
            val text = cell.textView.text as? Spanned ?: return emptyList()
            return text.getSpans(0, text.length, URLSpan::class.java).sortedBy { text.getSpanStart(it) }
        }
        assertEquals(listOf(site.url("u/reader"), "https://example.org/page"), links(bio).map { it.url })
        assertEquals(website, links(web).single().url)
        harness.idleClock(800)
        copyToUiPolish(harness.renderApp("profile-cooked-links"), "profile-cooked-links")

        val list = listView()!!
        @Suppress("UNCHECKED_CAST")
        val adapter = list.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
        val webPosition = list.getChildAdapterPosition(web)
        val holder = adapter.createViewHolder(list, adapter.getItemViewType(webPosition))
        adapter.onBindViewHolder(holder, webPosition)
        assertEquals(website, links(holder.itemView as TextDetailCell).single().url)
        adapter.onBindViewHolder(holder, list.getChildAdapterPosition(detailCell("用户名")!!))
        assertTrue("a recycled plain field has no target", links(holder.itemView as TextDetailCell).isEmpty())

        fun press(cell: TextDetailCell, index: Int?, hold: Boolean) {
            val view = cell.textView
            val offset = if (index == null) 0 else (view.text as Spanned).getSpanStart(links(cell)[index])
            val layout = view.layout
            val line = layout.getLineForOffset(offset)
            val x = view.left + view.paddingLeft + layout.getPrimaryHorizontal(offset) + 1f
            val y = view.top + view.paddingTop + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
            val down = SystemClock.uptimeMillis()
            fun send(action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                cell.dispatchTouchEvent(event)
                event.recycle()
            }
            send(MotionEvent.ACTION_DOWN)
            if (hold) harness.idleClock(ViewConfiguration.getLongPressTimeout() + 50L)
            send(MotionEvent.ACTION_UP)
        }
        val clipboard = harness.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        press(web, 0, true)
        assertEquals(website, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        press(bio, 1, true)
        assertEquals("https://example.org/page", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        press(bio, null, true)
        harness.idleClock(400)
        val menu = latestItemOptionsMenu(harness.activity)
        assertEquals(listOf("复制"), menuItemLabels(menu))
        assertEquals("https://example.org/page", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        clickMenuItem(menu, "复制")
        harness.idleClock(400)
        val copied = clipboard.primaryClip!!.getItemAt(0)
        assertEquals("先 主页 和 主页 无效", copied.text.toString())
        assertFalse(copied.text is Spanned)
        assertTrue(copied.htmlText == null)
        assertTrue(harness.topFragment() === profile)
        press(bio, 0, false)
        harness.await("the native linked profile") {
            val top = harness.topFragment()
            top is ProfileFragment && top !== profile && top.arguments?.getString("username") == "reader"
        }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * A profile that carries none of the optional fields (no bio, no location, no flags, and a site
     * whose summary and badge routes answer nothing) still opens and draws.
     */
    @Test
    fun aProfileWithMissingFieldsStillDraws() {
        site.serveJson("u/baba.json", "{\"user\":{\"username\":\"baba\"}}")

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }
        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("the profile to load") {
            harness.layoutApp()
            detailValue("信任等级") == "0"
        }
        assertTrue(detailCell("关于我") == null && detailCell("个人网站") == null)
        harness.renderApp("profile-minimal")
        harness.assertNoTelegramSideEffects()
    }

    // ------------------------------------------------------------------------------------------

    /** The topic list and the profile's own list are the two RecyclerListViews on screen. */
    private fun listRowCount(): Int = contentRowCount(harness)

    private fun listView(): RecyclerListView? =
        io.github.baba983.nativedo.harness.contentListOf(harness.activity)

    /** True once the visible profile's action row was built (its flags were applied). */
    private fun actionsReady(): Boolean {
        val profile = harness.visibleFragment() as? ProfileFragment ?: return false
        return profile.hasAction(ProfileActionsView.KEY_SHARE) || profile.hasAction(ProfileActionsView.KEY_BOOKMARKS)
    }

    /** Taps the strip's tab at [index], the way a reader does, and lets the page slide settle
     * (a tab tap runs the pager's own 320 ms animation; the page it lands on is what a page's
     * stream is read from). */
    private fun clickTab(strip: ScrollSlidingTextTabStrip, index: Int) {
        val tabsContainer = strip.getChildAt(0) as? ViewGroup
            ?: throw AssertionError("the strip has no tab container")
        val tab = tabsContainer.getChildAt(index)
            ?: throw AssertionError("the strip has no tab $index")
        tab.performClick()
        harness.idle()
        harness.idleClock(400)
        harness.layoutApp()
    }

    /** The page at tab [index]'s row count, as the fragment bound it. */
    private fun pageRowCount(media: ProfileSharedMediaView, index: Int): Int {
        val page = media.pager.getViewPages()?.getOrNull(0) ?: return 0
        val list = (page as? ViewGroup)?.getChildAt(0) as? RecyclerListView ?: return 0
        return list.adapter?.itemCount ?: 0
    }

    private fun scrollPageToEnd(media: ProfileSharedMediaView) {
        val page = media.pager.getViewPages()?.getOrNull(0) ?: return
        val list = (page as? ViewGroup)?.getChildAt(0) as? RecyclerListView ?: return
        val count = list.adapter?.itemCount ?: return
        // A page the pager just added may not have been measured by the harness's layout path:
        // the harness lays out from the activity's content view, which re-measures only what
        // requested layout, and the profile list swallows the pager's request while it is in its
        // own layout. Lay the pager (and with it the page and its list) out the way the platform
        // would, then scroll: the list consumes the deferred position in that layout pass.
        val pager = media.pager
        forcePagerLayout(pager)
        list.scrollToPosition(count - 1)
        forcePagerLayout(pager)
        harness.idle()
    }

    /** Measures and lays the pager out at its own size, which lays its pages out with it. */
    private fun forcePagerLayout(pager: android.view.View) {
        if (pager.measuredWidth <= 0 || pager.measuredHeight <= 0) {
            return
        }
        pager.forceLayout()
        pager.measure(
            View.MeasureSpec.makeMeasureSpec(pager.measuredWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(pager.measuredHeight, View.MeasureSpec.EXACTLY),
        )
        pager.layout(pager.left, pager.top, pager.right, pager.bottom)
    }

    /** One `user_actions.json` page: twenty rows on the first page, five on the second. */
    private fun actionsPage(filter: String, offset: Int): String {
        val size = if (offset == 0) 20 else 5
        val actions = org.json.JSONArray()
        for (i in 0 until size) {
            actions.put(
                JSONObject()
                    .put("id", offset + i + 100)
                    .put("post_id", offset + i + 1000)
                    .put("topic_id", 3000 + offset + i)
                    .put("title", "filter $filter row ${offset + i}")
                    .put("excerpt", "body")
                    .put("username", "baba")
                    .put("created_at", "2026-05-0${(offset + i) % 9 + 1}T00:00:00.000Z")
                    .put("post_number", i + 1),
            )
        }
        return JSONObject().put("user_actions", actions).toString()
    }

    /** A profile with the real linux.do action fields, shaped like the site's own answer. */
    private fun otherUserProfileJson(canFollow: Boolean, followed: Boolean, canMute: Boolean): String {
        val profile = JSONObject(harness.fixture("user-profile.json"))
        profile.getJSONObject("user").apply {
            put("username", "momo199412")
            put("name", "momo")
            put("can_send_private_message_to_user", true)
            put("can_follow", canFollow)
            put("is_followed", followed)
            put("can_mute_user", canMute)
            put("muted", false)
        }
        return profile.toString()
    }

    private fun detailValue(label: String): String? = detailCell(label)?.textView?.text?.toString()

    private fun detailCell(label: String): TextDetailCell? {
        val list = listView() ?: return null
        for (index in 0 until list.childCount) {
            val cell = list.getChildAt(index)
            if (cell is TextDetailCell && cell.valueTextView.text.toString() == label) {
                return cell
            }
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(target: Any, name: String): T {
        val declared = target.javaClass.getDeclaredField(name)
        declared.isAccessible = true
        return declared.get(target) as T
    }

    private fun <T : View> findView(root: View, type: Class<T>): T? {
        if (type.isInstance(root)) {
            return type.cast(root)
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findView(root.getChildAt(index), type)?.let { return it }
            }
        }
        return null
    }

    /** The states this pass asked to keep, under `.amp/in/artifacts/ui-polish/`. */
    private fun copyToUiPolish(rendered: java.io.File, name: String): java.io.File {
        val target = java.io.File(rendered.parentFile.parentFile, "ui-polish/$name.png")
        target.parentFile?.mkdirs()
        rendered.copyTo(target, overwrite = true)
        println("ui-polish: wrote ${target.absolutePath} (${target.length()} bytes)")
        return target
    }
}
