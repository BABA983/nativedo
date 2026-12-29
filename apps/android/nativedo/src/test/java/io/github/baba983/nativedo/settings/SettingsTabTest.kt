package io.github.baba983.nativedo.settings

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.network.DohSettings
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.textsOf
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.contentListOf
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Cells.SettingsSearchCell
import org.telegram.ui.Components.ProfileGooeyView
import org.telegram.ui.MainTabsLayout

/**
 * The settings tab.
 *
 * <p>The failure this pins: a reader has one place for what they change about the app, and the
 * account lives in it. The tab has to be this client's own screen - upstream's appearance page is
 * one row in, not the whole tab - built from upstream's cell styles, and leaving the account has to
 * actually leave it: the cookies the session is made of are gone before the login page opens, or
 * that page opens with the reader still signed in.</p>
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
internal class SettingsTabTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        site.start()
        site.serveFixture("u/baba/bookmarks.json", "user-bookmarks.json")
        site.serveFixture("u/baba.json", "user-profile.json")
        NativeDo.setContainerFactory { context ->
            site.authenticatedContainer(context).also { container = it }
        }
    }

    @After
    fun tearDown() {
        // FileProvider caches each authority's roots in a static map, and Robolectric gives every
        // test its own cache directory: without this, the second test that shares a file is refused.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
            .apply { isAccessible = true }
            .let { (it.get(null) as MutableMap<*, *>).clear() }
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi", shadows = [io.github.baba983.nativedo.search.SearchTest.ActiveIme::class])
    fun settingsSearchShowsLivePathsAndLocatesActionsWithoutRunningThem() {
        val shell = harness.bootApp()
        harness.await("the topic list") { currentFragmentName(shell) == "TopicListFragment" }
        DohSettings.setEnabled(harness.activity, false)
        tapTab(2)
        harness.await("settings") { currentFragmentName(shell) == "SettingsFragment" }
        harness.layoutApp()

        fun list() = checkNotNull(contentListOf(harness.activity))
        fun results() = viewsUnder(list()).filterIsInstance<SettingsSearchCell>()
        fun settleResults() {
            harness.layoutApp()
            harness.idleClock(600) // Let the header transition and removed rows settle.
            harness.layoutApp()
        }
        val settings = harness.visibleFragment() as SettingsFragment
        val bar = checkNotNull(settings.simpleActionBar)
        val avatar = viewsUnder(settings.fragmentView).filterIsInstance<ProfileGooeyView>().single()
        fun query(text: String) {
            if (!bar.isSearchFieldVisible) {
                tapCenter(viewsUnder(bar).single { it.contentDescription == "搜索设置" })
                settleResults()
                assertTrue("the search button opens the editor", bar.isSearchFieldVisible)
                assertTrue("the editor takes focus on opening", bar.searchField.isFocused)
            }
            bar.setSearchFieldText(text)
            settleResults()
        }
        fun select(label: String) {
            val cell = results().single { label in textsOf(it) }
            list().clickItem(cell, list().getChildAdapterPosition(cell))
            settleResults()
        }

        harness.renderApp("settings-search-start")
        for (word in listOf("linux", "linux.do settings search across the entire title bar")) {
            query(word)
            assertFalse(avatar.isShown)
            assertEquals(word, bar.searchField.text.toString())
            if (word == "linux") assertTrue(results().isNotEmpty())
            harness.renderApp(if (word == "linux") "settings-search-linux" else "settings-search-long")
            val clear = org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.ClearButton)
            tapCenter(viewsUnder(bar).single { it.contentDescription == clear && it.isShown })
            settleResults()
            assertEquals("", bar.searchField.text.toString())
            assertTrue(bar.isSearchFieldVisible && bar.searchField.isFocused)
            assertTrue(results().isEmpty() && "外观" in rowTexts())
        }
        harness.renderApp("settings-search-cleared")
        tapCenter(bar.backButton)
        settleResults()
        assertSame(settings, harness.visibleFragment())
        assertFalse(bar.isSearchFieldVisible || bar.searchField.isFocused)
        assertTrue(avatar.isShown)
        query("d")
        val editor = bar.searchField
        assertTrue("the first result refresh keeps keyboard focus", editor.isFocused)
        editor.append("oh")
        settleResults()
        assertEquals("doh", editor.text.toString())
        assertEquals(listOf("DoH 解析", "DoH 服务商"), results().map { textsOf(it).first() })
        query("清除 DNS 缓存")
        assertTrue("disabled DoH hides its actions", results().isEmpty())
        assertTrue("there is an empty state", "未找到相关设置" in rowTexts())
        harness.renderApp("settings-search-empty")
        query(" doh ")
        assertEquals(listOf("DoH 解析", "DoH 服务商"), results().map { textsOf(it).first() })
        assertTrue(results().all { "设置 > 网络" in textsOf(it) })
        harness.renderApp("settings-search-network")
        val ime = editor.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)!!
        val keyboard = org.robolectric.Shadows.shadowOf(ime)
        ime.showSoftInput(editor, 0)
        val rows = list()
        val down = android.os.SystemClock.uptimeMillis()
        fun touch(action: Int, elapsed: Long, y: Float) {
            val event = MotionEvent.obtain(down, down + elapsed, action, rows.width / 2f, rows.height * y, 0)
            rows.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 0, .8f)
        assertTrue(keyboard.isSoftInputVisible)
        touch(MotionEvent.ACTION_MOVE, 16, .5f)
        touch(MotionEvent.ACTION_CANCEL, 32, .5f)
        assertFalse("dragging even a short result list hides the keyboard", keyboard.isSoftInputVisible)
        assertEquals(" doh ", editor.text.toString())
        ime.showSoftInput(editor, 0)
        editor.setText("")
        settleResults()
        assertTrue("refreshing results keeps the keyboard", keyboard.isSoftInputVisible)
        assertFalse(list().canScrollVertically(-1))
        assertTrue(results().isEmpty() && "外观" in rowTexts())
        assertFalse(settings.onBackPressed(false))
        assertTrue(editor.isFocused)
        back()
        settleResults()
        assertSame(settings, harness.visibleFragment())
        assertFalse(bar.isSearchFieldVisible)
        assertFalse(editor.isFocused)
        assertTrue(avatar.isShown && !list().canScrollVertically(-1))
        harness.renderApp("settings-search-restored")
        query("doh")
        select("DoH 解析")
        assertFalse("locating a switch does not toggle it", DohSettings.isEnabled(harness.activity))
        assertTrue(results().isEmpty() && "DoH 解析" in rowTexts())

        query("账号")
        val before = ShadowDialog.getLatestDialog()
        select("退出登录")
        assertSame("locating logout does not even ask to sign out", before, ShadowDialog.getLatestDialog())
        assertTrue(container.cookieJar.hasAuthenticatedCookies())
        assertTrue(results().isEmpty() && "退出登录" in rowTexts())
        harness.renderApp("settings-search-located")
        query("夜间模式")
        assertTrue("设置 > 外观" in textsOf(results().single()))
        select("主题")
        harness.await("the appearance subpage") { currentFragmentName(shell) == "AppearanceFragment" }
        back()
        harness.await("settings again") { currentFragmentName(shell) == "SettingsFragment" }

        query("账号")
        assertTrue(results().any { "退出登录" in textsOf(it) })
        site.serveResponse("session/current.json") {
            okhttp3.mockwebserver.MockResponse().setResponseCode(401)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error_type":"not_logged_in","errors":["expired"]}""")
        }
        kotlinx.coroutines.runBlocking { runCatching { container.discourseApiClient.fetchCurrentUser() } }
        harness.await("the same query to reflect expiry") {
            harness.layoutApp()
            results().any { "登录 linux.do" in textsOf(it) }
        }
        assertFalse(results().any { "退出登录" in textsOf(it) || "打开验证页" in textsOf(it) })
        harness.renderApp("settings-search-expired")
        query("")
        assertTrue(results().isEmpty() && "外观" in rowTexts())
        assertNoWrites()
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun sessionDiagnosticsCanBeSharedAfterExpiryWithoutSharingCredentialsOrBodies() {
        val shell = harness.bootApp()
        harness.await("the topic list") { currentFragmentName(shell) == "TopicListFragment" }
        tapTab(2)
        harness.await("settings") { currentFragmentName(shell) == "SettingsFragment" }
        clickNamedRow("诊断")
        harness.await("diagnostics") { currentFragmentName(shell) == "DiagnosticsFragment" }
        harness.layoutApp()
        harness.renderApp("diagnostics-off")

        fun recording() = viewsUnder(checkNotNull(contentListOf(harness.activity)))
            .filterIsInstance<org.telegram.ui.Cells.TextCheckCell>().single().isChecked
        clickNamedRow("记录会话诊断")
        confirmButton(ShadowDialog.getLatestDialog() as AlertDialog, "取消")
        harness.layoutApp()
        assertFalse(recording())

        // Before consent, even a real request leaves no recorded event in the export.
        kotlinx.coroutines.runBlocking { runCatching { container.discourseApiClient.fetchCurrentUser() } }
        clickNamedRow("分享诊断日志")
        val empty = sharedDiagnosticFiles()
        assertFalse("recording is opt-in", empty.values.any { it.contains("event=") })

        clickNamedRow("记录会话诊断")
        val consent = ShadowDialog.getLatestDialog() as AlertDialog
        confirmButton(consent, "开启")
        harness.layoutApp()
        assertTrue(recording())
        harness.idleClock(400)
        harness.renderApp("diagnostics-on")

        site.serveResponse("session/current.json") {
            okhttp3.mockwebserver.MockResponse().setResponseCode(401)
                .setHeader("Content-Type", "application/json")
                .setHeader("Set-Cookie", "_t=PRIVATE-COOKIE-MARKER; Path=/; HttpOnly")
                .setBody("""{"error_type":"not_logged_in","errors":["PRIVATE-BODY-MARKER"]}""")
        }
        kotlinx.coroutines.runBlocking { runCatching { container.discourseApiClient.fetchCurrentUser() } }
        harness.await("the session to expire") {
            container.sessionCoordinator.sessionState.value is io.github.baba983.nativedo.core.session.AppSessionState.Expired
        }
        back()
        harness.await("settings after expiry") { currentFragmentName(shell) == "SettingsFragment" }
        clickNamedRow("诊断")
        harness.await("diagnostics still accessible after expiry") {
            currentFragmentName(shell) == "DiagnosticsFragment"
        }
        harness.renderApp("diagnostics-expired")
        clickNamedRow("分享诊断日志")
        val files = sharedDiagnosticFiles()
        assertTrue("the archive has build metadata", files.containsKey("build.txt"))
        val events = files.filterKeys { it.endsWith(".log") }.values.joinToString("\n")
        assertTrue("the classified HTTP failure is recorded", events.contains("status=401"))
        assertTrue("the server logout reason is distinguishable", events.contains("expired_ServerLoggedOut"))
        for (secret in listOf("PRIVATE-COOKIE-MARKER", "PRIVATE-BODY-MARKER", "session-token", "forum-session", site.baseUrl)) {
            assertFalse("the archive excludes $secret", files.values.any { it.contains(secret) })
        }

        clickNamedRow("记录会话诊断") // Stop; exporting does not implicitly re-enable it.
        clickNamedRow("清除诊断日志")
        confirmButton(ShadowDialog.getLatestDialog() as AlertDialog, "清除")
        harness.awaitNote("日志已清除")
        clickNamedRow("分享诊断日志")
        assertFalse("clear removes the recorded events", sharedDiagnosticFiles().values.any { it.contains("event=") })
        harness.assertNoTelegramSideEffects()
    }

    private fun sharedDiagnosticFiles(): Map<String, String> {
        var chooser: android.content.Intent? = null
        harness.await("the system share chooser") {
            chooser = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
            chooser != null
        }
        assertEquals(android.content.Intent.ACTION_CHOOSER, chooser!!.action)
        val send = chooser!!.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals(android.content.Intent.ACTION_SEND, send.action)
        assertEquals("application/zip", send.type)
        assertTrue("the receiver gets a temporary read grant",
            send.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = send.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)!!
        assertEquals("content", uri.scheme)
        assertEquals("${harness.context.packageName}.provider", uri.authority)
        return java.util.zip.ZipInputStream(harness.context.contentResolver.openInputStream(uri)).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readBytes().toString(Charsets.UTF_8))
                }
            }
        }
    }

    /**
     * The failure this pins: an update reaches the system installer only as the exact APK the release
     * published. A download whose SHA-256 differs from `update.json` is refused and deleted instead of
     * installed, and the matching one is handed over through this app's FileProvider with a read
     * grant, byte for byte.
     */
    @Test
    fun anUpdateReachesTheInstallerOnlyWhenItsChecksumMatchesTheRelease() {
        val published = ByteArray(200_000) { (it * 31 + 7).toByte() }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(published)
            .joinToString("") { "%02x".format(it) }
        var served = published.copyOf().also { it[100_000] = (it[100_000] + 1).toByte() }
        site.serveResponse("update.json") {
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"versionCode":999999,"versionName":"9.9.9","notes":"### 新功能\n* 外观页 in #1",""" +
                    """"notesHtml":"<h3 dir=\"auto\">新功能</h3>\n<ul dir=\"auto\">\n<li>外观页 in """ +
                    """<a href=\"https://github.com/BABA983/nativedo/pull/1\">#1</a></li>\n</ul>","apks":""" +
                    """{"mips":{"url":"${site.url("wrong.apk")}","sha256":"00"},""" +
                    """"universal":{"url":"${site.url("nativedo-9.9.9-universal.apk")}","sha256":"$sha"}}}""",
            )
        }
        site.serveResponse("nativedo-9.9.9-universal.apk") {
            okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(served))
        }

        val shell = harness.bootApp()
        harness.await("the topic list") { currentFragmentName(shell) == "TopicListFragment" }
        tapTab(2)
        harness.await("settings") { currentFragmentName(shell) == "SettingsFragment" }
        io.github.baba983.nativedo.update.AppUpdates.feedUrl = site.url("update.json")
        io.github.baba983.nativedo.update.AppUpdates.enabled = true
        try {
            fun offerUpdate() {
                clickNamedRow("检查更新")
                harness.await("the update offer") {
                    val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
                    dialog != null && dialog.isShowing && "发现新版本 9.9.9" in dialogTexts(dialog)
                }
                val offer = ShadowDialog.getLatestDialog() as AlertDialog
                // The notes arrive as GitHub rendered them: headings and links, not their markup.
                val notes = viewsUnder(offer.window!!.decorView).filterIsInstance<TextView>()
                    .single { "外观页" in it.text }
                assertFalse("no markup or raw Markdown leaks into the dialog",
                    "<" in notes.text || "###" in notes.text)
                assertTrue("the heading and the item both read", "新功能" in notes.text && "外观页 in #1" in notes.text)
                val links = (notes.text as android.text.Spanned)
                    .getSpans(0, notes.text.length, android.text.style.URLSpan::class.java)
                assertEquals("the PR reference stays a link", listOf("https://github.com/BABA983/nativedo/pull/1"),
                    links.map { it.url })
                harness.renderComposite(".amp/in/artifacts/nativedo/update-offer.png")
                confirmButton(offer, "更新")
            }

            offerUpdate()
            harness.await("the refused download") {
                val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
                dialog != null && "更新失败" in dialogTexts(dialog)
            }
            assertNull("a corrupted APK never reaches the installer",
                org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity)
            assertFalse("and is not left in the cache",
                java.io.File(harness.context.cacheDir, "updates/nativedo-9.9.9.apk").exists())
            confirmButton(ShadowDialog.getLatestDialog() as AlertDialog, "好")

            served = published
            offerUpdate()
            var install: android.content.Intent? = null
            harness.await("the system installer") {
                install = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
                install != null
            }
            assertEquals(android.content.Intent.ACTION_VIEW, install!!.action)
            assertEquals("application/vnd.android.package-archive", install!!.type)
            assertTrue("the installer gets a temporary read grant",
                install!!.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals("${harness.context.packageName}.provider", install!!.data!!.authority)
            val bytes = harness.context.contentResolver.openInputStream(install!!.data!!)!!.use { it.readBytes() }
            assertTrue("the installer reads exactly the published APK", bytes.contentEquals(published))
        } finally {
            io.github.baba983.nativedo.update.AppUpdates.enabled = false
            io.github.baba983.nativedo.update.AppUpdates.feedUrl =
                io.github.baba983.nativedo.update.AppUpdates.DEFAULT_FEED
        }
        harness.assertNoTelegramSideEffects()
    }

    /** Failure modes: no way out of a slow download; a cancelled one still installs, or reports a failure. */
    @Test
    fun aRunningUpdateDownloadCanBeCancelled() {
        val release = java.util.concurrent.CountDownLatch(1)
        site.serveResponse("update.json") {
            release.await(15, java.util.concurrent.TimeUnit.SECONDS)
            okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"versionCode":999999,"versionName":"9.9.9","notes":"慢","apks":{"universal":""" +
                    """{"url":"${site.url("slow.apk")}","sha256":"00"}}}""",
            )
        }
        site.serveResponse("slow.apk") {
            okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(ByteArray(400_000)))
                .throttleBody(20_000, 200, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        val shell = harness.bootApp()
        harness.await("the topic list") { currentFragmentName(shell) == "TopicListFragment" }
        tapTab(2)
        harness.await("settings") { currentFragmentName(shell) == "SettingsFragment" }
        io.github.baba983.nativedo.update.AppUpdates.feedUrl = site.url("update.json")
        io.github.baba983.nativedo.update.AppUpdates.enabled = true
        try {
            clickNamedRow("检查更新")
            harness.await("one pending check") { "update.json" in site.requestPaths }
            // Move the row clear of the floating tab bar before checking its visible value.
            contentListOf(harness.activity)!!.scrollBy(0, org.telegram.messenger.AndroidUtilities.dp(160f))
            harness.layoutApp()
            harness.idleClock(450)
            assertTrue("检查中…" in rowTexts())
            harness.renderApp("settings-update-checking")
            clickNamedRow("检查更新")
            release.countDown()
            harness.await("the update offer") {
                val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
                dialog != null && dialog.isShowing && "发现新版本 9.9.9" in dialogTexts(dialog)
            }
            assertEquals(1, site.requestPaths.count { it == "update.json" })
            confirmButton(ShadowDialog.getLatestDialog() as AlertDialog, "更新")
            harness.await("the download") { site.requestPaths.any { it == "slow.apk" } }
            val downloading = ShadowDialog.getLatestDialog() as AlertDialog
            val settings = currentFragment(shell) as SettingsFragment
            settings.onPause()
            harness.idleClock(250)
            settings.onResume()
            assertTrue("backgrounding is not cancellation", downloading.isShowing)
            assertEquals(1, site.requestPaths.count { it == "slow.apk" })
            harness.renderComposite(".amp/in/artifacts/nativedo/update-downloading.png")
            confirmButton(downloading, "取消")
            harness.await("the dialog closed") { !downloading.isShowing }
            Thread.sleep(1_500)
            harness.idleClock(500)
            assertSame("nothing is said about a download the reader stopped",
                downloading, ShadowDialog.getLatestDialog())
            assertNull(org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity)
            assertFalse("the partial file is not kept",
                java.io.File(harness.context.cacheDir, "updates/nativedo-9.9.9.apk").exists())

            clickNamedRow("检查更新")
            harness.await("another offer") {
                val offer = ShadowDialog.getLatestDialog() as? AlertDialog
                offer != null && offer.isShowing && "发现新版本 9.9.9" in dialogTexts(offer)
            }
            confirmButton(ShadowDialog.getLatestDialog() as AlertDialog, "更新")
            harness.await("another download") { site.requestPaths.count { it == "slow.apk" } == 2 }
            val second = ShadowDialog.getLatestDialog() as AlertDialog
            settings.clearViews()
            harness.await("removing the page closes its progress window") { !second.isShowing }
            assertNull(org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity)
        } finally {
            release.countDown()
            io.github.baba983.nativedo.update.AppUpdates.enabled = false
            io.github.baba983.nativedo.update.AppUpdates.feedUrl =
                io.github.baba983.nativedo.update.AppUpdates.DEFAULT_FEED
        }
    }

    @Test
    fun theTabIsOurOwnScreenAndItsRowsOpenTheThingsTheyName() {
        val shell = harness.bootApp()
        harness.await("the topic list to load") { currentFragmentName(shell) == "TopicListFragment" }

        tapTab(2)
        harness.await("the settings screen") { currentFragmentName(shell) == "SettingsFragment" }
        harness.layoutApp()
        harness.drawApp()
        val rows = rowTextsAcrossTheList()
        println("settings: rows = $rows")
        assertTrue("the settings tab is this client's own screen", "外观" in rows)
        assertTrue("and it carries the appearance entry", "主题" in rows)
        assertFalse("书签 and 私信 live on the profile and the 消息 tab, not here", "书签" in rows || "私信" in rows)
        assertTrue("with the account the session belongs to", rows.any { it.startsWith("@baba") })
        assertTrue("and the in-app link choice", "在应用内打开链接" in rows)
        // The session fixture has no avatar URL; its header must still draw initials, not a hole.
        val avatar = viewsUnder(harness.activity.findViewById(android.R.id.content))
            .filterIsInstance<org.telegram.ui.Components.BackupImageView>().first()
        val picture = android.graphics.Bitmap.createBitmap(avatar.width, avatar.height, android.graphics.Bitmap.Config.ARGB_8888)
        avatar.draw(android.graphics.Canvas(picture))
        assertTrue("an account without an avatar URL has a visible fallback",
            android.graphics.Color.alpha(picture.getPixel(picture.width / 2, picture.height / 2)) > 0)
        harness.renderApp("settings")
        harness.assertNoTelegramSideEffects()

        val settingsList = checkNotNull(contentListOf(shell))
        settingsList.scrollBy(0, settingsList.height * 5)
        harness.idleClock(500)
        harness.renderApp("settings-end")
        assertFalse(settingsList.canScrollVertically(1))
        val footer = settingsList.findViewHolderForAdapterPosition(settingsList.adapter!!.itemCount - 1)!!.itemView
        val tabs = viewsUnder(shell.findViewById(android.R.id.content)).filterIsInstance<MainTabsLayout>().single()
        val tabBounds = android.graphics.Rect()
        assertTrue(tabs.getGlobalVisibleRect(tabBounds))
        val update = (0 until settingsList.childCount).map { settingsList.getChildAt(it) }
            .single { "检查更新" in textsOf(it) }
        for (row in listOf(footer, update)) {
            val bounds = android.graphics.Rect()
            assertTrue(row.getGlobalVisibleRect(bounds))
            assertEquals(row.height, bounds.height())
            assertTrue("$bounds overlaps $tabBounds", bounds.bottom <= tabBounds.top)
        }

        clickNamedRow("主题")
        harness.await("the appearance page") { currentFragmentName(shell) == "AppearanceFragment" }
        harness.layoutApp()
        harness.drawApp()
        val appearance = viewsUnder(harness.activity.findViewById(android.R.id.content))
        assertTrue("the page lists the built-in themes",
            appearance.any { it is org.telegram.ui.Cells.ThemesHorizontalListCell && it.adapter!!.itemCount >= 4 })
        assertTrue("and the night-mode entry", "自动夜间模式" in rowTextsAcrossTheList())
        // Picking a theme rebuilds the settings list underneath, detached from the activity; the
        // device crash was that rebuild reading its local choices through a null context.
        val themes = viewsUnder(harness.activity.findViewById(android.R.id.content))
            .filterIsInstance<org.telegram.ui.Cells.ThemesHorizontalListCell>().single()
        val before = org.telegram.ui.ActionBar.Theme.getCurrentTheme()
        themes.selectTheme(org.telegram.ui.ActionBar.Theme.getTheme("Day"), themes.getChildAt(1))
        repeat(3) { harness.idle(); harness.layoutApp(); harness.drawApp() }
        assertEquals("the pick applies", "Day", org.telegram.ui.ActionBar.Theme.getCurrentTheme().getKey())
        themes.selectTheme(before, themes.getChildAt(0))
        repeat(3) { harness.idle(); harness.layoutApp(); harness.drawApp() }
        val theme = org.telegram.ui.ActionBar.Theme.getCurrentTheme()
        assertEquals("a first run starts on linux.do's gold, not Telegram blue",
            if (theme.isDark()) 0xFFFFB003.toInt() else 0xFFB57F00.toInt(),
            theme.getAccent(false)!!.accentColor)

        // Chat background: a colour, then the reader's own photo, then the theme's default again,
        // each stored on the device only (the closing side-effect check covers all three).
        viewsUnder(harness.activity.findViewById(android.R.id.content))
            .single { it.contentDescription == "纯色背景：米黄" }.performClick()
        harness.layoutApp()
        val colour = org.telegram.ui.ActionBar.Theme.getActiveTheme().overrideWallpaper
        assertTrue("a swatch stores a solid background", colour != null && colour.isColor)
        assertEquals("of the swatch's own colour", 0xFFF5EBD7.toInt(), colour!!.color)
        harness.renderApp("settings-theme")

        clickNamedRow("从相册选择图片")
        val picked = java.io.File(harness.context.cacheDir, "picked.png")
        val source = android.graphics.Bitmap.createBitmap(300, 600, android.graphics.Bitmap.Config.ARGB_8888)
        source.eraseColor(0xFF3366AA.toInt())
        java.io.FileOutputStream(picked).use { source.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        (currentFragment(shell) as AppearanceFragment).onActivityResultFragment(
            0x4e44, android.app.Activity.RESULT_OK,
            android.content.Intent().setData(android.net.Uri.fromFile(picked)))
        harness.await("the photo background") {
            val info = org.telegram.ui.ActionBar.Theme.getActiveTheme().overrideWallpaper
            info != null && !info.isColor && info.fileName.isNotEmpty()
        }
        val stored = org.telegram.utils.wallpaper.WallpaperFiles.userPicture(
            org.telegram.ui.ActionBar.Theme.getActiveTheme().overrideWallpaper.fileName)
        val pixel = android.graphics.BitmapFactory.decodeFile(stored.path).let { it.getPixel(it.width / 2, it.height / 2) }
        assertTrue("the stored background is the picked photo",
            Math.abs(android.graphics.Color.blue(pixel) - 0xAA) < 8 && Math.abs(android.graphics.Color.red(pixel) - 0x33) < 8)
        harness.await("the row to say it is in use") { "使用中" in rowTextsAcrossTheList() }

        viewsUnder(harness.activity.findViewById(android.R.id.content))
            .single { it.contentDescription == "默认背景" }.performClick()
        assertNull("default clears the stored background",
            org.telegram.ui.ActionBar.Theme.getActiveTheme().overrideWallpaper)
        assertFalse("and deletes the photo it held", stored.exists())
        clickNamedRow("自动夜间模式")
        harness.await("upstream's night-mode page") { currentFragmentName(shell) == "ThemeActivity" }
        back()
        harness.await("back on the appearance page") { currentFragmentName(shell) == "AppearanceFragment" }
        harness.assertNoTelegramSideEffects()

        back()
        harness.await("back on the settings screen") { currentFragmentName(shell) == "SettingsFragment" }
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The network section's DoH rows: the switch stores the reader's choice where the DNS
     * delegate reads it, and the provider row offers the catalogue and stores the pick. The
     * failure: a switch painted on but wired to nothing, so native lookups keep using the
     * system resolver while the screen claims otherwise.
     */
    @Test
    fun theDohRowsStoreTheSwitchAndTheProvider() {
        val shell = harness.bootApp()
        harness.await("the topic list to load") { currentFragmentName(shell) == "TopicListFragment" }
        try {
            DohSettings.setEnabled(harness.activity, false)
            DohSettings.setProvider(
                harness.activity,
                DohSettings.PROVIDERS.first { it.id == "dnspod" },
            )

            tapTab(2)
            harness.await("the settings screen") { currentFragmentName(shell) == "SettingsFragment" }
            harness.layoutApp()
            assertTrue("the network section carries the DoH switch", hasRow("DoH 解析"))
            assertTrue("and the provider row", hasRow("DoH 服务商"))
            assertTrue("and the IP family row", hasRow("IP 协议"))
            assertFalse("no race while disabled", hasRow("重新优选节点"))
            assertFalse(
                "DoH starts off",
                DohSettings.isEnabled(harness.activity),
            )

            clickNamedRow("DoH 解析")
            harness.await("the switch to store off->on") {
                DohSettings.isEnabled(harness.activity)
            }
            assertTrue(hasRow("自动优选节点"))
            assertTrue(hasRow("清除 DNS 缓存"))
            assertFalse("DoH alone never starts an edge race", hasRow("重新优选节点"))

            clickNamedRow("DoH 服务商")
            val picker = ShadowDialog.getLatestDialog() as? AlertDialog
                ?: throw AssertionError("choosing a provider asked nothing")
            val offered = dialogTexts(picker)
            println("settings: doh providers = $offered")
            assertTrue("the picker offers DNSPod", "DNSPod" in offered)
            assertTrue("and Cloudflare", "Cloudflare" in offered)
            val cloudflare = viewsUnder(picker.window!!.decorView)
                .filterIsInstance<TextView>()
                .firstOrNull { it.text.toString() == "Cloudflare" }
                ?: throw AssertionError("the picker has no Cloudflare row")
            var clickable: View? = cloudflare
            while (clickable != null && !clickable.isClickable) {
                clickable = clickable.parent as? View
            }
            (clickable ?: cloudflare).performClick()
            harness.idle()
            assertEquals(
                "the picked provider is the stored one",
                "cloudflare",
                DohSettings.provider(harness.activity).id,
            )
            harness.layoutApp()
            harness.renderApp("settings-doh")
            harness.assertNoTelegramSideEffects()
        } finally {
            DohSettings.setEnabled(harness.activity, false)
            DohSettings.setProvider(
                harness.activity,
                DohSettings.PROVIDERS.first { it.id == "dnspod" },
            )
        }
    }

    @Test
    fun browserAuthorizationFromSettingsOpensTheSystemBrowser() {
        val shell = harness.bootApp()
        harness.await("the topic list") { currentFragmentName(shell) == "TopicListFragment" }
        tapTab(2)
        harness.await("settings") { currentFragmentName(shell) == "SettingsFragment" }
        clickNamedRow("浏览器授权登录")
        val shadow = org.robolectric.Shadows.shadowOf(harness.activity)
        harness.await("the browser intent") { shadow.peekNextStartedActivity() != null }
        val uri = checkNotNull(shadow.nextStartedActivity.data)
        assertEquals("/user-api-key/new", uri.path)
        assertTrue(uri.getQueryParameter("nonce") == checkNotNull(container.deviceKeyStore.loadPendingBrowserNonce()))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun customDohNodesUseTheThemedMultilineEditorAndSaveOnlyOnConfirmation() {
        val shell = harness.bootApp()
        harness.await("the topic list") { currentFragmentName(shell) == "TopicListFragment" }
        val original = DohSettings.customNodes(shell)
        try {
            DohSettings.setEnabled(shell, true)
            DohSettings.setEdgeEnabled(shell, true)
            DohSettings.setCustomNodes(shell, listOf("192.0.2.1", "edge.example"))
            tapTab(2)
            harness.await("settings") { currentFragmentName(shell) == "SettingsFragment" }
            clickNamedRow("自定义节点")
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            val input = viewsUnder(dialog.window!!.decorView)
                .filterIsInstance<org.telegram.ui.Components.AlertsCreator.ThemedCursorEditText>().single()
            assertTrue(input.inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0)
            assertEquals("192.0.2.1\nedge.example", input.text.toString())
            assertEquals(input.length(), input.selectionStart)
            input.setText("192.0.2.2, edge.example\n192.0.2.3")
            assertEquals("192.0.2.1", DohSettings.customNodes(shell).first())
            harness.idleClock(400)
            harness.renderComposite(".amp/in/artifacts/nativedo/settings-doh-nodes.png")
            confirmButton(dialog, "保存")
            assertEquals(listOf("192.0.2.2", "edge.example", "192.0.2.3"), DohSettings.customNodes(shell))
            harness.assertNoTelegramSideEffects()
        } finally {
            DohSettings.setEnabled(shell, false)
            DohSettings.setEdgeEnabled(shell, false)
            DohSettings.setCustomNodes(shell, original)
        }
    }

    @Test
    fun leavingTheAccountClearsTheSessionBeforeTheLoginPageOpens() {
        val shell = harness.bootApp()
        harness.await("the topic list to load") { currentFragmentName(shell) == "TopicListFragment" }
        tapTab(2)
        harness.await("the settings screen") { currentFragmentName(shell) == "SettingsFragment" }
        harness.layoutApp()
        assertTrue("the reader is signed in to start with", container.cookieJar.hasAuthenticatedCookies())

        clickNamedRow("退出登录")
        val confirm = ShadowDialog.getLatestDialog() as? AlertDialog
            ?: throw AssertionError("leaving the account asked nothing")
        println("settings: the dialog says " + dialogTexts(confirm))
        confirmButton(confirm, "退出登录")

        harness.await("the login screen") { currentFragmentName(shell) == "LoginWebViewFragment" }
        assertFalse(
            "the cookies the session was made of are gone",
            container.cookieJar.hasAuthenticatedCookies(),
        )
        assertEquals(
            "the signed-out account is not remembered either",
            null,
            container.sessionStore.snapshot(),
        )
        harness.layoutApp()
        assertTrue(
            "the tab shell left with the session",
            viewsUnder(harness.activity.findViewById(android.R.id.content)).none { it is MainTabsLayout },
        )
        harness.renderApp("settings-signed-out")
        harness.assertNoTelegramSideEffects()
    }

    /** Returning from another screen must retain the verification page, not rebuild its menu and WebView. */
    @Test
    fun returningToVerificationRetainsItsPageAndSingleFinishButton() {
        val shell = openVerificationFromSettings()
        val fragment = currentFragment(shell) as org.telegram.ui.ActionBar.BaseFragment
        assertFalse(viewsUnder(fragment.fragmentView).any {
            it.contentDescription == "浏览器授权登录" || it.contentDescription == "使用设备码登录"
        })
        val web = verificationWebView()
        shell.present(io.github.baba983.nativedo.settings.SettingsFragment())
        harness.await("settings above verification") { currentFragmentName(shell) == "SettingsFragment" }
        harness.idleClock(600)
        harness.layoutApp()
        val settings = currentFragment(shell) as SettingsFragment
        val bar = checkNotNull(settings.simpleActionBar)
        tapCenter(viewsUnder(bar).single { it.contentDescription == "搜索设置" })
        harness.await("the standalone search editor") { bar.isSearchFieldVisible && bar.searchField.isFocused }
        val editor = bar.searchField
        editor.setText("doh")
        harness.layoutApp()
        harness.idleClock(400)
        assertFalse(settings.onBackPressed(false))
        assertEquals("doh", editor.text.toString())
        assertTrue(editor.isFocused)
        harness.renderApp("settings-standalone-search-preview")
        back()
        harness.idleClock(500)
        harness.layoutApp()
        assertSame(settings, currentFragment(shell))
        assertTrue(editor.text.isNullOrEmpty())
        assertFalse(editor.isFocused)
        assertTrue(settings.onBackPressed(false))
        harness.renderApp("settings-standalone-search-cleared")
        back()
        harness.await("return to verification") { currentFragment(shell) === fragment }
        harness.layoutApp()
        assertTrue("navigation retains the page and its history", web === verificationWebView())
        assertEquals("the verification page has one explicit finish button", 1,
            viewsUnder(fragment.actionBar).filterIsInstance<org.telegram.ui.ActionBar.ActionBarMenuItem>()
                .count { "完成验证" in viewsUnder(it).filterIsInstance<TextView>().map { text -> text.text.toString() } })
        assertNoWrites()
        harness.assertNoTelegramSideEffects()
    }

    /** Existing auth must not auto-close recovery or turn Back into a successful completion. */
    @Test
    fun verificationKeepsTheSessionAndCancelDoesNotCompleteItEvenWithHistory() {
        val shell = openVerificationFromSettings()
        val identity = container.sessionStore.snapshot()
        val generation = container.sessionCoordinator.currentRequestContext()
        val cookies = container.cookieJar.requestCookieHeader(site.baseUrl.toHttpUrl())
        val draftKey = io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey(site.baseUrl, "baba", 101)
        val readKey = io.github.baba983.nativedo.feature.topic.data.TopicReadPositionKey(site.baseUrl, "baba", 101)
        val draft = io.github.baba983.nativedo.feature.topic.data.TopicReplyDraft("kept draft", 7)
        container.topicReplyDraftStore.save(draftKey, draft)
        container.topicReadPositionStore.save(readKey, 19)
        val web = verificationWebView()
        finishWebPage(web, site.baseUrl)
        harness.idleClock(12_000)
        assertEquals("existing cookies leave the page visible", "LoginWebViewFragment", currentFragmentName(shell))
        assertEquals("page load is not session recovery", generation, container.sessionCoordinator.currentRequestContext())
        org.robolectric.Shadows.shadowOf(web).setCanGoBack(true)
        back()
        harness.await("cancel back to settings") { currentFragmentName(shell) == "SettingsFragment" }
        assertEquals(identity, container.sessionStore.snapshot())
        assertEquals(cookies, container.cookieJar.requestCookieHeader(site.baseUrl.toHttpUrl()))
        assertEquals(draft, container.topicReplyDraftStore.load(draftKey))
        assertEquals(19, container.topicReadPositionStore.load(readKey))
        assertEquals(generation, container.sessionCoordinator.currentRequestContext())
        assertNoWrites()
        harness.assertNoTelegramSideEffects()
    }

    /** A late DOM callback after cancellation must not announce recovery or replace the stack. */
    @Test
    fun cancelDuringExplicitCompletionDiscardsTheLateResult() {
        val shell = openVerificationFromSettings()
        val generation = container.sessionCoordinator.currentRequestContext()
        val web = verificationWebView()
        finishWebPage(web, site.baseUrl)
        completeVerification(shell)
        val callback = org.robolectric.Shadows.shadowOf(web).lastEvaluatedJavascriptCallback
            ?: throw AssertionError("completion never asked the page for identity")
        back()
        harness.await("cancel the in-flight completion") { currentFragmentName(shell) == "SettingsFragment" }
        callback.onReceiveValue(org.json.JSONObject.quote("""{"username":"baba","name":"Baba"}"""))
        harness.idle()
        assertEquals("SettingsFragment", currentFragmentName(shell))
        assertEquals("a cancelled completion cannot publish recovery", generation,
            container.sessionCoordinator.currentRequestContext())
        assertNoWrites()
        harness.assertNoTelegramSideEffects()
    }

    /** Failure and external navigation cannot complete; an explicit same-origin finish only syncs. */
    @Test
    fun onlyAnExplicitFinishOnALoadedSitePageSyncsWithoutAWriteProbe() {
        val shell = openVerificationFromSettings()
        val web = verificationWebView()
        val generation = container.sessionCoordinator.currentRequestContext()
        val client = org.robolectric.Shadows.shadowOf(web).webViewClient
        web.loadUrl(site.baseUrl)
        client.onPageStarted(web, site.baseUrl, null)
        client.onReceivedHttpError(web, object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(site.baseUrl)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }, android.webkit.WebResourceResponse("text/html", "UTF-8", 403, "Forbidden", emptyMap(), null))
        client.onPageFinished(web, site.baseUrl)
        completeVerification(shell)
        assertEquals("a failed page cannot complete", generation, container.sessionCoordinator.currentRequestContext())
        assertEquals("the challenge page stays available", View.VISIBLE, web.visibility)
        finishWebPage(web, "https://example.org/oauth")
        completeVerification(shell)
        assertEquals("neither can an external page", generation, container.sessionCoordinator.currentRequestContext())

        finishWebPage(web, site.baseUrl)
        android.webkit.CookieManager.getInstance().setCookie(site.baseUrl, "cf_clearance=renewed-clearance; Path=/")
        completeVerification(shell)
        val shadow = org.robolectric.Shadows.shadowOf(web)
        assertTrue((currentFragment(shell) as org.telegram.ui.ActionBar.BaseFragment).onBackPressed(false))
        shadow.lastEvaluatedJavascriptCallback!!.onReceiveValue(
            org.json.JSONObject.quote("""{"username":"baba","name":"Baba"}"""))
        harness.await("explicit completion back to settings") { currentFragmentName(shell) == "SettingsFragment" }
        assertTrue(container.cookieJar.hasAuthenticatedCookies())
        assertEquals("renewed-clearance", io.github.baba983.nativedo.core.session.SharedCookieJar.cookieValue(
            container.cookieJar.requestCookieHeader(site.baseUrl.toHttpUrl()), "cf_clearance"))
        assertTrue("completion actually ran the session use case",
            generation != container.sessionCoordinator.currentRequestContext())
        // The page is gone by the time the reader is back, and the shell keeps only the side the
        // reader's screen is in. The hint has to ride that side, as upstream's own component.
        val returned = currentFragment(shell) as org.telegram.ui.ActionBar.BaseFragment
        var live: View = returned.getBulletinLayoutContainer()
            ?: throw AssertionError("the screen the reader came back to carries no container")
        while (live.parent is View && live.parent !is org.telegram.ui.ActionBar.ActionBarLayout) {
            live = live.parent as View
        }
        assertTrue(
            "the recovery hint is a Bulletin on the screen the reader came back to",
            viewsUnder(live).filterIsInstance<TextView>()
                .any { text -> text.text.toString().contains("会话已同步") },
        )
        assertNull(
            "the recovery hint is not a platform toast",
            ShadowToast.getTextOfLatestToast(),
        )
        assertNoWrites()
        harness.assertNoTelegramSideEffects()
    }

    private fun openVerificationFromSettings(): NativeDoActivity {
        val shell = harness.bootApp()
        harness.await("the topic list") { currentFragmentName(shell) == "TopicListFragment" }
        tapTab(2)
        harness.await("settings") { currentFragmentName(shell) == "SettingsFragment" }
        harness.layoutApp()
        assertTrue("the account area offers non-destructive recovery", hasRow("打开验证页"))
        clickNamedRow("打开验证页")
        harness.await("verification WebView") { currentFragmentName(shell) == "LoginWebViewFragment" }
        val web = verificationWebView()
        harness.await("cookies before the first navigation") {
            org.robolectric.Shadows.shadowOf(web).lastLoadedUrl != null
        }
        assertEquals("recovery navigates to the site's challenge, not its login page", site.url("/challenge"),
            org.robolectric.Shadows.shadowOf(web).lastLoadedUrl)
        assertTrue("the browser keeps the existing auth", container.cookieJar.hasAuthenticatedCookies())
        return shell
    }

    private fun verificationWebView(): android.webkit.WebView =
        viewsUnder(harness.activity.findViewById(android.R.id.content))
            .filterIsInstance<android.webkit.WebView>().last()

    private fun finishWebPage(web: android.webkit.WebView, url: String) {
        web.loadUrl(url)
        val client = org.robolectric.Shadows.shadowOf(web).webViewClient
        client.onPageStarted(web, url, null)
        client.onPageFinished(web, url)
        harness.idle()
    }

    private fun completeVerification(shell: NativeDoActivity) {
        val fragment = currentFragment(shell) as org.telegram.ui.ActionBar.BaseFragment
        val item = viewsUnder(fragment.actionBar).filterIsInstance<org.telegram.ui.ActionBar.ActionBarMenuItem>()
            .single { "完成验证" in viewsUnder(it).filterIsInstance<TextView>().map { text -> text.text.toString() } }
        item.performClick()
        harness.idle()
    }

    private fun assertNoWrites() {
        assertTrue("verification does not probe posts, timings, upload or logout",
            site.recordedRequests.all { it.startsWith("GET ") || it.startsWith("HEAD ") })
    }

    // ------------------------------------------------------------------ shell traversal

    private fun currentFragmentName(shell: NativeDoActivity): String? = harness.visibleFragmentName()

    private fun currentFragment(shell: NativeDoActivity): Any? = harness.visibleFragment()

    private fun back() {
        (harness.activity as NativeDoActivity).onBackPressed()
        harness.idle()
    }

    private fun tapCenter(view: View) {
        harness.drawApp()
        assertTrue("the tapped control is visible", view.isShown && view.width > 0 && view.height > 0)
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val start = android.os.SystemClock.uptimeMillis()
        for (action in intArrayOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(), action,
                location[0] + view.width / 2f, location[1] + view.height / 2f, 0)
            harness.activity.dispatchTouchEvent(event)
            event.recycle()
            harness.idle()
        }
    }

    private fun tapTab(index: Int) {
        harness.drawApp()
        val tabs = viewsUnder(harness.activity.findViewById(android.R.id.content))
            .filterIsInstance<MainTabsLayout>().firstOrNull()
            ?: throw AssertionError("the shell shows no tab strip")
        val tab = tabs.getChildAt(index)
        val x = tab.x + tab.width / 2f
        val y = tab.y + tab.height / 2f
        for (action in intArrayOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(
                android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(), action, x, y, 0)
            tabs.dispatchTouchEvent(event)
            harness.idle()
        }
    }

    /**
     * The rows the settings list draws, top to bottom. A row's value is upstream's animated text
     * view, which paints its own glyphs rather than being a {@link TextView}, and a red button row
     * is upstream's {@link org.telegram.ui.ActionBar.SimpleTextView}, so all three are read.
     */
    private fun rowTexts(): List<String> {
        val list = contentListOf(harness.activity) ?: return emptyList()
        return (0 until list.childCount).flatMap { index -> textsOf(list.getChildAt(index)) }
    }

    /**
     * The settings list is taller than the window (a 188dp header and eight sections), so no one
     * viewport shows every row: the test walks the list the way the reader scrolls it and collects
     * the rows page by page. The walk advances one position at a time - the same stepping the
     * profile tests use, because a pending `scrollToPosition` is only bound by the next layout.
     */
    private fun rowTextsAcrossTheList(): List<String> {
        val list = contentListOf(harness.activity) ?: return emptyList()
        val count = list.adapter?.itemCount ?: 0
        val texts = LinkedHashSet<String>()
        for (position in 0 until count) {
            list.scrollToPosition(position)
            harness.layoutApp()
            texts += rowTexts()
        }
        list.scrollToPosition(0)
        harness.layoutApp()
        return texts.toList()
    }

    /** Whether [label] is a row of the settings list, wherever in the list it sits. */
    private fun hasRow(label: String): Boolean {
        val list = contentListOf(harness.activity) ?: return false
        val count = list.adapter?.itemCount ?: 0
        for (position in 0 until count) {
            list.scrollToPosition(position)
            harness.layoutApp()
            if (rowTexts().contains(label)) {
                return true
            }
        }
        return false
    }

    private fun textsOf(view: View): List<String> {
        val texts = viewsUnder(view)
        return texts.filterIsInstance<TextView>().map { it.text.toString() } +
            texts.filterIsInstance<org.telegram.ui.ActionBar.SimpleTextView>()
                .mapNotNull { it.text?.toString() } +
            texts.filterIsInstance<org.telegram.ui.Components.AnimatedTextView>()
                .mapNotNull { it.text?.toString() }
    }

    /** A tap on the row labelled [label], scrolling the list row by row when it is below the fold. */
    private fun clickNamedRow(label: String) {
        harness.layoutApp()
        val list = contentListOf(harness.activity) ?: throw AssertionError("the settings list is gone")
        val count = list.adapter?.itemCount ?: 0
        for (position in 0 until count) {
            list.scrollToPosition(position)
            harness.layoutApp()
            val child = (0 until list.childCount).map { list.getChildAt(it) }
                // A row that changes its label is there twice while the old look fades out.
                .firstOrNull { label in textsOf(it) && list.getChildAdapterPosition(it) >= 0 }
            if (child != null) {
                list.clickItem(child, list.getChildAdapterPosition(child))
                harness.idle()
                return
            }
        }
        throw AssertionError("no $label row")
    }

    private fun dialogTexts(dialog: AlertDialog): List<String> =
        viewsUnder(dialog.window!!.decorView).filterIsInstance<TextView>()
            .map { it.text.toString() }
            .filter { it.isNotEmpty() }

    /** The dialog's own button with that label: the reader's answer, not the title that says it. */
    private fun confirmButton(dialog: AlertDialog, label: String) {
        val button = viewsUnder(dialog.window!!.decorView)
            .filterIsInstance<TextView>()
            .lastOrNull { it.text.toString() == label }
            ?: throw AssertionError("the dialog has no $label button")
        println("settings: pressing " + button.text + " (" + button.javaClass.simpleName + ")")
        button.performClick()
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
}
