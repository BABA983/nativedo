package io.github.baba983.nativedo.settings

import android.content.Context
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AutoDeleteMediaTask
import org.telegram.messenger.BuildVars
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The cleanup Telegram runs from `LaunchActivity.checkFreeDiscSpace`, which this client never
 * hosts: cached media expires after the reader's keep period, the oldest media goes first once the
 * total passes the reader's limit, abandoned upload copies, recordings and update packages are
 * swept after a day, and debug logs after ten days (upstream's `SharedConfig.checkLogsToDelete`).
 *
 * <p>Upstream's `AutoDeleteMediaTask` is not reused: it skips the cache directory when expiring by
 * age - where most of this client's media lives - and its per-chat rules need Telegram's account.
 * Age is a file's modification time, the one usage time the platform reports reliably. Files
 * upstream marks as in use (`AutoDeleteMediaTask.usingFilePaths`) and its `drafts` directory are
 * never touched, and nothing outside the cache directories - session, cookies, drafts, read
 * positions - is in reach.</p>
 *
 * <p>It runs at most once a day when the app comes to the front, and at once after the reader
 * changes a setting.</p>
 */
object StorageJanitor {

    const val PREFS = "nativedo.storage"
    private const val KEY_KEEP_DAYS = "keep_days"
    private const val KEY_LIMIT_MB = "limit_mb"
    private const val KEY_LAST_SWEEP = "last_sweep"

    /** Keep periods the screen offers, in days; 0 keeps media until the limit removes it. */
    @JvmField val KEEP_DAYS = intArrayOf(3, 7, 30, 0)

    /** Limits the screen offers, in MB; 0 is no limit. */
    @JvmField val LIMIT_MB = intArrayOf(300, 1024, 2048, 5120, 0)

    private const val DEFAULT_KEEP_DAYS = 7
    private const val DEFAULT_LIMIT_MB = 1024
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val LOG_KEEP_MS = 10 * DAY_MS

    /** The app's own scratch directories under the private cache: picked uploads, recordings, update packages. */
    internal val TEMP_DIRS = listOf("reply-media", "voice-recordings", "updates")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @JvmStatic
    fun keepDays(context: Context): Int = prefs(context).getInt(KEY_KEEP_DAYS, DEFAULT_KEEP_DAYS)

    @JvmStatic
    fun limitMb(context: Context): Int = prefs(context).getInt(KEY_LIMIT_MB, DEFAULT_LIMIT_MB)

    /** Stores the reader's keep period and limit, then sweeps with them at once. */
    @JvmStatic
    fun update(context: Context, keepDays: Int, limitMb: Int, onDone: Runnable?) {
        prefs(context).edit().putInt(KEY_KEEP_DAYS, keepDays).putInt(KEY_LIMIT_MB, limitMb).apply()
        sweep(context.applicationContext, onDone)
    }

    /** The app came to the front: sweeps when the last sweep is a day old. */
    @JvmStatic
    fun onForeground(context: Context) {
        val last = prefs(context).getLong(KEY_LAST_SWEEP, 0L)
        if (Math.abs(System.currentTimeMillis() - last) < DAY_MS) return
        sweep(context.applicationContext, null)
    }

    private fun sweep(context: Context, onDone: Runnable?) {
        val now = System.currentTimeMillis()
        prefs(context).edit().putLong(KEY_LAST_SWEEP, now).apply()
        val keepDays = keepDays(context)
        val limitMb = limitMb(context)
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { sweepMedia(now, keepDays, limitMb) }
                runCatching { sweepTemp(context, now - DAY_MS) }
                runCatching { sweepLogs(now) }
            }
            onDone?.run()
        }
    }

    private fun sweepMedia(now: Long, keepDays: Int, limitMb: Int) {
        // Upstream's directories may share a path; every file is counted and judged once.
        val files = LinkedHashMap<String, File>()
        for (dir in StorageLoader.cacheDirs()) collect(dir, files)
        var remaining = files.values.toMutableList()
        if (keepDays > 0) {
            val cutoff = now - keepDays * DAY_MS
            remaining = remaining.filterNot { it.lastModified() < cutoff && deleteUnused(it) }.toMutableList()
        }
        if (limitMb > 0) {
            val limit = limitMb * 1024L * 1024L
            var total = remaining.sumOf { it.length() }
            for (file in remaining.sortedBy { it.lastModified() }) {
                if (total <= limit) break
                val size = file.length()
                if (deleteUnused(file)) total -= size
            }
        }
    }

    private fun collect(dir: File, into: MutableMap<String, File>) {
        val children = StorageLoader.mediaChildren(dir)
        for (child in children) {
            if (child.isDirectory) {
                collect(child, into)
            } else if (child.name != ".nomedia" && !AutoDeleteMediaTask.usingFilePaths.contains(child.absolutePath)) {
                into[child.absolutePath] = child
            }
        }
    }

    // A file may have acquired an owner since the size scan.
    private fun deleteUnused(file: File): Boolean =
        file.absolutePath !in AutoDeleteMediaTask.usingFilePaths && file.delete()

    /** Count only deleted bytes: a locked descendant can keep its directory alive. */
    internal fun clearUnused(file: File, cutoff: Long = Long.MAX_VALUE): Long {
        if (file.absolutePath in AutoDeleteMediaTask.usingFilePaths) return 0L
        if (file.isDirectory) {
            val bytes = StorageLoader.mediaChildren(file).sumOf { clearUnused(it, cutoff) }
            if (file.lastModified() < cutoff) deleteUnused(file)
            return bytes
        }
        val size = file.length()
        return if (file.lastModified() < cutoff && deleteUnused(file)) size else 0L
    }

    /** Age alone cannot distinguish an abandoned copy from a draft still awaiting retry. */
    internal fun sweepTemp(context: Context, cutoff: Long): Long = TEMP_DIRS.sumOf { name ->
        File(context.cacheDir, name).listFiles()?.sumOf { clearUnused(it, cutoff) } ?: 0L
    }

    private fun sweepLogs(now: Long) {
        if (!BuildVars.LOGS_ENABLED) return
        val dir = AndroidUtilities.getLogsDir() ?: return
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < now - LOG_KEEP_MS) deleteUnused(file)
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
