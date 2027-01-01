package io.github.baba983.nativedo.topic

import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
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
    private val link = Regex("""(?:\[([^\]\n]{1,160})]\(<?)?(https?://[^\s<>\[\]()]+)""", RegexOption.IGNORE_CASE)
    private val topicPath = Regex("""/t/(?:(?!\d+/)[^/]+/)?(\d+)(?:/\d+)?/?""")

    @JvmStatic fun open(host: BaseFragment, composer: ChatActivityEnterView) {
        val source = DiscourseComposerMarkdown.raw(composer.editField?.text)
        if (source.isNotBlank()) ArticleReader.preview(host, source)
    }

    fun install(
        host: BaseFragment,
        composer: ChatActivityEnterView,
        input: ChatInputViewsContainer,
        topic: Supplier<TopicDetail?>,
        onVisibilityChanged: Runnable,
    ): View {
        val field = checkNotNull(composer.editField)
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
            setOnClickListener { open(host, composer) }
        }
        input.addView(button, FrameLayout.LayoutParams(-2, dp(40f), Gravity.END or Gravity.BOTTOM).apply {
            marginStart = dp(12f)
            marginEnd = dp(12f)
        })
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
                val wanted = if (s.isNullOrBlank() || host is TopicFragment && host.isEditingPost) View.GONE else View.VISIBLE
                if (button.visibility != wanted) {
                    button.visibility = wanted
                    onVisibilityChanged.run()
                }
                button.text = "预览"
                if (button.visibility == View.VISIBLE) field.postDelayed(update, 180)
            }
        }
        field.addTextChangedListener(watcher)
        watcher.afterTextChanged(field.text)
        return button
    }
}
