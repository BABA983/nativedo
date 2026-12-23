package io.github.baba983.nativedo.update

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import io.github.baba983.nativedo.BuildConfig
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/** One APK of a release, as the release workflow writes it into `update.json`. */
@Serializable
data class UpdateApk(val url: String, val sha256: String, val size: Long = 0)

/** The latest release's `update.json`: what it is, what changed, and one APK per ABI. */
@Serializable
data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val notes: String = "",
    /** [notes] as GitHub renders them on the release page; empty in feeds older than the field. */
    val notesHtml: String = "",
    val page: String = "",
    val apks: Map<String, UpdateApk> = emptyMap(),
) {
    /** The device's preferred ABI first, else the universal package. */
    fun apkFor(abis: Array<String>): UpdateApk? =
        abis.firstNotNullOfOrNull { apks[it] } ?: apks["universal"]
}

/** The downloaded file is not the one the release published. */
class ChecksumMismatchException : IOException("checksum mismatch")

/**
 * Checks GitHub's latest release for a newer build and installs it through the system installer.
 *
 * <p>The feed is the release's own `update.json` (written by the release workflow), so a release
 * is visible to the app exactly when it is the latest release. A newer build is one with a larger
 * `versionCode`. A downloaded APK reaches the installer only when its SHA-256 matches the feed; the
 * installer itself still refuses an APK signed with another key. The debug build is a separate
 * package that releases never update, so it does not check.</p>
 */
object AppUpdates {
    fun interface Checked { fun done(newer: UpdateInfo?, error: Exception?) }
    fun interface Newer { fun found(info: UpdateInfo) }
    fun interface Progress { fun percent(value: Int) }
    fun interface Downloaded { fun done(apk: File?, error: Exception?) }

    const val DEFAULT_FEED = "https://github.com/BABA983/nativedo/releases/latest/download/update.json"

    @JvmField var feedUrl = DEFAULT_FEED
    @JvmField var enabled = !BuildConfig.DEBUG

    private const val PREFS = "nativedo_updates"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_SKIPPED = "skipped_version_code"
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun installedVersionCode(context: Context): Long =
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    /** Answers on the main thread with the newer release, or null when this build is current. */
    @JvmStatic
    fun check(context: Context, client: OkHttpClient, onDone: Checked) {
        val app = context.applicationContext
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { fetch(client) } }
            result.fold(
                { info ->
                    val newer = info.versionCode > installedVersionCode(app) &&
                        info.apkFor(Build.SUPPORTED_ABIS) != null
                    onDone.done(info.takeIf { newer }, null)
                },
                { error -> onDone.done(null, error as? Exception ?: IOException(error)) },
            )
        }
    }

    /** The automatic check: at most once a day, quiet on failure, and silent for a skipped version. */
    @JvmStatic
    fun checkDaily(context: Context, client: OkHttpClient, onNewer: Newer) {
        if (!enabled) return
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0) in 0 until DAY_MS) return
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        check(context, client) { newer, _ ->
            if (newer != null && newer.versionCode != prefs.getLong(KEY_SKIPPED, 0)) onNewer.found(newer)
        }
    }

    /** The reader declined this version; the daily check stays quiet until a later one. */
    @JvmStatic
    fun skip(context: Context, versionCode: Long) {
        prefs(context).edit().putLong(KEY_SKIPPED, versionCode).apply()
    }

    private fun fetch(client: OkHttpClient): UpdateInfo {
        val request = Request.Builder().url(feedUrl).header("Cache-Control", "no-cache").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("update feed answered ${response.code}")
            return json.decodeFromString(UpdateInfo.serializer(), response.body!!.string())
        }
    }

    /**
     * Downloads this device's APK into the cache and checks its SHA-256 while writing it. A file
     * that does not match is deleted and answered as [ChecksumMismatchException]. The returned
     * function stops it: the partial file is dropped and neither callback is called again.
     */
    fun download(context: Context, client: OkHttpClient, info: UpdateInfo, progress: Progress, onDone: Downloaded): () -> Unit {
        val dir = File(context.cacheDir, "updates")
        val apk = info.apkFor(Build.SUPPORTED_ABIS)
        val call = apk?.let { client.newCall(Request.Builder().url(it.url).build()) }
        val job = scope.launch {
            if (apk == null || call == null) return@launch onDone.done(null, IOException("no APK for this device"))
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    dir.deleteRecursively()
                    dir.mkdirs()
                    val target = File(dir, "nativedo-${info.versionName}.apk")
                    val digest = MessageDigest.getInstance("SHA-256")
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw IOException("download answered ${response.code}")
                        val body = response.body!!
                        val total = body.contentLength().takeIf { it > 0 } ?: apk.size
                        var read = 0L
                        var shown = -1
                        body.byteStream().use { input ->
                            target.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    output.write(buffer, 0, n)
                                    digest.update(buffer, 0, n)
                                    read += n
                                    val percent = if (total > 0) (read * 100 / total).toInt().coerceAtMost(100) else 0
                                    if (percent != shown) {
                                        shown = percent
                                        launch(Dispatchers.Main) { progress.percent(percent) }
                                    }
                                }
                            }
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actual.equals(apk.sha256, ignoreCase = true)) {
                        target.delete()
                        throw ChecksumMismatchException()
                    }
                    target
                }
            }
            if (!isActive) {
                File(dir, "nativedo-${info.versionName}.apk").delete()
                return@launch
            }
            result.fold(
                { file -> onDone.done(file, null) },
                { error -> onDone.done(null, error as? Exception ?: IOException(error)) },
            )
        }
        return {
            job.cancel()
            // The read on the way does not notice the job; closing its connection ends it.
            call?.cancel()
        }
    }

    /** Hands a verified APK to the system installer, which asks for the install permission itself. */
    @JvmStatic
    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".provider", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
