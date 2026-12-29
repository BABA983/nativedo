package io.github.baba983.nativedo.app

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the installed app may do and what other apps may start in it, read through the package manager
 * from the merged manifest. Both lists are written out here because upstream's manifest is merged
 * into ours: a new upstream release can add to them without a line of this app changing.
 */
internal class MergedManifestTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun handlers(intent: Intent) = context.packageManager
        .queryIntentActivities(intent.setPackage(context.packageName), 0).map { it.activityInfo.name }

    @Test
    fun onlySiteLinksAndSharesResolveToTheShell() {
        val shell = listOf(NativeDoActivity::class.java.name)
        for (url in listOf("tg://resolve?domain=telegram", "tgb://open", "tonsite://open",
            "https://t.me/telegram", "https://telegram.me/telegram", "https://telegram.dog/telegram")) {
            assertTrue(url, handlers(Intent(Intent.ACTION_VIEW, Uri.parse(url))).isEmpty())
        }
        for (url in listOf("https://linux.do/t/welcome/123", "https://linux.do/t/123/4",
            "https://linux.do/c/develop/4", "https://linux.do/tag/15-tag/15",
            "https://linux.do/tags/c/develop/4/15-tag/15", "https://linux.do/chat/c/-/71/9001",
            "nativedo://topic/123", "nativedo://topic/123/4", "linuxdo://topic/123",
            "linuxdo://topic/123/4", "nativedo://linux.do/t/123/4")) {
            assertEquals(url, shell, handlers(Intent(Intent.ACTION_VIEW, Uri.parse(url))))
        }
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            for (type in listOf("text/plain", "image/png", "video/mp4", "application/pdf")) {
                assertEquals(type, shell, handlers(Intent(action).setType(type)))
            }
        }
    }

    @Test
    fun incomingSharesKeepTheTitleAndOnlyExternalContent() {
        val image = Uri.parse("content://com.example.gallery/shot.png")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putExtra(Intent.EXTRA_SUBJECT, "A page").putExtra(Intent.EXTRA_TEXT, "https://example.com/a")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(
                Uri.parse("content://${context.packageName}.provider/private.png"), image,
                Uri.parse("file:///private.png")))
        assertEquals(SharedContent("A page", "https://example.com/a", listOf(image)), SharedContent.from(context, intent))
    }

    @Test
    fun theAppAsksOnlyForWhatItUses() {
        val asked = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
            .map { it.removePrefix("android.permission.") }
            .filterNot { it.endsWith(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") }
        assertEquals(
            sortedSetOf(
                "INTERNET", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE",
                "CAMERA", "RECORD_AUDIO", "MODIFY_AUDIO_SETTINGS",
                "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO",
                "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE",
                // Upstream's music player, for the sounds SiteAudio leaves to it.
                "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "WAKE_LOCK",
                // The notification check, which is kept across a restart of the phone.
                "POST_NOTIFICATIONS", "RECEIVE_BOOT_COMPLETED",
                "VIBRATE", "REQUEST_INSTALL_PACKAGES",
            ),
            asked.toSortedSet(),
        )
    }

    @Test
    fun otherAppsCanStartOnlyThisAppsOwnScreen() {
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        val info = context.packageManager.getPackageInfo(context.packageName, flags)
        val open = (info.activities.orEmpty().toList() + info.services.orEmpty() + info.receivers.orEmpty() +
            info.providers.orEmpty()).filter { it.exported }.map { it.name }
            .filterNot { it.startsWith("androidx.") || it.startsWith("com.google.") }
            // Debug builds only.
            .filterNot { it.endsWith(".GlassProbeActivity") }
        assertEquals(
            sortedSetOf(
                "io.github.baba983.nativedo.app.NativeDoActivity",
                "io.github.baba983.nativedo.notifications.NotificationCheckService",
                // Upstream's player, which stops itself when nothing is playing.
                "org.telegram.messenger.MusicPlayerService",
            ),
            open.toSortedSet(),
        )
    }

    // The shipped manifest removes both upstream widget engines. Even a non-exported service
    // can start an isolated process with no access to the app's preferences.
    @Test
    fun theInstalledAppCannotStartTheIsolatedWidgetProcess() {
        val flags = PackageManager.GET_SERVICES or PackageManager.MATCH_DISABLED_COMPONENTS
        val services = context.packageManager.getPackageInfo(context.packageName, flags).services.orEmpty()
        val isolated = services.filter {
            it.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0 || it.processName.endsWith(":widgets") ||
                it.name.startsWith("org.telegram.utils.twidget.WidgetEngineService")
        }
        assertTrue("Unexpected isolated services: ${isolated.map { it.name }}", isolated.isEmpty())
    }
}
