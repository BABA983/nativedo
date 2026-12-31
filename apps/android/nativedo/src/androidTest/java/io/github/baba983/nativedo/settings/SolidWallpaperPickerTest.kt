package io.github.baba983.nativedo.settings

import io.github.baba983.nativedo.app.ShellFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class SolidWallpaperPickerTest : ShellFixture() {
    @Test fun onlyTheCheckmarkCommitsAnOpaqueColorOnce() {
        launch()
        await("home") { page != null }
        val applied = mutableListOf<Int>()
        lateinit var picker: SolidWallpaperPicker
        fun open() {
            scenario.onActivity { activity ->
                picker = SolidWallpaperPicker(activity, null, 0xff234567.toInt()) { applied.add(it) }
                picker.show()
                picker.setColor(0x417abcde)
            }
            await("color picker") { picker.containerView.isShown && picker.containerView.width > 0 }
        }
        open()
        scenario.onActivity { picker.dismiss() }
        await("cancel") { !picker.isShowing }
        assertTrue(applied.isEmpty())
        open()
        scenario.onActivity {
            val done = views(picker.containerView).single { it.contentDescription == "应用纯色背景" }
            assertTrue(done.performClick())
            picker.dismiss()
        }
        await("confirm") { !picker.isShowing }
        assertEquals(listOf(0xff7abcde.toInt()), applied)
    }
}
