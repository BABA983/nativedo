package io.github.baba983.nativedo.settings

import io.github.baba983.nativedo.app.ShellFixture
import io.github.baba983.nativedo.core.model.LoginDevice
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Test
import org.telegram.ui.ActionBar.AlertDialog

internal class LoginDevicesTest : ShellFixture() {
    @Test fun firstRefusalOnlyRestoresTheFirstDevice() {
        val path = "u/baba/preferences/revoke-auth-token"
        val release = CountDownLatch(1)
        site.serveFixture("u/baba.json", "user-preferences.json")
        site.serveResponse(path) {
            if (site.requestBodiesFor(path).size == 1) {
                release.await(15, TimeUnit.SECONDS)
                MockResponse().setResponseCode(422).setBody("""{"errors":["refused"]}""")
            } else MockResponse().setBody("""{"success":"OK"}""")
        }
        launch()
        await("home") { "latest.json" in site.requestPaths }
        val screen = PreferencesFragment(PreferencesFragment.MODE_DEVICES)
        scenario.onActivity { it.present(screen) }
        fun devices() = screen.listView.adapter.let { adapter ->
            (0 until adapter.itemCount).mapNotNull { adapter.getItem(it)?.`object` as? LoginDevice }
        }
        await("three devices") { devices().size == 3 }
        try {
            for (id in listOf(7002L, 7003L)) {
                scenario.onActivity {
                    screen.confirmRevoke(devices().single { it.id == id })
                    (screen.visibleDialog as AlertDialog).getButton(-1).performClick()
                }
                await("request for $id") {
                    "token_id=$id" in site.requestBodiesFor(path) && devices().none { it.id == id }
                }
            }
        } finally {
            release.countDown()
        }
        await("failed device restored") { devices().any { it.id == 7002L } }
        scenario.onActivity {
            assertEquals(listOf(7001L, 7002L), devices().map { device -> device.id })
            assertEquals(listOf("token_id=7002", "token_id=7003"), site.requestBodiesFor(path))
        }
    }
}
