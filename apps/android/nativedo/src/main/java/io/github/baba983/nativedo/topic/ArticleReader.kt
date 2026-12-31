package io.github.baba983.nativedo.topic

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.URLSpan
import android.view.Gravity
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.SiteLinks
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.TopicDetail
import io.github.baba983.nativedo.core.web.DiscourseLinks
import io.github.baba983.nativedo.hooks.NativeDoHooks
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.AndroidUtilities.addToClipboard
import org.telegram.messenger.ImageReceiver
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.RichMessageLayout
import org.telegram.messenger.SharedConfig
import org.telegram.messenger.Utilities
import org.telegram.messenger.browser.Browser
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ArticleViewer
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.RadioCell
import org.telegram.ui.Cells.TextSelectionHelper
import org.telegram.ui.Components.AnimatedTextView
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.CubicBezierInterpolator
import org.telegram.ui.Components.LinkPath
import org.telegram.ui.Components.SeekBarView
import org.telegram.ui.PhotoViewer
import org.telegram.ui.web.WebActionBar
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A read-only rich page. Only a tap can start a media request. */
class ArticleReader private constructor(
    private val title: String,
    private val message: MessageObject,
    private val positionKey: String?,
    private val actions: List<Pair<String, Runnable?>>,
    private val fragments: ReaderFragments? = null,
) : BaseFragment(), ForumGallery.Reader {
    companion object {
        private const val FIND = 101
        private const val SITE = 102
        private const val SHARE = 103
        private const val MIN_SIZE = 12
        private const val MAX_SIZE = 30
        private const val STEPS = MAX_SIZE - MIN_SIZE

        @JvmStatic fun canRead(post: Post?): Boolean = post != null && post.postNumber == 1 && !post.isDeleted && !post.canRevealHidden &&
            post.cookedHtml.length >= 500 && Jsoup.parseBodyFragment(post.cookedHtml).text().length >= 500

        @JvmStatic fun open(
            host: BaseFragment, topic: TopicDetail?, post: Post?, bookmarked: Boolean,
            reply: Runnable?, bookmark: Runnable?, replies: Runnable?, original: Runnable? = null,
        ) {
            if (topic == null || post == null || !canRead(post)) return
            val container = NativeDo.container(host.fragmentView.context)
            val account = container.sessionStore.snapshot()?.username.orEmpty()
            val fragments = ReaderFragments(topic.id, container.baseUrl, post, (host as? ForumGallery.Host)?.galleryDelegate(),
                original, container.sessionCoordinator.currentRequestContext().generation)
            val html = fragments.media.prepare(post.cookedHtml, container.baseUrl)
            host.presentFragment(ArticleReader(
                topic.title, page(post, topic.id, container.baseUrl, html, fragments),
                "${container.baseUrl}|$account|${topic.id}|${post.id}",
                listOf("回复" to reply, (if (bookmarked) "取消收藏" else "收藏") to bookmark, "查看回复" to replies),
                fragments,
            ))
        }

        internal fun preview(host: BaseFragment, source: String) {
            val html = DiscourseRichText.rawToHtml(source)
            val draft = Post(id = 1, authorUsername = "", cookedHtml = "")
            host.presentFragment(ArticleReader(
                "Markdown 预览", page(draft, 1, NativeDo.container(host.fragmentView.context).baseUrl, html),
                null, listOf("继续编辑" to Runnable {}),
            ))
        }

        // Only text and formatting enter RichHtml. In particular an unsent draft cannot insert
        // Telegram media IDs, widgets or an image URL that an attached layout would resolve.
        private fun page(post: Post, topicId: Long, base: String, html: String, fragments: ReaderFragments? = null): MessageObject {
            val draftPreview = fragments == null
            val doc = Jsoup.parseBodyFragment(html, base)
            // Stripping a spoiler's wrapper must not silently disclose it, including to TalkBack.
            for (hidden in doc.select("spoiler, .spoiler, [data-spoiler], [hidden]")) {
                if (hidden.ownerDocument() == null) continue
                (hidden.closest("a.lightbox") ?: hidden).replaceWith(TextNode("［隐藏内容］"))
            }
            // The shared editor keeps image markup as a literal bang followed by a link.
            if (draftPreview) for (link in doc.select("a")) {
                val prefix = link.previousSibling() as? TextNode ?: continue
                if (prefix.wholeText.endsWith('!')) {
                    prefix.text(prefix.wholeText.dropLast(1))
                    link.replaceWith(TextNode("［图片：${link.text()}］"))
                }
            }
            if (draftPreview) doc.select("a").unwrap()
            // Resolve bare fragments against this post, not the site's home page. Telegram's
            // own # handler requires a ChatMessageCell and would otherwise consume the tap.
            for (link in doc.select("a[href^=#]")) link.attr("href", "/t/$topicId${link.attr("href")}")
            val images = mutableListOf<PostImage>()
            if (!draftPreview) {
                doc.select("[data-reader-photo]").removeAttr("data-reader-photo")
                doc.select(".lightbox-wrapper .meta, a.lightbox .meta").remove()
                val generic = Regex("(?i)image|图片|.*\\.(?:png|jpe?g|webp|gif|avif|svg)")
                for (image in doc.select("img")) {
                    if (image.ownerDocument() == null) continue
                    val lightbox = image.closest("a.lightbox")
                    if (image.closest("details:not([open])") != null) {
                        (lightbox ?: image).replaceWith(TextNode("［隐藏图片］"))
                        continue
                    }
                    val photo = DiscourseImageBridge.postImage(image, base, reader = true) ?: continue
                    if (photo.concealed) continue
                    val link = lightbox ?: Element("a")
                    val caption = sequenceOf(image.attr("alt"), link.attr("title"), image.attr("title"))
                        .map { it.trim() }.firstOrNull { it.isNotEmpty() && !generic.matches(it) }
                    if (lightbox == null) {
                        val destination = image.closest("a")
                        if (destination == null) image.replaceWith(link) else destination.after(link)
                    }
                    link.attr("data-reader-photo", images.size.toString()).attr("href", photo.url)
                        .text("［${caption ?: "图 ${images.size + 1}"} · 查看原图］")
                    images += photo
                }
            }
            for (image in doc.select("img")) image.replaceWith(TextNode(image.attr("alt").ifBlank { "［图片］" }))
            if (!draftPreview) DiscourseDates.localize(doc.body())
            for (wrapper in doc.select("span, div")) {
                if (!draftPreview && wrapper.hasClass("math")) wrapper.attr("class", "math")
                else wrapper.removeAttr("class")
            }
            for (list in doc.select("ol[start]")) {
                val start = list.attr("start").trim().toIntOrNull()
                if (start == null || start > Int.MAX_VALUE - (list.childrenSize() - 1).coerceAtLeast(0)) list.removeAttr("start")
                else list.attr("start", start.toString())
            }
            // Only the display flags travel to the cell-less reader, never checklist write metadata.
            for (item in doc.select("li[data-checkbox]")) {
                item.attr("data-checkbox", "1")
                if (item.hasAttr("data-checked")) item.attr("data-checked", "1")
            }
            doc.select("li[data-checked]:not([data-checkbox])").removeAttr("data-checked")
            for (cell in doc.select("th, td")) {
                // Convert only whole alignment declarations; the cleaner still rejects style itself.
                for (declaration in cell.attr("style").split(';')) {
                    val value = declaration.substringAfter(':', "").trim().lowercase()
                    when (declaration.substringBefore(':').trim().lowercase()) {
                        "text-align" -> if (value in listOf("left", "center", "right")) cell.attr("align", value)
                        "vertical-align" -> if (value in listOf("top", "middle", "bottom")) cell.attr("valign", value)
                    }
                }
                if (cell.attr("align").lowercase() !in listOf("left", "center", "right")) cell.removeAttr("align")
                if (cell.attr("valign").lowercase() !in listOf("top", "middle", "bottom")) cell.removeAttr("valign")
            }
            val allowed = Safelist.none().addTags(
                "p", "br", "b", "strong", "em", "i", "u", "s", "del", "strike", "code", "pre", "hr",
                "ul", "ol", "li", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "sub", "sup",
                "table", "thead", "tbody", "th", "tr", "td", "details", "summary", "cite", "a", "div", "span",
            ).addAttributes("a", "href").addProtocols("a", "href", "https", "http")
                .addAttributes("span", "class").addAttributes("div", "class").addAttributes("ol", "start")
                .addAttributes("blockquote", "class").addAttributes("pre", "language")
                .addAttributes("li", "data-checkbox", "data-checked")
                .addAttributes("td", "colspan", "rowspan", "align", "valign")
                .addAttributes("th", "colspan", "rowspan", "align", "valign")
            if (!draftPreview) allowed.addAttributes(":all", "id").addAttributes("a", "name", "data-reader-photo", "data-reader-media")
            val clean = Cleaner(allowed).clean(doc)
            clean.outputSettings().prettyPrint(false)
            for (table in clean.select("table")) boundTable(table)
            clean.select("details").attr("open", "")
            fragments?.mark(clean.body(), images)
            val body = PreparedPostBody(clean.body().html(), emptyList(), emptyList())
            return DiscourseRows.postMessage(post, topicId, hashMapOf(), body, base)
        }

        // RichTableBlock takes the first row as its grid width. TableLayout rejects later rows
        // wider than that and either axis over 1024, even when each individual span is small.
        private fun boundTable(table: Element) {
            val rows = table.select("tr").filter { it.closest("table") === table }
            var width = 0
            for ((index, row) in rows.withIndex()) {
                val cells = row.children().filter { it.normalName() == "td" || it.normalName() == "th" }
                var columns = 0
                for (cell in cells) {
                    val across = cell.attr("colspan").trim().toIntOrNull()?.takeIf { it in 2..32 }
                    val down = cell.attr("rowspan").trim().toIntOrNull()?.takeIf { it in 2..minOf(32, rows.size - index) }
                    if (across == null) cell.removeAttr("colspan") else cell.attr("colspan", across.toString())
                    if (down == null) cell.removeAttr("rowspan") else cell.attr("rowspan", down.toString())
                    columns += across ?: 1
                }
                if (index == 0) width = columns.coerceAtLeast(1)
                if (columns > width) cells.forEach { it.removeAttr("colspan") }
                if (rows.size > 1024 || width > 1024 || cells.size > width) {
                    table.replaceWith(Element("p").text(table.text()))
                    return
                }
            }
        }
    }

    private lateinit var scroll: NestedScrollView
    private lateinit var header: WebActionBar
    private lateinit var contents: ScrollView
    private lateinit var article: PageView
    private lateinit var prefs: android.content.SharedPreferences
    private var size = SharedConfig.ivFontSize
    private var serif = false
    private var pending: Anchor? = null
    private var jumping = false
    private var toolMotion: ValueAnimator? = null
    private var beforeFind: Anchor? = null
    private var find: Find? = null

    override fun createView(context: Context): View {
        actionBar.setAddToContainer(false)
        find?.cancel()
        find = positionKey?.let { Find(context) }
        prefs = context.getSharedPreferences("article-reader", Context.MODE_PRIVATE)
        val fonts = context.getSharedPreferences("articles", Context.MODE_PRIVATE)
        serif = fonts.getInt("font_type", 0) == 1
        val settings = MessagesController.getGlobalMainSettings()
        fun saveSize() {
            SharedConfig.ivFontSize = size
            settings.edit().putInt("iv_font_size", size).apply()
        }
        size = SharedConfig.ivFontSize.coerceIn(MIN_SIZE, MAX_SIZE)
        if (prefs.contains("size")) {
            if (!settings.contains("iv_font_size")) {
                size = prefs.getInt("size", size).coerceIn(MIN_SIZE, MAX_SIZE)
                if (positionKey != null) saveSize()
            }
            if (positionKey != null) prefs.edit().remove("size").apply()
        }
        if (positionKey != null) {
            beforeFind = null
            pending = Anchor(prefs.getInt(positionKey, 0), prefs.getFloat("$positionKey:fraction", 0f))
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }
        val tools = LinearLayout(context)
        val footer = LinearLayout(context)
        val bottomBar = FrameLayout(context)
        val threshold = dp(32f)
        var travel = 0
        var expanded = true
        fun showTools(show: Boolean, animated: Boolean = true) {
            travel = if (show) 0 else threshold
            if (show == expanded && animated) return
            expanded = show
            toolMotion?.cancel()
            toolMotion = null
            val top = tools.layoutParams as LinearLayout.LayoutParams
            val bottom = bottomBar.layoutParams as LinearLayout.LayoutParams
            // Keep buttons full size. Moving both margins on one clock gives their space to the page.
            fun slide(hidden: Float) {
                val inset = (threshold * hidden).roundToInt()
                header.setHeight(dp(56f) - inset)
                (header.layoutParams as LinearLayout.LayoutParams).bottomMargin = -inset
                top.topMargin = -(top.height * hidden).roundToInt()
                bottom.bottomMargin = -(bottom.height * hidden).roundToInt()
                tools.visibility = if (hidden == 1f) View.INVISIBLE else View.VISIBLE
                bottomBar.visibility = tools.visibility
                root.requestLayout()
            }
            val target = if (show) 0f else 1f
            if (!animated || !RowsAdapter.animationsEnabled()) return slide(target)
            toolMotion = ValueAnimator.ofFloat(-top.topMargin.toFloat() / top.height, target).apply {
                duration = 180
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { slide(it.animatedValue as Float) }
                start()
            }
        }
        header = object : WebActionBar(context, resourceProvider) {
            private var restoreSelection: (() -> Unit)? = null

            override fun onSearchUpdated(s: String) {
                if (isSearching) find?.change(s)
            }

            override fun showSearch(show: Boolean, animated: Boolean) {
                val search = find ?: return
                if (show == isSearching) return
                if (show) {
                    closeContents()
                    restoreSelection = article.suspendSelection()
                    beforeFind = pending ?: article.anchor()
                    showTools(true, animated = false)
                }
                super.showSearch(show, animated)
                footer.visibility = if (show) View.INVISIBLE else View.VISIBLE
                if (!show) {
                    // A new long press supersedes the range that opened search.
                    if (article.selection.isInSelectionMode) restoreSelection = null
                    if (restoreSelection != null) pending = beforeFind
                    beforeFind = null
                    search.change("")
                    searchEditText.setText("")
                    pending?.let { scroll.scrollTo(0, article.offset(it)) }
                    scroll.requestLayout()
                    restoreSelection?.invoke()
                    restoreSelection = null
                }
            }
        }.apply {
            occupyStatusBar(actionBar.getOccupyStatusBar())
            setBackgroundColor(0, getThemedColor(Theme.key_iv_background))
            setTitle(this@ArticleReader.title, false)
            contentDescription = this@ArticleReader.title
            setBackButton(true)
            backButton.setOnClickListener { if (onBackPressed(true)) finishFragment() }
            setOnClickListener {
                if (!longClicked && !isSearching) {
                    closeContents()
                    scroll.smoothScrollTo(0, 0)
                }
            }
            forwardButton.setImageResource(R.drawable.msg_list)
            forwardButton.contentDescription = "目录"
            menuButton.visibility = if (find == null) View.GONE else View.VISIBLE
            searchEditText.hint = "在文章中查找"
            searchEditText.setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
                hideKeyboard()
                find?.next?.performClick()
                true
            }
            clearButton.contentDescription = "清空查找"
        }
        root.addView(header, -1, -2)
        root.addView(tools, -1, dp(48f))
        article = PageView(context)
        scroll = object : NestedScrollView(context) {
            private fun updateProgress() {
                header.setProgress((scrollY.toFloat() / (article.height - height).coerceAtLeast(1)).coerceIn(0f, 1f))
            }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                article.selection.trackPointer(event)
                return super.dispatchTouchEvent(event)
            }

            override fun setScrollY(value: Int) {
                val previous = scrollY
                super.setScrollY(value)
                article.selection.afterScrollStep(scrollY != previous)
            }

            override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
                super.onScrollChanged(x, y, oldX, oldY)
                if (y == oldY) return
                updateProgress()
                article.selection.parentScrolled()
                if (positionKey == null || beforeFind != null || visibility != View.VISIBLE ||
                    article.selection.isInSelectionMode || pending != null || isInLayout || (jumping && y != 0)) return
                // ArticleViewer.checkScroll accumulates 56→24dp. Our two rows have
                // full-size touch targets, so release their space only at the endpoint.
                travel = (travel + y - oldY).coerceIn(0, threshold)
                if (y == 0 || travel == 0) showTools(true)
                else if (travel == threshold && expanded &&
                    article.height > height + tools.height + footer.height + threshold) showTools(false)
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                if (beforeFind != null && (changed || pending != null)) find?.reflow()
                pending?.let { scrollTo(0, article.offset(it)) }
                pending = null
                updateProgress()
                if (scrollY == 0 && beforeFind == null && !expanded &&
                    !article.selection.isInSelectionMode) showTools(true, animated = false)
            }
        }
        article.selection.setScrollingParent(scroll)
        scroll.addView(article, -1, -2)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        contents = ScrollView(context).apply { visibility = View.GONE }
        root.addView(contents, LinearLayout.LayoutParams(-1, 0, 1f))
        header.forwardButton.setOnClickListener {
            if (contents.visibility == View.VISIBLE) return@setOnClickListener closeContents()
            showTools(true, animated = false)
            article.selection.clear(true)
            val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            for ((index, label) in article.sections()) {
                list.button(label) {
                    pending = Anchor(index, 0f)
                    closeContents()
                }
            }
            contents.removeAllViews()
            contents.addView(list, -1, -2)
            scroll.visibility = View.GONE
            contents.visibility = View.VISIBLE
        }
        val sizeBar = SeekBarView(context, resourceProvider)
        fun sizeValue() = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteValueText))
            text = size.toString()
        }
        val value = sizeValue()
        fun syncThumb(bar: SeekBarView = sizeBar) = bar.setProgress((size - MIN_SIZE).toFloat() / STEPS)
        fun resize(target: Int) {
            val next = target.coerceIn(MIN_SIZE, MAX_SIZE)
            if (size == next) return
            if (pending == null) pending = article.anchor()
            size = next
            if (positionKey != null) saveSize()
            value.text = size.toString()
            closeContents()
            article.requestLayout()
        }
        fun configure(row: LinearLayout, bar: SeekBarView, label: TextView) {
            fun change(target: Int, stop: Boolean) {
                resize(target)
                label.text = size.toString()
                if (bar !== sizeBar) syncThumb()
                if (stop) syncThumb(bar)
            }
            bar.setReportChanges(true)
            bar.setSeparatorsCount(STEPS + 1)
            bar.setDelegate(object : SeekBarView.SeekBarViewDelegate {
                override fun onSeekBarDrag(stop: Boolean, progress: Float) {
                    change(MIN_SIZE + (progress * STEPS).roundToInt(), stop)
                }
                override fun getContentDescription() = "字号 $size"
                override fun getStepsCount() = STEPS
            })
            bar.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
                if (r - l != oldR - oldL) syncThumb(bar)
            }
            row.button("A−", "缩小字号") { change(size - 2, true) }
            row.addView(bar, LinearLayout.LayoutParams(0, dp(48f), 2f))
            row.addView(label, dp(28f), dp(48f))
            row.button("A+", "放大字号") { change(size + 2, true) }
        }
        configure(tools, sizeBar, value)
        fragments?.let { page ->
            header.setMenuType(ArticleViewer.PageLayout.TYPE_ARTICLE)
            header.setMenuListener { id ->
                val activity = parentActivity ?: return@setMenuListener
                if (isFinished || isPaused || !isLastFragment) return@setMenuListener
                when (id) {
                    WebActionBar.search_item -> header.showSearch(true, RowsAdapter.animationsEnabled())
                    WebActionBar.open_item -> {
                        val view = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(page.address))
                        // NativeDo itself handles /t/ links. Only offer other apps here.
                        activity.startActivity(Intent.createChooser(view, null)
                            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(activity.componentName)))
                    }
                    WebActionBar.share_item -> {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, page.address)
                        activity.startActivity(Intent.createChooser(send, "分享链接"))
                    }
                    WebActionBar.settings_item -> {
                        closeContents()
                        showTools(true, animated = false)
                        val row = LinearLayout(activity)
                        configure(row, SeekBarView(activity, resourceProvider), sizeValue())
                        val settingsView = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(row, -1, dp(48f))
                        }
                        val choices = listOf(RadioCell(activity, resourceProvider), RadioCell(activity, resourceProvider))
                        choices.forEachIndexed { index, cell ->
                            val useSerif = index == 1
                            cell.setText(if (useSerif) "衬线字体" else "默认字体", serif == useSerif, !useSerif)
                            cell.setOnClickListener {
                                if (serif == useSerif) return@setOnClickListener
                                pending = pending ?: article.anchor()
                                serif = useSerif
                                fonts.edit().putInt("font_type", index).apply()
                                choices.forEach { it.setChecked(it === cell, RowsAdapter.animationsEnabled()) }
                                article.requestLayout()
                            }
                            settingsView.addView(cell)
                        }
                        showDialog(BottomSheet.Builder(activity, false, resourceProvider).setTitle("字号")
                            .setCustomView(settingsView).create())
                    }
                }
            }
        }
        for ((label, action) in actions) if (action != null) footer.button(label) {
            if (finishFragment(false)) action.run()
        }
        bottomBar.addView(footer, -1, -1)
        find?.let { bottomBar.addView(it.panel, -1, -1) }
        root.addView(bottomBar, -1, dp(51f))
        fragmentView = root
        return root
    }

    private fun closeContents() {
        contents.visibility = View.GONE
        scroll.visibility = View.VISIBLE
    }

    override fun canBeginSlide() = onBackPressed(false) && super.canBeginSlide()

    override fun isSwipeBackEnabled(event: MotionEvent?) = canBeginSlide() && super.isSwipeBackEnabled(event)

    override fun onBackPressed(invoked: Boolean): Boolean {
        when {
            beforeFind != null -> if (invoked) header.showSearch(false, RowsAdapter.animationsEnabled())
            ::contents.isInitialized && contents.visibility == View.VISIBLE -> if (invoked) closeContents()
            ::article.isInitialized && article.selection.isInSelectionMode -> if (invoked) article.selection.clear(true)
            else -> return super.onBackPressed(invoked)
        }
        return false
    }

    private data class Hit(val part: RichMessageLayout.Text, val start: Int, val end: Int)

    override fun onFragmentDestroy() {
        find?.cancel()
        photoStarters.forEach { (name, starter) -> DiscourseImageBridge.clearPhotoStarter(name, starter) }
        super.onFragmentDestroy()
    }

    private inner class Find(context: Context) {
        private var showing = false
        val panel = LinearLayout(context).apply {
            visibility = View.GONE
            translationY = dp(51f).toFloat()
            isClickable = true
            setPadding(0, dp(3f), 0, 0)
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }
        private val count = AnimatedTextView(context, true, true, true).apply {
            setScaleProperty(.6f)
            setAnimationProperties(.4f, 0, 350, CubicBezierInterpolator.EASE_OUT_QUINT)
            setTypeface(AndroidUtilities.bold())
            drawable.setOverrideFullWidth(AndroidUtilities.displaySize.x)
            setTextSize(dp(15f).toFloat())
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
            setGravity(Gravity.LEFT)
            setPadding(dp(18f), 0, 0, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            panel.addView(this, LinearLayout.LayoutParams(0, -1, 1f))
        }
        private val previous = arrow("上一个", R.drawable.msg_go_up, -1)
        val next = arrow("下一个", R.drawable.msg_go_down, 1)
        private var query = ""
        private var hits: List<Int> = emptyList()
        private var source: CharSequence? = null
        private var generation = 0
        private var delayed: Runnable? = null
        private val originals = mutableMapOf<RichMessageLayout.Text, LinkPath?>()
        private var index = -1

        private fun arrow(label: String, icon: Int, step: Int) = ImageView(panel.context).apply {
            contentDescription = label
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(icon)
            setColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
            background = Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector), 1)
            setOnClickListener { select(index + step) }
            panel.addView(this, dp(48f), -1)
        }

        fun cancel() {
            generation++
            delayed?.let { AndroidUtilities.cancelRunOnUIThread(it) }
            delayed = null
        }

        fun change(value: String, target: Int = 0) {
            cancel()
            query = value
            val visible = article.rich?.joinedText
            source = visible
            hits = emptyList()
            if (value.isBlank() || visible == null) return select(-1)
            fun applyResults(results: List<Int>) {
                hits = results
                select(if (hits.isEmpty()) -1 else target.coerceIn(hits.indices))
            }
            if (visible.length < 32_768) return applyResults(matches(visible.toString(), value))
            // Like ArticleViewer.processSearch, delay typing bursts. Only the immutable text
            // crosses to searchQueue; resolve the selected range against live layouts on UI.
            val token = generation
            delayed = Runnable {
                val text = visible.toString()
                Utilities.searchQueue.postRunnable {
                    val results = matches(text, value)
                    AndroidUtilities.runOnUIThread {
                        if (token == generation && find === this && beforeFind != null && !isFinished &&
                            article.rich?.joinedText === visible) {
                            delayed = null
                            applyResults(results)
                        }
                    }
                }
            }.also { AndroidUtilities.runOnUIThread(it, 400) }
            select(-1)
        }

        private fun matches(text: String, value: String): List<Int> = buildList {
            var start = text.indexOf(value, ignoreCase = true)
            while (start >= 0) {
                add(start)
                start = text.indexOf(value, start + value.length, ignoreCase = true)
            }
        }

        private fun range(start: Int): List<Hit> = buildList {
            val layout = article.rich ?: return@buildList
            val offsets = layout.textBlockCharOffsets
            val first = offsets.binarySearch(start).let { if (it >= 0) it else -it - 2 }
            for (i in first until offsets.size) {
                val offset = offsets[i]
                if (offset >= start + query.length) break
                val part = layout.textBlocks[i] as? RichMessageLayout.Text ?: continue
                val from = maxOf(0, start - offset)
                val to = minOf(part.layout.text.length, start + query.length - offset)
                if (from < to) add(Hit(part, from, to))
            }
        }

        fun reflow() {
            if (source !== article.rich?.joinedText) change(query, index) else select(index)
        }

        private fun select(target: Int) {
            if (target != -1 && target !in hits.indices) return
            for ((part, original) in originals) part.markPath = original
            originals.clear()
            index = target
            val selected = hits.getOrNull(target)?.let { range(it) }.orEmpty()
            for (hit in selected) {
                val original = hit.part.markPath
                originals[hit.part] = original
                // Use Telegram's own mark layer so code, tables and RTL keep their transforms.
                hit.part.markPath = LinkPath(true).apply {
                    setAllowReset(false)
                    original?.let { addPath(it) }
                    setCurrentLayout(hit.part.layout, hit.start, 0f)
                    hit.part.layout.getSelectionPath(hit.start, hit.end, this)
                    setAllowReset(true)
                }
            }
            val show = query.isNotBlank() && delayed == null
            if (show != showing) {
                showing = show
                panel.animate().cancel()
                val targetY = if (show) 0f else dp(51f).toFloat()
                panel.visibility = View.VISIBLE
                panel.animate().translationY(targetY).setDuration(if (RowsAdapter.animationsEnabled()) 320L else 0L)
                    .setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT)
                    .withEndAction { if (!show) panel.visibility = View.GONE }.start()
            }
            if (show) {
                val label = when (hits.size) {
                    0 -> LocaleController.getString(R.string.NoResult)
                    1 -> LocaleController.getString(R.string.OneResult)
                    else -> String.format(LocaleController.getPluralString("CountOfResults", hits.size), index + 1, hits.size)
                }
                count.cancelAnimation()
                count.setText(label, RowsAdapter.animationsEnabled())
                count.contentDescription = label
            }
            previous.isEnabled = index > 0
            next.isEnabled = index < hits.lastIndex
            previous.alpha = if (previous.isEnabled) 1f else .5f
            next.alpha = if (next.isEnabled) 1f else .5f
            article.refreshMark()
            selected.firstOrNull()?.let {
                pending = null
                article.reveal(it)
            }
        }
    }

    private fun LinearLayout.button(label: String, description: String = label, click: () -> Unit) {
        val row = orientation == LinearLayout.HORIZONTAL
        val button = TextView(context).apply {
            text = label
            contentDescription = description
            gravity = if (row) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(12f), 0)
            textSize = 16f
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText))
            background = Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector), 3)
            setOnClickListener { click() }
        }
        addView(button, if (row) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, dp(52f)))
    }

    override fun onPause() {
        if (toolMotion?.isRunning == true) toolMotion?.end()
        toolMotion = null
        if (::header.isInitialized) header.hideKeyboard()
        if (::article.isInitialized) article.selection.clear(true)
        if (positionKey != null && ::article.isInitialized) {
            val anchor = pending ?: article.anchor()
            prefs.edit().putInt(positionKey, anchor.block).putFloat("$positionKey:fraction", anchor.fraction)
                .apply()
        }
        super.onPause()
    }

    private data class Anchor(val block: Int, val fraction: Float)

    private class ReaderFragments(private val topicId: Long, private val base: String, val post: Post,
                                  val delegate: RichCellDelegate?, val original: Runnable?, val generation: Int) {
        val address = "${base}t/$topicId/1"
        val media = ReaderMedia(address)
        data class Marker(val names: List<String>, val href: String, val photo: PostImage? = null,
                          val action: ReaderMedia.Action? = null)
        val markers = mutableMapOf<String, Marker>()

        fun localName(target: String): String? {
            if ('#' !in target) return null
            val topic = DiscourseLinks.topicLink(target, base) ?: return null
            if (topic.topicId != topicId || topic.floor !in 0..1) return null
            return android.net.Uri.decode(target.substringAfter('#'))
        }

        // RichHtml drops ids. Carry the destination on the first text run through its URL
        // importer, then replace it with Telegram's inert AnchorSpan in bindBlocks. No
        // sentinel characters in selection/search, and a footnote reference keeps its href.
        fun mark(body: Element, images: List<PostImage>) {
            for (link in body.select("a[data-reader-media]")) {
                val action = media.actions[link.attr("data-reader-media").toInt()]
                val key = "reader-media:${markers.size}"
                markers[key] = Marker(emptyList(), address, action = action)
                link.removeAttr("data-reader-media").attr("href", key)
            }
            for (link in body.select("a[data-reader-photo]")) {
                val photo = images[link.attr("data-reader-photo").toInt()]
                val key = "reader-photo:${markers.size}"
                markers[key] = Marker(emptyList(), photo.url, photo)
                link.removeAttr("data-reader-photo").attr("href", key)
            }
            for (node in body.select("[id], a[name]")) {
                val names = listOf(node.id(), node.attr("name")).filter { it.isNotBlank() }
                node.removeAttr("id").removeAttr("name")
                if (names.isEmpty()) continue
                val root = if (node.normalName() == "a" && !node.hasText()) {
                    node.closest("h1,h2,h3,h4,h5,h6,p,li") ?: node.nextElementSibling() ?: continue
                } else node
                val run = root.nodeStream(TextNode::class.java).filter { !it.isBlank }.findFirst().orElse(null) ?: continue
                val parent = run.parent() as? Element ?: continue
                if (parent.closest("pre, .math") != null) continue
                val link = parent.closest("a") ?: Element("a").also { run.replaceWith(it); it.appendChild(run) }
                val href = link.attr("href")
                val previous = markers[href]
                val key = if (previous == null) "reader-anchor:${markers.size}" else href
                markers[key] = (previous ?: Marker(emptyList(), href)).copy(names = previous?.names.orEmpty() + names)
                link.attr("href", key)
            }
        }
    }

    private fun openLink(target: String) {
        if (positionKey == null || isFinished || parentActivity == null) return
        fragments?.localName(target)?.let { name ->
            if (beforeFind == null) {
                jumping = true
                try { article.jumpTo(name) } finally { jumping = false }
            }
            return
        }
        val screen = SiteLinks.screenFor(target, NativeDo.container(article.context).baseUrl)
        if (screen != null) presentFragment(screen) else Browser.openUrl(parentActivity, target)
    }

    private val photoStarters = mutableMapOf<String, Runnable>()
    private var gallery: PreparedPostBody? = null

    private fun openMedia(action: ReaderMedia.Action) {
        val page = fragments ?: return
        val activity = parentActivity ?: return
        if (isFinished || isPaused || !isLastFragment ||
            NativeDo.container(activity).sessionCoordinator.currentRequestContext().generation != page.generation) return
        fun failed() {
            if (isFinished || isPaused || !isLastFragment) return
            showDialog(AlertDialog.Builder(activity).setTitle("无法在线播放")
                .setPositiveButton("回原帖查看") { _, _ -> openMedia(ReaderMedia.Action.Original) }
                .setNegativeButton("取消", null).create())
        }
        when (action) {
            ReaderMedia.Action.Original -> if (finishFragment(false)) page.original?.run()
            is ReaderMedia.Action.Audio -> page.delegate?.playAudio(this, action.url, ::failed) ?: failed()
            is ReaderMedia.Action.Video -> {
                SiteAudio.get().pause()
                val clips = page.media.actions.filterIsInstance<ReaderMedia.Action.Video>().map { it.clip }
                gallery = PreparedPostBody("", emptyList(), emptyList(), videos = clips)
                if (!ArticlePhotoViewer.openTableVideo(this, message, action.clip, ::failed)) failed()
            }
        }
    }

    fun videoPlace(id: Long) = article.videoPlace(id)

    override fun galleryMessages() = listOf(message)
    override fun galleryBody(message: MessageObject) = gallery
    override fun galleryPost(message: MessageObject) = fragments?.post
    override fun galleryLink(message: MessageObject) = fragments?.address
    override fun galleryDelegate() = fragments?.delegate
    override fun galleryLocate(message: MessageObject) { finishFragment() }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        if (galleryDelegate()?.handleSaveResult(requestCode, resultCode, data) != true) {
            super.onActivityResultFragment(requestCode, resultCode, data)
        }
    }

    private fun showLinkActions(target: String, open: () -> Unit) {
        val activity = parentActivity ?: return
        if (positionKey == null || isFinished || isPaused || beforeFind != null) return
        val sheet = BottomSheet.Builder(activity, false, resourceProvider)
            .setTitle(android.net.Uri.decode(target))
            .setTitleMultipleLines(true)
            .setItems(arrayOf(LocaleController.getString(R.string.Open), LocaleController.getString(R.string.Copy))) { _, which ->
                if (which == 0) open()
                else if (!isFinished && parentActivity != null && target.isNotEmpty() && addToClipboard(target)) {
                    BulletinFactory.of(this).createCopyLinkBulletin().show()
                }
            }
        showDialog(sheet.create())
    }

    private fun copyCode(code: String) {
        if (code.isNotEmpty() && addToClipboard(code)) BulletinFactory.of(this).createCopyBulletin("代码已复制").show()
    }

    /** Scale the whole logical page so Android maps touches, handles and text through the same transform. */
    private inner class PageView(context: Context) : FrameLayout(context) {
        private val margin = dp(20f)
        private var scale = 1f
        var rich: RichMessageLayout? = null
            private set
        private val layer = FrameLayout(context).apply { pivotX = 0f; pivotY = 0f }
        private val body = Body(context)
        val selection = ReaderSelection()
        private val handles = selection.getOverlayView(context)

        inner class ReaderSelection : TextSelectionHelper.ArticleTextSelectionHelper(), NativeDoHooks.SelectionActions {
            private val edge = dp(36f)
            private var pointerX = 0f
            private var pointerY = 0f
            private var targetY = 0
            private val continueDrag = Runnable { sendDrag(MotionEvent.ACTION_MOVE) }
            private var settling = false
            private val settled = Runnable {
                settling = false
                stopScrolling()
            }

            // The overlay lives in the scaled page, not in the scroll view's viewport.
            private fun logicalY(y: Float) = (scroll.scrollY + y - margin) / scale
            override fun getParentTopPadding() = logicalY(edge.toFloat()).roundToInt()
            override fun getParentBottomPadding() = layer.height - logicalY((scroll.height - edge).toFloat()).roundToInt()

            override fun selectLayout(x: Int, y: Int): Boolean {
                val top = logicalY(0f).roundToInt().coerceAtLeast(1)
                val bottom = logicalY(scroll.height.toFloat()).roundToInt().coerceAtMost(body.height - 1)
                targetY = y.coerceIn(top, maxOf(top, bottom))
                return super.selectLayout(x, targetY)
            }

            // During edge scroll Telegram replaces y with the full parent height or zero.
            // Keep the actual handle line within the block chosen by selectLayout instead.
            override fun getCharOffsetFromCord(x: Int, y: Int, offsetX: Int, offsetY: Int,
                view: TextSelectionHelper.ArticleSelectableView, maybe: Boolean): Int =
                super.getCharOffsetFromCord(x, if (maybe) y else targetY, offsetX, offsetY, view, maybe)

            fun trackPointer(event: MotionEvent) {
                removeCallbacks(continueDrag)
                pointerX = event.x
                pointerY = event.y
            }

            private fun sendDrag(action: Int) {
                if (!movingHandle) return
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, action, (pointerX - margin) / scale, logicalY(pointerY), 0)
                handles.onTouchEvent(event)
                event.recycle()
            }

            fun afterScrollStep(moved: Boolean) {
                if (!movingHandle) return
                // Upstream reposts immediately, even at a boundary. Re-hit the stationary
                // finger without requesting another step until the next display frame.
                parentNestedScrollView = null
                try {
                    sendDrag(MotionEvent.ACTION_MOVE)
                } finally {
                    setScrollingParent(scroll)
                }
                if (moved) postOnAnimation(continueDrag)
            }

            fun parentScrolled() {
                if (!isInSelectionMode) return
                onParentScrolled()
                settling = true
                removeCallbacks(settled)
                postDelayed(settled, 100)
            }

            override fun clear(instant: Boolean) {
                removeCallbacks(continueDrag)
                sendDrag(MotionEvent.ACTION_CANCEL)
                if (settling) {
                    removeCallbacks(settled)
                    settled.run()
                }
                super.clear(instant)
            }

            override fun onCopyOverride(): Boolean {
                val plain = selectedTextPublic?.toString() ?: return true
                // Article handles are child-relative. Only the visible layout's joined offsets
                // can be passed to Telegram's HTML exporter, never the draft preview's spans.
                val layout = rich?.takeIf { positionKey != null }
                fun offset(child: Int, local: Int): Int {
                    val part = layout?.textBlocks?.getOrNull(child) ?: return -1
                    if (local !in 0..part.layout.text.length) return -1
                    return layout.textBlockCharOffsets.getOrNull(child)?.plus(local) ?: -1
                }
                val a = offset(startChildPosition, startOffset)
                val b = offset(endChildPosition, endOffset)
                SiteTextSelection.copySelection(this@ArticleReader, plain, layout, minOf(a, b), maxOf(a, b))
                return true
            }

            override fun addActions(menu: Menu) {
                if (positionKey == null) return
                menu.add(0, FIND, 6, "在文章中查找")
                menu.add(0, SITE, 7, "站内搜索")
                menu.add(0, SHARE, 8, "分享选文")
            }

            override fun performAction(id: Int): Boolean {
                if (positionKey == null || id !in FIND..SHARE) return false
                val activity = parentActivity ?: return true
                if (isFinished || !isInSelectionMode) return true
                val text = selectedTextPublic?.toString() ?: return true
                if (text.isBlank()) return true
                // showSearch suspends the range so closing find can restore it.
                if (id == FIND) {
                    header.showSearch(true, RowsAdapter.animationsEnabled())
                    header.searchEditText.apply {
                        setText(text)
                        setSelection(length())
                    }
                    return true
                }
                clear(true)
                if (id == SITE) {
                    presentFragment(TopicListFragment(Bundle().apply { putString("selectedQuery", text) }))
                } else {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    activity.startActivity(Intent.createChooser(send, "分享选文"))
                }
                return true
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    textArea.set(0, 0, body.width, body.height)
                    setMaybeView(event.x.toInt(), event.y.toInt(), body)
                }
                return super.onTouchEvent(event)
            }
        }

        init {
            addView(layer)
            layer.addView(body, -1, -1)
            layer.addView(handles, -1, -1)
            selection.setParentView(layer)
            selection.setCallback(object : TextSelectionHelper.Callback() {
                override fun onStateChanged(isSelected: Boolean) {
                    if (isSelected) {
                        layer.requestDisallowInterceptTouchEvent(true)
                        if (header.isSearching) header.showSearch(false, RowsAdapter.animationsEnabled())
                    }
                }
            })
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val nextScale = size.toFloat() / SharedConfig.fontSize.coerceAtLeast(1)
            val logical = ((width - 2 * margin) / nextScale).toInt().coerceAtLeast(dp(80f))
            val face = if (serif) Typeface.SERIF else Typeface.DEFAULT
            if (rich?.maxWidth != logical || scale != nextScale || rich?.textPaint?.typeface != face) {
                if (rich != null && pending == null) pending = anchor()
                selection.clear(true)
                rich?.detach(body)
                scale = nextScale
                rich = object : RichMessageLayout(message, logical, null) {
                    // The constructor calls layout. Set metrics before StaticLayout breaks lines.
                    override fun layout(prev: RichMessageLayout?) {
                        textPaint.typeface = face
                        numTextPaint.typeface = face
                        super.layout(prev)
                    }
                }.also {
                    message.richLayout = it
                    it.setResourcesProvider(resourceProvider)
                    it.checkQuoteLine(null, null)
                    it.setChatMessageCellDelegate(null, object : ChatMessageCell.ChatMessageCellDelegate {
                        override fun didPressRichCodeCopy(cell: ChatMessageCell?, code: String, language: String?) = copyCode(code)
                    })
                    bindBlocks(it)
                    if (isAttachedToWindow) it.attach(body)
                }
                layer.scaleX = scale
                layer.scaleY = scale
                body.invalidate()
            }
            layer.measure(MeasureSpec.makeMeasureSpec(logical, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rich!!.height, MeasureSpec.EXACTLY))
            setMeasuredDimension(width, ceil(rich!!.height * scale).toInt() + 2 * margin)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            layer.layout(margin, margin, margin + layer.measuredWidth, margin + layer.measuredHeight)
        }

        fun suspendSelection(): (() -> Unit)? {
            if (!selection.isInSelectionMode) return null
            val first = selection.startChildPosition
            val last = selection.endChildPosition
            val from = selection.startOffset
            val to = selection.endOffset
            selection.clear(true)
            return { selection.selectChildRange(body, first, from, last, to) }
        }

        fun refreshMark() = body.invalidate()

        fun reveal(hit: Hit) {
            val layout = hit.part.layout
            val y = hit.part.getY() + layout.getLineTop(layout.getLineForOffset(hit.start))
            scroll.scrollTo(0, margin + (y * scale).roundToInt() - scroll.height / 3)
        }

        fun jumpTo(name: String) {
            val layout = rich ?: return
            if (name.isEmpty()) return scroll.scrollTo(0, 0)
            for (part in layout.textBlocks) {
                val text = part.layout.text as? Spannable ?: continue
                val anchor = text.getSpans(0, text.length, RichMessageLayout.AnchorSpan::class.java)
                    .firstOrNull { it.name == name } ?: continue
                val line = part.layout.getLineForOffset(text.getSpanStart(anchor))
                scroll.scrollTo(0, ((part.y + part.layout.getLineTop(line)) * scale).roundToInt())
                return
            }
        }

        // PhotoViewer's source-less fade can leave a playing video black. Give its normal
        // opening transition the visible link's geometry, without loading a poster.
        fun videoPlace(id: Long): PhotoViewer.PlaceProviderObject? {
            val origin = IntArray(2)
            body.getLocationInWindow(origin)
            for (part in rich?.textBlocks.orEmpty()) {
                val layout = part.layout
                val text = layout.text as? Spannable ?: continue
                for (link in text.getSpans(0, text.length, ReaderLink::class.java)) {
                    val video = link.marker?.action as? ReaderMedia.Action.Video ?: continue
                    if (video.clip.id != id) continue
                    val start = text.getSpanStart(link)
                    val line = layout.getLineForOffset(start)
                    val top = (part.y + layout.getLineTop(line)) * scale
                    val height = (layout.getLineBottom(line) - layout.getLineTop(line)) * scale
                    if (top + height < scroll.scrollY || top > scroll.scrollY + scroll.height) continue
                    val width = layout.paint.measureText(text, start, text.getSpanEnd(link)) * scale
                    return PhotoViewer.PlaceProviderObject().apply {
                        parentView = scroll
                        viewX = origin[0] + ((part.x + layout.getPrimaryHorizontal(start)) * this@PageView.scale).roundToInt()
                        viewY = origin[1] + top.roundToInt()
                        imageReceiver = ImageReceiver(body).apply {
                            setImageCoords(0f, 0f, width, height)
                            drawRegion.set(0f, 0f, width, height)
                        }
                        fadeIn = true
                        keepImageReceiverVisible = true
                    }
                }
            }
            return null
        }

        private val photos = mutableListOf<ReaderLink>()

        private inner class ReaderLink(private val source: URLSpan, target: String, val marker: ReaderFragments.Marker?) : URLSpan(target) {
            val photo = marker?.photo
            override fun updateDrawState(ds: TextPaint) = source.updateDrawState(ds)
            override fun onClick(widget: View) {
                marker?.action?.let { return openMedia(it) }
                if (photo == null) return openLink(url)
                if (isFinished || isPaused || parentActivity == null || this !in photos) return
                val images = photos.mapNotNull { it.photo }
                val container = NativeDo.container(context)
                for (image in images) {
                    val name = DiscourseImageBridge.photoFileName(image)
                    photoStarters.getOrPut(name) {
                        NativeDoHooks.setClientMediaFile(name, true)
                        if (image.extension == "gif") NativeDoHooks.setClientMediaAnimated(name, true)
                        val starter = Runnable { DiscourseLoader.fetchPostPhoto(container, image, {}) }
                        DiscourseImageBridge.registerPhotoStarter(name, starter)
                        starter
                    }
                }
                gallery = PreparedPostBody("", emptyList(), images)
                ArticlePhotoViewer.openReader(this@ArticleReader, message, images, photos.indexOf(this))
            }
        }

        private fun bindBlocks(layout: RichMessageLayout) {
            // With no chat cell Telegram calls the span directly. Keep its styling and hit testing,
            // but never let the default URLSpan bypass NativeDo's internal routes.
            photos.clear()
            for (part in layout.textBlocks) {
                val text = part.layout.text as? Spannable ?: continue
                for (link in text.getSpans(0, text.length, URLSpan::class.java)) {
                    if (link is ReaderLink) {
                        if (link.photo != null) photos += link
                        continue
                    }
                    val start = text.getSpanStart(link)
                    val end = text.getSpanEnd(link)
                    val flags = text.getSpanFlags(link)
                    val marker = fragments?.markers?.get(link.url)
                    for (name in marker?.names.orEmpty()) {
                        text.setSpan(RichMessageLayout.AnchorSpan(name), start, end, flags)
                    }
                    val href = marker?.href ?: link.url
                    if (positionKey != null && href.isNotEmpty()) {
                        val readerLink = ReaderLink(link, href, marker)
                        text.setSpan(readerLink, start, end, flags)
                        if (readerLink.photo != null) photos += readerLink
                    }
                    text.removeSpan(link)
                }
            }
            layer.removeViews(2, layer.childCount - 2)
            for (block in layout.blocks) {
                if (!block.currVisible || block.currH <= 0) continue
                val text = SpannableStringBuilder()
                block.appendAccessibilityText(text)
                if (text.isBlank()) continue
                val node = View(context)
                node.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
                if (block.isAccessibilityElementCheckbox(0)) {
                    ViewCompat.setStateDescription(node, if (block.isAccessibilityElementChecked(0)) "已勾选" else "未勾选")
                }
                node.contentDescription = listOfNotNull(block.accessibilityListMarker, block.accessibilityLabel, text).joinToString(" ")
                if (block is RichMessageLayout.RichPreformattedBlock) {
                    ViewCompat.addAccessibilityAction(node, "复制代码") { _, _ -> copyCode(block.plain); true }
                }
                if (positionKey != null) for (link in text.getSpans(0, text.length, URLSpan::class.java)) {
                    val label = text.subSequence(text.getSpanStart(link), text.getSpanEnd(link))
                    ViewCompat.addAccessibilityAction(node, "打开链接：$label") { _, _ ->
                        if (link is ReaderLink) link.onClick(body) else openLink(link.url)
                        true
                    }
                }
                layer.addView(node, LayoutParams(-1, block.currH).apply { topMargin = block.currY.roundToInt() })
            }
        }

        private inner class Body(context: Context) : View(context), TextSelectionHelper.ArticleSelectableView {
            override fun onAttachedToWindow() { super.onAttachedToWindow(); rich?.attach(this) }
            override fun onDetachedFromWindow() {
                cancelLinkPress()
                selection.clear(true)
                rich?.detach(this)
                super.onDetachedFromWindow()
            }

            // RichMessageLayout handles haptics and suppresses the tap, but dispatches a long
            // press only to a chat cell. Follow its pressed text rather than selecting the URL.
            private var linkPress: Runnable? = null

            private fun cancelLinkPress() {
                linkPress?.let { removeCallbacks(it) }
                linkPress = null
            }

            private fun trackLink(layout: RichMessageLayout, event: MotionEvent) {
                if (!layout.isPressingLink) return
                val part = layout.textBlocks.firstOrNull { it is RichMessageLayout.Text && it.isPressingLink } ?: return
                val text = part.layout.text as? Spannable ?: return
                val line = part.layout.getLineForVertical(event.y.toInt() - part.y)
                val offset = part.layout.getOffsetForHorizontal(line, event.x - part.x)
                val link = text.getSpans(offset, offset, ReaderLink::class.java).firstOrNull() ?: return
                linkPress = Runnable {
                    if (rich === layout && layout.isPressingLink) showLinkActions(link.url) { link.onClick(this) }
                }.also { postDelayed(it, ViewConfiguration.getLongPressTimeout().toLong()) }
            }

            override fun fillTextLayoutBlocks(blocks: ArrayList<TextSelectionHelper.TextLayoutBlock>) {
                rich?.let { blocks.addAll(it.textBlocks) }
            }

            override fun onDraw(canvas: Canvas) {
                val layout = rich ?: return
                val clip = canvas.clipBounds
                layout.draw(canvas, 0, 0, null, clip.top.toFloat(), clip.bottom.toFloat())
                if (!selection.isInSelectionMode) return
                for (i in selection.startChildPosition..selection.endChildPosition) {
                    val part = layout.textBlocks.getOrNull(i) ?: continue
                    if (part.y > clip.bottom || part.y + part.layout.height < clip.top) continue
                    canvas.save()
                    canvas.translate(part.x.toFloat(), part.y.toFloat())
                    selection.draw(canvas, this, i)
                    canvas.restore()
                }
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                val layout = rich ?: return false
                if (event.actionMasked != MotionEvent.ACTION_MOVE) cancelLinkPress()
                if (beforeFind != null) {
                    selection.onTouchEvent(event)
                    return true
                }
                if (selection.isInSelectionMode) {
                    if (!handles.checkOnTap(event)) handles.onTouchEvent(event)
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    layout.onTouchEvent(cancel)
                    cancel.recycle()
                } else {
                    // reposition() replaces joinedText, but without a chat cell it only invalidates.
                    val visible = layout.joinedText
                    layout.onTouchEvent(event)
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) trackLink(layout, event)
                    if (linkPress == null) selection.onTouchEvent(event)
                    if (layout.joinedText !== visible) {
                        selection.clear(true)
                        bindBlocks(layout)
                        requestLayout()
                    }
                }
                return true
            }
        }

        fun sections(): List<Pair<Int, String>> = buildList {
            add(0 to "回到开头")
            val headings = setOf(R.string.ArticleHeading1, R.string.ArticleHeading2, R.string.ArticleHeading3,
                R.string.ArticleHeading4, R.string.ArticleHeading5, R.string.ArticleHeading6)
            val blocks = rich?.blocks.orEmpty()
            blocks.forEachIndexed { index, block ->
                if (block.currVisible && block is RichMessageLayout.RichTextBlock && block.accessibilityLabelResId in headings) {
                    add(index to block.text.layout.text.toString())
                }
            }
            if (this.size == 1) for (index in 5 until blocks.size step 5) {
                val block = blocks[index] as? RichMessageLayout.RichTextBlock ?: continue
                if (!block.currVisible) continue
                add(index to block.text.layout.text.take(32).toString())
            }
        }

        fun anchor(): Anchor {
            val y = (scroll.scrollY - margin) / scale
            val blocks = rich?.blocks.orEmpty()
            val index = blocks.indexOfLast { it.currVisible && it.currY <= y }
            if (index < 0) return Anchor(0, 0f)
            val block = blocks[index]
            return Anchor(index, (y - block.currY) / block.currH.coerceAtLeast(1))
        }

        fun offset(anchor: Anchor): Int {
            if (anchor.block == 0 && anchor.fraction == 0f) return 0
            val block = rich?.blocks?.getOrNull(anchor.block) ?: return 0
            return margin + ((block.currY + block.currH * anchor.fraction) * scale).roundToInt()
        }
    }
}
