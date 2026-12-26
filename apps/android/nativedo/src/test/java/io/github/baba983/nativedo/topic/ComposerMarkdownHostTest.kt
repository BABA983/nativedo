// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic

import android.graphics.Bitmap
import android.graphics.Color
import android.text.style.ImageSpan
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.contentRowCount
import io.github.baba983.nativedo.harness.shadows.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLDecoder
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.Components.ChatActivityEnterView

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    application = ApplicationLoader::class, instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowConnectionsManager::class, ShadowNativeByteBuffer::class, ShadowUtilities::class,
        ShadowMediaController::class, ShadowIntro::class, ShadowMrzRecognizer::class,
        ShadowRLottieNative::class, ShadowAnimatedFileNative::class, ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class, ShadowSQLitePreparedStatement::class,
    ],
)
internal class ComposerMarkdownHostTest {
    @get:Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer
    private lateinit var composer: ChatActivityEnterView
    private lateinit var panel: DiscourseMentionsPanel
    private val topic = 445566L

    @Before fun open() {
        site.start()
        site.serveSinglePost(topic) {}
        site.serveJson("posts.json", harness.fixture("new-topic-post.json"))
        site.serveJson("emojis.json", """{"custom":[{"name":"smile","url":"/emoji/smile.png"}]}""")
        val image = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.MAGENTA)
        site.serveImage("emoji/smile.png", ByteArrayOutputStream().also {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray())
        image.recycle()
        container = site.authenticatedContainer(harness.context)
        NativeDo.setContainerFactory { container }
        harness.bootApp()
        harness.await("feed") { contentRowCount(harness) == 2 }
        val fragment = TopicFragment.forTopic(topic, "Composer Markdown")
        harness.present(fragment)
        harness.await("topic") { harness.visibleFragment() === fragment && contentRowCount(harness) == 1 }
        harness.layoutApp()
        fun tree(view: View): List<View> = buildList {
            add(view)
            if (view is ViewGroup) repeat(view.childCount) { addAll(tree(view.getChildAt(it))) }
        }
        val views = tree(fragment.fragmentView)
        composer = views.filterIsInstance<ChatActivityEnterView>().single()
        panel = views.filterIsInstance<DiscourseMentionsPanel>().single()
    }

    @After fun close() {
        harness.visibleFragment()?.onFragmentDestroy()
        site.stop()
    }

    private fun capture(name: String) {
        harness.idleClock(600)
        harness.layoutApp()
        val out = File("../../../.amp/in/artifacts/composer-markdown").apply { mkdirs() }
        harness.renderApp(name).copyTo(File(out, "$name.png"), overwrite = true)
    }

    @Test fun formatOnlyChangesPersistAndTheSendCallbackKeepsSpans() {
        val field = composer.editField!!
        composer.setFieldText("**raw** hello :smile:")
        field.setSelection(8, 13)
        field.makeSelectedBold()
        val expected = "**raw** **hello** :smile:"
        val key = TopicReplyDraftKey(site.baseUrl, "baba", topic)
        harness.await("a span-only edit saved Markdown") { container.topicReplyDraftStore.load(key).raw == expected }
        field.setSelection(field.length())
        capture("reply-bold")
        composer.sendMessage()
        harness.idleClock(400)
        harness.await("reply") { site.requestBodyFor("posts.json") != null }
        val raw = site.requestBodyFor("posts.json")!!.split('&').single { it.startsWith("raw=") }
        assertEquals(expected, URLDecoder.decode(raw.substringAfter('='), "UTF-8"))
        harness.assertNoTelegramSideEffects()
    }

    @Test fun shortcodeCompletionPreservesSuffixAndImeBackspaceRemovesOnePicture() {
        val field = composer.editField!!
        field.requestFocus()
        composer.setFieldText("前 :smile后")
        field.setSelection(5)
        harness.await("site suggestion") { panel.isShowing }
        capture("reply-shortcode-candidates")
        panel.listView.onItemClickListener.onItemClick(null, 1)
        assertEquals("前 :smile:后", field.text.toString())
        harness.await("inline image") { field.text.getSpans(0, field.length(), ImageSpan::class.java).size == 1 }
        capture("reply-shortcode-image")
        assertEquals(9, field.selectionStart)
        field.onCreateInputConnection(EditorInfo())!!.deleteSurroundingText(1, 0)
        assertEquals("前 后", field.text.toString())
        assertEquals(2, field.selectionStart)
        composer.setFieldText("`:smile:`\n```js\n:smile: :sm")
        harness.idleClock(400)
        assertFalse(panel.isShowing)
        assertTrue(field.text.getSpans(0, field.length(), ImageSpan::class.java).isEmpty())
        assertTrue(site.queriesFor("u/search/users").isEmpty())
        harness.assertNoTelegramSideEffects()
    }
}
