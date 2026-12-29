package io.github.baba983.nativedo.core.session

import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.rules.ExternalResource

/** The device keeps the WebView jar and the active reader across test methods. */
internal class FreshSession : ExternalResource() {
    override fun before() = reset()
    override fun after() = reset()

    private fun reset() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val cleared = CountDownLatch(1)
        instrumentation.runOnMainSync {
            CookieManager.getInstance().removeAllCookies { cleared.countDown() }
        }
        check(cleared.await(10, TimeUnit.SECONDS)) { "WebView did not clear cookies" }
        for (name in listOf("cookie_store", "session_store", "device_key", "read_cache")) {
            instrumentation.targetContext.getSharedPreferences("nativedo.$name", 0).edit().clear().commit()
        }
    }
}
