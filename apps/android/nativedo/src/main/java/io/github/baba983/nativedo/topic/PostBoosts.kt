package io.github.baba983.nativedo.topic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ReplacementSpan
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.model.PostBoost
import io.github.baba983.nativedo.hooks.NativeDoHooks
import me.vkryl.android.util.ClickHelper
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.ImageReceiver
import org.telegram.messenger.R
import org.telegram.messenger.RichMessageLayout
import org.telegram.tgnet.tl.TL_iv
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AvatarDrawable
import java.io.File
import java.net.URI

/**
 * A post's boosts, as the last thing in its rich message. Upstream lays an anchor out as nothing,
 * so the message's own text, selection and copy never include them; [appendRichBlocks] then adds
 * the pills under the text each time upstream builds the layout.
 */
class PostBoosts : TL_iv.pageBlockAnchor(), NativeDoHooks.RichBlocksHost {
    @JvmField var boosts: List<PostBoost> = emptyList()
    @JvmField var canBoost = false
    /** The reader's own boost, drawn in the colour of a chosen reaction. */
    @JvmField var ownId = 0L
    @JvmField var expanded = false

    override fun appendRichBlocks(layout: RichMessageLayout) {
        if (boosts.isNotEmpty()) layout.blocks.add(PostBoostsBlock(layout, this))
    }

    companion object {
        /** More than this many fold behind a "+N" pill, so a crowd never buries the post. */
        const val FOLD_LIMIT = 12

        @JvmStatic
        fun of(message: TL_iv.RichMessage?): PostBoosts? = message?.blocks?.lastOrNull() as? PostBoosts
    }
}

/**
 * The site's boost bubbles - a round avatar and a short note each, wrapping under the post - in the
 * size and colours of upstream's reaction chips.
 */
internal class PostBoostsBlock(
    private val layout: RichMessageLayout,
    private val source: PostBoosts,
) : RichMessageLayout.RichBlock(layout, Rect(0, dp(4f), 0, dp(2f)), layout.maxWidth) {

    private inner class Pill(val boost: PostBoost?, val label: CharSequence, val description: String) {
        val bounds = RectF()
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(13f).toFloat() }
        val text: StaticLayout? = label.takeIf { it.isNotEmpty() }?.let {
            val width = kotlin.math.ceil(Layout.getDesiredWidth(it, textPaint)).toInt()
                .coerceAtMost(maxWidth - dp(AVATAR + 16f))
            StaticLayout.Builder.obtain(it, 0, it.length, textPaint, width.coerceAtLeast(1))
                .setMaxLines(1).setEllipsize(android.text.TextUtils.TruncateAt.END).setIncludePad(false).build()
        }
        val avatar: ImageReceiver? = boost?.let { ImageReceiver() }
        val width: Float = when {
            text == null -> dp(HEIGHT).toFloat()
            boost == null -> (text.width + dp(20f)).toFloat()
            else -> (dp(INSET + AVATAR + 6f + 10f) + text.width).toFloat()
        }
    }

    private val pills = ArrayList<Pill>()
    private val background = Paint(Paint.ANTI_ALIAS_FLAG)
    private val add = ContextCompat.getDrawable(ApplicationLoader.applicationContext, R.drawable.filled_limit_boost)!!.mutate()
    private var contentWidth = 0f
    private var lastRowWidth = 0f
    private var contentHeight = 0
    private var pressed: Pill? = null

    init {
        val shown = if (source.expanded || source.boosts.size <= PostBoosts.FOLD_LIMIT) source.boosts
            else source.boosts.take(PostBoosts.FOLD_LIMIT)
        for (boost in shown) {
            val text = boostText(boost)
            pills += Pill(boost, text, "${boost.username} 的 Boost：$text")
        }
        val hidden = source.boosts.size - shown.size
        if (hidden > 0) pills += Pill(null, "+$hidden", "展开其余 $hidden 个 Boost")
        if (source.canBoost) pills += Pill(null, "", "添加 Boost")
        place()
    }

    private fun place() {
        var x = 0f
        var y = 0f
        for (pill in pills) {
            if (x > 0 && x + pill.width > maxWidth) {
                x = 0f
                y += dp(HEIGHT + GAP)
            }
            pill.bounds.set(x, y, x + pill.width, y + dp(HEIGHT))
            contentWidth = maxOf(contentWidth, pill.bounds.right)
            lastRowWidth = pill.bounds.right
            x += pill.width + dp(GAP)
        }
        contentHeight = (y + dp(HEIGHT)).toInt()
    }

    override fun getHeight() = padding.top + contentHeight + padding.bottom
    override fun getMinWidth() = padding.left + kotlin.math.ceil(contentWidth).toInt() + padding.right
    override fun getLastLineWidth() = padding.left + kotlin.math.ceil(lastRowWidth).toInt() + padding.right

    override fun onDraw(canvas: Canvas) {
        val accent = Theme.getColor(Theme.key_chat_inReactionButtonBackground)
        for (pill in pills) {
            val own = pill.boost != null && pill.boost.id == source.ownId
            // ReactionsLayoutInBubble's own pair: solid when chosen, 0.156 of it otherwise.
            val alpha = if (own) 1f else if (pill === pressed) 0.3f else 0.156f
            background.color = ColorUtils.setAlphaComponent(accent, (Color.alpha(accent) * alpha).toInt())
            val radius = pill.bounds.height() / 2f
            canvas.drawRoundRect(pill.bounds, radius, radius, background)
            pill.avatar?.let {
                it.setImageCoords(pill.bounds.left + dp(INSET), pill.bounds.top + dp(INSET), dp(AVATAR).toFloat(), dp(AVATAR).toFloat())
                it.draw(canvas)
            }
            val text = pill.text
            if (text == null) {
                val size = dp(16f)
                val left = (pill.bounds.centerX() - size / 2f).toInt()
                val top = (pill.bounds.centerY() - size / 2f).toInt()
                add.setTint(Theme.getColor(Theme.key_chat_inReactionButtonText))
                add.setBounds(left, top, left + size, top + size)
                add.draw(canvas)
                continue
            }
            pill.textPaint.color = Theme.getColor(when {
                own -> Theme.key_chat_inReactionButtonTextSelected
                pill.boost == null -> Theme.key_chat_inReactionButtonText
                else -> Theme.key_chat_messageTextIn
            })
            canvas.save()
            canvas.translate(
                pill.bounds.left + if (pill.boost == null) dp(10f) else dp(INSET + AVATAR + 6f),
                pill.bounds.centerY() - text.height / 2f,
            )
            text.draw(canvas)
            canvas.restore()
        }
    }

    // ---------------------------------------------------------------- pictures

    override fun onAttachedToWindow() {
        val container = NativeDo.container(ApplicationLoader.applicationContext)
        for (pill in pills) {
            val receiver = pill.avatar ?: continue
            val boost = pill.boost ?: continue
            receiver.setParentView(view)
            receiver.setRoundRadius(dp(AVATAR / 2f))
            receiver.onAttachedToWindow()
            val user = DiscourseAvatars.user(boost.username, boost.name, boost.avatarTemplate, container.baseUrl)
            fun show() = receiver.setImage(DiscourseAvatars.imageLocation(user), "50_50", AvatarDrawable(user), null, user, 0)
            show()
            val url = DiscourseAvatars.url(boost.avatarTemplate, container.baseUrl)
            if (url != null && !DiscourseAvatars.isCached(user)) {
                DiscourseLoader.cacheAvatar(container, url, user) { if (isAttachedToWindow) show() }
            }
            for (span in (pill.label as? Spanned)?.getSpans(0, pill.label.length, EmojiSpan::class.java).orEmpty()) {
                if (span.bitmap != null) continue
                DiscourseLoader.cachePicture(container, span.url) { file ->
                    span.load(file)
                    view?.invalidate()
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        pressed = null
        for (pill in pills) pill.avatar?.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------- touch and accessibility

    private val clicks = ClickHelper(object : ClickHelper.Delegate {
        override fun needClickAt(view: View, x: Float, y: Float): Boolean {
            pressed = pillAt(x, y)
            view.invalidate()
            return pressed != null
        }

        override fun onClickTouchUp(view: View, x: Float, y: Float) {
            pressed = null
            view.invalidate()
        }

        override fun onClickAt(view: View, x: Float, y: Float) {
            val pill = pillAt(x, y) ?: return
            press(pill, pill.boost != null && x < pill.bounds.left + dp(INSET + AVATAR + 3f))
        }

        override fun needLongPress(x: Float, y: Float) = true

        // A hold on a pill is a hold on the post: the message menu.
        override fun onLongPressRequestedAt(view: View, x: Float, y: Float): Boolean {
            val cell = layout.cell ?: return false
            layout.delegate?.didLongPress(cell, cell.textX + x, cell.textY + currY + padding.top + y)
            return true
        }
    })

    private fun pillAt(x: Float, y: Float) = pills.firstOrNull { it.bounds.contains(x, y) }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val host = view ?: return false
        return clicks.onTouchEvent(host, event)
    }

    private fun press(pill: Pill, onAvatar: Boolean) {
        val cell = layout.cell ?: return
        val delegate = layout.delegate as? RichCellDelegate ?: return
        val boost = pill.boost
        when {
            boost == null && pill.text == null -> delegate.didPressAddBoost(cell)
            boost == null -> delegate.didPressMoreBoosts(cell)
            onAvatar -> delegate.didPressBoostAuthor(cell, boost)
            else -> delegate.didPressBoost(cell, boost, RectF(pill.bounds).apply {
                offset((cell.textX + padding.left).toFloat(), cell.textY + currY + padding.top)
            })
        }
    }

    override fun getBlockAccessibilityElementCount() = pills.size
    override fun getBlockAccessibilityElementText(element: Int): CharSequence? = pills.getOrNull(element)?.description
    override fun getBlockAccessibilityElementBounds(element: Int, out: Rect) {
        val bounds = pills.getOrNull(element)?.bounds ?: return super.getBlockAccessibilityElementBounds(element, out)
        bounds.round(out)
        out.offset(padding.left, currY.toInt() + padding.top)
    }

    override fun onBlockAccessibilityElementClick(element: Int, host: View): Boolean {
        press(pills.getOrNull(element) ?: return false, false)
        return true
    }

    /** One of the site's emoji pictures, on the note's line. */
    private class EmojiSpan(val url: String) : ReplacementSpan() {
        var bitmap: Bitmap? = null
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val target = RectF()

        fun load(file: File) {
            bitmap = BitmapFactory.decodeFile(file.absolutePath)
        }

        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) = dp(18f)

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val picture = bitmap ?: return
            val size = dp(16f)
            val center = (top + bottom) / 2f
            target.set(x + dp(1f), center - size / 2f, x + dp(1f) + size, center + size / 2f)
            canvas.drawBitmap(picture, null, target, this.paint)
        }
    }

    private companion object {
        const val HEIGHT = 28f
        const val AVATAR = 22f
        const val INSET = 3f
        const val GAP = 6f

        /** The site's cook of a boost on one line, its emoji pictures as spans. */
        fun boostText(boost: PostBoost): CharSequence {
            val out = SpannableStringBuilder()
            fun append(node: Node) {
                when {
                    node is TextNode -> out.append(node.text())
                    node is Element && node.normalName() == "img" -> {
                        val label = node.attr("alt").ifEmpty { "￼" }
                        val url = runCatching {
                            URI(NativeDo.container(ApplicationLoader.applicationContext).baseUrl).resolve(node.attr("src")).toString()
                        }.getOrNull()
                        val start = out.length
                        out.append(label)
                        if (url != null) out.setSpan(EmojiSpan(url), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    else -> node.childNodes().forEach(::append)
                }
            }
            append(Jsoup.parseBodyFragment(boost.cookedHtml).body())
            return out
        }
    }
}
