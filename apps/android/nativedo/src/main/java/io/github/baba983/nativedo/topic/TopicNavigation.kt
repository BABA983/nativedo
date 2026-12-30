package io.github.baba983.nativedo.topic

import android.content.Context
import android.text.InputType
import android.text.Spanned
import android.text.style.URLSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.model.Post
import java.lang.ref.WeakReference
import java.util.function.Consumer
import java.util.function.IntConsumer
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities.density
import org.telegram.messenger.AndroidUtilities.displaySize
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.MessageObject
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.SharedLinkCell
import org.telegram.ui.Cells.SharedMediaSectionCell
import org.telegram.ui.Cells.SharedPhotoVideoCell2
import org.telegram.ui.Cells.TextCell
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.IntSeekBarAccessibilityDelegate
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.SeekBarView
import org.telegram.ui.Components.TextStyleSpan
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.Components.UniversalRecyclerView

object TopicNavigation {
    @JvmStatic fun jump(host: TopicFragment, current: Int?, highest: Int, go: IntConsumer) {
        val context = host.parentActivity ?: return
        val end = maxOf(1, current ?: 1, highest)
        val field = EditTextBoldCursor(context).apply {
            contentDescription = "楼层号"
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack))
            setText((current ?: 1).toString())
            selectAll()
        }
        val seek = SeekBarView(context, host.resourceProvider).apply {
            setReportChanges(true)
            setDelegate { _, fraction -> field.setText((1 + Math.round(fraction * (end - 1))).toString()) }
            // A long topic can have many more floors than pixels in the thumb's travel.
            setAccessibilityDelegate(object : IntSeekBarAccessibilityDelegate() {
                override fun getMinValue() = 1
                override fun getMaxValue() = end
                override fun getProgress() = (field.text.toString().toIntOrNull() ?: 1).coerceIn(1, end)
                override fun setProgress(progress: Int) = field.setText(progress.toString())
            })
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
            seek.contentDescription = if (number == null) "选择楼层" else "第 $number 层，共 $end 层"
            if (number != null && end > 1) seek.setProgress((number - 1f) / (end - 1))
        }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = update()
        })
        update()
    }

    private const val COLUMNS = 3
    private data class Photo(val source: MessageObject, val image: PostImage)
    private data class Entry(val section: String, val floor: Int, val label: String,
                             val file: PostAttachment? = null, val thumbnail: String? = null, val url: String? = null,
                             val photo: Photo? = null)

    private object PhotoFactory : UItem.UItemFactory<SharedPhotoVideoCell2>() {
        init { setup(this) }

        fun item(index: Int, entry: Entry) = UItem.ofFactory(javaClass).setId(index).setSpanCount(1).apply {
            `object` = entry
        }

        override fun createView(context: Context, listView: RecyclerListView, currentAccount: Int, classGuid: Int,
                                resourcesProvider: Theme.ResourcesProvider?) =
            SharedPhotoVideoCell2(context, listView.tag as SharedPhotoVideoCell2.SharedResources, currentAccount)

        override fun bindView(view: View, item: UItem, divider: Boolean, adapter: UniversalAdapter, listView: UniversalRecyclerView) {
            val cell = view as SharedPhotoVideoCell2
            val entry = item.`object` as Entry
            val image = requireNotNull(entry.photo).image
            // A local message gives the receiver its normal attach/detach lifecycle. Never hand
            // Telegram a file location to download, even when the site preview is still missing.
            val local = TLRPC.TL_message().apply { id = item.id + 1; message = "" }
            val message = MessageObject(0, local, "", "", "", true, false, false, false)
            cell.setMessageObject(message, COLUMNS)
            cell.contentDescription = "#${entry.floor} ${entry.label}，长按定位"
            val resources = listView.tag as SharedPhotoVideoCell2.SharedResources
            val filter = resources.getFilterString((displaySize.x / COLUMNS / density).toInt())
            val path = localThumbnail(image)
            if (path != null) {
                cell.imageReceiver.setImage(path, filter, null, null, 0)
            } else {
                val target = WeakReference(cell)
                DiscourseLoader.cachePostPhotos(NativeDo.container(view.context), listOf(image)) { ready ->
                    val bound = target.get() ?: return@cachePostPhotos
                    if (bound.messageId == message.id) localThumbnail(ready)?.let {
                        bound.imageReceiver.setImage(it, filter, null, null, 0)
                    }
                }
            }
        }
    }

    // RichMessageLayout only puts visible blocks in textBlocks. Its joinedText drops the spans.
    private fun links(message: MessageObject, body: PreparedPostBody): Map<String, String> = buildMap {
        for (block in message.richLayout?.textBlocks.orEmpty()) {
            val text = block.layout?.text as? Spanned ?: continue
            for (span in text.getSpans(0, text.length, URLSpan::class.java)) {
                val url = span.url ?: continue
                if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) continue
                if (url in body.audioUrls || url in body.tableVideos || url in body.tablePhotos) continue
                val start = text.getSpanStart(span)
                val end = text.getSpanEnd(span)
                if (text.getSpans(start, end, TextStyleSpan::class.java).any { it.isSpoiler && !it.isSpoilerRevealed }) continue
                putIfAbsent(url, text.subSequence(start, end).toString())
            }
        }
    }

    private fun localThumbnail(image: PostImage): String? =
        (DiscourseImageBridge.previewLocalFiles(image) + DiscourseImageBridge.localFiles(image))
            .firstOrNull { it.isFile && it.length() > 0 }?.absolutePath

    @JvmStatic fun media(host: TopicFragment, posts: List<Post>, rows: List<Int>, bodies: List<PreparedPostBody?>,
                         bubbles: List<MessageObject>, delegate: RichCellDelegate, open: Consumer<String>, go: IntConsumer,
                         topicList: RecyclerListView) {
        val context = host.parentActivity ?: return
        val seen = mutableSetOf<Pair<Int, String>>()
        val entries = buildList {
            bodies.forEachIndexed { index, body ->
                if (body == null) return@forEachIndexed
                val post = posts.getOrNull(rows[index]) ?: return@forEachIndexed
                val floor = post.postNumber ?: return@forEachIndexed
                if (post.isDeleted || post.canRevealHidden) return@forEachIndexed
                val photos = body.images + body.tablePhotos.values
                photos.filterNot { it.concealed }.forEachIndexed { position, image ->
                    add(Entry("图片", floor, "图片 ${position + 1}", photo = Photo(bubbles[index], image)))
                }
                if (photos.any { it.concealed }) add(Entry("图片与视频", floor, "折叠图片"))
                for (video in body.videos) {
                    if (video.concealed) add(Entry("图片与视频", floor, "视频"))
                    else add(Entry("图片与视频", floor, "视频 · ${video.name}", thumbnail = video.cover?.let(::localThumbnail)))
                }
                if (body.tableVideos.isNotEmpty()) add(Entry("图片与视频", floor, "视频 · ${body.tableVideos.size} 条"))
                if (body.audioUrls.isNotEmpty()) add(Entry("音频", floor, "音频 · ${body.audioUrls.size} 条"))
                body.attachments.forEach { add(Entry("文件", floor, it.name, file = it)) }
                links(bubbles[index], body).forEach { (url, label) ->
                    if (seen.add(floor to url)) add(Entry("链接", floor, label, url = url))
                }
            }
        }
        val sheet = BottomSheet(context, false)
        sheet.setTitle("媒体与文件 · 仅已加载楼层")
        fun jump(entry: Entry) { sheet.dismiss(); go.accept(entry.floor) }
        fun activate(entry: Entry) {
            val file = entry.file
            when {
                entry.photo != null -> {
                    sheet.dismiss()
                    ArticlePhotoViewer.openPhoto(host, entry.photo.source, entry.photo.image, topicList)
                }
                entry.url != null -> { sheet.dismiss(); open.accept(entry.url) }
                file == null -> jump(entry)
                file.progress.value == 1f -> { sheet.dismiss(); delegate.saveDocument(DiscourseImageBridge.documentFor(file)) }
                else -> file.toggleDownload(context)
            }
        }
        // Keep stock cells and their receivers stable while file progress updates the buttons.
        val grouped = entries.withIndex().groupBy { it.value.section }
        val sections = grouped.entries.sortedByDescending { it.key == "图片" }.map { (section, group) ->
            val header = UItem.asCustom(-1, SharedMediaSectionCell(context).apply { setText(section) })
            header to group.map row@{ (index, entry) ->
                if (entry.photo != null) return@row index to PhotoFactory.item(index, entry)
                val title = "#${entry.floor}  ${entry.label}"
                val cell = when {
                    entry.url != null -> SharedLinkCell(context, SharedLinkCell.VIEW_TYPE_DEFAULT, host.resourceProvider).apply {
                        // A display-only local message, never a Telegram preview or photo request.
                        val page = TLRPC.TL_webPage().also { it.url = entry.url; it.title = title }
                        val local = TLRPC.TL_message().apply {
                            message = ""
                            media = TLRPC.TL_messageMediaWebPage().also { it.webpage = page }
                        }
                        setLink(MessageObject(0, local, "", "", "", true, false, false, false), true)
                    }
                    entry.thumbnail != null -> TextCell(context, host.resourceProvider).apply {
                        setTextAndSticker("$title · 定位", entry.thumbnail, true)
                    }
                    else -> null
                }
                index to cell?.let {
                    it.setOnClickListener { activate(entry) }
                    it.setOnLongClickListener { jump(entry); true }
                    UItem.asCustom(index, it)
                }
            }
        }
        val list = UniversalRecyclerView(host, { items, _ ->
            if (entries.isEmpty()) items.add(UItem.asShadow("当前楼层没有媒体、文件或链接"))
            for ((header, group) in sections) {
                items.add(header)
                for ((index, custom) in group) {
                    if (custom != null) { items.add(custom); continue }
                    val entry = entries[index]
                    val action = if (entry.file == null) "定位" else when (val fraction = entry.file.progress.value) {
                        null -> "下载"
                        1f -> "另存为…"
                        else -> "取消 ${(fraction * 100).toInt()}%"
                    }
                    items.add(UItem.asButton(index, "#${entry.floor}  ${entry.label}", action))
                }
            }
        }, { item, _, _, _, _ ->
            entries.getOrNull(item.id)?.let(::activate)
        }, { item, _, _, _, _ ->
            entries.getOrNull(item.id)?.let(::jump)
            true
        })
        val resources = SharedPhotoVideoCell2.SharedResources(context, host.resourceProvider)
        list.tag = resources
        list.setSpanCount(COLUMNS)
        list.contentDescription = "本页媒体与文件"
        sheet.setCustomView(list)
        val scope = MainScope()
        if (host.showDialog(sheet) { scope.cancel(); resources.recycleAll() } == null) return
        entries.mapNotNull { it.file }.distinct().forEach { file ->
            scope.launch {
                file.progress.map { it?.times(100)?.toInt() }.distinctUntilChanged().collect { list.adapter.update(false) }
            }
        }
    }
}
