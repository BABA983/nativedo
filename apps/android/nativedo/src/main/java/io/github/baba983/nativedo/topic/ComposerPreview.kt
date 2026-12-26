package io.github.baba983.nativedo.topic

import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.model.TopicDetail
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.chat.ChatInputViewsContainer
import java.net.URI
import java.util.function.Supplier

/** Local only: no URL resolver, web view, image loader or onebox endpoint sees draft text. */
object ComposerPreview {
    const val HEIGHT_DP = 48
    private val link = Regex("""(?:\[([^\]\n]{1,160})]\(<?)?(https?://[^\s<>\[\]()]+)""", RegexOption.IGNORE_CASE)
    private val topicPath = Regex("""/t/(?:(?!\d+/)[^/]+/)?(\d+)(?:/\d+)?/?""")

    @JvmStatic
    fun install(
        host: BaseFragment,
        composer: ChatActivityEnterView,
        input: ChatInputViewsContainer,
        attachment: View?,
        topic: Supplier<TopicDetail?>,
    ) {
        val field = composer.editField ?: return
        val base = URI(NativeDo.container(field.context).baseUrl)
        val button = TextView(field.context).apply {
            contentDescription = "Markdown 预览"
            gravity = Gravity.CENTER
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14f), 0, dp(14f), 0)
            textSize = 14f
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText))
            background = Theme.createRoundRectDrawable(dp(20f), Theme.getColor(Theme.key_windowBackgroundWhite))
            setOnClickListener {
                val source = DiscourseComposerMarkdown.raw(field.text)
                if (source.isNotBlank()) ArticleReader.preview(host, source)
            }
        }
        input.addView(button, FrameLayout.LayoutParams(-2, dp(HEIGHT_DP - 8f), Gravity.END or Gravity.BOTTOM).apply {
            marginEnd = dp(12f)
        })
        // The island moves during IME animations without necessarily laying the field out again.
        val position = ViewTreeObserver.OnPreDrawListener {
            if (button.visibility == View.VISIBLE) {
                val strip = attachment?.takeIf { it.visibility == View.VISIBLE }?.height ?: 0
                button.translationY = input.inputBubbleTop - input.height - strip - dp(10f)
                val limit = (input.width - dp(24f)).coerceAtLeast(0)
                if (button.maxWidth != limit) button.maxWidth = limit
            }
            true
        }
        button.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnPreDrawListener(position)
            override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnPreDrawListener(position)
        })
        if (button.isAttachedToWindow) button.viewTreeObserver.addOnPreDrawListener(position)
        val update = Runnable {
            val match = link.find(field.text ?: "") ?: return@Runnable
            val uri = runCatching { URI(match.groupValues[2]) }.getOrNull()
            val domain = uri?.host ?: return@Runnable
            if (uri.userInfo != null) return@Runnable
            val local = topic.get()?.takeIf {
                uri.scheme == base.scheme && uri.authority == base.authority &&
                    topicPath.matchEntire(uri.path)?.groupValues?.get(1)?.toLongOrNull() == it.id
            }
            val title = local?.title ?: match.groupValues[1]
            button.text = if (title.isBlank()) "预览  ·  $domain" else "预览  ·  $domain  ·  $title"
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                field.removeCallbacks(update)
                button.visibility = if (s.isNullOrBlank()) View.GONE else View.VISIBLE
                button.text = "预览"
                if (button.visibility == View.VISIBLE) field.postDelayed(update, 180)
            }
        }
        field.addTextChangedListener(watcher)
        watcher.afterTextChanged(field.text)
    }
}
