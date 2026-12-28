package io.github.baba983.nativedo.notifications

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.baba983.nativedo.R
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.model.NotificationItem
import io.github.baba983.nativedo.core.model.NotificationPage
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.telegram.messenger.FileLog

/**
 * The site's notifications in the system's shade while the app is away. There is no push gateway,
 * so a system job asks for the newest page about every quarter of an hour, which is as often as the
 * platform allows. The check only reads: it never marks anything read, never says the reader is
 * present, and a refusal or a challenge never touches the session - the next visit deals with that.
 */
object SystemNotifications {

    const val ACTION_OPEN = "io.github.baba983.nativedo.OPEN_NOTIFICATION"
    const val EXTRA_READER = "notification_reader"
    private const val PREFS = "nativedo.system_notifications"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_ASKED = "asked"
    private const val KEY_LEFT_AT = "left_at"
    private const val KEY_KNOWN = "known."
    private const val CHANNEL = "nativedo.replies"
    private const val TAG = "nativedo.site"
    private const val SUMMARY_ID = 0
    private const val JOB_ID = 0x4e44
    private const val PERMISSION_REQUEST = 0x4e45

    /**
     * What is worth an interruption: the types Discourse itself pushes (`PostAlerter`'s
     * `NOTIFIABLE_TYPES`), a chat mention, an invitation to a private message and a reminder the
     * reader set. Likes, badges and edits wait in the list.
     */
    private val TYPES = setOf(1, 2, 3, 6, 7, 9, 11, 15, 17, 24, 27, 28, 29, 36)

    /** The app is in front, where its own badges say what arrived. */
    @Volatile
    private var inFront = false

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether something would be shown: the reader's choice here and the system's permission. */
    @JvmStatic
    fun isOn(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        return preferences(context).getBoolean(KEY_ENABLED, true) && manager.areNotificationsEnabled() &&
            manager.getNotificationChannelCompat(CHANNEL)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    /** The settings switch. Turning it on asks for the permission, or opens the system's page for it. */
    @JvmStatic
    fun toggle(activity: Activity) {
        val on = !isOn(activity)
        preferences(activity).edit().putBoolean(KEY_ENABLED, on).apply()
        if (!on) {
            clear(activity)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            NotificationManagerCompat.from(activity).areNotificationsEnabled() && !isOn(activity)
        ) {
            activity.startActivity(
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL),
            )
        } else if (!isOn(activity) && !request(activity)) {
            activity.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                    .putExtra("app_package", activity.packageName)
                    .putExtra("app_uid", activity.applicationInfo.uid),
            )
        }
    }

    /** Asks for the permission once, where the reader first looks at what the site has for them. */
    @JvmStatic
    fun askOnce(activity: Activity?) {
        if (activity != null && !preferences(activity).getBoolean(KEY_ASKED, false) &&
            preferences(activity).getBoolean(KEY_ENABLED, true)
        ) {
            request(activity)
        }
    }

    /** False when the system would not show its question any more, or has none to show. */
    private fun request(activity: Activity): Boolean {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val asked = preferences(activity).getBoolean(KEY_ASKED, false)
        if (asked && !activity.shouldShowRequestPermissionRationale(permission)) return false
        preferences(activity).edit().putBoolean(KEY_ASKED, true).apply()
        activity.requestPermissions(arrayOf(permission), PERMISSION_REQUEST)
        return true
    }

    @JvmStatic
    fun onForeground() {
        inFront = true
    }

    /** The app left the screen: the checks go on from here. A job already waiting keeps its turn. */
    @JvmStatic
    fun onBackground(context: Context) {
        inFront = false
        preferences(context).edit().putLong(KEY_LEFT_AT, System.currentTimeMillis()).apply()
        if (!isOn(context) || reader(context) == null) return
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(JOB_ID) != null) return
        scheduler.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, NotificationCheckService::class.java))
                .setPeriodic(TimeUnit.MINUTES.toMillis(15))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build(),
        )
    }

    /** The reader is gone or wants no more of these: nothing of theirs stays in the shade. */
    @JvmStatic
    fun clear(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        cancelShown(context)
    }

    /** The reader has the list in front of them, so nothing on it is news any more. */
    fun onListRead(context: Context, username: String, page: NotificationPage) {
        know(context, username, page)
        cancelShown(context)
    }

    /** One check; the job's whole work. */
    suspend fun check(context: Context) {
        val username = reader(context)
        if (username == null || !isOn(context)) {
            clear(context)
            return
        }
        if (inFront) return
        val page = NativeDo.container(context).discourseApiClient.peekNotifications(username)
        // The reader may have come back, signed out or changed while the answer was on its way.
        if (inFront || reader(context) != username || !isOn(context)) return
        val known = preferences(context).getLong(KEY_KNOWN + username, -1)
        val leftAt = preferences(context).getLong(KEY_LEFT_AT, 0)
        val news = page.items.filter { item ->
            !item.isRead && item.type in TYPES &&
                // Without a list read to go by, what the site already had when the reader left is old.
                if (known >= 0) item.id > known else createdAt(item) >= leftAt
        }
        know(context, username, page)
        show(context, username, news, page.items.filter { it.isRead }.map(::shadeId))
    }

    private fun reader(context: Context): String? {
        val container = NativeDo.container(context)
        if (!container.cookieJar.hasAuthenticatedCookies() && !container.deviceKeyStore.isKeyModeEnabled()) {
            return null
        }
        return container.sessionStore.snapshot()?.username?.takeIf { it.isNotBlank() }
    }

    private fun know(context: Context, username: String, page: NotificationPage) {
        val newest = page.items.maxOfOrNull { it.id } ?: 0
        val key = KEY_KNOWN + username
        if (newest > preferences(context).getLong(key, -1)) {
            preferences(context).edit().putLong(key, newest).apply()
        }
    }

    private fun createdAt(item: NotificationItem): Long =
        runCatching { Instant.parse(item.createdAt).toEpochMilli() }.getOrDefault(0)

    private fun shadeId(item: NotificationItem): Int =
        (item.id and 0x7fffffff).toInt().coerceAtLeast(SUMMARY_ID + 1)

    private fun cancelShown(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        manager.activeNotifications.filter { it.tag == TAG }.forEach { manager.cancel(TAG, it.id) }
    }

    @Suppress("MissingPermission") // [isOn] was just asked, and a refused post is a no-op.
    private fun show(context: Context, username: String, news: List<NotificationItem>, read: List<Int>) {
        val manager = NotificationManagerCompat.from(context)
        // The page may omit older items, and a swipe only changes the system's copy.
        val active = manager.activeNotifications.filter { it.tag == TAG }
        val summary = active.firstOrNull { it.id == SUMMARY_ID }?.notification
        val children = active.mapTo(mutableSetOf()) { it.id }
        children.remove(SUMMARY_ID)
        read.forEach { if (children.remove(it)) manager.cancel(TAG, it) }
        news.mapTo(children, ::shadeId)
        if (children.isEmpty()) {
            if (summary != null) manager.cancel(TAG, SUMMARY_ID)
            return
        }
        val title = "${children.size} 条新通知"
        if (news.isEmpty() && summary?.extras?.getCharSequence(Notification.EXTRA_TITLE) == title) return
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName("回复与提及")
                .build(),
        )
        // The summary holds the group together, and is what the shade shows of it when it is folded.
        manager.notify(
            TAG, SUMMARY_ID,
            builder(context)
                .setContentTitle(title)
                .setGroupSummary(true)
                .setContentIntent(open(context, username, null))
                .build(),
        )
        // Oldest first, so the newest ends on top.
        news.asReversed().forEach { item -> manager.notify(TAG, shadeId(item), notification(context, username, item)) }
    }

    private fun notification(context: Context, username: String, item: NotificationItem): Notification {
        val row = DiscourseNotifications.row(item)
        return builder(context)
            .setContentTitle(row.name)
            .setContentText(row.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(row.message))
            .setWhen(row.date * 1000L)
            .setShowWhen(true)
            .setContentIntent(open(context, username, item))
            .build()
    }

    private fun builder(context: Context) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.nativedo_notification)
        .setGroup(TAG)
        .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
        .setAutoCancel(true)

    /** Keep separate taps distinct even if neither item has a destination. */
    private fun open(context: Context, username: String, item: NotificationItem?): PendingIntent {
        val intent = Intent(context, NativeDoActivity::class.java)
        intent.action = ACTION_OPEN
        intent.putExtra(EXTRA_READER, username)
        intent.data = item?.let { DiscourseNotifications.destination(it, username, NativeDo.container(context).baseUrl) }
            ?.let(Uri::parse)
        return PendingIntent.getActivity(
            context, item?.let(::shadeId) ?: SUMMARY_ID, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
        )
    }
}

/** The system's side of [SystemNotifications]: one check per turn, and a failed one waits for the next. */
class NotificationCheckService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = scope.launch {
            runCatching { SystemNotifications.check(applicationContext) }
                .onFailure { error -> FileLog.e("notification check failed", error) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return false
    }
}
