package io.github.baba983.nativedo.settings

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.AutoDeleteMediaTask
import org.telegram.messenger.FileLoader
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.CacheControlActivity.ClearCacheButton
import org.telegram.ui.Cells.CheckBoxCell
import org.telegram.ui.Components.SlideChooseView
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.MainTabsLayout
import java.io.File

/**
 * The storage screen and its one dangerous button.
 *
 * <p>The failure this pins: the cache this client clears lives in the same app-private storage as
 * everything else, so a sweep that is too wide would take the reader's login with it. Clearing has
 * to empty the media directories and leave the session - cookie jar and stored identity - exactly
 * where it was.</p>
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
internal class StorageTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        site.start()
        site.serveFixture("u/baba.json", "user-preferences.json")
        NativeDo.setContainerFactory { context ->
            site.authenticatedContainer(context).also { container = it }
        }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun changingTheSliderOnlySweepsOnceTheReaderAppliesIt() {
        val shell = bootToSettings()
        clickNamedRow("缓存占用与清理")
        harness.await("storage") { currentFragmentName(shell) == "StorageFragment" }
        harness.idleClock(500)
        val cached = File(FileLoader.checkDirectory(FileLoader.MEDIA_DIR_CACHE), "five-days.bin")
        cached.writeBytes(ByteArray(4096))
        assertTrue(cached.setLastModified(System.currentTimeMillis() - 5 * 86_400_000L))

        val list = checkNotNull(contentListOf(harness.activity))
        list.scrollToPosition(list.adapter!!.itemCount - 1)
        harness.layoutApp()
        val sliders = viewsUnder(list).filterIsInstance<SlideChooseView>()
        fun slider(value: String) = sliders.single { it.createAccessibilityNodeInfo().text.toString() == value }
        val back = android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        assertTrue(slider("1 GB").performAccessibilityAction(back, null))
        assertTrue(slider("1 周").performAccessibilityAction(back, null))
        harness.drawApp()
        harness.idleClock(400)
        harness.renderApp("storage-sliders")
        assertTrue(cached.exists())
        fun applySettings(): AlertDialog {
            clickNamedRow("应用自动清理设置")
            return ShadowDialog.getLatestDialog() as AlertDialog
        }
        val preview = applySettings()
        assertTrue(textsOf(preview.window!!.decorView).any { "300 MB" in it && "3 天" in it })
        harness.renderComposite(".amp/in/artifacts/nativedo/storage-limits-confirm.png")
        confirmButton(preview, "取消")
        assertTrue(StorageJanitor.limitMb(harness.context) == 1024)
        assertTrue(StorageJanitor.keepDays(harness.context) == 7)
        assertTrue(cached.exists())
        assertTrue(slider("300 MB").performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        confirmButton(applySettings(), "应用")
        harness.await("only the confirmed three-day limit removes the old file") { !cached.exists() }
        assertTrue(StorageJanitor.keepDays(harness.context) == 3)
        assertTrue(StorageJanitor.limitMb(harness.context) == 1024)
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun manualAndAutomaticCleanupSkipLockedFilesButDeleteTheirStaleNeighbours() {
        bootToSettings()
        val cache = FileLoader.checkDirectory(FileLoader.MEDIA_DIR_CACHE)!!
        val media = File(cache, "nested-media").apply { mkdirs() }
        val uploads = File(harness.context.cacheDir, "reply-media").apply { mkdirs() }
        fun stale(parent: File, name: String) = File(parent, name).apply {
            writeBytes(ByteArray(123))
            assertTrue(setLastModified(System.currentTimeMillis() - 10 * 86_400_000L))
        }
        val locked = listOf(stale(media, "busy.bin"), stale(uploads, "retry.bin"))
        val recent = File(uploads, "fresh.bin").apply { writeText("new") }
        locked.forEach { AutoDeleteMediaTask.lockFile(it) }
        try {
            val expired = listOf(stale(media, "expired.bin"), stale(uploads, "orphan.bin"))
            var done = false
            StorageJanitor.update(harness.context, 3, 0) { done = true }
            harness.await("the automatic sweep") { done }
            assertTrue(expired.none { it.exists() })
            assertTrue(locked.all { it.exists() })

            val stale = listOf(stale(media, "unused.bin"), stale(uploads, "abandoned.bin"))
            var freed: Long? = null
            StorageLoader.clear { freed = it }
            harness.await("the manual sweep") { freed != null }
            assertTrue(freed!! >= 246L)
            assertTrue(stale.none { it.exists() })
            assertTrue(locked.all { it.exists() })
            assertTrue(recent.exists())
        } finally {
            locked.forEach { AutoDeleteMediaTask.unlockFile(it) }
        }
        var cleared = false
        StorageLoader.clear { cleared = true }
        harness.await("the copies are eligible again") { cleared }
        assertTrue(locked.none { it.exists() })
        assertTrue(recent.exists())
        harness.assertNoTelegramSideEffects()
    }

    // A selected parent must not absorb a nested image root; duplicate aliases must not inflate
    // the amount in the dialog, and cancelling must not perform even a partial sweep.
    @Test
    fun onlyConfirmedGroupsAreClearedAndTheChartRowsCountEachEligibleFileOnce() {
        bootToSettings()
        val cache = File(harness.context.cacheDir, "group-test").apply { mkdirs() }
        val docs = File(cache, "docs").apply { mkdirs() }
        val images = File(docs, "images").apply { mkdirs() }
        FileLoader.setMediaDirs(android.util.SparseArray<File>().apply {
            put(FileLoader.MEDIA_DIR_CACHE, cache)
            put(FileLoader.MEDIA_DIR_AUDIO, cache)
            put(FileLoader.MEDIA_DIR_VIDEO_PUBLIC, cache)
            put(FileLoader.MEDIA_DIR_DOCUMENT, docs)
            put(FileLoader.MEDIA_DIR_FILES, File(docs, "."))
            put(FileLoader.MEDIA_DIR_IMAGE, images)
            put(FileLoader.MEDIA_DIR_IMAGE_PUBLIC, images)
        })
        fun file(dir: File, name: String, length: Int) = File(dir, name).apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(length))
        }
        val document = file(docs, "manual.pdf", 8192)
        val photo = file(images, "photo.jpg", 16384)
        java.nio.file.Files.createSymbolicLink(File(docs, "alias").toPath(), images.toPath())
        val cached = file(cache, "avatar.bin", 4096)
        val draft = file(docs, "drafts/keep", 4096)
        val marker = file(docs, ".nomedia", 7)
        val busy = file(docs, "busy", 4096)
        val scratch = File(harness.context.cacheDir, "reply-media")
        val recent = file(scratch, "upload", 4096)
        val stale = file(scratch, "old", 2048)
        assertTrue(stale.setLastModified(System.currentTimeMillis() - 7_200_000L))
        AutoDeleteMediaTask.lockFile(busy)
        try {
            clickNamedRow("缓存占用与清理")
            harness.await("storage") { harness.visibleFragment() is StorageFragment }
            val list = checkNotNull(contentListOf(harness.activity))
            val adapter = list.adapter as UniversalAdapter
            fun clear() = viewsUnder(list).filterIsInstance<ClearCacheButton>().single().getChildAt(0)
            fun toggle(group: Int) {
                harness.layoutApp()
                fun current() = viewsUnder(list).filterIsInstance<CheckBoxCell>().firstOrNull {
                    adapter.getItem(list.getChildAdapterPosition(it))?.id == group
                }
                val cell = checkNotNull(current())
                val previous = cell.isChecked
                list.clickItem(cell, list.getChildAdapterPosition(cell))
                harness.await("checkbox $group toggled") { current()?.isChecked == !previous }
            }
            harness.layoutApp()
            harness.await("eligible bytes measured") { clear().isClickable }
            harness.layoutApp()
            val eligible = listOf(document, photo, cached, stale).sumOf { it.length() }
            assertEquals("清理缓存\t" + AndroidUtilities.formatFileSize(eligible), clear().contentDescription.toString())
            assertEquals(listOf(photo.length(), document.length(), cached.length() + stale.length()).map {
                AndroidUtilities.formatFileSize(it)
            }, viewsUnder(list).filterIsInstance<CheckBoxCell>().map { it.valueTextView.text.toString() })
            toggle(StorageLoader.IMAGES)
            toggle(StorageLoader.OTHER)
            toggle(StorageLoader.DOCUMENTS)
            assertFalse(clear().isClickable)
            toggle(StorageLoader.DOCUMENTS)
            val amount = AndroidUtilities.formatFileSize(document.length())
            assertEquals("清理所选缓存\t$amount", clear().contentDescription.toString())
            harness.idleClock(500)
            harness.renderApp("storage-documents-selected")
            val chart = viewsUnder(list).filterIsInstance<org.telegram.ui.Components.CacheChart>().single()
            fun touch(action: Int, radius: Float) {
                val event = android.view.MotionEvent.obtain(0, 0, action, chart.width / 2f,
                    chart.height / 2f + AndroidUtilities.dp(radius), 0)
                chart.dispatchTouchEvent(event)
                event.recycle()
            }
            touch(android.view.MotionEvent.ACTION_DOWN, 81f)
            val docsRow = list.findViewHolderForAdapterPosition((0 until adapter.itemCount).single {
                adapter.getItem(it).id == StorageLoader.DOCUMENTS
            })!!.itemView
            harness.drawApp() // CacheChart starts the selection animation on its first draw.
            harness.idleClock(200)
            harness.renderApp("storage-documents-pressed")
            assertTrue(list.selectorRect.centerY() in docsRow.top..docsRow.bottom)
            assertTrue(android.R.attr.state_pressed in list.selectorDrawable.state)
            touch(android.view.MotionEvent.ACTION_MOVE, 0f)
            assertFalse(android.R.attr.state_pressed in list.selectorDrawable.state)
            touch(android.view.MotionEvent.ACTION_MOVE, 81f)
            assertTrue(android.R.attr.state_pressed in list.selectorDrawable.state)
            touch(android.view.MotionEvent.ACTION_CANCEL, 81f)
            assertFalse(android.R.attr.state_pressed in list.selectorDrawable.state)
            touch(android.view.MotionEvent.ACTION_DOWN, 81f)
            touch(android.view.MotionEvent.ACTION_UP, 81f)
            assertFalse(android.R.attr.state_pressed in list.selectorDrawable.state)
            assertEquals("清理所选缓存\t$amount", clear().contentDescription.toString())
            assertTrue(clear().performClick())
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            val message = textsOf(dialog.window!!.decorView).single { "将清理" in it }
            assertTrue("文件" in message && amount in message && "图片" !in message && "其他缓存" !in message)
            harness.renderComposite(".amp/in/artifacts/nativedo/storage-documents-confirm.png")
            confirmButton(dialog, "取消")
            assertTrue(document.exists())
            assertTrue(clear().performClick())
            confirmButton(ShadowDialog.getLatestDialog() as AlertDialog, "清理")
            harness.await("selected bytes remeasured") {
                !document.exists() && !clear().isClickable && clear().contentDescription.toString().trim() == "清理所选缓存"
            }
            assertTrue(listOf(photo, cached, draft, marker, busy, recent, stale).all { it.isFile })
            assertTrue(container.cookieJar.hasAuthenticatedCookies())
            harness.assertNoTelegramSideEffects()
        } finally {
            AutoDeleteMediaTask.unlockFile(busy)
        }
    }

    @Test
    fun clearingTheCacheEmptiesTheMediaFilesAndKeepsTheSession() {
        val shell = bootToSettings()

        val cacheDir = FileLoader.checkDirectory(FileLoader.MEDIA_DIR_CACHE)
            ?: throw AssertionError("the media directories are not initialised")
        // A device has these on its external storage, which the harness does not.
        FileLoader.setMediaDirs(android.util.SparseArray<File>().apply {
            put(FileLoader.MEDIA_DIR_CACHE, cacheDir)
            put(FileLoader.MEDIA_DIR_IMAGE, File(cacheDir.parentFile, "test-images").apply { mkdirs() })
            put(FileLoader.MEDIA_DIR_DOCUMENT, File(cacheDir.parentFile, "test-documents").apply { mkdirs() })
        })
        val cached = File(cacheDir, "nativedo-cache-test.bin")
        cached.writeBytes(ByteArray(4096))
        File(FileLoader.checkDirectory(FileLoader.MEDIA_DIR_IMAGE)!!, "nativedo-photo.jpg").writeBytes(ByteArray(20_000))
        File(FileLoader.checkDirectory(FileLoader.MEDIA_DIR_DOCUMENT)!!, "nativedo-file.bin").writeBytes(ByteArray(9_000))
        assertTrue("the cache file is on disk before the sweep", cached.exists())

        clickNamedRow("缓存占用与清理")
        harness.await("the storage screen") { currentFragmentName(shell) == "StorageFragment" }
        harness.layoutApp()
        harness.idleClock(1500)
        harness.renderApp("settings-storage")
        val button = viewsUnder(checkNotNull(contentListOf(harness.activity))).filterIsInstance<ClearCacheButton>().single()
        assertTrue(button.getChildAt(0).performClick())
        val confirm = ShadowDialog.getLatestDialog() as? AlertDialog
            ?: throw AssertionError("clearing the cache asked nothing")
        confirmButton(confirm, "清理")

        harness.await("the cached file to be swept") { !cached.exists() }
        assertTrue(
            "clearing a cache must not clear the cookies the session is made of",
            container.cookieJar.hasAuthenticatedCookies(),
        )
        assertNotNull(
            "or the identity the app stores",
            container.sessionStore.snapshot(),
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The cleanup upstream runs from its own launch screen runs here when the app comes to the
     * front. The failure modes: media that outlived the keep period left behind; past the limit,
     * the newest file deleted instead of the oldest; an abandoned upload copy kept forever, or one
     * still in use swept; and a sweep wide enough to take the session.
     */
    @Test
    fun theDailySweepExpiresOldMediaAndKeepsTheNewestUnderTheLimit() {
        val context = harness.context
        context.getSharedPreferences(StorageJanitor.PREFS, 0).edit().clear().putInt("limit_mb", 300).commit()
        // The static FileLoader can still point at the preceding Robolectric app's cache.
        FileLoader.setMediaDirs(org.telegram.messenger.ImageLoader.getInstance().createMediaPaths())
        val cacheDir = FileLoader.checkDirectory(FileLoader.MEDIA_DIR_CACHE)
            ?: throw AssertionError("the media directories are not initialised")
        val now = System.currentTimeMillis()
        val hour = 60L * 60 * 1000
        fun file(dir: File, name: String, bytes: Long, age: Long): File = File(dir, name).also {
            dir.mkdirs()
            java.io.RandomAccessFile(it, "rw").use { raf -> raf.setLength(bytes) }
            it.setLastModified(now - age)
        }
        val expired = file(cacheDir, "sweep-expired.bin", 4096, 10 * 24 * hour)
        val olderLarge = file(cacheDir, "sweep-older-large.bin", 200L * 1024 * 1024, 24 * hour)
        val newerLarge = file(cacheDir, "sweep-newer-large.bin", 200L * 1024 * 1024, 2 * hour)
        val recent = file(cacheDir, "sweep-recent.bin", 4096, hour)
        val uploads = File(context.cacheDir, "reply-media")
        val abandoned = file(uploads, "1-abandoned.jpg", 4096, 48 * hour)
        val inFlight = file(uploads, "2-in-flight.jpg", 4096, 0)

        bootToSettings()
        assertEquals(300, StorageJanitor.limitMb(harness.activity))
        assertEquals(cacheDir, FileLoader.checkDirectory(FileLoader.MEDIA_DIR_CACHE))
        harness.await("the abandoned upload to expire") { !abandoned.exists() }
        assertFalse("the oldest large file is evicted", olderLarge.exists())

        assertFalse("media past the one-week keep period expires", expired.exists())
        assertTrue("past the 300 MB limit the newest large file stays", newerLarge.exists())
        assertTrue("and so does recent media", recent.exists())
        assertTrue("an upload copy from this session is not swept", inFlight.exists())
        assertTrue("the session's cookies stay", container.cookieJar.hasAuthenticatedCookies())
        assertNotNull("and so does its identity", container.sessionStore.snapshot())
        newerLarge.delete()
        harness.assertNoTelegramSideEffects()
    }

    // ------------------------------------------------------------------ shell traversal

    private fun bootToSettings(): NativeDoActivity {
        val shell = harness.bootApp()
        harness.await("the topic list to load") { currentFragmentName(shell) == "TopicListFragment" }
        harness.drawApp()
        val tabs = viewsUnder(harness.activity.findViewById(android.R.id.content))
            .filterIsInstance<MainTabsLayout>().firstOrNull()
            ?: throw AssertionError("the shell shows no tab strip")
        val tab = tabs.getChildAt(2)
        val x = tab.x + tab.width / 2f
        val y = tab.y + tab.height / 2f
        for (action in intArrayOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(
                android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(), action, x, y, 0)
            tabs.dispatchTouchEvent(event)
            harness.idle()
        }
        harness.await("the settings screen") { currentFragmentName(shell) == "SettingsFragment" }
        harness.layoutApp()
        return shell
    }

    private fun currentFragmentName(shell: NativeDoActivity): String? = harness.visibleFragmentName()

    private fun textsOf(view: View): List<String> {
        val texts = viewsUnder(view)
        return texts.filterIsInstance<TextView>().map { it.text.toString() } +
            texts.filterIsInstance<org.telegram.ui.ActionBar.SimpleTextView>()
                .mapNotNull { it.text?.toString() } +
            texts.filterIsInstance<org.telegram.ui.Components.AnimatedTextView>()
                .mapNotNull { it.text?.toString() }
    }

    /** A tap on the row labelled [label], scrolling the list down when the row is below the fold. */
    private fun clickNamedRow(label: String) {
        harness.layoutApp()
        val list = contentListOf(harness.activity) ?: throw AssertionError("no list on the screen")
        fun find(): View? = (0 until list.childCount).map { list.getChildAt(it) }
            .firstOrNull { label in textsOf(it) }
        var child = find()
        if (child == null) {
            list.scrollToPosition((list.adapter?.itemCount ?: 1) - 1)
            harness.layoutApp()
            child = find()
        }
        val row = child ?: throw AssertionError("no $label row")
        list.clickItem(row, list.getChildAdapterPosition(row))
        harness.idle()
    }

    /** The dialog's own button with that label: the reader's answer, not the title that says it. */
    private fun confirmButton(dialog: AlertDialog, label: String) {
        val button = viewsUnder(dialog.window!!.decorView)
            .filterIsInstance<TextView>()
            .lastOrNull { it.text.toString() == label }
            ?: throw AssertionError("the dialog has no $label button")
        button.performClick()
        harness.idle()
    }

    private fun viewsUnder(root: View): List<View> {
        val found = mutableListOf<View>()
        fun walk(view: View) {
            found += view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))
                }
            }
        }
        walk(root)
        return found
    }
}
