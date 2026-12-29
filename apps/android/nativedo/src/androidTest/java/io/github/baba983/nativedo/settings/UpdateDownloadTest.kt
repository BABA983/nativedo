package io.github.baba983.nativedo.settings

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.update.AppUpdates
import io.github.baba983.nativedo.update.ChecksumMismatchException
import io.github.baba983.nativedo.update.UpdateApk
import io.github.baba983.nativedo.update.UpdateInfo
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class UpdateDownloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val site = FakeDiscourseSite()
    private val client = OkHttpClient()
    private val target = File(context.cacheDir, "updates/nativedo-9.9.9.apk")
    private val results = LinkedBlockingQueue<Pair<File?, Exception?>>()
    private val published = ByteArray(64_000) { it.toByte() }

    @Before fun start() { site.start() }

    @After fun stop() {
        site.stop()
        target.delete()
    }

    private fun download(progress: AppUpdates.Progress = AppUpdates.Progress {}) : () -> Unit {
        val sha = MessageDigest.getInstance("SHA-256").digest(published).joinToString("") { "%02x".format(it) }
        val info = UpdateInfo(999999, "9.9.9", apks = mapOf(
            "universal" to UpdateApk(site.url("release.apk"), sha),
        ))
        return AppUpdates.download(context, client, info, progress) { file, error -> results.add(file to error) }
    }

    @Test fun onlyTheVerifiedDownloadIsReadableByTheInstaller() {
        site.serveResponse("release.apk") { MockResponse().setBody("corrupt") }
        download()
        val (rejected, error) = checkNotNull(results.poll(15, TimeUnit.SECONDS))
        assertNull(rejected)
        assertTrue(error is ChecksumMismatchException)
        assertFalse(target.exists())

        site.serveResponse("release.apk") { MockResponse().setBody(Buffer().write(published)) }
        download()
        val (file, failure) = checkNotNull(results.poll(15, TimeUnit.SECONDS))
        assertNull(failure)
        val intent = AppUpdates.installIntent(context, checkNotNull(file))
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = checkNotNull(intent.data)
        assertEquals("${context.packageName}.provider", uri.authority)
        assertArrayEquals(published, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    @Test fun cancellingAPartialDownloadDiscardsItWithoutReportingSuccessOrFailure() {
        site.serveResponse("release.apk") {
            MockResponse().setBody(Buffer().write(published)).throttleBody(1024, 200, TimeUnit.MILLISECONDS)
        }
        val started = CountDownLatch(1)
        val cancel = download { if (it in 1..99) started.countDown() }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        assertTrue(target.exists())
        cancel()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (target.exists() && System.nanoTime() < deadline) Thread.sleep(25)
        assertFalse(target.exists())
        assertTrue(results.isEmpty())
    }
}
