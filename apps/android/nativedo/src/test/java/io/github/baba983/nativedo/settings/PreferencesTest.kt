package io.github.baba983.nativedo.settings

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.clickMenuItem
import io.github.baba983.nativedo.harness.contentListOf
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
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.Cells.ManageChatUserCell
import org.telegram.ui.Cells.TextCheckCell
import org.telegram.ui.MainTabsLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The linux.do preference screens.
 *
 * <p>The failure this pins: a switch on a server-backed setting is a request, not a local flag.
 * When linux.do refuses the write, the switch has to go back - a client that leaves it flipped
 * tells the reader the site holds a setting it answered 422 to - and the refusal has to be named,
 * not swallowed.</p>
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
internal class PreferencesTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        site.start()
        site.serveFixture("u/baba.json", "user-preferences.json")
        NativeDo.setContainerFactory { context ->
            site.authenticatedContainer(context).also { container = it }
        }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun aRefusedPreferenceWritePutsTheSwitchBackAndSaysWhy() {
        val shell = bootToSettings()
        clickNamedRow("资料可见性与私信")
        harness.await("the privacy preferences") { currentFragmentName(shell) == "PreferencesFragment" }
        harness.await("the site's values") { harness.layoutApp(); checkRow("隐藏公开资料与在线状态") != null }
        val before = checkRow("隐藏公开资料与在线状态")
            ?: throw AssertionError("the privacy screen draws no visibility switch")
        assertFalse("the switch starts from the site's own value", before.isChecked)

        // The screen has loaded; from here the site answers the write with a refusal.
        site.serveResponse("u/baba.json") {
            MockResponse()
                .setResponseCode(422)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"errors":["资料设置被拒绝"],"error_type":"invalid_parameters"}""")
        }

        clickRow("隐藏公开资料与在线状态")
        harness.await("the refused write to reach the site") {
            site.recordedRequests.any { it == "PUT /u/baba.json" }
        }
        println("preferences: writes = " + site.requestBodiesFor("u/baba.json"))
        assertTrue(
            "the write carries the site's own field name and encoding",
            site.requestBodyFor("u/baba.json")!!.contains("hide_profile=true"),
        )
        assertEquals(
            "and the token the site asks writes for",
            "csrf-token-demo",
            site.csrfHeaderFor("u/baba.json"),
        )

        harness.await("the refusal dialog") {
            (ShadowDialog.getLatestDialog() as? AlertDialog) != null
        }
        harness.layoutApp()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val texts = viewsUnder(dialog.window!!.decorView).filterIsInstance<TextView>()
            .map { it.text.toString() }
        println("preferences: the refusal dialog says $texts")
        assertTrue("the refusal is named", texts.any { "没能保存" in it })
        assertTrue("with the site's own message", texts.any { "资料设置被拒绝" in it })

        val after = checkRow("隐藏公开资料与在线状态")
            ?: throw AssertionError("the switch row disappeared")
        assertFalse("a refused write leaves the switch where the site has it", after.isChecked)
        assertEquals(
            "and only one write went out",
            1,
            site.recordedRequests.count { it == "PUT /u/baba.json" },
        )
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aLateRefusalDoesNotUndoAnotherPreference() = overlappingPrivacyWrites(refusalFirst = false)

    @Test
    fun aLateSuccessDoesNotRestoreARefusedPreference() = overlappingPrivacyWrites(refusalFirst = true)

    private fun overlappingPrivacyWrites(refusalFirst: Boolean) {
        val shell = bootToSettings()
        clickNamedRow("资料可见性与私信")
        val visibility = "隐藏公开资料与在线状态"
        val messages = "允许用户给我发私信"
        harness.await("both privacy switches") {
            currentFragmentName(shell) == "PreferencesFragment" &&
                checkRow(visibility)?.isChecked == false && checkRow(messages)?.isChecked == true
        }
        val path = "u/baba.json"
        val releaseRefusal = CountDownLatch(1)
        val releaseSuccess = CountDownLatch(1)
        val both = CountDownLatch(2)
        site.serveResponse(path) {
            val first = both.count == 2L
            both.countDown()
            val response = MockResponse().setHeader("Content-Type", "application/json")
            if (first) {
                check(releaseRefusal.await(15, TimeUnit.SECONDS))
                response.setResponseCode(422).setBody("""{"errors":["资料设置被拒绝"]}""")
            } else {
                check(releaseSuccess.await(15, TimeUnit.SECONDS))
                response.setBody("""{"success":"OK"}""")
            }
        }
        fun saved() = savesOf("allow_private_messages") == 1
        fun refused() = (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true
        try {
            clickRow(visibility)
            harness.await("the first write") { both.count == 1L }
            clickRow(messages)
            harness.await("the independent write") { both.count == 0L }
            if (refusalFirst) releaseRefusal.countDown() else releaseSuccess.countDown()
            harness.await("the unblocked callback") {
                if (refusalFirst) refused() else saved()
            }
            harness.idleClock(500)
            harness.layoutApp()
            assertFalse("the other callback must not reset messages", checkRow(messages)!!.isChecked)
            assertEquals(!refusalFirst, checkRow(visibility)!!.isChecked)
        } finally {
            releaseRefusal.countDown()
            releaseSuccess.countDown()
        }
        harness.await("both callbacks") { refused() && saved() }
        harness.idleClock(500)
        harness.layoutApp()
        assertFalse("visibility was refused", checkRow(visibility)!!.isChecked)
        assertFalse("messages were saved", checkRow(messages)!!.isChecked)
        assertEquals(listOf("hide_profile=true", "allow_private_messages=false"), site.requestBodiesFor(path))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun aPendingSwitchIgnoresRepeatTapsUntilSaved() {
        bootToSettings()
        clickNamedRow("资料可见性与私信")
        val visibility = "隐藏公开资料与在线状态"
        harness.await("the visibility switch") { checkRow(visibility)?.isChecked == false }
        val path = "u/baba.json"
        val release = CountDownLatch(1)
        site.serveResponse(path) {
            check(release.await(15, TimeUnit.SECONDS))
            MockResponse().setHeader("Content-Type", "application/json").setBody("""{"success":"OK"}""")
        }
        try {
            clickRow(visibility)
            harness.await("the pending write") { site.requestBodiesFor(path).size == 1 }
            clickRow(visibility)
            harness.idleClock(500)
            harness.layoutApp()
            assertTrue("the pending value still shows", checkRow(visibility)!!.isChecked)
        } finally {
            release.countDown()
        }
        harness.await("the first save") { savesOf("hide_profile") == 1 }
        clickRow(visibility)
        harness.await("the next save") { savesOf("hide_profile") == 2 }
        assertEquals(listOf("hide_profile=true", "hide_profile=false"), site.requestBodiesFor(path))
        harness.assertNoTelegramSideEffects()
    }

    private fun savesOf(field: String) = ShadowLog.getLogsForTag("NativeDoPreferences").count {
        it.msg == "event=saved field=$field"
    }

    /**
     * 活动摘要 is one choice over two site fields. The failure modes: "never" written as a
     * frequency of 0 (the site rejects it) or leaving `email_digests` on, and a frequency chosen
     * after "never" that leaves the summary switched off.
     */
    @Test
    fun theDigestChoiceWritesBothOfTheSitesFields() {
        val shell = bootToSettings()
        clickNamedRow("点赞、提及与跟踪")
        harness.await("the notification preferences") { currentFragmentName(shell) == "PreferencesFragment" }
        harness.await("the site's values") { harness.layoutApp(); "活动摘要" in rowTexts() }
        site.serveResponse("u/baba.json") {
            MockResponse().setHeader("Content-Type", "application/json").setBody("""{"success":"OK"}""")
        }

        clickRow("活动摘要")
        pickDialogItem("从不")
        harness.await("the first digest save") { savesOf("email_digests") == 1 }
        clickRow("活动摘要")
        pickDialogItem("每天")
        harness.await("the second write") { site.requestBodiesFor("u/baba.json").size == 2 }
        harness.idleClock(500) // the changed row cross-fades with its old self
        harness.renderApp("preferences-email")

        val (off, daily) = site.requestBodiesFor("u/baba.json")
        println("preferences: digest writes = [$off] [$daily]")
        assertEquals("never switches the summary off and keeps the frequency", "email_digests=false", off)
        assertTrue("a frequency switches it back on", "email_digests=true" in daily)
        assertTrue("at that frequency", "digest_after_minutes=1440" in daily)
        val list = contentListOf(harness.activity) ?: throw AssertionError("no list")
        val row = (0 until list.childCount).map { list.getChildAt(it) }
            .firstOrNull { "活动摘要" in textsOf(it) } ?: throw AssertionError("no digest row")
        assertTrue("the row shows what the site now holds", "每天" in textsOf(row))
        harness.assertNoTelegramSideEffects()
    }

    /**
     * 屏蔽 and 忽略 lists on the privacy screen. The failure modes: an ignore sent without the
     * `expiring_at` the site requires (it answers 400), a user left in both lists after moving
     * from mute to ignore, and an unmute that writes nothing or the wrong user.
     */
    @Test
    fun mutingIgnoringAndLiftingWriteTheSitesUserLevel() {
        for (name in listOf("spam_user", "noisy_user")) {
            site.serveResponse("u/$name/notification_level.json") {
                MockResponse().setHeader("Content-Type", "application/json").setBody("""{"success":"OK"}""")
            }
        }
        val shell = bootToSettings()
        clickNamedRow("资料可见性与私信")
        harness.await("the privacy preferences") { currentFragmentName(shell) == "PreferencesFragment" }
        harness.await("the site's lists") { harness.layoutApp(); "noisy_user" in rowTexts() }

        clickRow("屏蔽用户")
        typeIntoDialog("  ")
        val prompt = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(prompt.isShowing)
        typeIntoDialog("@@")
        assertTrue(prompt.isShowing)
        prompt.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        harness.idleClock(350)
        assertFalse(prompt.isShowing)
        clickRow("屏蔽用户")
        typeIntoDialog("@BaBa")
        harness.idleClock(350)
        val invalid = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(invalid.isShowing)
        assertTrue(viewsUnder(invalid.window!!.decorView).filterIsInstance<android.widget.TextView>().any { it.text.toString().contains("自己") })
        harness.renderComposite(".amp/in/artifacts/nativedo/preferences-invalid.png")
        typeIntoDialog("@spam_user")
        harness.await("the mute") { site.requestBodiesFor("u/spam_user/notification_level.json").size == 1 }
        clickRow("忽略用户")
        typeIntoDialog("spam_user")
        pickDialogItem("永久")
        harness.await("the ignore") { site.requestBodiesFor("u/spam_user/notification_level.json").size == 2 }
        harness.idleClock(500) // the changed row cross-fades with its old self
        harness.renderApp("preferences-users")
        val (mute, ignore) = site.requestBodiesFor("u/spam_user/notification_level.json")
        println("preferences: user level writes = [$mute] [$ignore]")
        assertEquals("a mute is the site's own level, without the @", "notification_level=mute", mute)
        assertTrue("an ignore is the site's level", ignore.startsWith("notification_level=ignore&expiring_at="))
        val year = Regex("expiring_at=(\\d{4})").find(ignore)?.groupValues?.get(1)?.toInt() ?: 0
        assertTrue("and forever is a date far out, not missing ($year)", year > 2900)
        assertEquals("the site's CSRF token", "csrf-token-demo", site.csrfHeaderFor("u/spam_user/notification_level.json"))
        val texts = rowTexts()
        assertEquals("ignoring moved the user out of the muted list, not into both", 1, texts.count { it == "spam_user" })
        assertTrue("the ignored list sits after the muted one",
            texts.indexOf("spam_user") > texts.indexOf("屏蔽用户"))

        // A mute would silently erase the ignore even when the username is typed in another case.
        clickRow("屏蔽用户")
        typeIntoDialog("@Spam_User")
        harness.await("confirmation before replacing an ignore") {
            (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true
        }
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        harness.idleClock(350)
        assertTrue(site.requestBodiesFor("u/Spam_User/notification_level.json").isEmpty())
        assertEquals(2, site.requestBodiesFor("u/spam_user/notification_level.json").size)

        val list = contentListOf(harness.activity)!!
        val user = (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<ManageChatUserCell>()
            .single { "noisy_user" in textsOf(it) }
        assertTrue(list.longClickItem(user, list.getChildAdapterPosition(user)))
        harness.idleClock(500)
        harness.renderComposite(".amp/in/artifacts/nativedo/preferences-menu.png")
        clickMenuItem(latestItemOptionsMenu(harness.activity), "取消屏蔽")
        harness.await("the lift prompt") { (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true }
        assertTrue(site.requestBodiesFor("u/noisy_user/notification_level.json").isEmpty())
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.await("the unmute") { site.requestBodiesFor("u/noisy_user/notification_level.json").size == 1 }
        assertEquals("notification_level=normal", site.requestBodyFor("u/noisy_user/notification_level.json"))
        harness.idleClock(500)
        assertFalse("and the row is gone", "noisy_user" in rowTexts())
        clickRow("spam_user")
        harness.await("tap opens the ignored user's profile") { currentFragmentName(shell) == "ProfileFragment" }
        assertEquals(2, site.requestBodiesFor("u/spam_user/notification_level.json").size)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * 登录设备 lists `user_auth_tokens` with upstream's session rows. The failure modes: a revoke
     * sent without `token_id` (the site then signs out every session, this app's included), the
     * current session offered for sign-out (the site refuses it), and an IP drawn on screen.
     */
    @Test
    fun aDeviceIsSignedOutByItsOwnTokenAndTheCurrentOneIsNot() {
        site.serveResponse("u/baba/preferences/revoke-auth-token") {
            MockResponse().setHeader("Content-Type", "application/json").setBody("""{"success":"OK"}""")
        }
        val shell = bootToSettings()
        clickNamedRow("管理在哪里登录了 linux.do")
        harness.await("the devices screen") { currentFragmentName(shell) == "PreferencesFragment" }
        harness.await("its rows") { harness.layoutApp(); "Safari" in rowTexts() }
        harness.renderApp("preferences-devices")
        val before = rowTexts()
        println("preferences: devices = $before")
        assertTrue("other devices are listed", "Firefox" in before)
        assertFalse("no address reaches the screen", before.any { "203.0.113" in it || "198.51.100" in it })

        clickRow("Google Chrome")
        harness.idleClock(500)
        val current = ShadowDialog.getLatestDialog() as BottomSheet
        harness.renderComposite(".amp/in/artifacts/nativedo/preferences-current.png")
        val details = textsOf(current.window!!.decorView)
        assertTrue("Android 设备" in details && "当前设备" in details)
        assertFalse("退出这台设备" in details)
        current.dismiss()
        harness.idleClock(500)

        clickRow("Safari")
        harness.idleClock(500)
        val sheet = (ShadowDialog.getLatestDialog() as BottomSheet).window!!.decorView
        harness.renderComposite(".amp/in/artifacts/nativedo/preferences-other.png")
        assertTrue(textsOf(sheet).containsAll(listOf("Safari", "Mac", "macOS", "示例城市", "上次活动")))
        assertFalse(textsOf(sheet).any { "198.51.100" in it || "203.0.113" in it })
        viewsUnder(sheet).filterIsInstance<BottomSheet.BottomSheetCell>().single { "退出这台设备" in textsOf(it) }.performClick()
        harness.await("the sign-out prompt") { (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true }
        assertTrue(site.requestBodiesFor("u/baba/preferences/revoke-auth-token").isEmpty())
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.await("the revoke") { site.requestBodiesFor("u/baba/preferences/revoke-auth-token").size == 1 }
        assertEquals("exactly that device's token", "token_id=7002",
            site.requestBodyFor("u/baba/preferences/revoke-auth-token"))
        assertEquals("csrf-token-demo", site.csrfHeaderFor("u/baba/preferences/revoke-auth-token"))
        harness.layoutApp()
        assertFalse("and its row is gone", "Safari" in rowTexts())
        harness.idleClock(500)
        clickRow("Firefox")
        val other = (ShadowDialog.getLatestDialog() as BottomSheet).window!!.decorView
        viewsUnder(other).filterIsInstance<BottomSheet.BottomSheetCell>().single { "退出这台设备" in textsOf(it) }.performClick()
        container.sessionStore.save(container.sessionStore.snapshot()!!.copy(username = "another"))
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.idleClock(500)
        assertEquals(listOf("token_id=7002"), site.requestBodiesFor("u/baba/preferences/revoke-auth-token"))
        harness.assertNoTelegramSideEffects()
    }

    private fun rowTexts(): List<String> {
        val list = contentListOf(harness.activity) ?: throw AssertionError("no list")
        return (0 until list.childCount).flatMap { textsOf(list.getChildAt(it)) }
    }

    private fun typeIntoDialog(text: String) {
        harness.await("the username prompt") { (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true }
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val input = viewsUnder(dialog.window!!.decorView).filterIsInstance<android.widget.EditText>().first()
        input.setText(text)
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.idle()
    }

    private fun pickDialogItem(label: String) {
        harness.await("the $label choice") { (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true }
        harness.layoutApp()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val cell = viewsUnder(dialog.window!!.decorView)
            .filter { it is AlertDialog.AlertDialogCell || it is org.telegram.ui.Cells.RadioColorCell }
            .firstOrNull { label in textsOf(it) } ?: throw AssertionError("the dialog offers no $label")
        cell.performClick()
        harness.idle()
    }

    // ------------------------------------------------------------------ shell traversal

    private fun bootToSettings(): NativeDoActivity {
        val shell = harness.bootApp()
        harness.await("the topic list to load") { currentFragmentName(shell) == "TopicListFragment" }
        harness.drawApp()
        val tabs = viewsUnder(harness.activity.findViewById(android.R.id.content))
            .filterIsInstance<MainTabsLayout>().firstOrNull()
            ?: throw AssertionError("the shell shows no tab strip")
        val tab = tabs.getChildAt(2)
        val x = tab.x + tab.width / 2f
        val y = tab.y + tab.height / 2f
        for (action in intArrayOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(
                android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(), action, x, y, 0)
            tabs.dispatchTouchEvent(event)
            harness.idle()
        }
        harness.await("the settings screen") { currentFragmentName(shell) == "SettingsFragment" }
        harness.layoutApp()
        return shell
    }

    private fun currentFragmentName(shell: NativeDoActivity): String? = harness.visibleFragmentName()

    private fun textsOf(view: View): List<String> {
        val texts = viewsUnder(view)
        return texts.filterIsInstance<TextView>().map { it.text.toString() } +
            texts.filterIsInstance<org.telegram.ui.ActionBar.SimpleTextView>()
                .mapNotNull { it.text?.toString() } +
            texts.filterIsInstance<org.telegram.ui.Components.AnimatedTextView>()
                .mapNotNull { it.text?.toString() }
    }

    /** The switch row labelled [label] on the preference screen, as a cell. */
    private fun checkRow(label: String): TextCheckCell? {
        val list = contentListOf(harness.activity) ?: return null
        return (0 until list.childCount)
            .map { list.getChildAt(it) }
            .filterIsInstance<TextCheckCell>()
            .firstOrNull { label in textsOf(it) }
    }

    /** A tap on the row labelled [label], scrolling the list down when the row is below the fold. */
    private fun clickNamedRow(label: String) {
        harness.layoutApp()
        val list = contentListOf(harness.activity) ?: throw AssertionError("no list on the screen")
        fun find(): View? = (0 until list.childCount).map { list.getChildAt(it) }
            .firstOrNull { label in textsOf(it) }
        var child = find()
        if (child == null) {
            list.scrollToPosition((list.adapter?.itemCount ?: 1) - 1)
            harness.layoutApp()
            child = find()
        }
        val row = child ?: throw AssertionError("no $label row in " + (0 until list.childCount).flatMap { textsOf(list.getChildAt(it)) } + " on " + harness.visibleFragmentName())
        list.clickItem(row, list.getChildAdapterPosition(row))
        harness.idle()
    }

    private fun clickRow(label: String) = clickNamedRow(label)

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
}
