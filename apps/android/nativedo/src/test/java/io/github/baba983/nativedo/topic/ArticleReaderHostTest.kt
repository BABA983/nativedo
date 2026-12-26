package io.github.baba983.nativedo.topic

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.*
import io.github.baba983.nativedo.harness.shadows.*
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
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Cells.ChatMessageCell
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
internal class ArticleReaderHostTest {
    @get:Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before fun start() {
        site.start()
        site.serveFixture("categories.json", "categories.json")
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        harness.bootApp()
        harness.await("home") { contentRowCount(harness) == 2 }
    }

    @After fun stop() {
        harness.visibleFragment()?.onFragmentDestroy()
        site.stop()
    }

    private fun tree(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) repeat(view.childCount) { addAll(tree(view.getChildAt(it))) }
    }

    private fun views() = tree(harness.topFragment()!!.fragmentView)
    private fun tap(label: String) {
        val view = views().first { it.contentDescription == label && it.isShown }
        assertTrue(view.performClick())
        harness.idleClock(600)
        harness.layoutApp()
    }

    private fun topic(html: String): TopicFragment {
        site.serveSinglePost(445566L) { it.put("cooked", html) }
        val owner = TopicFragment.forTopic(445566L, "Reading")
        harness.present(owner)
        harness.await("topic") { harness.visibleFragment() === owner && contentRowCount(harness) == 1 }
        harness.layoutApp()
        return owner
    }

    @Test fun readerRemembersTheSectionAcrossReflowAndReturnsToTheRealReplyComposer() {
        val owner = topic((1..10).joinToString("") {
            "<h2>Section $it</h2><p>${"A paragraph for long-form reading. ".repeat(10)}</p>"
        })
        fun open() {
            owner.actionBar.createMenu().getItem(1).performClick()
            harness.idle()
            clickMenuItem(latestItemOptionsMenu(harness.activity), "阅读模式")
            harness.idleClock(650)
            harness.layoutApp()
            assertTrue(harness.visibleFragment() is ArticleReader)
        }
        fun page() = views().filterIsInstance<ScrollView>().single { it.isShown }
        open()
        tap("目录")
        harness.renderApp("reader-contents")
        tap("Section 5")
        assertTrue(page().scrollY > page().height)
        val height = page().getChildAt(0).height
        tap("放大字号")
        assertTrue(page().getChildAt(0).height > height)
        assertTrue(page().scrollY > page().height)
        val offset = page().scrollY
        harness.renderApp("reader-section-five")
        harness.topFragment()!!.finishFragment()
        harness.idleClock(600)
        open()
        assertEquals(offset.toDouble(), page().scrollY.toDouble(), 3.0)
        site.serveJson("t/445566/bookmark.json", "{}")
        tap("收藏")
        harness.await("topic bookmark") { "PUT /t/445566/bookmark.json" in site.recordedRequests }
        assertSame(owner, harness.visibleFragment())
        open()
        tap("回复")
        assertSame(owner, harness.visibleFragment())
        assertTrue(views().filterIsInstance<ChatActivityEnterView>().single().editField!!.hasFocus())
        harness.assertNoTelegramSideEffects()
    }

    @Test fun replyPreviewLeavesTheDraftAndItsLinksLocal() = preview(topic("<p>First post</p>"), "reply")

    @Test fun newTopicPreviewLeavesTheDraftAndItsLinksLocal() {
        val owner = NewTopicFragment.create()
        harness.present(owner)
        preview(owner, "new-topic")
    }

    private fun preview(owner: BaseFragment, name: String) {
        val composer = views().filterIsInstance<ChatActivityEnterView>().single()
        val draft = "## Local preview\n\n**Strong** [Unsent](${site.url("private-link")})\n\n![Photo](${site.url("private-image")})"
        composer.setFieldText(draft)
        harness.idleClock(450)
        harness.layoutApp()
        val chip = views().filterIsInstance<TextView>().single { it.contentDescription == "Markdown 预览" }
        assertTrue(chip.isShown && chip.text.contains("Unsent"))
        harness.renderApp("$name-local-link")
        tap("Markdown 预览")
        assertTrue(harness.visibleFragment() is ArticleReader)
        assertTrue(views().any { it.contentDescription?.contains("Strong Unsent") == true })
        harness.renderApp("$name-markdown-preview")
        tap("继续编辑")
        assertSame(owner, harness.visibleFragment())
        assertEquals(draft, composer.editField!!.text.toString())
        assertTrue(site.queriesFor("private-link").isEmpty())
        assertTrue(site.queriesFor("private-image").isEmpty())
        assertNull(site.requestBodyFor("posts.json"))
        harness.assertNoTelegramSideEffects()
    }

    @Test fun standaloneCardUsesTheTitleDestinationNotTheAvatarOrPublisher() {
        topic("""<aside class="onebox"><header><a href="/publisher">Publisher</a></header>
            <article class="onebox-body"><a href="/author"></a><h2><a href="https://example.org/guide">Guide</a></h2>
            <p></p><p>Read the manual.</p></article></aside>""")
        val cell = views().filterIsInstance<ChatMessageCell>().single()
        val layout = cell.messageObject.richLayout!!
        assertTrue(layout.joinedText.contains("Guide"))
        assertTrue(layout.joinedText.contains("Read the manual."))
        val links = layout.blocks.filterIsInstance<org.telegram.messenger.RichMessageLayout.RichTextBlock>()
            .mapNotNull { it.text.layout.text as? android.text.Spanned }
            .flatMap { it.getSpans(0, it.length, android.text.style.URLSpan::class.java).toList() }
        assertTrue(links.any { it.url == "https://example.org/guide" })
        harness.renderApp("reader-standalone-onebox")
        harness.assertNoTelegramSideEffects()
    }
}
