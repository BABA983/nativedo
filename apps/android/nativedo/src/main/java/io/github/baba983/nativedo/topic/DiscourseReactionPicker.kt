// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.html.resolvePostImageUrl
import io.github.baba983.nativedo.core.network.toEmojiCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ImageLocation
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.RecyclerListView

/** Remember the last topic's ordered list for settings, never as authority for a post write. */
object DiscourseReactionPicker {
    private fun prefs(context: Context) =
        context.getSharedPreferences("nativedo_reactions", Context.MODE_PRIVATE)
    private fun key(container: AppContainer) = "quick:${container.baseUrl}"

    @JvmStatic
    fun remember(context: Context, container: AppContainer, allowed: List<String>) {
        val value = JSONArray(allowed.filter(String::isNotBlank).distinct()).toString()
        val prefs = prefs(context)
        val key = "allowed:${container.baseUrl}"
        if (prefs.getString(key, null) != value) prefs.edit().putString(key, value).apply()
    }

    @JvmStatic
    fun allowed(context: Context, container: AppContainer): List<String> {
        val json = prefs(context).getString("allowed:${container.baseUrl}", null) ?: return emptyList()
        val ids = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return List(ids.length()) { ids.optString(it) }.filter(String::isNotBlank)
    }

    /** Missing means site default, empty means off. Never silently substitute a revoked choice. */
    fun resolve(context: Context, container: AppContainer, allowed: List<String>?): String? {
        val choice = prefs(context).getString(key(container), null)
        return if (choice == null) allowed?.firstOrNull(String::isNotBlank)
        else choice.takeIf { it.isNotBlank() && allowed?.contains(it) == true }
    }

    @JvmStatic
    fun label(context: Context): String {
        val container = NativeDo.container(context)
        return when (val choice = prefs(context).getString(key(container), null)) {
            null -> "站点默认"
            "" -> "关闭"
            else -> if (choice in allowed(context, container)) ":$choice:" else "暂不可用"
        }
    }

    @JvmStatic
    fun configure(fragment: BaseFragment, changed: Runnable) {
        val context = fragment.parentActivity ?: return
        val container = NativeDo.container(context)
        val prefs = prefs(context)
        val choice = prefs.getString(key(container), null)
        val ids = allowed(context, container)
        val options = listOf(null, "") + ids
        show(fragment, container, "双击反应", options, container.emojiCatalogStore.groups.value.toEmojiCatalog(), choice) {
            prefs.edit().putString(key(container), it).apply()
            changed.run()
        }
    }

    internal fun show(fragment: BaseFragment, container: AppContainer, title: String, ids: List<String?>,
                      catalog: Map<String, String>, selected: String?, pick: (String?) -> Unit) {
        val context = fragment.parentActivity ?: return
        val sheet = BottomSheet(context, false)
        sheet.setTitle(title)
        val grid = RecyclerListView(context)
        val columns = (context.resources.displayMetrics.widthPixels / dp(88f)).coerceIn(2, 6)
        grid.layoutManager = GridLayoutManager(context, columns)
        grid.minimumHeight = dp(84f) * ((ids.size + columns - 1) / columns).coerceAtMost(4)
        var picked = false
        grid.adapter = object : RecyclerListView.SelectionAdapter() {
            override fun isEnabled(holder: RecyclerView.ViewHolder) = true
            override fun getItemCount() = ids.size
            override fun onCreateViewHolder(parent: ViewGroup, type: Int) = RecyclerListView.Holder(
                ReactionTile(context).apply {
                    layoutParams = RecyclerView.LayoutParams(LayoutHelper.MATCH_PARENT, dp(84f))
                })
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val id = ids[position]
                val tile = holder.itemView as ReactionTile
                tile.bind(container, id, catalog[id], selected == id)
                tile.setOnClickListener {
                    if (!picked) {
                        picked = true
                        sheet.dismiss()
                        pick(id)
                    }
                }
            }
        }
        sheet.setCustomView(grid)
        fragment.showDialog(sheet)
    }
}

private class ReactionTile(context: Context) : FrameLayout(context) {
    private val icon = ReactionPicture(context, 36)
    private val label = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 12f
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(Theme.getColor(Theme.key_dialogTextBlack))
    }
    init {
        addView(icon, LayoutHelper.createFrame(54, 44f, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0f, 6f, 0f, 0f))
        addView(label, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 24f, Gravity.BOTTOM, 4f, 0f, 4f, 6f))
    }
    fun bind(container: AppContainer, id: String?, path: String?, chosen: Boolean) {
        val name = when (id) { null -> "站点默认"; "" -> "关闭"; else -> ":$id:" }
        contentDescription = name
        label.text = name
        isSelected = chosen
        background = if (chosen) Theme.createRoundRectDrawable(dp(12f),
            Theme.multAlpha(Theme.getColor(Theme.key_chat_inReactionButtonBackground), 0.24f))
        else Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2)
        icon.bind(container, when (id) { null -> "↺"; "" -> "×"; else -> id }, path)
    }
}

/** Only local files enter ImageReceiver. A recycled tile must not acquire the previous site's icon. */
internal class ReactionPicture(context: Context, private val side: Int) : FrameLayout(context) {
    private val image = BackupImageView(context)
    private val fallback = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Theme.getColor(Theme.key_dialogTextBlack))
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    private var load: Job? = null
    private var source: Pair<AppContainer, String>? = null

    init {
        addView(fallback, LayoutHelper.createFrameMatchParent())
        addView(image, LayoutHelper.createFrame(side, side, Gravity.CENTER))
    }

    fun bind(container: AppContainer, id: String, path: String?) {
        load?.cancel()
        image.setImageBitmap(null)
        fallback.visibility = VISIBLE
        val glyph = DiscourseReactions.emoticonOf(id)
        fallback.text = if (glyph == id && id.length > 2) id.take(2).uppercase() else glyph
        fallback.textSize = if (glyph == id && id.length > 2) side * .45f else side * .78f
        source = path?.takeIf(String::isNotBlank)?.let { container to resolvePostImageUrl(container.baseUrl, it) }
        if (isAttachedToWindow) loadPicture()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        loadPicture()
    }

    override fun onDetachedFromWindow() {
        load?.cancel()
        super.onDetachedFromWindow()
    }

    private fun loadPicture() {
        val (container, url) = source ?: return
        load = CoroutineScope(Dispatchers.Main).launch {
            val file = DiscourseReactionEmoji.cache(container.imageOkHttpClient, url) ?: return@launch
            image.setImage(ImageLocation.getForPath(file.absolutePath), "${side}_$side", null as Drawable?, null)
            fallback.visibility = GONE
        }
    }
}
