package io.github.baba983.nativedo.app

import android.app.Activity
import io.github.baba983.nativedo.chat.ChatChannelFragment
import io.github.baba983.nativedo.core.web.DiscourseLinks
import io.github.baba983.nativedo.hooks.NativeDoHooks
import io.github.baba983.nativedo.profile.ProfileFragment
import io.github.baba983.nativedo.topic.TopicFragment
import io.github.baba983.nativedo.topic.TopicListFragment
import org.telegram.messenger.browser.Browser
import org.telegram.ui.ActionBar.BaseFragment

/** Where an address on the site leads inside the app; every screen that opens a link asks here. */
object SiteLinks {

    /** Browser.openUrl first tries other apps, including our own /chat/c/ intent filter. */
    @JvmStatic
    fun openWebPage(activity: Activity, url: String) {
        if (NativeDoHooks.isWebBrowserOpenInApp(url, false) && Browser.openInTelegramBrowser(activity, url, null)) return
        Browser.openUrl(activity, url)
    }

    /** The app's own screen for [url], or null for an address only a browser can show. */
    @JvmStatic
    @JvmOverloads
    fun screenFor(url: String?, baseUrl: String, title: String? = null): BaseFragment? {
        DiscourseLinks.topicLink(url, baseUrl)?.let { topic ->
            return TopicFragment.forFloor(topic.topicId, title, topic.floor.takeIf { it > 0 })
        }
        DiscourseLinks.feedLink(url, baseUrl)?.let { return TopicListFragment.forLink(it) }
        DiscourseLinks.chatLink(url, baseUrl)?.let { chat ->
            return if (chat.messageId > 0) {
                ChatChannelFragment.forMessage(chat.channelId, title, chat.messageId)
            } else {
                ChatChannelFragment.forChannel(chat.channelId, title)
            }
        }
        return DiscourseLinks.profileUsername(url, baseUrl)?.let { ProfileFragment.forUser(it, it) }
    }
}
