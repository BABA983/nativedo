package io.github.baba983.nativedo.topic

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.clickMenuItem
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.contentRowCount
import io.github.baba983.nativedo.harness.latestItemOptionsMenu
import io.github.baba983.nativedo.harness.textsOf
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
import io.github.baba983.nativedo.profile.ProfileFragment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.Bulletin

/** Only the platform feedback decision changes; the clipboard, menus and bulletins are real. */
@Implements(value = AndroidUtilities::class, isInAndroidSdk = false)
internal class NoSystemClipboardNotice {
    companion object {
        @JvmStatic @Implementation fun shouldShowClipboardToast() = true
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    application = ApplicationLoader::class,
    instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowConnectionsManager::class, ShadowNativeByteBuffer::class, ShadowUtilities::class,
        ShadowMediaController::class, ShadowIntro::class, ShadowMrzRecognizer::class,
        ShadowRLottieNative::class, ShadowAnimatedFileNative::class, ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class, ShadowSQLitePreparedStatement::class,
    ],
)
internal class CopyFeedbackTest {
    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serveCooked(707L, "<p>Hello <strong>world</strong></p><pre><code>one\n  two</code></pre>")
        site.serveFixture("u/baba.json", "user-profile.json")
        site.serveFixture("u/baba/summary.json", "user-summary.json")
        site.serveJson("user_actions.json", """{"user_actions":[]}""")
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        harness.bootApp()
        harness.await("feed") { contentRowCount(harness) == 2 }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        site.stop()
    }

    private fun clip() = harness.activity.getSystemService(ClipboardManager::class.java)!!.primaryClip!!.getItemAt(0)

    private fun openTopic() {
        harness.present(TopicFragment.forTopic(707L, "Copy"))
        harness.await("the post") { contentRowCount(harness) == 1 }
        harness.layoutApp()
    }

    private fun postMenu(label: String) {
        val list = contentListOf(harness.activity)!!
        val cell = (0 until list.childCount).map(list::getChildAt).filterIsInstance<ChatMessageCell>().first()
        cell.delegate.didLongPress(cell, 0f, 0f)
        harness.idleClock(400)
        clickMenuItem(latestItemOptionsMenu(harness.activity), label)
        harness.idleClock(350)
    }

    @Test
    @Config(shadows = [NoSystemClipboardNotice::class])
    fun richPostKeepsHtmlAndShowsTextFeedback() {
        openTopic()
        postMenu("复制")
        assertEquals("Hello world\none\n  two", clip().text.toString())
        assertTrue(clip().htmlText.orEmpty().contains("<pre"))
        harness.awaitNote("已复制")
        harness.renderApp("copy-post-rich")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    @Config(shadows = [NoSystemClipboardNotice::class])
    fun refusedClipboardWriteDoesNotClaimSuccessOrRetryAsPlainText() {
        openTopic()
        val app = ApplicationLoader.applicationContext
        var attempts = 0
        ApplicationLoader.applicationContext = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? {
                if (name != Context.CLIPBOARD_SERVICE) return super.getSystemService(name)
                attempts++
                throw SecurityException("Clipboard unavailable")
            }
        }
        try {
            postMenu("复制")
            assertEquals(1, attempts)
            // The topic can already be showing its own page retry bulletin.
            val notices = textsOf(Bulletin.getVisibleBulletin()?.layout)
            assertTrue(notices.none { "已复制" in it })
        } finally {
            ApplicationLoader.applicationContext = app
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    @Config(shadows = [NoSystemClipboardNotice::class])
    fun topicAndPostMenusCopyDifferentLinksWithTelegramFeedback() {
        openTopic()
        harness.topFragment()!!.actionBar.createMenu().getItem(1).performClick()
        harness.idle()
        clickMenuItem(latestItemOptionsMenu(harness.activity), "复制链接")
        harness.idleClock(350)
        assertEquals("${site.baseUrl}t/707", clip().text.toString())
        val copied = LocaleController.getString(R.string.LinkCopied)
        val topicNotice = harness.awaitNote(copied)
        harness.renderApp("copy-topic-link")
        postMenu("复制链接")
        assertEquals("${site.baseUrl}t/707/1", clip().text.toString())
        assertTrue(topicNotice !== harness.awaitNote(copied))
        harness.renderApp("copy-post-link")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun profileCopyDoesNotDuplicateTheSystemNotice() {
        val profile = ProfileFragment.forUser("baba", "Baba")
        harness.present(profile)
        harness.await("profile") { site.queriesFor("user_actions.json").isNotEmpty() }
        harness.layoutApp()
        profile.simpleActionBar!!.menu!!.getItem(10)!!.performClick()
        harness.idleClock(400)
        clickMenuItem(latestItemOptionsMenu(harness.activity), "复制链接")
        harness.idleClock(350)
        assertEquals("${site.baseUrl}u/baba", clip().text.toString())
        assertNull(Bulletin.getVisibleBulletin())
        harness.renderApp("copy-profile-system-feedback")
        harness.assertNoTelegramSideEffects()
    }
}
