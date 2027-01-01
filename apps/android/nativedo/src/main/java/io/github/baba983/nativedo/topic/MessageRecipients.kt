package io.github.baba983.nativedo.topic

import android.text.Editable
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.profile.ProfileLoader
import io.github.baba983.nativedo.search.UserSearch
import org.telegram.messenger.utils.TextWatcherImpl
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Cells.GraySectionCell
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.FragmentSpansContainer
import org.telegram.ui.Components.GroupCreateSpan
import org.telegram.ui.Components.LayoutHelper

/** GroupCreateActivity's selection, with a comma-separated Discourse draft instead of contact ids. */
internal class MessageRecipients(
    fragment: BaseFragment,
    private val container: AppContainer,
    form: LinearLayout,
    private val field: EditTextBoldCursor,
    private val changed: Runnable,
) {
    private val resources = fragment.resourceProvider
    private val spans = FragmentSpansContainer(field.context, fragment.currentAccount)
    private var deleting: GroupCreateSpan? = null
    private val section = GraySectionCell(field.context, 18, resources)
    private val results = LinearLayout(field.context).apply { orientation = LinearLayout.VERTICAL }
    private val search = UserSearch(container, section, resources, { rows ->
        results.removeAllViews()
        rows.forEach { results.addView(it) }
    }, { user ->
        add(user.username, user)
        field.text.clear()
    })

    init {
        form.addView(spans, form.indexOfChild(field), LayoutHelper.createLinear(-1, -2))
        form.addView(section, LayoutHelper.createLinear(-1, 32))
        form.addView(results, LayoutHelper.createLinear(-1, -2))
        section.visibility = View.GONE
        spans.visibility = View.GONE
        // Restore once, before installing the watcher: prefill is neither typing nor a draft edit.
        field.text.toString().split(',').forEach { add(it) }
        field.text.clear()
        field.addTextChangedListener(object : TextWatcherImpl {
            override fun afterTextChanged(text: Editable) {
                cancelDelete()
                val comma = text.lastIndexOf(',')
                if (comma >= 0) {
                    text.substring(0, comma).split(',').forEach { add(it) }
                    text.delete(0, comma + 1)
                    return
                }
                query(text.toString())
                changed.run()
            }
        })
        field.setOnFocusChangeListener { _, focused ->
            cancelDelete()
            query(if (focused) field.text.toString() else "")
        }
        field.setOnClickListener { cancelDelete() }
        var wasEmpty = false
        field.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_DEL) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_DOWN) wasEmpty = field.length() == 0
            if (event.action == KeyEvent.ACTION_UP && wasEmpty && spans.allSpans.isNotEmpty()) {
                remove(spans.allSpans.last())
                true
            } else false
        }
    }

    private fun query(text: String) {
        section.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
        search.query(text)
    }

    private fun add(raw: String, peer: TLRPC.User? = null) {
        val name = raw.trim()
        if (name.isEmpty() || spans.allSpans.any { it.tag.toString().trim().equals(name, true) }) return
        val user = peer?.takeIf { DiscourseAvatars.isCached(it) }
            ?: DiscourseAvatars.user(name, name, "", container.baseUrl)
        val span = GroupCreateSpan(field.context, user, null, resources)
        span.tag = raw
        span.contentDescription = name
        span.setOnClickListener {
            if (span.isDeleting) remove(span) else {
                cancelDelete()
                deleting = span
                span.startDeleteAnimation()
            }
        }
        spans.visibility = View.VISIBLE
        spans.addSpan(span)
    }

    private fun cancelDelete() {
        deleting?.cancelDeleteAnimation()
        deleting = null
    }

    private fun remove(span: GroupCreateSpan) {
        cancelDelete()
        if (spans.allSpans.size == 1) {
            spans.removeAllSpans(false)
            spans.selectedContacts.clear()
            spans.visibility = View.GONE
        } else spans.removeSpan(span)
        changed.run()
    }

    fun value(): String = buildList<String> {
        spans.allSpans.forEach { add(it.tag.toString()) }
        if (field.text.isNotBlank()) add(field.text.toString())
    }.joinToString(",")

    fun names(): String = value().split(',').map { it.trim().removePrefix("@") }
        .filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.joinToString(",")

    companion object {
        /** Search results and post authors don't carry the profile's permission. */
        @JvmStatic fun check(owner: BaseFragment, container: AppContainer, names: String, ready: Runnable) {
            val generation = container.sessionCoordinator.currentRequestContext().generation
            val reader = container.sessionStore.snapshot()?.username.orEmpty()
            val pending = names.split(',').iterator()
            fun active() = !owner.isFinished && !owner.isPaused && owner.parentActivity != null &&
                generation == container.sessionCoordinator.currentRequestContext().generation &&
                reader == container.sessionStore.snapshot()?.username.orEmpty()
            fun refused(message: String) {
                if (active()) owner.showDialog(AlertDialog.Builder(owner.parentActivity, owner.resourceProvider)
                    .setTitle("还不能发送").setMessage(message).setPositiveButton("好", null).create())
            }
            fun next() {
                if (!active()) return
                if (!pending.hasNext()) return ready.run()
                val name = pending.next()
                if (reader.isBlank() || name.equals(reader, true) || !name.matches(Regex("[\\p{L}\\p{N}_.-]+"))) {
                    return refused("请选择其他用户")
                }
                ProfileLoader.refresh(container, name, { profile ->
                    if (profile.username.equals(name, true) && profile.canSendPrivateMessage) next()
                    else refused("无法向 @$name 发送私信")
                }, { refused("无法确认 @$name 的私信权限，请重试") })
            }
            next()
        }
    }

    fun destroy() {
        field.onFocusChangeListener = null
        search.cancel()
        spans.endAnimation()
    }
}
