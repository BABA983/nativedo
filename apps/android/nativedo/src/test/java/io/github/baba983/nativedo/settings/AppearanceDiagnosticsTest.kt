package io.github.baba983.nativedo.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.shadows.*
import io.github.baba983.nativedo.harness.textsOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.SharedConfig
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.RadioColorCell
import org.telegram.ui.Cells.SlideIntChooseView
import org.telegram.ui.Cells.TextCell
import org.telegram.ui.Cells.ThemePreviewMessagesCell
import org.telegram.ui.Cells.ThemesHorizontalListCell
import org.telegram.ui.Cells.WallpaperCell
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.MainTabsLayout
import org.telegram.utils.wallpaper.WallpaperFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    application = ApplicationLoader::class,
    instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowConnectionsManager::class, ShadowNativeByteBuffer::class, ShadowUtilities::class,
        ShadowMediaController::class, ShadowIntro::class, ShadowMrzRecognizer::class,
        ShadowRLottieNative::class, ShadowAnimatedFileNative::class, ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class, ShadowSQLitePreparedStatement::class,
    ],
)
internal class AppearanceDiagnosticsTest {
    @get:Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()
    private val list get() = checkNotNull(contentListOf(harness.activity))

    @Before
    fun openSettings() {
        site.start()
        site.serveFixture("u/baba/bookmarks.json", "user-bookmarks.json")
        site.serveFixture("u/baba.json", "user-profile.json")
        NativeDo.setContainerFactory { site.authenticatedContainer(it) }
        harness.bootApp()
        harness.await("home") { harness.visibleFragmentName() == "TopicListFragment" }
        harness.drawApp()
        val tabs = views(harness.activity.window.decorView).filterIsInstance<MainTabsLayout>().first()
        val tab = tabs.getChildAt(2)
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                tab.x + tab.width / 2f, tab.y + tab.height / 2f, 0)
            tabs.dispatchTouchEvent(event)
            event.recycle()
            harness.idle()
        }
        harness.await("settings tab") { harness.visibleFragmentName() == "SettingsFragment" }
    }

    @After
    fun stop() {
        site.stop()
    }

    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup) {
        (0 until root.childCount).flatMap { views(root.getChildAt(it)) }
    } else emptyList()

    private fun click(label: String) {
        val rows = list
        repeat(rows.adapter!!.itemCount) { position ->
            rows.scrollToPosition(position)
            harness.layoutApp()
            for (i in 0 until rows.childCount) {
                val row = rows.getChildAt(i)
                val index = rows.getChildAdapterPosition(row)
                if (index >= 0 && label in textsOf(row)) {
                    rows.clickItem(row, index)
                    return
                }
            }
        }
        error("Missing row: $label")
    }

    private fun items() = (list.adapter as UniversalAdapter).let { adapter ->
        (0 until adapter.itemCount).map { adapter.getItem(it) }
    }

    // The upstream preview parser tries to download a missing WLS wallpaper even for a local file.
    @Test
    fun importedThemePreviewStaysOffline() {
        val file = File(harness.context.cacheDir, "local.attheme")
        file.writeText("WLS=https://example.invalid/bg?slug=missing\n")
        val local = Theme.ThemeInfo(Theme.getCurrentTheme()).apply {
            name = file.name
            pathToFile = file.path
            assetName = null
            previewParsed = false
        }
        Theme.themes.add(local)
        try {
            val before = ShadowConnectionsManager.REQUEST_ATTEMPTS
            click("主题")
            harness.await("appearance") { harness.visibleFragment() is AppearanceFragment }
            val themes = views(list).filterIsInstance<ThemesHorizontalListCell>().single()
            themes.scrollToPosition(themes.adapter!!.itemCount - 1)
            harness.layoutApp()
            assertEquals("missing", local.slug)
            assertEquals(before, ShadowConnectionsManager.REQUEST_ATTEMPTS)
            harness.assertNoTelegramSideEffects()
        } finally {
            Theme.themes.remove(local)
            file.delete()
        }
    }

    // A long press must not apply a theme. A day/night switch must honor the saved local choice.
    @Test
    fun localThemeMenuAndDayNightSwitch() {
        click("主题")
        harness.await("appearance") { harness.visibleFragment() is AppearanceFragment }
        harness.idleClock(500)
        harness.layoutApp()
        val themes = views(list).filterIsInstance<ThemesHorizontalListCell>().single()
        val preview = views(list).filterIsInstance<ThemePreviewMessagesCell>().single()
        assertTrue(list.findContainingItemView(preview)!!.bottom <= list.findContainingItemView(themes)!!.top)
        harness.renderApp("appearance-local")
        val original = Theme.getActiveTheme()
        val night = Theme.getTheme("Night")
        val position = Theme.themes.filter { it.info == null && it.pathToFile == null }
            .sortedBy { it.sortIndex }.indexOf(night)
        themes.scrollToPosition(position)
        harness.layoutApp()
        assertTrue(themes.longClickItem(themes.findViewHolderForAdapterPosition(position)!!.itemView, position))
        harness.idleClock(400)
        harness.renderComposite(".amp/in/artifacts/nativedo/appearance-options.png")
        val menu = ShadowDialog.getLatestDialog().window!!.decorView
        views(menu).filterIsInstance<org.telegram.ui.ActionBar.AlertDialog.AlertDialogCell>()
            .single { "设为夜间切换主题" in textsOf(it) }.performClick()
        harness.idleClock(400)
        assertSame(original, Theme.getActiveTheme())
        fun toggle(label: String) {
            views(list).filterIsInstance<TextCell>().single { label in textsOf(it) }.performClick()
            harness.idleClock(800)
            harness.layoutApp()
        }
        toggle("切换到夜间模式")
        assertSame(night, Theme.getActiveTheme())
        harness.renderApp("appearance-night")
        toggle("切换到日间模式")
        assertFalse(Theme.isCurrentThemeDark())
        click("浏览主题")
        harness.idleClock(400)
        harness.renderComposite(".amp/in/artifacts/nativedo/appearance-browser.png")
        val options = views(ShadowDialog.getLatestDialog().window!!.decorView).filterIsInstance<RadioColorCell>()
        assertTrue(Theme.getCurrentTheme().getName() in textsOf(options.single { it.isChecked }))
        options.single { night.getName() in textsOf(it) }.performClick()
        harness.idleClock(800)
        assertSame(night, Theme.getActiveTheme())
        harness.assertNoTelegramSideEffects()
    }

    // A persisted size alone used to leave no immediate example. Reuse the same two messages.
    @Test
    fun changingSizeRelayoutsTheLivePreviewAndLocalChoicesShowSelection() {
        click("主题")
        harness.await("appearance") { harness.visibleFragment() is AppearanceFragment }
        fun preview() = views(list).filterIsInstance<ThemePreviewMessagesCell>().single()
        val messages = preview()
        assertEquals(2, messages.cells.size)
        val slider = views(list).filterIsInstance<SlideIntChooseView>().single()
        val bar = views(slider).filterIsInstance<org.telegram.ui.Components.SeekBarView>().single()
        fun choose(fraction: Float) {
            for (action in intArrayOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(0, 0, action, fraction * bar.width, bar.height / 2f, 0)
                bar.dispatchTouchEvent(event)
                event.recycle()
            }
            harness.idleClock(450)
            harness.layoutApp()
        }
        val slide = items().single { it.intCallback != null }.intCallback
        val original = SharedConfig.fontSize
        val wasDefault = SharedConfig.fontSizeIsDefault
        try {
            choose(.01f)
            assertEquals(12, SharedConfig.fontSize)
            val small = messages.height
            harness.renderApp("appearance-preview-small")
            choose(.8f)
            assertTrue(SharedConfig.fontSize >= 25)
            assertSame(messages, preview())
            assertTrue("larger messages have to reflow", small > 0 && messages.height > small)
            harness.renderApp("appearance-preview-large")
        } finally {
            slide.run(original)
            SharedConfig.fontSizeIsDefault = wasDefault
            if (wasDefault) harness.context.getSharedPreferences("mainconfig", 0).edit().remove("fons_size").apply()
        }
        harness.layoutApp()
        fun accents() = views(list).filterIsInstance<RadioColorCell>()
            .filter { it.contentDescription.toString().startsWith("强调色：") }
        val choices = accents()
        assertTrue(choices.size > 1)
        assertEquals(choices.size, choices.map { it.contentDescription }.distinct().size)
        assertTrue(choices.single { it.isChecked }.isSelected)
        val next = choices.last { !it.isChecked }
        next.performClick()
        harness.await("new accent checked") {
            accents().singleOrNull { it.isChecked }?.contentDescription == next.contentDescription
        }
        assertEquals(Theme.getCurrentTheme().themeAccents[choices.indexOf(next)].id,
            Theme.getCurrentTheme().currentAccentId)
        harness.idleClock(700)
        harness.topFragment()!!.finishFragment(false)
        harness.await("back to settings") { harness.visibleFragment() is SettingsFragment }
        click("主题")
        harness.await("appearance reopened") { harness.visibleFragment() is AppearanceFragment }
        harness.idleClock(500)
        harness.layoutApp()
        val selected = accents().single { it.isChecked }
        assertEquals(next.contentDescription, selected.contentDescription)
        val bounds = android.graphics.Rect()
        assertTrue(selected.getGlobalVisibleRect(bounds) && bounds.width() == selected.width)
        harness.renderApp("appearance-accent-reopened")
        val background = items().indexOfFirst { it.text == "从相册选择图片" }
        list.scrollToPosition(background)
        harness.layoutApp()
        fun wallpapers() = views(list).filterIsInstance<WallpaperCell>()
        wallpapers()[1].getChildAt(0).performClick()
        harness.await("solid background selected") { wallpapers()[1].getChildAt(0).isSelected }
        assertEquals(0xFFF5EBD7.toInt(), Theme.getActiveTheme().overrideWallpaper.color)
        harness.idleClock(4000)
        harness.renderApp("appearance-local-colors")
        views(list).single { it.contentDescription == "默认背景" }.performClick()
        assertNull(Theme.getActiveTheme().overrideWallpaper)
        harness.assertNoTelegramSideEffects()
    }

    // A late decode must neither replace the last choice nor leave a private JPEG behind.
    @Test
    fun newerWallpaperChoicesAndThemeChangesDiscardPendingPhotosEvenWhenTheLastPickFails() {
        click("主题")
        harness.await("appearance") { harness.visibleFragment() is AppearanceFragment }
        val page = harness.visibleFragment() as AppearanceFragment
        val theme = Theme.getActiveTheme()
        val originalAccent = theme.getAccent(false)
        val source = File(harness.context.cacheDir, "background.png")
        val bitmap = android.graphics.Bitmap.createBitmap(160, 320, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xFF94B6D4.toInt())
        source.outputStream().use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        fun result(file: File = source) = Intent().setData(Uri.fromFile(file))
        fun pick(file: File = source) {
            click("从相册选择图片")
            page.onActivityResultFragment(0x4e44, Activity.RESULT_OK, result(file))
        }
        fun pictures() = WallpaperFiles.getPicturesDirectory().list().orEmpty().toSet()
        val baseline = pictures()
        fun drained() {
            var done = false
            Utilities.globalQueue.postRunnable {
                org.telegram.messenger.AndroidUtilities.runOnUIThread { done = true }
            }
            harness.await("all photo results and stale-file cleanup") { done && pictures() == baseline }
        }
        click("从相册选择图片")
        val activity = shadowOf(harness.activity)
        val picker = activity.nextStartedActivityForResult.intent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
        activity.receiveResult(picker, Activity.RESULT_OK, result())
        harness.await("first photo applied") { !theme.overrideWallpaper?.fileName.isNullOrEmpty() }
        val first = theme.overrideWallpaper
        val stored = WallpaperFiles.userPicture(first.fileName)
        assertTrue(stored.isFile)
        pick()
        pick(File(source.parentFile, "missing.png"))
        harness.awaitNote("无法读取这张图片")
        harness.await("failed replacement retains only original photo") { pictures() == baseline + stored.name }
        assertSame(first, theme.overrideWallpaper)
        harness.renderApp("appearance-photo-failed-replacement")

        pick()
        views(list).single { it.contentDescription == "默认背景" }.performClick()
        drained()
        assertNull(theme.overrideWallpaper)
        pick()
        views(list).single { it.contentDescription == "纯色背景：米黄" }.performClick()
        drained()
        assertEquals(0xFFF5EBD7.toInt(), theme.overrideWallpaper.color)
        views(list).single { it.contentDescription == "默认背景" }.performClick()
        harness.idle()
        pick()
        list.scrollToPosition(0)
        harness.layoutApp()
        val themes = views(list).filterIsInstance<ThemesHorizontalListCell>().single()
        val other = Theme.getTheme(if (theme.key == "Day") "Night" else "Day")
        val prior = other.overrideWallpaper
        themes.selectTheme(other, themes.getChildAt(1))
        drained()
        assertSame(other, Theme.getActiveTheme())
        assertSame(prior, other.overrideWallpaper)
        assertNull(theme.overrideWallpaper)
        themes.selectTheme(theme, themes.getChildAt(0))
        harness.await("original theme") { Theme.getActiveTheme() === theme }
        pick()
        list.scrollToPosition(0)
        harness.layoutApp()
        val accent = views(list).filterIsInstance<RadioColorCell>()
            .first { !it.isChecked && it.contentDescription.toString().startsWith("强调色：") }
        accent.performClick()
        drained()
        assertFalse(theme.getAccent(false) === originalAccent)
        assertNull(theme.overrideWallpaper)
        assertNull(originalAccent.overrideWallpaper)
        harness.assertNoTelegramSideEffects()
    }

    // A save must own the progress state through the picker. Even close() can reject the write.
    @Test
    fun onlySavingLoadsAndARejectedCloseIsNotSuccess() {
        click("诊断")
        harness.await("diagnostics") { harness.visibleFragment() is DiagnosticsFragment }
        val activity = shadowOf(harness.activity)
        val save = "保存诊断日志到文件"
        fun checkState(busy: Boolean) {
            val actions = items().filter { it.id > 0 }
            assertTrue(actions.any { it.text == "分享诊断日志" })
            assertEquals(if (busy) listOf(save) else emptyList(), actions.filter { it.locked }.map { it.text })
            assertTrue(actions.all { it.enabled == !busy })
        }
        fun startSave(): Intent {
            click(save)
            harness.await("document picker") { activity.peekNextStartedActivityForResult() != null }
            checkState(true)
            val intent = activity.nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
            assertEquals("application/zip", intent.type)
            return intent
        }
        val first = startSave()
        harness.idleClock(300)
        repeat(12) { harness.drawApp(); harness.idleClock(20) }
        harness.renderApp("diagnostics-saving")
        activity.receiveResult(first, Activity.RESULT_CANCELED, null)
        harness.idle()
        checkState(false)

        val main = Thread.currentThread()
        for (reject in listOf(true, false)) {
            val picker = startSave()
            val destination = Uri.parse("content://documents/diagnostics-$reject.zip")
            val output = object : ByteArrayOutputStream() {
                var writer: Thread? = null
                var closed = false
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    writer = Thread.currentThread()
                    super.write(bytes, offset, length)
                }
                override fun close() {
                    closed = true
                    if (reject) throw IOException()
                    super.close()
                }
            }
            shadowOf(harness.context.contentResolver).registerOutputStream(destination, output)
            activity.receiveResult(picker, Activity.RESULT_OK, Intent().setData(destination))
            harness.awaitNote(if (reject) "保存失败" else "已保存")
            assertTrue(output.closed)
            assertFalse(output.writer == null || output.writer === main)
            ZipInputStream(output.toByteArray().inputStream()).use { assertEquals("build.txt", it.nextEntry.name) }
            checkState(false)
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun leavingBeforeTheExportCallbackDoesNotLaunchThePicker() {
        click("诊断")
        harness.await("diagnostics") { harness.visibleFragment() is DiagnosticsFragment }
        val page = harness.visibleFragment() as DiagnosticsFragment
        click("保存诊断日志到文件")
        page.finishFragment(false)
        // The writer serializes clear/export callbacks; a second export fences the first callback.
        var drained = false
        io.github.baba983.nativedo.core.session.SessionDiagnostics.export(harness.context) { drained = true }
        harness.await("export callback after leaving") { drained && page.isFinished }
        assertNull(shadowOf(harness.activity).peekNextStartedActivityForResult())
        harness.assertNoTelegramSideEffects()
    }
}
