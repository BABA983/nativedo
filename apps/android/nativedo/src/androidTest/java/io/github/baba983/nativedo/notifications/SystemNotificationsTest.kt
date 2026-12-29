package io.github.baba983.nativedo.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Uses the target package's real jobs, notification group and activity intent gate. */
internal class SystemNotificationsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val prefs = context.getSharedPreferences("nativedo.system_notifications", Context.MODE_PRIVATE)
    private val site = FakeDiscourseSite()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Before
    fun setUp() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        site.start()
        site.serveBootstrap()
        site.serveJson("session/current.json", """{"current_user":{"id":7,"username":"baba"}}""")
        prefs.edit().clear().apply()
        SystemNotifications.clear(context)
        instrumentation.runOnMainSync {
            val container = site.authenticatedContainer(context, scope)
            NativeDo.setContainerFactory { container }
        }
        SystemNotifications.onForeground()
    }

    @After
    fun tearDown() {
        SystemNotifications.onForeground()
        SystemNotifications.clear(context)
        prefs.edit().clear().apply()
        scope.cancel()
        NativeDo.setContainerFactory { AppContainer(it, NativeDo.SITE_URL) }
        site.stop()
    }

    @Test
    fun anotherReadersTapOpensOnlyTheCurrentInbox() {
        serve(item(500))
        val tap = Intent(context, NativeDoActivity::class.java)
            .setAction(SystemNotifications.ACTION_OPEN)
            .setData(Uri.parse(site.url("t/101/3")))
            .putExtra(SystemNotifications.EXTRA_READER, "someone_else")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(tap)
        try {
            await { "notifications.json" in site.requestPaths }
            instrumentation.waitForIdleSync()
            assertTrue(site.requestPaths.none { it.startsWith("t/101") })
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    @Test
    fun onlyNewPersonalRepliesRingAndDismissedChildrenStayGone() {
        serve(item(500, seconds = -60), item(501), item(502, read = true), item(503, type = 1), item(504, type = 5))
        poll()
        assertTrue(site.presenceFor("notifications.json").isEmpty())
        SystemNotifications.onBackground(context)
        val job = scheduler.getPendingJob(0x4e44)!!
        assertTrue(job.isPersisted)
        val service = ComponentName(context, NotificationCheckService::class.java)
        assertEquals(service, job.service)
        assertEquals(JobService.PERMISSION_BIND, context.packageManager.getServiceInfo(service, 0).permission)
        poll()
        // The scheduler can also run the job as soon as the network constraint is met.
        val presence = site.presenceFor("notifications.json")
        assertTrue(presence.isNotEmpty() && presence.all { it == "false" })
        expectGroup(501, 503)
        manager.cancel("nativedo.site", 501)
        await { manager.activeNotifications.none { it.tag == "nativedo.site" && it.id == 501 } }
        poll()
        expectGroup(503)
        serve(item(505))
        poll()
        expectGroup(503, 505)
        serve(item(503, read = true))
        poll()
        expectGroup(505)
        runBlocking { NativeDo.container(context).sessionCoordinator.onLogout().join() }
        val reads = site.presenceFor("notifications.json").size
        poll()
        await { manager.activeNotifications.none { it.tag == "nativedo.site" } }
        assertNull(scheduler.getPendingJob(0x4e44))
        assertEquals(reads, site.presenceFor("notifications.json").size)
    }

    @Test
    fun backgroundRefusalsNeverInvalidateTheSession() {
        val container = NativeDo.container(context)
        SystemNotifications.onBackground(context)
        for (answer in listOf(
            MockResponse().setResponseCode(403).setHeader("cf-mitigated", "challenge"),
            MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json")
                .setBody("""{"errors":["x"],"error_type":"not_logged_in"}"""),
            MockResponse().setResponseCode(502),
        )) {
            site.serveResponse("notifications.json") { answer }
            assertTrue(runCatching { poll() }.isFailure)
            assertEquals("baba", container.sessionStore.snapshot()?.username)
            assertTrue(container.cookieJar.hasAuthenticatedCookies())
        }
        assertEquals(3, site.presenceFor("notifications.json").size)
        assertTrue(manager.activeNotifications.none { it.tag == "nativedo.site" })
    }

    private fun poll() = runBlocking { SystemNotifications.check(context) }

    private fun expectGroup(vararg ids: Int) = await {
        val group = manager.activeNotifications.filter { it.tag == "nativedo.site" }.associateBy { it.id }
        group.keys == ids.toSet() + 0 &&
            group[0]?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE).toString() == "${ids.size} 条新通知"
    }

    private fun await(condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (!condition() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(50)
        assertTrue(condition())
    }

    private fun serve(vararg items: String) =
        site.serveJson("notifications.json", """{"notifications":[${items.joinToString(",")}]}""")

    private fun item(id: Int, type: Int = 2, read: Boolean = false, seconds: Long = 60) =
        """{"id":$id,"user_id":7,"notification_type":$type,"read":$read,"high_priority":false,
        "created_at":"${Instant.now().plusSeconds(seconds)}","post_number":3,"topic_id":101,"slug":"t",
        "fancy_title":"话题 $id","data":{"topic_title":"话题 $id","display_username":"searcher"}}"""
}
