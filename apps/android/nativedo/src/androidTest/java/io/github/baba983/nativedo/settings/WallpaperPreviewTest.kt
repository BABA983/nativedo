package io.github.baba983.nativedo.settings

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import io.github.baba983.nativedo.app.ShellFixture
import java.io.File
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.ThemePreviewMessagesCell
import org.telegram.utils.wallpaper.WallpaperFiles

internal class WallpaperPreviewTest : ShellFixture() {
    @Test fun backingOutKeepsThePreviousWallpaperAndOnlyConfirmSavesThePhoto() {
        launch()
        await("home") { page != null }
        val photo = File.createTempFile("background", ".png", context.cacheDir)
        photo.outputStream().use { stream ->
            val bitmap = Bitmap.createBitmap(120, 200, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff236745.toInt())
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
        val appearance = object : AppearanceFragment() {
            override fun startActivityForResult(intent: Intent, requestCode: Int) {
                check(intent.action == Intent.ACTION_OPEN_DOCUMENT)
                onActivityResultFragment(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(photo)))
            }

            fun pick() {
                val adapter = listView.adapter
                val index = (0 until adapter.itemCount).single { adapter.getItem(it).text == "从相册选择图片" }
                onClick(adapter.getItem(index), listView, index, 0f, 0f)
            }
        }
        scenario.onActivity { it.layout.presentFragment(appearance) }
        await("appearance") { page === appearance }
        val theme = Theme.getActiveTheme()
        val original = theme.overrideWallpaper
        fun preview() {
            scenario.onActivity { appearance.pick() }
            await("photo preview") {
                page !== appearance && views(window.decorView).any { it is ThemePreviewMessagesCell && it.isShown } &&
                    views(window.decorView).any { it.contentDescription == "设置背景" && it.isShown }
            }
            assertSame(original, theme.overrideWallpaper)
        }
        try {
            preview()
            scenario.onActivity { it.page!!.finishFragment() }
            await("cancel") { page === appearance }
            assertSame(original, theme.overrideWallpaper)
            preview()
            scenario.onActivity { activity ->
                assertTrue(views(activity.window.decorView).single { it.contentDescription == "设置背景" }.performClick())
            }
            await("applied") { page === appearance && theme.overrideWallpaper !== original }
            assertTrue(WallpaperFiles.userPicture(theme.overrideWallpaper.fileName).length() > 0)
        } finally {
            photo.delete()
            scenario.onActivity {
                theme.setOverrideWallpaper(original)
                Theme.reloadWallpaper(true)
            }
        }
    }
}
