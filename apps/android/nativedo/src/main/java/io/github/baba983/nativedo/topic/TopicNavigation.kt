package io.github.baba983.nativedo.topic

import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import io.github.baba983.nativedo.core.model.Post
import java.util.function.IntConsumer
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.SeekBarView
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalRecyclerView

object TopicNavigation {
    @JvmStatic fun jump(host: TopicFragment, current: Int?, highest: Int, go: IntConsumer) {
        val context = host.parentActivity ?: return
        val end = maxOf(1, current ?: 1, highest)
        val field = EditTextBoldCursor(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack))
            setText((current ?: 1).toString())
            selectAll()
        }
        val seek = SeekBarView(context, host.resourceProvider).apply {
            setReportChanges(true)
            setDelegate { _, fraction -> field.setText((1 + Math.round(fraction * (end - 1))).toString()) }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), 0, dp(20f), 0)
            addView(field, -1, dp(48f))
            if (end > 1) addView(seek, -1, dp(48f))
        }
        val dialog = AlertDialog.Builder(context, host.resourceProvider).setTitle("跳转楼层 · 1 至 $end")
            .setView(panel).setNegativeButton("取消", null)
            .setPositiveButton("跳转") { _, _ -> field.text.toString().toIntOrNull()?.takeIf { it in 1..end }?.let(go::accept) }
            .create()
        host.showDialog(dialog)
        fun update() {
            val number = field.text.toString().toIntOrNull()?.takeIf { it in 1..end }
            dialog.getButton(-1)?.isEnabled = number != null
            if (number != null && end > 1) seek.setProgress((number - 1f) / (end - 1))
        }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = update()
        })
        update()
    }

    private data class Entry(val floor: Int, val label: String, val file: PostAttachment? = null)

    @JvmStatic fun media(host: TopicFragment, posts: List<Post>, rows: List<Int>, bodies: List<PreparedPostBody?>,
                         delegate: RichCellDelegate, go: IntConsumer) {
        val context = host.parentActivity ?: return
        val entries = buildList {
            bodies.forEachIndexed { index, body ->
                if (body == null) return@forEachIndexed
                val post = posts.getOrNull(rows[index]) ?: return@forEachIndexed
                val floor = post.postNumber ?: return@forEachIndexed
                if (post.isDeleted) return@forEachIndexed
                val photos = body.images.size + body.tablePhotos.size
                if (photos > 0) add(Entry(floor, "图片 · $photos 张"))
                body.videos.forEach { add(Entry(floor, "视频 · ${it.name}")) }
                if (body.audioUrls.isNotEmpty()) add(Entry(floor, "音频 · ${body.audioUrls.size} 条"))
                body.attachments.forEach { add(Entry(floor, it.name, it)) }
            }
        }
        val sheet = BottomSheet(context, false)
        sheet.setTitle("媒体与文件 · 仅已加载楼层")
        val list = UniversalRecyclerView(host, { items, _ ->
            if (entries.isEmpty()) items.add(UItem.asShadow("当前楼层没有媒体或附件"))
            entries.forEachIndexed { index, entry ->
                val action = if (entry.file == null) "定位" else when (val fraction = entry.file.progress.value) {
                    null -> "下载"
                    1f -> "另存为…"
                    else -> "取消 ${(fraction * 100).toInt()}%"
                }
                items.add(UItem.asButton(index, "#${entry.floor}  ${entry.label}", action))
            }
        }, { item, _, _, _, _ ->
            val entry = entries.getOrNull(item.id) ?: return@UniversalRecyclerView
            val file = entry.file
            when {
                file == null -> { sheet.dismiss(); go.accept(entry.floor) }
                file.progress.value == 1f -> { sheet.dismiss(); delegate.saveDocument(DiscourseImageBridge.documentFor(file)) }
                else -> file.toggleDownload(context)
            }
        }, { item, _, _, _, _ ->
            entries.getOrNull(item.id)?.let { sheet.dismiss(); go.accept(it.floor) }
            true
        })
        list.contentDescription = "本页媒体与文件"
        sheet.setCustomView(list)
        val scope = MainScope()
        if (host.showDialog(sheet) { scope.cancel() } == null) return
        entries.mapNotNull { it.file }.distinct().forEach { file ->
            scope.launch {
                file.progress.map { it?.times(100)?.toInt() }.distinctUntilChanged().collect { list.adapter.update(false) }
            }
        }
    }
}
