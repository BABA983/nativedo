package io.github.baba983.nativedo.topic

import android.content.Context
import android.graphics.Canvas
import android.view.View
import io.github.baba983.nativedo.app.NativeDo
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.RichMessageLayout
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.MediaActionDrawable
import org.telegram.ui.Components.RadialProgress2

internal fun PostAttachment.toggleDownload(context: Context) {
    if (progress.compareAndSet(null, 0f)) {
        DiscourseLoader.fetchAttachment(NativeDo.container(context), this)
    } else if (progress.value != 1f) {
        active.get()?.cancel() ?: progress.compareAndSet(0f, null)
    }
}

/** Intercept the document's FileLoader action until NativeDo has published the local file. */
internal class AttachmentProgress(context: Context, private val block: RichMessageLayout.RichDocumentBlock,
    private val document: PostDocument) : View(context) {
    private var observer: Job? = null
    private val ring = RadialProgress2(this).apply {
        setColorKeys(Theme.key_chat_inLoader, Theme.key_chat_inLoaderSelected,
            Theme.key_chat_inMediaIcon, Theme.key_chat_inMediaIconSelected)
        setCircleRadius(dp(21f))
        setProgressColor(Theme.getColor(Theme.key_chat_inFileProgress))
    }

    init {
        setOnClickListener { document.attachment.toggleDownload(context) }
    }

    // Let View handle scroll interception, ACTION_CANCEL and keyboard activation alike.
    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        ring.setPressed(pressed, false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ring.onAttachedToWindow()
        observer = MainScope().launch {
            document.attachment.progress.collect { fraction ->
                val size = if (fraction == 1f) DiscourseImageBridge.attachmentFile(document.attachment).length()
                    else document.attachment.total
                if (fraction == 1f || size > 0 && size != document.size) {
                    document.size = size
                    // RichDocumentBlock caches the formatted size at construction.
                    val cell = block.root.cell
                    if (cell?.messageObject?.richLayout === block.root && block.root.blocks.contains(block)) {
                        block.root.layout(null)
                        cell.requestLayout()
                        cell.invalidate()
                    }
                }
                if (fraction == 1f) {
                    isPressed = false
                    isClickable = false
                    visibility = GONE
                } else {
                    contentDescription = when (fraction) {
                        null -> "点按下载"
                        0f -> "正在下载，点按取消"
                        else -> "已下载 ${(fraction * 100).toInt()}%，点按取消"
                    }
                    ring.setIcon(if (fraction == null) MediaActionDrawable.ICON_DOWNLOAD else
                        MediaActionDrawable.ICON_CANCEL_PERCENT, false, false)
                    ring.setProgress(fraction ?: 0f, true)
                    invalidate()
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        observer?.cancel()
        observer = null
        isPressed = false
        ring.onDetachedFromWindow()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val left = dp(16f) - block.root.padLeft
        ring.setProgressRect(left, dp(9f), left + dp(42f), dp(51f))
        ring.draw(canvas)
    }
}
