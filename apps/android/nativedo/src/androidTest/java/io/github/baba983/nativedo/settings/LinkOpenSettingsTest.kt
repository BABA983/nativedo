package io.github.baba983.nativedo.settings

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.hooks.NativeDoHooks
import io.github.baba983.nativedo.settings.LinkOpenSettings.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkOpenSettingsTest {
    @Test fun togglingInAppKeepsBothOutsideChoicesAndSeparateExceptions() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = target.getSharedPreferences("test_link_modes", 0)
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        val original = NativeDoHooks.isWebBrowserOpenInAppEnabled()
        try {
            prefs.edit().clear().putBoolean("open_links_in_app", false).apply()
            with(LinkOpenSettings) {
                assertEquals(Mode.CUSTOM_TAB, mode(context))
                addException(context, "www.inside.example")
                setCustomTabs(context, false)
                setInApp(context, true)
                assertEquals(Mode.IN_APP, mode(context))
                addException(context, "outside.example")
                assertEquals(setOf("outside.example"), exceptions(context))
                setInApp(context, false)
                assertEquals(Mode.EXTERNAL, mode(context))
                assertEquals(setOf("inside.example"), exceptions(context))
                setCustomTabs(context, true)
                setInApp(context, true)
                setInApp(context, false)
                assertEquals(Mode.CUSTOM_TAB, mode(context))
            }
        } finally {
            NativeDoHooks.setWebBrowserOpenInAppEnabled(original)
            prefs.edit().clear().apply()
        }
    }
}
