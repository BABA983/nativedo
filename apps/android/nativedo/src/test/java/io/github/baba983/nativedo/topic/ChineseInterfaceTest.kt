package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.Cells.ChatActionCell
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.ChatActivityEnterView

/**
 * Telegram's own words on a hosted screen are Chinese: upstream ships English and fetches other
 * languages from its servers, which this app never calls, so the app's `strings.xml` carries them.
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
internal class ChineseInterfaceTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        site.serve(TOPIC_ID, "topic-detail.json")
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        site.stop()
    }

    @Test
    fun aTopicSaysItsDatesTimesAndControlsInChinese() {
        harness.bootApp()
        harness.await("the topic list") { (contentListOf(harness.activity)?.adapter?.itemCount ?: 0) == 2 }
        harness.present(TopicFragment.forTopic(TOPIC_ID, "Chinese"))
        harness.await("the topic") {
            harness.drawApp()
            rows().any { it is ChatMessageCell } && rows().any { it is ChatActionCell }
        }
        harness.renderApp("topic-in-chinese")

        assertEquals("the day", "2026年4月5日",
            rows().filterIsInstance<ChatActionCell>().first().messageObject.messageText.toString())
        val cell = rows().filterIsInstance<ChatMessageCell>().first()
        assertTrue("the time: ${field(cell, "currentTimeString")}",
            Regex("\\d\\d:\\d\\d").matches(field(cell, "currentTimeString").toString().trim()))
        assertEquals("the discussion button", "条回复",
            (field(cell, "commentLayout") as android.text.StaticLayout).text.toString())
        val composer = views(harness.activity.window.decorView).filterIsInstance<ChatActivityEnterView>().first()
        assertEquals("the reply field", "输入内容", composer.editField!!.hint?.toString() ?: field(composer.editField!!, "hint"))
        harness.assertNoTelegramSideEffects()
    }

    private fun rows() = contentListOf(harness.activity)
        ?.let { list -> (0 until list.childCount).map { list.getChildAt(it) } }.orEmpty()

    private fun views(root: android.view.View): List<android.view.View> = listOf(root) +
        ((root as? android.view.ViewGroup)?.let { group ->
            (0 until group.childCount).flatMap { views(group.getChildAt(it)) }
        } ?: emptyList())

    private fun field(target: Any, name: String): Any? {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            runCatching { return type!!.getDeclaredField(name).apply { isAccessible = true }.get(target) }
            type = type.superclass
        }
        throw NoSuchFieldException(name)
    }

    private companion object {
        const val TOPIC_ID = 505L
    }
}
