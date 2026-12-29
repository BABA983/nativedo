package io.github.baba983.nativedo.topic

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.hooks.NativeDoHooks
import io.github.baba983.nativedo.topic.DiscourseImageBridge.PhotoDownload
import io.github.baba983.nativedo.topic.DiscourseImageBridge.VideoDownload
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

internal class TopicImageTest {
    private val site = FakeDiscourseSite()
    private val bridge = DiscourseImageBridge
    private lateinit var client: OkHttpClient
    private val files = mutableSetOf<File>()

    @Before
    fun start() {
        site.start()
        client = site.authenticatedContainer(InstrumentationRegistry.getInstrumentation().targetContext).imageOkHttpClient
    }

    @After
    fun stop() {
        site.stop()
        files.forEach { it.delete() }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(80, 48, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bitmap.recycle()
        return bytes.toByteArray()
    }

    @Test
    fun previewOnlyThenRefusedOriginalKeepsThePreviewUntilRetrySucceeds() = runBlocking {
        val image = bridge.prepare("<a class='lightbox' href='/full.png'>" +
            "<img src='/small.png' width='320' height='180'></a>", site.baseUrl).images.single()
        val previews = bridge.previewLocalFiles(image)
        val originals = bridge.localFiles(image)
        files.addAll(previews + originals)
        val small = png(Color.MAGENTA)
        val full = png(Color.CYAN)
        site.serveImage("small.png", small)
        site.serveResponse("full.png") { MockResponse().setResponseCode(403) }
        var ready = false
        bridge.downloadPhoto(client, image, original = false) { ready = true }
        assertTrue(ready)
        assertFalse("full.png" in site.requestPaths)
        assertEquals(PhotoDownload.Failed("HTTP 403"), bridge.downloadPhoto(client, image) {})
        assertTrue(originals.none { it.exists() })
        previews.forEach { assertArrayEquals(small, it.readBytes()) }
        site.serveResponse("full.png") { MockResponse().setBody(Buffer().write(full)) }
        assertEquals(PhotoDownload.Stored, bridge.downloadPhoto(client, image) {})
        originals.forEach { assertArrayEquals(full, it.readBytes()) }
        assertEquals(1, site.requestPaths.count { it == "small.png" })
        assertEquals(2, site.requestPaths.count { it == "full.png" })
        assertTrue(site.cookieHeaderFor("full.png")?.contains("_t=") == true)
    }

    @Test
    fun duplicateReadersShareOneTransferAndCancelLeavesNoPartialFile() = runBlocking {
        val image = bridge.prepare("<img src='/slow.png' width='300' height='200'>", site.baseUrl).images.single()
        val name = bridge.photoFileName(image)
        files.addAll(bridge.localFiles(image))
        site.serveThrottled("slow.png", ByteArray(65536), "image/png", 1024, 250)
        val first = async { bridge.downloadPhoto(client, image) {} }
        withTimeout(5000) { while ("slow.png" !in site.requestPaths) delay(20) }
        val second = async { bridge.downloadPhoto(client, image) {} }
        delay(150)
        NativeDoHooks.onMediaBlockCancel(name)
        assertEquals(PhotoDownload.Cancelled, first.await())
        assertEquals(PhotoDownload.Cancelled, second.await())
        assertEquals(1, site.requestPaths.count { it == "slow.png" })
        assertFalse(NativeDoHooks.isFileLoading(name))
        assertNoPartialFiles()
    }

    private fun assertNoPartialFiles() {
        for (file in files) {
            assertFalse(file.exists())
            assertTrue(file.parentFile!!.list().orEmpty().none { it.startsWith(file.name + ".") && it.endsWith(".part") })
        }
    }

    @Test
    fun videoCapRefusalAndCancellationAllowANewDownload() = runBlocking {
        val video = bridge.prepare("<video poster='/cover.png'><source src='/clip.mp4'></video>", site.baseUrl).videos.single()
        val file = bridge.videoFile(video)
        files.add(file)
        val document = bridge.videoDocument(video)
        assertEquals(site.url("clip.mp4"), (document as NativeDoHooks.StreamedDocument).streamUri().toString())
        assertFalse("clip.mp4" in site.requestPaths)
        site.serveResponse("clip.mp4") { MockResponse().setHeader("Content-Length", 25 * 1024 * 1024 + 1) }
        assertEquals(VideoDownload.TooLarge, bridge.downloadVideo(client, video))
        site.serveResponse("clip.mp4") { MockResponse().setResponseCode(403) }
        assertEquals(VideoDownload.Failed, bridge.downloadVideo(client, video))
        site.serveThrottled("clip.mp4", ByteArray(65536), "video/mp4", 1024, 250)
        val fetch = async { bridge.downloadVideo(client, video) }
        withTimeout(5000) { while (site.requestPaths.count { it == "clip.mp4" } < 3) delay(20) }
        val name = bridge.videoFileName(video)
        assertTrue(NativeDoHooks.isFileLoading(name))
        NativeDoHooks.onMediaBlockCancel(name)
        assertEquals(VideoDownload.Cancelled, fetch.await())
        assertFalse(NativeDoHooks.isFileLoading(name))
        assertNoPartialFiles()
        site.serveResponse("clip.mp4") { MockResponse().setBody("complete") }
        repeat(2) { assertEquals(VideoDownload.Stored, bridge.downloadVideo(client, video)) }
        assertEquals("complete", file.readText())
        assertEquals(4, site.requestPaths.count { it == "clip.mp4" })
        assertTrue(site.cookieHeaderFor("clip.mp4")?.contains("_t=") == true)
    }

    @Test
    fun attachmentIsPublishedOnlyAfterACompleteDownload() = runBlocking {
        val body = bridge.prepare("<p><a class='attachment' href='/guide.pdf'>../guide.pdf</a> (1.5 KB)</p>", site.baseUrl)
        val attachment = body.attachments.single()
        val file = bridge.attachmentFile(attachment)
        files.add(file)
        assertEquals("${attachment.id}_guide.pdf", file.name)
        assertEquals(1536L, bridge.documentFor(attachment).size)
        assertNull(bridge.cacheAttachment(client, attachment))
        assertFalse("guide.pdf" in site.requestPaths)
        site.serveResponse("guide.pdf") { MockResponse().setBody("") }
        attachment.progress.value = 0f
        assertNull(bridge.cacheAttachment(client, attachment))
        assertNull(attachment.progress.value)
        assertNoPartialFiles()
        site.serveResponse("guide.pdf") { MockResponse().setBody("whole") }
        attachment.progress.value = 0f
        assertEquals(file, bridge.cacheAttachment(client, attachment))
        assertEquals(1f, attachment.progress.value)
        assertEquals("whole", file.readText())
        assertEquals(5L, bridge.documentFor(attachment).size)
        assertEquals(file, bridge.cacheAttachment(client, attachment))
        assertEquals(2, site.requestPaths.count { it == "guide.pdf" })
    }
}
