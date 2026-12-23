package io.github.baba983.nativedo.diagnostics

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.AlertDialog

/**
 * The crash record, from the crash to the report the reader can send. The failure modes: a crash
 * that leaves nothing behind (the device crash this replaced was only visible through adb), a
 * report that carries what the reader never meant to publish - an address, a username, a cookie
 * or token, an email - and a prompt that keeps asking about the same crash.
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
internal class CrashReportTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        site.stop()
    }

    @Test
    fun aCrashIsOfferedOnceAsARedactedReport() {
        val context = ApplicationLoader.applicationContext
        val cause = IllegalStateException("clearance refused: cf_clearance=Zx9Q81aa7 for 2001:db8:0:0:0:0:0:1")
        val crash = RuntimeException(
            "GET https://linux.do/u/secret_reader.json?api_key=k9 failed for reader@example.com " +
                "from 203.0.113.7, cookie _t=abcSECRET42, mention @secret_reader, " +
                "token a1b2c3d4e5f6a7b8c9d0e1f2a3b4",
            cause,
        )
        CrashReports.record(context, "main", crash)

        harness.bootApp()
        harness.await("the crash prompt") {
            (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true
        }
        harness.layoutApp()
        val prompt = ShadowDialog.getLatestDialog() as AlertDialog
        val texts = viewsUnder(prompt.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("the prompt names the crash", texts.any { "异常退出" in it })
        harness.renderComposite(".amp/in/artifacts/nativedo/crash-prompt.png")
        prompt.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        harness.idle()

        val opened = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
            ?: throw AssertionError("去反馈 opened nothing")
        val url = opened.data!!
        println("crash report: url length = ${url.toString().length}")
        assertEquals("GitHub's own bug template", "github.com", url.host)
        assertEquals("bug_report.yml", url.getQueryParameter("template"))
        val logs = url.getQueryParameter("logs")!!
        println("crash report: logs =\n$logs")
        assertTrue("the exception and its cause", "Exception: java.lang.RuntimeException" in logs &&
            "Caused by: java.lang.IllegalStateException" in logs)
        assertTrue("with the frames that locate it", "CrashReportTest.aCrashIsOfferedOnceAsARedactedReport" in logs)
        for (secret in listOf("secret_reader", "reader@example.com", "203.0.113.7", "abcSECRET42",
                "api_key=k9", "Zx9Q81aa7", "2001:db8", "a1b2c3d4e5f6a7b8c9d0e1f2a3b4")) {
            assertFalse("the report carries no '$secret'", secret in logs || secret in url.toString())
        }
        assertTrue("redaction keeps the shape", "https://linux.do/<redacted>" in logs && "<email>" in logs && "<ip>" in logs)
        assertTrue("the site's version field is filled", url.getQueryParameter("version")!!.isNotEmpty())

        assertNull("a crash is asked about once", CrashReports.takePending(context))

        val exported = java.util.concurrent.atomic.AtomicReference<java.io.File?>()
        io.github.baba983.nativedo.core.session.SessionDiagnostics.export(context) { exported.set(it) }
        harness.await("the diagnostics export") { exported.get() != null }
        val names = java.util.zip.ZipFile(exported.get()!!).use { zip -> zip.entries().toList().map { it.name } }
        assertTrue("the export carries the report ($names)", names.any { it.matches(Regex("crashes/crash-\\d+\\.txt")) })
        harness.present(io.github.baba983.nativedo.settings.DiagnosticsFragment())
        harness.await("the diagnostics page") { harness.visibleFragmentName() == "DiagnosticsFragment" }
        harness.layoutApp()
        harness.renderApp("diagnostics-crash")
        harness.assertNoTelegramSideEffects()
    }

    private fun viewsUnder(root: View): List<View> =
        if (root is ViewGroup) listOf(root) + (0 until root.childCount).flatMap { viewsUnder(root.getChildAt(it)) }
        else listOf(root)
}
