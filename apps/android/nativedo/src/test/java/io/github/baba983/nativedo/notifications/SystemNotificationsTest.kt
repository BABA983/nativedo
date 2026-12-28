package io.github.baba983.nativedo.notifications

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.pm.PackageManager
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.session.AppSessionState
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
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.telegram.messenger.ApplicationLoader

/**
 * The site's notifications in the system's shade while the app is away.
 *
 * <p>The failures this pins: old, read or trivial notifications ringing; the same one ringing twice,
 * or again after the reader swiped it away; ringing while the app is in front; a background read that
 * tells the site the reader is there; a refusal nobody can act on ending the session; a tap that
 * opens the wrong floor; and a previous reader's notifications left in the shade.</p>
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
internal class SystemNotificationsTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer
    private val manager get() = harness.context.getSystemService(NotificationManager::class.java)
    private val scheduler get() = harness.context.getSystemService(JobScheduler::class.java)

    @Before
    fun setUp() {
        site.start()
        site.serve(TOPIC_ID, "topic-detail.json")
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context).also { container = it } }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun whatArrivesWhileAwayIsShownOnceAndOpensItsFloor() {
        serve(item(500, REPLY))
        val shell = boot()
        harness.present(NotificationsFragment())
        harness.await("the list to be read") { site.requestPaths.contains("notifications.json") && rowCount() == 1 }

        serve(item(501, REPLY))
        check()
        assertEquals("the app is in front", emptyList<String>(), shown())
        assertNull("and nothing is scheduled", job())

        controllerOf(shell).pause().stop()
        val job = job()
        assertNotNull("the checks go on while the app is away", job)
        assertTrue("and after a restart", job!!.isPersisted)
        val packages = harness.context.packageManager
        val service = packages.getServiceInfo(
            ComponentName(harness.context, NotificationCheckService::class.java), 0)
        assertEquals("only the system may run it", JobService.PERMISSION_BIND, service.permission)
        assertTrue("a persisted job needs this", Manifest.permission.RECEIVE_BOOT_COMPLETED in
            packages.getPackageInfo(harness.context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!)

        serve(item(504, LIKE), item(503, MENTION, floor = 2), item(502, REPLY, read = true), item(501, REPLY),
            item(500, REPLY))
        check()
        assertEquals("only the new, unread and personal ones", listOf("话题 501", "话题 503"), shown())
        assertEquals("the site is not told the reader is there", "false",
            site.presenceFor("notifications.json").last())

        val mention = children().single { titleOf(it) == "话题 503" }
        manager.cancel(TAG, 501)
        check()
        assertEquals("a swiped one stays away", listOf("话题 503"), shown())
        assertEquals("1 条新通知", summary())

        controllerOf(shell).restart().resume().newIntent(shadowOf(mention.contentIntent).savedIntent)
        harness.await("the topic") { harness.visibleFragmentName() == "TopicFragment" }
        val arguments = harness.topFragment()!!.arguments
        assertEquals(TOPIC_ID, arguments.getLong("topic_id"))
        assertEquals("on the floor that mentions the reader", 2, arguments.getInt("floor"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun chatMentionOpensTheSameMessageColdAndWarmAndSummaryOpensNotifications() {
        site.serveFixture("chat/api/channels/71.json", "chat-channel.json")
        site.serveFixture("chat/api/channels/71/messages.json", "chat-messages.json")
        site.serveFixture("chat/api/channels/71/read.json", "chat-read.json")
        val first = boot()
        controllerOf(first).pause().stop()
        val at = Instant.ofEpochMilli(System.currentTimeMillis() + 60_000)
        serve("""{"id":601,"user_id":7,"notification_type":29,"read":false,"created_at":"$at",
            "data":{"chat_channel_id":71,"chat_message_id":9002,"chat_channel_title":"站点反馈"}}""")
        check()
        val tap = shadowOf(children().single().contentIntent).savedIntent
        val summary = shadowOf(manager.activeNotifications.single { it.id == 0 }.notification.contentIntent).savedIntent
        controllerOf(first).destroy()
        val shell = harness.bootApp(tap)
        fun reachedMessage() = site.queriesFor("chat/api/channels/71/messages.json").count { "target_message_id=9002" in it }
        harness.await("cold message anchor") { reachedMessage() == 1 }
        harness.idleClock(500)
        harness.topFragment()!!.finishFragment(false)
        harness.await("home") { harness.visibleFragmentName() == "TopicListFragment" }
        controllerOf(shell).newIntent(tap)
        harness.await("warm message anchor") { reachedMessage() == 2 }
        harness.idleClock(500)
        controllerOf(shell).newIntent(summary)
        harness.await("summary opens notifications") { harness.visibleFragmentName() == "NotificationsFragment" }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun threadMentionKeepsTheThreadAndMessageInTheBrowser() {
        val shell = boot()
        controllerOf(shell).pause().stop()
        val at = Instant.ofEpochMilli(System.currentTimeMillis() + 60_000)
        serve("""{"id":602,"user_id":7,"notification_type":29,"read":false,"created_at":"$at",
            "data":{"chat_channel_id":71,"chat_thread_id":23,"chat_message_id":9002}}""")
        check()
        val tap = shadowOf(children().single().contentIntent).savedIntent
        assertEquals(site.url("chat/c/-/71/t/23/9002"), tap.dataString)
        controllerOf(shell).restart().resume().newIntent(tap)
        harness.idleClock(800) // ArticleViewer defers navigation until the sheet is open.
        val layout = harness.topFragment()!!.parentLayout as org.telegram.ui.ActionBar.ActionBarLayout
        harness.await("the thread's web page") {
            val sheet = layout.getSheetFragment(false)?.lastSheet as? org.telegram.ui.ArticleViewer.Sheet
            sheet?.articleViewer?.lastWebView?.url == tap.dataString
        }
        assertTrue(site.requestPaths.none { it.startsWith("chat/api/channels/71") })
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun anotherReadersNotificationCannotOpenTheirTopic() {
        val tap = android.content.Intent(SystemNotifications.ACTION_OPEN, android.net.Uri.parse(site.baseUrl + "t/$TOPIC_ID/3"))
            .putExtra(SystemNotifications.EXTRA_READER, "someone_else")
        harness.bootApp(tap)
        harness.await("current reader's notifications") { harness.visibleFragmentName() == "NotificationsFragment" }
        assertTrue("no request to the previous reader's topic", site.requestPaths.none { it.startsWith("t/$TOPIC_ID") })
    }

    @Test
    fun summaryCountsSurvivingChildrenAcrossPages() {
        val shell = boot()
        controllerOf(shell).pause().stop()
        val soon = System.currentTimeMillis() + 60_000
        serve(item(802, MENTION, at = soon), item(801, REPLY, at = soon))
        check()
        assertEquals("2 条新通知", summary())
        serve(item(803, REPLY))
        check()
        assertEquals("3 条新通知", summary())
        serve(item(801, REPLY, read = true), item(802, MENTION, read = true))
        check()
        assertEquals(listOf("话题 803"), shown())
        assertEquals("1 条新通知", summary())
        serve(item(803, REPLY, read = true))
        check()
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun blockedReplyChannelStopsChecksAndOpensItsOwnSettings() {
        val shell = boot()
        assertTrue(SystemNotifications.isOn(shell))
        val channel = "nativedo.replies"
        manager.createNotificationChannel(android.app.NotificationChannel(channel, "回复与提及", NotificationManager.IMPORTANCE_NONE))
        assertTrue(!SystemNotifications.isOn(shell))
        SystemNotifications.toggle(shell)
        val settings = shadowOf(shell).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, settings.action)
        assertEquals(channel, settings.getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID))
        controllerOf(shell).pause().stop()
        val reads = site.requestPaths.count { it == "notifications.json" }
        check()
        assertNull(job())
        assertEquals(reads, site.requestPaths.count { it == "notifications.json" })
        manager.getNotificationChannel(channel).importance = NotificationManager.IMPORTANCE_DEFAULT
        assertTrue(SystemNotifications.isOn(shell))
    }

    private fun summary() = titleOf(manager.activeNotifications.single { it.tag == TAG && it.id == 0 }.notification)

    @Test
    fun whatWasThereBeforeTheReaderLeftIsNotNews() {
        val shell = boot()
        controllerOf(shell).pause().stop()
        val left = System.currentTimeMillis()
        serve(item(601, REPLY, at = left + 60_000), item(600, REPLY, at = left - 60_000))
        check()
        assertEquals(listOf("话题 601"), shown())

        // The reader opens the list in the app: what it shows is no longer news.
        controllerOf(shell).restart().resume()
        harness.present(NotificationsFragment())
        harness.await("the shade to empty") { manager.activeNotifications.isEmpty() }
    }

    @Test
    fun aRefusalWhileAwayLeavesTheSessionAlone() {
        val shell = boot()
        controllerOf(shell).pause().stop()
        val answers = listOf(
            MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge"),
            MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
                .setBody("""{"errors":["x"],"error_type":"not_logged_in"}"""),
            MockResponse().setResponseCode(502),
        )
        for (answer in answers) {
            site.serveResponse("notifications.json") { answer }
            assertTrue("the check reports it", runCatching { check() }.isFailure)
            assertTrue("$answer ends nothing",
                container.sessionCoordinator.sessionState.value is AppSessionState.Authenticated)
            assertTrue(container.cookieJar.hasAuthenticatedCookies())
        }
        assertEquals(emptyList<String>(), shown())
    }

    @Test
    fun nothingStaysForAReaderWhoLeftOrTurnedItOff() {
        val shell = boot()
        val soon = System.currentTimeMillis() + 60_000
        controllerOf(shell).pause().stop()
        serve(item(701, REPLY, at = soon))
        check()
        assertEquals(listOf("话题 701"), shown())

        SystemNotifications.toggle(shell)
        assertTrue("off empties the shade", manager.activeNotifications.isEmpty())
        assertNull("and stops the checks", job())
        serve(item(702, REPLY, at = soon))
        check()
        assertEquals("off", emptyList<String>(), shown())

        SystemNotifications.toggle(shell)
        controllerOf(shell).restart().resume().pause().stop()
        check()
        assertEquals("on again", listOf("话题 702"), shown())
        container.sessionCoordinator.onLogout()
        harness.await("logout to empty the shade") { manager.activeNotifications.isEmpty() }
        assertNull("and stops the checks", job())
        val reads = site.requestPaths.count { it == "notifications.json" }
        check()
        assertEquals("nobody to ask for", reads, site.requestPaths.count { it == "notifications.json" })
    }

    private fun boot(): NativeDoActivity {
        val shell = harness.bootApp()
        harness.await("the feed") { harness.visibleFragmentName() == "TopicListFragment" && rowCount() == 2 }
        return shell
    }

    /** What the system's job runs on its turn. */
    private fun check() = runBlocking { SystemNotifications.check(harness.context) }

    private fun job() = scheduler.allPendingJobs.singleOrNull()

    private fun children(): List<Notification> = manager.activeNotifications.map { it.notification }
        .filter { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    private fun titleOf(notification: Notification) =
        notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    private fun shown(): List<String> = children().map(::titleOf).sorted()

    private fun rowCount(): Int = contentListOf(harness.activity)?.adapter?.itemCount ?: 0

    private fun serve(vararg items: String) =
        site.serveJson("notifications.json", """{"notifications":[${items.joinToString(",")}]}""")

    private fun item(id: Int, type: Int, floor: Int = 3, read: Boolean = false, at: Long = 1_717_400_000_000) =
        """{"id":$id,"user_id":7,"notification_type":$type,"read":$read,"high_priority":false,
        "created_at":"${Instant.ofEpochMilli(at)}","post_number":$floor,"topic_id":$TOPIC_ID,"slug":"t",
        "fancy_title":"话题 $id","data":{"topic_title":"话题 $id","display_username":"searcher"}}"""

    @Suppress("UNCHECKED_CAST")
    private fun controllerOf(activity: Activity): ActivityController<NativeDoActivity> {
        val shadow = shadowOf(activity)
        return shadow.javaClass.getDeclaredField("controller").apply { isAccessible = true }
            .get(shadow) as ActivityController<NativeDoActivity>
    }

    private companion object {
        const val TAG = "nativedo.site"
        const val TOPIC_ID = 101L
        const val MENTION = 1
        const val REPLY = 2
        const val LIKE = 5
    }
}
