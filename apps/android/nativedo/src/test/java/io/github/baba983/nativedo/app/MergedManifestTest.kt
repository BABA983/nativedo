package io.github.baba983.nativedo.app

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.telegram.messenger.ApplicationLoader

/**
 * What the installed app may do and what other apps may start in it, read through the package manager
 * from the merged manifest. Both lists are written out here because upstream's manifest is merged
 * into ours: a new upstream release can add to them without a line of this app changing.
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
internal class MergedManifestTest {

    private val context: Context get() = org.robolectric.RuntimeEnvironment.getApplication()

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

    /**
     * The crash seen on a device: upstream's isolated process has no storage, and this app's startup
     * read its preferences there.
     */
    @Test
    fun theIsolatedProcessStartsWithoutTouchingStorage() {
        val name = org.telegram.utils.twidget.WidgetEngineService::class.java.getDeclaredField("processName")
            .apply { isAccessible = true }
        val instance = ApplicationLoader.applicationLoaderInstance
        val before = ApplicationLoader.applicationContext
        val real = name.get(null)
        val opened = mutableListOf<String>()
        try {
            name.set(null, context.packageName + ":widgets")
            val app = NativeDoApplication()
            ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
                .apply { isAccessible = true }
                .invoke(app, object : ContextWrapper(context) {
                    override fun getApplicationContext(): Context = this
                    override fun getSharedPreferences(file: String, mode: Int): android.content.SharedPreferences {
                        opened += file
                        throw IllegalStateException("no storage in an isolated process")
                    }
                })
            app.onCreate()
            assertTrue("nothing is read: $opened", opened.isEmpty())
        } finally {
            name.set(null, real)
            ApplicationLoader.applicationLoaderInstance = instance
            ApplicationLoader.applicationContext = before
        }
    }
}
