package io.github.baba983.nativedo.search

import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.topic.DiscourseAvatars
import io.github.baba983.nativedo.topic.DiscourseLoader
import java.util.function.Consumer
import org.telegram.messenger.AndroidUtilities
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.GraySectionCell
import org.telegram.ui.Cells.GroupCreateUserCell

/** Both pickers search Discourse people, never Telegram contacts or mentionable groups. */
class UserSearch(
    private val container: AppContainer,
    private val section: GraySectionCell,
    private val resources: Theme.ResourcesProvider?,
    private val show: Consumer<List<GroupCreateUserCell>>,
    private val pick: Consumer<TLRPC.User>,
) {
    private var pending: Runnable? = null
    private var generation = 0
    private var rows = emptyList<GroupCreateUserCell>()

    fun cancel() {
        generation++
        pending?.let { AndroidUtilities.cancelRunOnUIThread(it) }
        rows.forEach { it.recycle() }
        rows = emptyList()
    }

    fun query(text: String) {
        cancel()
        show.accept(rows)
        val term = text.trim().removePrefix("@")
        if (term.isBlank()) {
            section.setText("输入用户名查找")
            return
        }
        section.setText("正在查找…")
        val asked = generation
        pending = Runnable {
            DiscourseLoader.searchPeople(container, term, { found ->
                if (asked != generation) return@searchPeople
                section.setText(if (found.isEmpty()) "没有找到这个用户" else "用户")
                rows = found.map { person ->
                    val username = person.username
                    val peer = DiscourseAvatars.user(username, username, person.avatarTemplate, container.baseUrl,
                        person.animatedAvatarUrl)
                    val cell = GroupCreateUserCell(section.context, 0, 0, false, false, resources)
                    cell.background = Theme.getSelectorDrawable(false)
                    cell.setOnClickListener { if (asked == generation) pick.accept(peer) }
                    val name = person.name.ifEmpty { username }
                    val status = "@$username"
                    // Do not give ImageReceiver a file location until our HTTP client has filled it.
                    if (peer.photo != null && !DiscourseAvatars.isCached(peer)) {
                        cell.setObject(DiscourseAvatars.user(username, username, "", container.baseUrl), name, status)
                        val url = DiscourseAvatars.url(person.avatarTemplate, container.baseUrl)
                            ?: DiscourseAvatars.url(person.animatedAvatarUrl, container.baseUrl)
                        if (url != null) DiscourseLoader.cacheAvatar(container, url, peer) {
                            if (asked == generation && DiscourseAvatars.isCached(peer)) cell.setObject(peer, name, status)
                        }
                    } else cell.setObject(peer, name, status)
                    cell
                }
                show.accept(rows)
            }, {
                if (asked == generation) section.setText("没能查到用户", "重试") { query(term) }
            })
        }.also { AndroidUtilities.runOnUIThread(it, 250) }
    }
}
