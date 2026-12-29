package io.github.baba983.nativedo.diagnostics

import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.session.FreshSession
import io.github.baba983.nativedo.core.session.SessionDiagnostics
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.settings.DiagnosticsFragment
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.Components.Bulletin

/** WindowInspector exposes the real dialog window separately from the activity on API 29+. */
@SdkSuppress(minSdkVersion = 29)
internal class CrashReportTest {
    @get:Rule val session = FreshSession()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val site = FakeDiscourseSite()
    private var opened: Uri? = null
    private var missingBrowser = false
    private val browser = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_VIEW) return null
            opened = intent.data
            if (missingBrowser) throw ActivityNotFoundException()
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }

    @Before
    fun setUp() {
        site.start()
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        instrumentation.addMonitor(browser)
    }

    @After
    fun tearDown() {
        instrumentation.removeMonitor(browser)
        CrashReports.clear(context)
        NativeDo.setContainerFactory { AppContainer(it, NativeDo.SITE_URL, null, null) }
        site.stop()
    }

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(30)
        }
        throw AssertionError(description)
    }

    private fun View.textViews(): List<TextView> = when (this) {
        is TextView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).textViews() }
        else -> emptyList()
    }

    private fun launch(
        button: String,
        error: Throwable = IllegalStateException("test crash"),
        check: (NativeDoActivity) -> Unit,
    ) {
        CrashReports.record(context, "main", error)
        val intent = Intent(context, NativeDoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as NativeDoActivity
        try {
            await("crash prompt: $button") {
                val dialog = WindowInspector.getGlobalWindowViews().map { it.textViews() }
                    .firstOrNull { views -> views.any { "异常退出" in it.text } } ?: return@await false
                dialog.firstOrNull { it.text.toString() == button }?.performClick() == true
            }
            await("activity focus after prompt") { activity.hasWindowFocus() }
            check(activity)
        } finally {
            onMain { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun copyFromDiagnostics(activity: NativeDoActivity) {
        val fragment = onMain { DiagnosticsFragment().also { activity.present(it) } }
        await("diagnostics copy row") {
            val list = fragment.listView ?: return@await false
            val position = (0 until list.adapter.itemCount).firstOrNull {
                list.adapter.getItem(it).text == "复制最近一次闪退报告"
            } ?: return@await false
            val row = list.layoutManager?.findViewByPosition(position)
            if (row == null) {
                list.scrollToPosition(position)
                return@await false
            }
            list.clickItem(row, position)
            true
        }
    }

    private fun awaitNote(text: String) = await(text) {
        Bulletin.getVisibleBulletin()?.layout?.textViews()?.any { text in it.text } == true
    }

    private fun assertCopied(activity: NativeDoActivity) {
        val clipboard = activity.getSystemService(ClipboardManager::class.java)!!
        val report = checkNotNull(CrashReports.latest(context))
        await("clipboard matches report") { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == report }
        if (AndroidUtilities.shouldShowClipboardToast()) awaitNote("闪退报告已复制")
        else assertNull(onMain { Bulletin.getVisibleBulletin() })
        clipboard.clearPrimaryClip()
    }

    @Test
    fun promptAndDiagnosticsConfirmOnlyTheReportActuallyCopied() {
        launch("复制报告") { activity ->
            assertCopied(activity)
            copyFromDiagnostics(activity)
            assertCopied(activity)
        }
    }

    @Test
    fun missingBrowserCopiesTheReportWithoutDuplicatingSystemFeedback() {
        missingBrowser = true
        launch("去反馈") { assertCopied(it) }
    }

    @Test
    fun blockedClipboardDoesNotClaimSuccessFromBrowserFallbackOrDiagnostics() {
        missingBrowser = true
        val original = ApplicationLoader.applicationContext
        try {
            ApplicationLoader.applicationContext = object : ContextWrapper(original) {
                override fun getSystemService(name: String): Any? {
                    if (name == Context.CLIPBOARD_SERVICE) throw SecurityException("Clipboard unavailable")
                    return super.getSystemService(name)
                }
            }
            launch("去反馈") {
                awaitNote("无法复制闪退报告")
                copyFromDiagnostics(it)
                awaitNote("复制失败")
            }
        } finally {
            ApplicationLoader.applicationContext = original
        }
    }

    @Test
    fun aCrashIsOfferedOnceAsARedactedReport() {
        val crash = RuntimeException(
            "GET https://linux.do/u/secret_reader.json?api_key=k9 failed for reader@example.com " +
                "from 203.0.113.7, cookie _t=abcSECRET42, mention @secret_reader, token a1b2c3d4e5f6a7b8c9d0e1f2a3b4",
            IllegalStateException("clearance refused: cf_clearance=Zx9Q81aa7 for 2001:db8:0:0:0:0:0:1"),
        )
        launch("去反馈", crash) {
            val url = checkNotNull(opened)
            assertEquals("github.com", url.host)
            assertEquals("bug_report.yml", url.getQueryParameter("template"))
            assertTrue(!url.getQueryParameter("version").isNullOrEmpty())
            val logs = checkNotNull(url.getQueryParameter("logs"))
            assertTrue("Exception: java.lang.RuntimeException" in logs && "Caused by: java.lang.IllegalStateException" in logs)
            assertTrue("CrashReportTest.aCrashIsOfferedOnceAsARedactedReport" in logs)
            for (secret in listOf("secret_reader", "reader@example.com", "203.0.113.7", "abcSECRET42",
                    "api_key=k9", "Zx9Q81aa7", "2001:db8", "a1b2c3d4e5f6a7b8c9d0e1f2a3b4")) {
                assertFalse(secret in Uri.decode(url.toString()))
            }
            assertTrue("https://linux.do/<redacted>" in logs && "<email>" in logs && "<ip>" in logs)
            assertNull(CrashReports.takePending(context))
            val exported = CompletableFuture<File?>()
            SessionDiagnostics.export(context) { exported.complete(it) }
            ZipFile(checkNotNull(exported.get(10, TimeUnit.SECONDS))).use { zip ->
                val report = CrashReports.reports(context).first()
                val entry = checkNotNull(zip.getEntry("crashes/${report.name}"))
                assertTrue(zip.getInputStream(entry).bufferedReader().use { it.readText() } == report.readText())
            }
        }
    }
}
