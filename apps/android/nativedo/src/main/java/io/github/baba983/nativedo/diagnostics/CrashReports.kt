package io.github.baba983.nativedo.diagnostics

import android.content.Context
import android.net.Uri
import android.os.Build
import io.github.baba983.nativedo.BuildConfig
import java.io.File

/**
 * The app's own crash record: an uncaught exception is written to a small local file before the
 * process dies, the next launch offers to report it, and the diagnostics export carries it.
 * Nothing is uploaded; a report leaves the device only when the reader sends it themselves.
 *
 * <p>A report is the exception's class, its redacted message and its stack frames. Frames are
 * code locations - class, method, file and line - and carry no reader data; the message can (a
 * URL, a username in a path, an address), so it goes through [redact] and is cut short. Recording
 * is on regardless of the session-diagnostics switch: it holds only this redacted shape, at most
 * [KEEP] files, and a crash cannot be asked about after the fact.</p>
 */
object CrashReports {

    private const val KEEP = 5
    private const val MAX_FRAMES = 40
    private const val MAX_CAUSES = 5
    private const val MAX_MESSAGE = 300
    private const val PREFERENCES = "nativedo_crash_reports"
    private const val KEY_PENDING = "pending"
    private val NAME = Regex("crash-\\d+\\.txt")
    const val ISSUE_URL = "https://github.com/BABA983/nativedo/issues/new"

    @Volatile private var installed = false

    /** Chains before the handler already installed, so the system still ends the process. */
    @JvmStatic
    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(app, thread.name, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Writes one report synchronously - the process is about to die - and marks it unread. */
    @JvmStatic
    fun record(context: Context, threadName: String, error: Throwable): File {
        val dir = directory(context).apply { mkdirs() }
        val time = System.currentTimeMillis()
        val file = File(dir, "crash-$time.txt")
        file.writeText(header(time, threadName) + "\n" + format(error))
        reports(context).drop(KEEP).forEach { it.delete() }
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putString(KEY_PENDING, file.name).commit()
        return file
    }

    /** The report from the last crash nobody has been asked about yet; asking clears the mark. */
    @JvmStatic
    fun takePending(context: Context): String? {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val name = preferences.getString(KEY_PENDING, null) ?: return null
        preferences.edit().remove(KEY_PENDING).apply()
        return File(directory(context), name).takeIf { it.isFile }?.readText()
    }

    /** The newest report on the device, for the diagnostics page. */
    @JvmStatic
    fun latest(context: Context): String? = reports(context).firstOrNull()?.readText()

    /** The report files, newest first; only this object's own names, never a directory dump. */
    @JvmStatic
    fun reports(context: Context): List<File> =
        directory(context).listFiles { file -> NAME.matches(file.name) }
            ?.sortedByDescending { it.name.removePrefix("crash-").removeSuffix(".txt").toLongOrNull() ?: 0L }
            .orEmpty()

    @JvmStatic
    fun clear(context: Context): Boolean {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().remove(KEY_PENDING).apply()
        return reports(context).map { it.delete() }.all { it }
    }

    /**
     * GitHub's new-issue page on the bug template, prefilled with what the template asks: the
     * version, the system and device, the build, and [report] as the log. The reader still reads
     * and submits it themselves. The log is cut to keep the URL inside what browsers accept.
     */
    @JvmStatic
    fun issueUrl(report: String?): String {
        val builder = Uri.parse(ISSUE_URL).buildUpon()
            .appendQueryParameter("template", "bug_report.yml")
            .appendQueryParameter("version", BuildConfig.VERSION_NAME)
            .appendQueryParameter("android", "Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}")
            .appendQueryParameter("build", if (BuildConfig.BUILD_TYPE == "release") "release" else "debug")
        if (report != null) {
            builder.appendQueryParameter("title", "[Bug]: " + report.lineSequence()
                .firstOrNull { it.startsWith("Exception: ") }?.removePrefix("Exception: ")?.take(80).orEmpty())
            builder.appendQueryParameter("logs", report.take(5000))
        }
        return builder.build().toString()
    }

    private fun header(time: Long, threadName: String): String =
        "format=1\nversion=${BuildConfig.VERSION_NAME}\nversion_code=${BuildConfig.VERSION_CODE}\n" +
            "build_type=${BuildConfig.BUILD_TYPE}\nandroid_sdk=${Build.VERSION.SDK_INT}\n" +
            "time_ms=$time\nthread=${redact(threadName)}\n"

    private fun format(error: Throwable): String {
        val out = StringBuilder()
        var current: Throwable? = error
        var depth = 0
        val seen = HashSet<Throwable>()
        while (current != null && depth < MAX_CAUSES && seen.add(current)) {
            out.append(if (depth == 0) "Exception: " else "Caused by: ")
                .append(current.javaClass.name)
            current.message?.let { out.append(": ").append(redact(it).take(MAX_MESSAGE)) }
            out.append('\n')
            val frames = current.stackTrace
            frames.take(MAX_FRAMES).forEach { out.append("\tat ").append(it).append('\n') }
            if (frames.size > MAX_FRAMES) out.append("\t... ${frames.size - MAX_FRAMES} more\n")
            current = current.cause
            depth++
        }
        return out.toString()
    }

    /*
     * What a message can carry that is the reader's: a URL (its path and query can hold a topic,
     * a username or a token), a username in one of the site's own paths, a mention, an email, an
     * address, a cookie or token assignment, or an opaque value long enough to be a secret.
     * Order matters: assignments and URLs go first, so their parts are not half-replaced by the
     * narrower rules after them.
     */
    private val RULES: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        Regex("(?i)\\b(_t|_forum_session|cf_clearance|csrf[\\w-]*|[\\w-]*token|password|cookie|authorization|session|key)\\s*[=:]\\s*[^\\s;,&]+")
            to { m -> m.groupValues[1] + "=<redacted>" },
        Regex("(?i)\\b([a-z][a-z0-9+.-]*)://([^/\\s\"'<>?#]*)[^\\s\"'<>]*")
            to { m -> "${m.groupValues[1]}://${m.groupValues[2].substringAfterLast('@')}/<redacted>" },
        Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+") to { _ -> "<email>" },
        Regex("(?i)(/u/|/users/|private-messages(?:-sent|-unread|-archive)?/|/user_avatar/[^/\\s]+/)[^/\\s.?]+")
            to { m -> m.groupValues[1] + "<user>" },
        Regex("(?<![\\w.])@[\\w.-]{2,}") to { _ -> "@<user>" },
        Regex("\\b(\\d{1,3}\\.){3}\\d{1,3}\\b") to { _ -> "<ip>" },
        Regex("(?i)\\b([0-9a-f]{1,4}:){3,7}[0-9a-f]{1,4}\\b") to { _ -> "<ip>" },
        // A token mixes digits into a long run; a long class or method name does not.
        Regex("[A-Za-z0-9_\\-+/=]{24,}") to { m ->
            if (m.value.count { it.isDigit() } >= 4) "<redacted>" else m.value
        },
    )

    @JvmStatic
    fun redact(text: String): String =
        RULES.fold(text) { acc, (pattern, replace) -> pattern.replace(acc, replace) }

    private fun directory(context: Context) = File(context.noBackupFilesDir, "crash-reports")
}
