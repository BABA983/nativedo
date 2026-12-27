package io.github.baba983.nativedo.topic

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.model.PostPoll
import io.github.baba983.nativedo.core.model.PostPollOption
import io.github.baba983.nativedo.core.model.PostReactionUser
import io.github.baba983.nativedo.core.model.PostReactionUsersGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.Cells.GraySectionCell
import org.telegram.ui.Cells.TextCell
import org.telegram.ui.Cells.UserCell
import org.telegram.ui.Components.EmptyTextProgressView
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.RecyclerListView

/**
 * Who voted, option by option: the site's own `/polls/voters.json`.
 *
 * Upstream's poll cell asks its host for this when the reader presses "View Votes"; Telegram answers
 * with its own voters sheet. linux.do's payload is the same shape - voters grouped by the option
 * digest - so the sheet is built here instead: one section per option that has votes, and a row per
 * voter whose tap opens that reader's profile.
 */
object DiscoursePollVotersUi {

    @JvmStatic
    fun voters(
        fragment: BaseFragment,
        container: AppContainer,
        postId: Long,
        poll: PostPoll,
        onUser: (String, String) -> Unit,
    ): BottomSheet {
        val activity = fragment.parentActivity!!
        val sheet = BottomSheet(activity, false)
        sheet.setTitle(poll.title.ifBlank { "投票" })
        val body = PollVotersView(activity, container, postId, poll, sheet) { user ->
            sheet.dismiss()
            onUser(user.username, user.displayName)
        }
        sheet.setCustomView(body)
        sheet.setOnDismissListener(Runnable { body.destroy() })
        return sheet
    }
}

private class PollVotersView(
    context: Context,
    private val container: AppContainer,
    private val postId: Long,
    private val poll: PostPoll,
    private val sheet: BottomSheet,
    private val onUser: (PostReactionUser) -> Unit,
) : FrameLayout(context) {

    private sealed interface Row {
        class Section(val option: PostPollOption) : Row {
            val voters = linkedMapOf<String, Voter>()
            var page = 0
            var more = false
            var loading = false
            var failed = false

            fun append(group: PostReactionUsersGroup?): List<Voter> {
                page++
                loading = false
                val added = group?.users.orEmpty().mapNotNull { user ->
                    val key = user.username.lowercase()
                    if (key in voters) null else Voter(user).also { voters[key] = it }
                }
                more = (group?.count ?: 0) >= PAGE_SIZE && voters.size < (option.votes ?: Int.MAX_VALUE)
                return added
            }
        }
        data class More(val section: Section) : Row
        data class Voter(val user: PostReactionUser) : Row
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val list = RecyclerListView(context)
    private val state = EmptyTextProgressView(context)
    private val sections = poll.options.map { Row.Section(it) }
    private var rows = emptyList<Row>()
    private var destroyed = false

    private val adapter = object : RecyclerListView.SelectionAdapter() {
        override fun isEnabled(holder: RecyclerView.ViewHolder) = holder.itemViewType != 0
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Section -> 0
            is Row.Voter -> 1
            is Row.More -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            RecyclerListView.Holder(
                if (viewType == 0) {
                    GraySectionCell(parent.context)
                } else if (viewType == 2) {
                    TextCell(parent.context)
                } else {
                    UserCell(parent.context, 0, 0, false).apply {
                        layoutParams = RecyclerView.LayoutParams(
                            LayoutHelper.MATCH_PARENT,
                            AndroidUtilities.dp(64f),
                        )
                    }
                },
            )

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Section -> (holder.itemView as GraySectionCell).setText(row.option.label,
                    row.option.votes?.let { "$it 票" } ?: "已加载 ${row.voters.size} 人", null)
                is Row.More -> {
                    val label = when {
                        row.section.loading -> "正在加载…"
                        row.section.failed -> "加载失败，点击重试"
                        else -> "查看更多投票人"
                    }
                    (holder.itemView as TextCell).setTextAndIcon(label, R.drawable.arrow_more, false)
                }
                is Row.Voter -> {
                    val user = row.user
                    val peer = DiscourseAvatars.user(
                        user.username, user.displayName, user.avatarTemplate,
                        container.baseUrl, user.animatedAvatarUrl,
                    )
                    (holder.itemView as UserCell).apply {
                        setData(peer, user.displayName.ifBlank { user.username }, "@${user.username}", 0)
                        DiscourseAvatars.imageLocation(peer)?.let { location ->
                            avatarImageView.setImage(
                                location, "50_50", avatarImageView.imageReceiver.getDrawable(), peer,
                            )
                        }
                    }
                }
            }
        }
    }

    init {
        minimumHeight = AndroidUtilities.dp(180f)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.setOnItemClickListener { view, position ->
            when (val row = rows.getOrNull(position)) {
                is Row.Voter -> if (view is UserCell) onUser(row.user)
                is Row.More -> if (view is TextCell) loadMore(row.section)
                else -> Unit
            }
        }
        addView(list, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 180f))
        addView(state, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 180f))
        state.setOnTouchListener(null)
        state.setOnClickListener { if (it.isClickable) load() }
        load()
    }

    fun destroy() {
        destroyed = true
        state.isClickable = false
        scope.cancel()
    }

    private fun load() {
        if (destroyed) return
        state.isClickable = false
        state.contentDescription = null
        state.visibility = View.VISIBLE
        state.showProgress()
        scope.launch {
            runCatching { container.discourseApiClient.fetchPollVoters(postId, poll.name, limit = PAGE_SIZE) }
                .onSuccess { groups ->
                    if (destroyed) return@onSuccess
                    // The site answers per option digest; the poll's own order and labels are what
                    // the reader saw in the bubble, so the sheet follows that order, not the map's.
                    val byOption = groups.associateBy { group -> group.id }
                    for (section in sections) cacheAvatars(section.append(byOption[section.option.id]))
                    rebuildRows()
                    val height = rows.sumOf { row ->
                        if (row is Row.Section) AndroidUtilities.dp(32f) else AndroidUtilities.dp(64f)
                    }.coerceIn(AndroidUtilities.dp(180f), AndroidUtilities.dp(6 * 64f))
                    list.layoutParams.height = height
                    state.layoutParams.height = height
                    minimumHeight = height
                    requestLayout()
                    if (rows.isEmpty()) {
                        state.setText("还没有人投票")
                        state.showTextView()
                    } else {
                        state.visibility = View.GONE
                    }
                }
                .onFailure {
                    if (!destroyed && it !is kotlinx.coroutines.CancellationException) {
                        val message = "加载失败，点击重试"
                        state.setText(message)
                        state.contentDescription = message
                        state.isClickable = true
                        state.showTextView()
                    }
                }
        }
    }

    private fun rebuildRows() {
        rows = buildList {
            for (section in sections) {
                if (section.voters.isEmpty()) continue
                add(section)
                addAll(section.voters.values)
                if (section.more) add(Row.More(section))
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun loadMore(section: Row.Section) {
        if (destroyed || !section.more || section.loading) return
        section.loading = true
        section.failed = false
        adapter.notifyDataSetChanged()
        scope.launch {
            val id = section.option.id
            val result = runCatching {
                container.discourseApiClient.fetchPollVoters(postId, poll.name, id, section.page + 1, PAGE_SIZE)
            }
            if (destroyed) return@launch
            result.onSuccess { groups ->
                cacheAvatars(section.append(groups.find { it.id == id }))
            }.onFailure {
                section.loading = false
                section.failed = true
            }
            rebuildRows()
        }
    }

    private fun cacheAvatars(built: List<Row.Voter>) {
        for (row in built) {
            val user = row.user
            scope.launch {
                val url = DiscourseAvatars.url(user.avatarTemplate, container.baseUrl) ?: return@launch
                val peer = DiscourseAvatars.user(
                    user.username, user.displayName, user.avatarTemplate,
                    container.baseUrl, user.animatedAvatarUrl,
                )
                val file = DiscourseAvatars.cache(container.imageOkHttpClient, url, peer)
                if (!destroyed && file != null) adapter.notifyDataSetChanged()
            }
        }
    }

    private companion object {
        const val PAGE_SIZE = 50
    }
}
