package io.github.baba983.nativedo.settings

import android.content.Context

/**
 * Which of the site's lists the home tab opens on: `latest` (with the category strip and tag
 * filter), `hot`, `top` (with a strip of periods), `new` or `unread`. Local to this device, like the site's own homepage choice is per
 * browser. The tab host reads it when it builds the home tab, so a change applies on next launch.
 */
object HomeFeedSettings {

    const val LATEST = "latest"
    const val HOT = "hot"
    const val TOP = "top"
    const val NEW = "new"
    const val UNREAD = "unread"

    @JvmField val VALUES = arrayOf(LATEST, HOT, TOP, NEW, UNREAD)
    @JvmField val LABELS = arrayOf("最新", "热门", "排行", "新话题", "未读")

    private const val PREFS = "nativedo.home"
    private const val KEY_FEED = "feed"

    @JvmStatic
    fun feed(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FEED, LATEST)
            ?.takeIf { it in VALUES } ?: LATEST

    @JvmStatic
    fun setFeed(context: Context, feed: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_FEED, feed).apply()
    }

    @JvmStatic
    fun label(feed: String): String = LABELS[VALUES.indexOf(feed).coerceAtLeast(0)]
}
