package io.github.baba983.nativedo.app

import android.content.Intent
import android.net.Uri
import io.github.baba983.nativedo.auth.LoginWebViewFragment
import io.github.baba983.nativedo.chat.ChatChannelFragment
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.session.AppSessionState
import io.github.baba983.nativedo.core.session.SessionFreshness
import io.github.baba983.nativedo.feature.topic.data.TopicReadPositionKey
import io.github.baba983.nativedo.notifications.SystemNotifications
import io.github.baba983.nativedo.topic.TopicFragment
import io.github.baba983.nativedo.topic.TopicListFragment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.ChatActivityEnterView

internal class ShellRecreationTest : ShellFixture() {
    private fun tap(path: String) = Intent(SystemNotifications.ACTION_OPEN, Uri.parse(site.url(path)))
        .putExtra(SystemNotifications.EXTRA_READER, "baba")

    private fun NativeDoActivity.receive(link: Intent) {
        // Only saved state, not the last intent, should be able to recover the pending link.
        val original = intent
        instrumentation.callActivityOnNewIntent(this, link)
        intent = original
    }

    private fun awaitTopic(floor: Int) {
        await("topic above the root") { page is TopicFragment }
        scenario.onActivity {
            val stack = it.layout.fragmentStack
            assertEquals(2, stack.size)
            assertTrue(stack.first() is NativeDoMainTabsActivity)
            assertEquals(1L, stack.last().arguments.getLong("topic_id"))
            assertEquals(floor, stack.last().arguments.getInt("floor"))
        }
    }

    @Test
    fun pendingLinkDoesNotReadBeforeVerificationOrReplaceTheHome() {
        val release = CountDownLatch(1)
        site.serveResponse("session/current.json") {
            release.await(20, TimeUnit.SECONDS)
            MockResponse().setBody("""{"current_user":{"id":7,"username":"baba"}}""")
        }
        lateinit var root: BaseFragment
        try {
            launch(Intent(Intent.ACTION_VIEW, Uri.parse("nativedo://topic/1/3")))
            await("home while verifying") { page is TopicListFragment && "session/current.json" in site.requestPaths }
            scenario.onActivity { root = it.layout.fragmentStack.single() }
            assertTrue(site.requestPaths.none { it.startsWith("t/") || it.startsWith("chat/") ||
                it.startsWith("notifications") || it in setOf("latest.json", "categories.json", "tags.json") })
            assertTrue(site.recordedRequests.all { it.startsWith("GET ") || it.startsWith("HEAD ") })
        } finally {
            release.countDown()
        }
        awaitTopic(3)
        scenario.onActivity { assertSame(root, it.layout.fragmentStack.first()) }
        scenario.recreate()
        await("one restored topic") { page is TopicFragment }
        scenario.onActivity { assertEquals(2, it.layout.fragmentStack.size) }
        assertTrue(root.isFinished)
    }

    @Test fun cachedColdTapOpensAfterVerification() = notification(true, "baba")
    @Test fun warmTapCannotFollowADifferentReader() = notification(false, "alice")

    private fun notification(cold: Boolean, reader: String) {
        site.serveResponse("session/current.json") { MockResponse().setResponseCode(503) }
        site.serveResponse("") { MockResponse().setResponseCode(503) }
        if (cold) launch(tap("t/1/3")) else launch()
        fun cached() = (container.sessionCoordinator.sessionState.value as? AppSessionState.Authenticated)
            ?.freshness == SessionFreshness.Cached
        await("cached home") { cached() && page is TopicListFragment }
        if (!cold) scenario.onActivity {
            it.receive(tap("chat/c/-/71/9002"))
            it.receive(tap("t/1/3"))
        }
        scenario.recreate()
        await("recipient check still pending") { cached() && page is TopicListFragment }
        assertTrue(site.requestPaths.none { it.startsWith("t/1") || it.startsWith("chat/") })
        site.serveResponse("session/current.json") {
            MockResponse().setBody("""{"current_user":{"username":"$reader"}}""")
        }
        runBlocking { container.sessionCoordinator.start() }
        if (reader == "baba") awaitTopic(3) else {
            await("new reader's inbox") { page is io.github.baba983.nativedo.notifications.NotificationsFragment && "notifications.json" in site.requestPaths }
            assertTrue(site.requestPaths.none { it.startsWith("t/1") })
        }
        assertTrue(site.requestPaths.none { it.startsWith("chat/api/channels/71") })
    }

    @Test
    fun onlyTheLatestTapSurvivesLoginAndRecreation() = pendingTap("t/1/3")

    @Test
    fun aNonTopicAddressSurvivesLoginAndRecreation() {
        site.serveFixture("categories.json", "categories.json")
        site.serveFixture("c/domestic-lv1/99/l/latest.json", "category-latest.json")
        pendingTap("c/domestic/domestic-lv1/99")
    }

    private fun pendingTap(path: String) {
        NativeDo.setContainerFactory { AppContainer(it, site.baseUrl, null, scope) }
        container.sessionStore.clear()
        site.serveJson("login", "{}")
        val signedIn = java.util.concurrent.atomic.AtomicBoolean()
        site.serveResponse("session/current.json") {
            if (signedIn.get()) MockResponse().setBody("""{"current_user":{"id":7,"username":"baba"}}""")
            else MockResponse().setResponseCode(401).setBody("""{"error_type":"not_logged_in"}""")
        }
        site.serveJson("", "{}")
        launch(tap("chat/c/-/71/9002"))
        await("login") { page is LoginWebViewFragment }
        scenario.onActivity { it.receive(tap(path)) }
        scenario.recreate()
        await("login again") { page is LoginWebViewFragment }
        assertTrue(site.requestPaths.none { it.startsWith("chat/") || it.startsWith("t/") || it.startsWith("c/") })
        signedIn.set(true)
        site.seedSharedJarCookie("_t=new-login; Path=/")
        runBlocking { container.sessionCoordinator.completeLoginFromWebViewStaged("baba") }
        scenario.onActivity { assertTrue(it.completeExternalLoginIfGated()) }
        if (path.startsWith("t/")) awaitTopic(3) else {
            await("linked category over the feed") { layout.lastFragment is TopicListFragment && page.actionBar.title == "一号水区" }
            scenario.onActivity { assertTrue(it.layout.fragmentStack.first() is NativeDoMainTabsActivity) }
        }
        assertTrue(site.requestPaths.none { it.startsWith("chat/api/channels/71") })
    }

    @Test
    fun recreationRestoresTheCurrentFloorAndSelectedTab() {
        launch()
        await("verified home") { page is TopicListFragment && "latest.json" in site.requestPaths }
        tapTab(2)
        await("settings") { page?.javaClass?.simpleName == "SettingsFragment" }
        scenario.onActivity { it.present(TopicFragment.forFloor(1L, "Topic", 3)) }
        awaitTopic(3)
        container.topicReadPositionStore.save(TopicReadPositionKey(container.baseUrl, "baba", 1L), 9)
        scenario.recreate()
        awaitTopic(9)
        scenario.onActivity { it.onBackPressed() }
        await("restored settings") { page?.javaClass?.simpleName == "SettingsFragment" }
        scenario.onActivity {
            assertFalse(it.layout.lastFragment.onBackPressed(false))
            assertEquals("SettingsFragment", it.page.javaClass.simpleName)
            it.onBackPressed()
        }
        await("commit returns to topics") { page is TopicListFragment }
    }

    @Test
    fun lostSessionCannotRestorePrivateContentOrOpenWarmLinks() {
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("linuxdo://topic/1/3")))
        awaitTopic(3)
        runBlocking { container.sessionCoordinator.onLogout().join() }
        NativeDo.setContainerFactory { AppContainer(it, site.baseUrl, null, scope) }
        scenario.recreate()
        await("login after logout") { page is LoginWebViewFragment }
        scenario.onActivity {
            it.receive(Intent(Intent.ACTION_VIEW, Uri.parse(site.url("t/99/4"))))
            assertTrue(it.layout.fragmentStack.single() is LoginWebViewFragment)
        }
        assertTrue(site.requestPaths.none { it.startsWith("t/99") })
    }

    @Test fun sameReaderRestoresChannelWithoutReplayingSend() = channel("baba")
    @Test fun differentReaderNeverRequestsSavedChannel() = channel("alice")

    private fun channel(reader: String) {
        val messages = "chat/api/channels/71/messages.json"
        site.serveFixture("chat/api/channels/71.json", "chat-channel.json")
        site.serveFixture(messages, "chat-messages.json")
        site.serveFixture("chat/api/channels/71/read.json", "chat-read.json")
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("nativedo://topic/1/3")))
        awaitTopic(3)
        scenario.onActivity { it.present(ChatChannelFragment.forChannel(71, "站点反馈")) }
        await("channel") { page is ChatChannelFragment && messages in site.requestPaths }
        val release = CountDownLatch(1)
        site.serveFor("chat/71.json") {
            release.await(20, TimeUnit.SECONDS)
            MockResponse().setResponseCode(422)
        }
        try {
            if (reader == "baba") {
                scenario.onActivity {
                    val composer = views(it.page.fragmentView).filterIsInstance<ChatActivityEnterView>().first()
                    composer.setFieldText("只发送一次")
                    composer.sendMessage()
                }
                await("send in flight") { "chat/71.json" in site.requestPaths }
            }
            site.serveJson("session/current.json", """{"current_user":{"username":"$reader"}}""")
            NativeDo.setContainerFactory { site.authenticatedContainer(it, scope) }
            scenario.recreate()
        } finally {
            release.countDown()
        }
        await("fresh reader") {
            val state = container.sessionCoordinator.sessionState.value as? AppSessionState.Authenticated
            state?.username == reader && state.freshness == SessionFreshness.Verified
        }
        if (reader == "baba") {
            await("restored channel") { page is ChatChannelFragment && site.requestPaths.count { it == messages } == 2 }
            assertEquals(1, site.requestPaths.count { it == "chat/71.json" })
        } else {
            await("new reader's feed") { page is TopicListFragment && site.requestPaths.count { it == "latest.json" } >= 2 }
            assertEquals(1, site.requestPaths.count { it == messages })
            assertEquals(1, site.requestPaths.count { it == "chat/api/channels/71.json" })
        }
    }
}
