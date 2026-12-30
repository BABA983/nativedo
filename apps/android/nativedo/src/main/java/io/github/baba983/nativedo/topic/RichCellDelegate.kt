package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.model.PostBoost
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.RectF
import android.text.SpannableString
import android.text.Spanned
import android.text.style.CharacterStyle
import android.text.style.URLSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerControlView
import androidx.media3.ui.R as MediaR
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.R as AppR
import java.io.File
import java.io.IOException
import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessageObject
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.messenger.browser.Browser
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_iv
import org.telegram.ui.ActionBar.ActionBarMenuItem
import org.telegram.ui.ActionBar.ActionBarMenuSlider
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.ItemOptions
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.SpeedIconDrawable
import org.telegram.ui.Components.URLSpanMono
import org.telegram.utils.code.highlight.CodeHighlighting

/** One delegate per screen: the document picker can outlive the row that opened it. */
abstract class RichCellDelegate(private val owner: BaseFragment) : ChatMessageCell.ChatMessageCellDelegate {
    class CachedAudio(val file: File, private val size: Long, val mime: String?, val authorized: () -> Boolean) {
        fun available() = authorized() && file.isFile && file.length() == size
    }

    private class PendingSave(val file: File, val audio: CachedAudio?, val authorized: () -> Boolean)
    private var pendingSave: PendingSave? = null
    private val cachedAudio = mutableMapOf<String, CachedAudio>()
    private val pendingSeeks = mutableMapOf<String, Float>()
    private var audioDialog: AlertDialog? = null
    private var loadingRow: PlaybackControls? = null
    private var request = 0L

    protected open fun beforePlayback() {}
    protected open fun resolveAudio(url: String, ready: (CachedAudio?) -> Unit, failed: (Throwable) -> Unit) = ready(null)
    protected open fun audioUploadName(message: MessageObject, url: String): String? = null

    /** Names [message]'s audio in the player strip and says where a tap on the strip goes. */
    protected abstract fun audioSource(message: MessageObject): AudioSource

    /** Drops audio that has not started and the audio dialog; what already plays keeps playing. */
    fun cancelLoading() {
        request++
        loadingRow?.loading = false
        loadingRow = null
        audioDialog?.dismiss()
        audioDialog = null
    }

    /** Silences the site's audio for something else that is about to make or record sound. */
    fun pausePlayback() {
        cancelLoading()
        SiteAudio.get().pause()
    }

    abstract fun openFile(cell: ChatMessageCell, block: TL_iv.PageBlock): Boolean

    /** ChatActivity opens the message menu here; TalkBack's "message options" action arrives this way. */
    override fun didPressOther(cell: ChatMessageCell, otherX: Float, otherY: Float) =
        didLongPress(cell, otherX, otherY)

    /** ChatActivity's avatar long press, without Telegram's account-backed previewer. */
    override fun didLongPressUserAvatar(cell: ChatMessageCell, user: TLRPC.User?, touchX: Float, touchY: Float): Boolean {
        val username = user?.username?.takeIf { it.isNotBlank() } ?: return false
        if (owner.isFinished) return false
        val menu = ItemOptions.makeOptions(owner, cell)
        menu.add(R.drawable.msg_openprofile, "查看主页") { didPressUserAvatar(cell, user, touchX, touchY, false) }
        if (canMention()) menu.add(R.drawable.msg_mention, "提及") { mention(username) }
        menu.show()
        return true
    }

    protected open fun canMention() = false
    protected open fun mention(username: String) {}

    override fun openArticlePhoto(cell: ChatMessageCell, block: TL_iv.PageBlock): Boolean {
        val activity = owner.parentActivity ?: return false
        if (ArticlePhotoViewer.videoOf(block) == null) return openFile(cell, block)
        pausePlayback()
        beforePlayback()
        val message = cell.messageObject
        // As a tap on a chat's video does: upstream's own viewer, streaming the site's address.
        return ArticlePhotoViewer.open(owner, message, block, cell.parent as? RecyclerListView) {
            if (owner.isFinished || owner.isPaused) return@open
            owner.showDialog(AlertDialog.Builder(activity)
                .setTitle("无法在线播放")
                .setMessage("可以尝试下载后播放。文件超过 25 MiB 或下载失败时，将交给系统播放器打开。")
                .setPositiveButton("下载播放") { _, _ ->
                    if (cell.messageObject === message) openFile(cell, block)
                }.setNegativeButton("取消", null).create())
        }
    }

    open fun didPressAddBoost(cell: ChatMessageCell) {}
    open fun didPressMoreBoosts(cell: ChatMessageCell) {}

    /** What takes [boost] back when it is the reader's own; null for anyone else's. */
    protected open fun takeBackBoost(cell: ChatMessageCell, boost: PostBoost): Runnable? = null

    fun didPressBoostAuthor(cell: ChatMessageCell, boost: PostBoost) {
        if (boost.username.isBlank()) return
        val container = io.github.baba983.nativedo.app.NativeDo.container(cell.context)
        didPressUserAvatar(cell, DiscourseAvatars.user(boost.username, boost.name, boost.avatarTemplate,
            container.baseUrl), 0f, 0f, false)
    }

    /** A pill names no one, as on the site; its menu does, lit over the pill alone. */
    fun didPressBoost(cell: ChatMessageCell, boost: PostBoost, bounds: RectF) {
        if (owner.isFinished || owner.parentActivity == null) return
        cell.setScrimBlockBounds(bounds)
        val menu = ItemOptions.makeOptions(owner, cell)
        menu.add(R.drawable.msg_openprofile, "@${boost.username}") { didPressBoostAuthor(cell, boost) }
        takeBackBoost(cell, boost)?.let { menu.add(R.drawable.msg_delete, "撤回 Boost", true, it) }
        menu.setOnDismiss { if (cell.scrimBlockBounds === bounds) cell.setScrimBlockBounds(null) }.show()
    }

    override fun didPressCodeCopy(cell: ChatMessageCell, block: MessageObject.TextLayoutBlock) {
        didPressRichCodeCopy(cell, block.textLayout?.text?.toString() ?: return, block.language)
    }

    override fun didPressRichCodeCopy(cell: ChatMessageCell, code: String, language: String?) {
        if (code.isEmpty()) return
        val text = SpannableString(code)
        text.setSpan(CodeHighlighting.Span(false, 0, null, language, code), 0, code.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (AndroidUtilities.addToClipboard(text)) BulletinFactory.of(owner).createCopyBulletin("代码已复制").show()
    }

    protected abstract fun openLink(target: String)

    protected abstract fun bodyFor(message: MessageObject): PreparedPostBody?

    @JvmName("audioControls")
    internal fun audioControlsFor(cell: ChatMessageCell, url: String) = PlaybackControls(cell.context, url, pendingSeeks).apply row@{
        val message = cell.messageObject
        val name = audioUploadName(message, url)
        // StreamAudio deliberately has no Telegram document. Use the rich document menu on
        // the site's playback row, never RichAudioBlock's account-backed download path.
        val options = if (name == null) null else ImageButton(context).also { button ->
            button.setImageResource(R.drawable.msg_actions)
            button.setColorFilter(Theme.getColor(Theme.key_chat_inAudioDurationText))
            button.background = Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector))
            button.contentDescription = "音频选项"
            button.visibility = android.view.View.GONE
            button.setOnClickListener {
                val clip = cachedAudio[url] ?: return@setOnClickListener
                val mime = clip.mime ?: return@setOnClickListener
                if (!clip.available() || owner.isFinished || cell.messageObject !== message) return@setOnClickListener
                val bounds = RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
                saveOptions(cell, bounds) {
                    if (audioUploadName(message, url) == name) beginSave(clip.file, mime, name, clip)
                }
            }
            addView(button, AndroidUtilities.dp(40f), AndroidUtilities.dp(44f))
        }
        fun showOptions(clip: CachedAudio?) {
            options?.visibility = if (clip?.mime != null && clip.available()) android.view.View.VISIBLE else android.view.View.GONE
        }
        shown = { visible ->
            if (visible) {
                showOptions(cachedAudio[url])
                SiteAudio.get().show(this, url)
            } else {
                SiteAudio.get().hide(this)
                if (loadingRow === this) cancelLoading()
            }
        }
        start = start@{
            val cancel = loadingRow === this
            cancelLoading()
            if (cancel) return@start
            beforePlayback()
            loadingRow = this
            val token = request
            loading = true
            fun ready(clip: CachedAudio?) {
                if (token == request && cell.messageObject === message && !owner.isPaused && !owner.isFinished) {
                    cancelLoading()
                    if (clip != null) {
                        if (!clip.available()) return
                        cachedAudio[url] = clip
                        showOptions(clip)
                    }
                    SiteAudio.get().play(url, clip?.file, audioSource(message), pendingSeeks.remove(url))
                }
            }
            val cached = cachedAudio[url]
            if (cached != null && cached.available()) ready(cached) else resolveAudio(url, ::ready) {
                if (token == request) {
                    cancelLoading()
                    notice("音频下载失败，请重试")
                }
            }
        }
    }

    // Neither a table link nor a reader link has a RichAudioBlock. The visible fragment
    // owns the dialog so its normal pause/dismiss path releases the player.
    internal fun playAudio(screen: BaseFragment, target: String, failed: () -> Unit) {
        val activity = screen.parentActivity ?: return
        pausePlayback()
        if (screen === owner) beforePlayback()
        val controls = LayoutInflater.from(activity).inflate(AppR.layout.post_audio, null) as PlayerControlView
        val accent = Theme.getColor(Theme.key_dialogButton)
        val gray = Theme.getColor(Theme.key_dialogTextGray)
        controls.findViewById<ImageButton>(MediaR.id.exo_play_pause).setColorFilter(accent)
        controls.findViewById<TextView>(MediaR.id.exo_position).setTextColor(gray)
        controls.findViewById<TextView>(MediaR.id.exo_duration).setTextColor(gray)
        controls.findViewById<DefaultTimeBar>(MediaR.id.exo_progress).apply {
            setPlayedColor(accent)
            setScrubberColor(accent)
            setBufferedColor(Theme.multAlpha(accent, 0.35f))
            setUnplayedColor(Theme.multAlpha(gray, 0.25f))
        }
        val speed = ActionBarMenuItem(activity, null, 0, accent)
        val size = AndroidUtilities.dp(44f)
        controls.addView(speed, FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL))
        val dialog = AlertDialog.Builder(activity).setTitle("播放音频")
            .setView(controls, 56).setNegativeButton("关闭", null).create()
        if (screen.showDialog(dialog) {
            speed.closeSubMenu()
            val player = controls.player
            controls.player = null
            player?.release()
            if (audioDialog === dialog) audioDialog = null
        } == null) return
        audioDialog = dialog
        val audio = SiteAudio.get().playerForTest?.invoke() ?: mediaPlayer(activity)
        controls.player = audio
        bindSpeed(speed, controls, accent)
        audio.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                dialog.dismiss()
                failed()
            }
        })
        audio.setAudioAttributes(AudioAttributes.DEFAULT, true)
        audio.setMediaItem(MediaItem.fromUri(target))
        audio.prepare()
        audio.play()
    }

    private fun bindSpeed(button: ActionBarMenuItem, controls: PlayerControlView, accent: Int) {
        val icon = SpeedIconDrawable(true).apply { setColor(accent) }
        button.setIcon(icon)
        button.setLongClickEnabled(false)
        button.setShowSubmenuByMove(false)
        fun showSpeed(speed: Float, animated: Boolean) {
            icon.setValue(speed, animated)
            button.contentDescription = "播放速度 ${SpeedIconDrawable.formatNumber(speed)} 倍，长按调整"
        }
        fun changeSpeed(speed: Float) {
            val player = controls.player ?: return
            player.setPlaybackSpeed(speed)
            showSpeed(player.playbackParameters.speed, true)
        }
        showSpeed(controls.player!!.playbackParameters.speed, false)
        button.setOnClickListener {
            val speed = controls.player?.playbackParameters?.speed ?: return@setOnClickListener
            changeSpeed(when {
                speed <= 1.1f -> 1.5f
                speed <= 1.6f -> 2f
                else -> 1f
            })
        }
        val slider = ActionBarMenuSlider.SpeedSlider(button.context, null)
        slider.setRoundRadiusDp(6f)
        slider.setDrawShadow(true)
        slider.setOnValueChange { value, _ -> changeSpeed(slider.getSpeed(value)) }
        val speeds = floatArrayOf(.5f, 1f, 1.2f, 1.5f, 1.7f, 2f)
        val icons = intArrayOf(R.drawable.msg_speed_slow, R.drawable.msg_speed_normal, R.drawable.msg_speed_medium,
            R.drawable.msg_speed_fast, R.drawable.msg_speed_veryfast, R.drawable.msg_speed_superfast)
        speeds.forEachIndexed { index, speed ->
            button.addSubItem(index, icons[index], "${SpeedIconDrawable.formatNumber(speed)} 倍")
        }
        button.setDelegate { changeSpeed(speeds[it]) }
        button.setOnLongClickListener {
            val player = controls.player ?: return@setOnLongClickListener false
            slider.setSpeed(player.playbackParameters.speed, false)
            slider.setBackgroundColor(Theme.getColor(Theme.key_actionBarDefaultSubmenuBackground))
            button.setDimMenu(.15f)
            button.toggleSubMenu(slider, null)
            true
        }
    }

    override fun didPressUrl(cell: ChatMessageCell, url: CharacterStyle, longPress: Boolean) {
        if (owner.isFinished || owner.parentActivity == null) return
        if (url is URLSpanMono) {
            val text = cell.messageObject?.messageText as? Spanned
            val start = text?.getSpanStart(url) ?: -1
            val end = text?.getSpanEnd(url) ?: -1
            if (text == null || start < 0 || end <= start) {
                // A span from a separate layout owns its range and reports no copy result.
                url.copyToClipboard()
            } else if (AndroidUtilities.addToClipboard(text.subSequence(start, end).toString())) {
                BulletinFactory.of(owner).createCopyBulletin("代码已复制").show()
            }
            return
        }
        val target = (url as? URLSpan)?.url?.takeIf { it.isNotBlank() } ?: return
        if (!longPress) {
            val message = cell.messageObject
            val body = bodyFor(message)
            if (body != null) {
                if (target in body.audioUrls) {
                    if (cell is PostMediaCell && cell.toggleAudio(target)) return
                    return playAudio(owner, target) { notice("音频播放失败，可长按链接打开原地址") }
                }
                if (target in body.tableVideos) {
                    pausePlayback()
                    beforePlayback()
                    ArticlePhotoViewer.openTableVideo(owner, message, DiscourseImageBridge.linkedVideo(target)) {
                        notice("视频播放失败")
                    }
                    return
                }
                body.tablePhotos[target]?.let { image ->
                    val container = io.github.baba983.nativedo.app.NativeDo.container(cell.context)
                    DiscourseLoader.fetchPostPhoto(container, image, {
                        if (!owner.isFinished && !owner.isPaused && cell.messageObject === message && cell.isShown) {
                            if (DiscourseImageBridge.localFiles(image).any { it.length() > 0 }) {
                                ArticlePhotoViewer.openTablePhoto(owner, message, DiscourseImageBridge.photoOf(image))
                            } else notice("图片加载失败，请重试")
                        }
                    })
                    return
                }
            }
            // Match the actual attribution span, not another link to the same floor in this post.
            if (owner is TopicFragment) {
                for (block in message.richLayout?.blocks.orEmpty()) {
                    if (block !is org.telegram.messenger.RichMessageLayout.RichQuoteBlock) continue
                    val author = block.author?.layout?.text as? Spanned ?: continue
                    if (author.getSpanStart(url) >= 0) {
                        val source = io.github.baba983.nativedo.app.SiteLinks.screenFor(target,
                            io.github.baba983.nativedo.app.NativeDo.container(owner.parentActivity).baseUrl)
                        if (source is TopicFragment) {
                            source.highlightQuoteOnOpen(block.text.layout.text.toString())
                            owner.presentFragment(source)
                            return
                        }
                    }
                }
            }
            return openLink(target)
        }
        cell.resetPressedLink(-1)
        val site = NativeDo.container(cell.context).baseUrl.toHttpUrlOrNull()
        val link = target.toHttpUrlOrNull()
        // Require a literal web authority too: HttpUrl alone repairs missing slashes and backslashes.
        val external = site != null && link != null && site.host.trimEnd('.') != link.host.trimEnd('.') &&
            runCatching { URI(target).let { it.host != null && it.rawUserInfo == null } }.getOrDefault(false)
        ItemOptions.makeOptions(owner, cell)
            .add(R.drawable.msg_openin, "打开链接") { openLink(target) }
            .addIf(external, R.drawable.msg_openin, "在外部浏览器打开一次") {
                val activity = owner.parentActivity ?: return@addIf
                if (!owner.isFinished && !Browser.openInExternalBrowser(activity, target, false)) {
                    notice("无法打开外部浏览器")
                }
            }
            .add(R.drawable.msg_share, "分享链接") {
                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, target)
                owner.parentActivity?.startActivity(Intent.createChooser(share, "分享链接"))
            }
            .add(R.drawable.msg_link, "复制链接") {
                if (AndroidUtilities.addToClipboard(target)) BulletinFactory.of(owner).createCopyLinkBulletin().show()
            }.show()
    }

    override fun canSaveRichDocument(cell: ChatMessageCell) = !owner.isFinished

    override fun didPressRichDocumentOptions(cell: ChatMessageCell, document: TLRPC.Document, blockBounds: RectF) {
        saveOptions(cell, blockBounds) { saveDocument(document) }
    }

    private fun saveOptions(cell: ChatMessageCell, blockBounds: RectF, save: Runnable) {
        cell.setScrimBlockBounds(blockBounds)
        ItemOptions.makeOptions(owner, cell)
            .add(R.drawable.msg_download, "另存为…", save).setOnDismiss {
                if (cell.scrimBlockBounds === blockBounds) cell.setScrimBlockBounds(null)
            }.show()
    }

    fun saveDocument(document: TLRPC.Document) {
        val source = document.localPath?.let(::File) ?: return
        beginSave(source, document.mime_type ?: "application/octet-stream", source.name.substringAfter('_'), null)
    }

    internal fun beginSave(source: File, mime: String, name: String, audio: CachedAudio?,
                          authorized: () -> Boolean = { audio?.authorized?.invoke() != false }) {
        if (owner.isFinished || pendingSave != null) return
        if (!source.isFile || source.length() == 0L || audio?.available() == false) {
            notice("附件尚未下载完成")
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime).putExtra(Intent.EXTRA_TITLE, name)
        pendingSave = PendingSave(source, audio, authorized)
        try {
            owner.startActivityForResult(intent, SAVE_ATTACHMENT)
        } catch (_: ActivityNotFoundException) {
            pendingSave = null
            notice("无法打开系统文件选择器")
        }
    }

    fun handleSaveResult(request: Int, result: Int, data: Intent?): Boolean {
        if (request != SAVE_ATTACHMENT) return false
        val save = pendingSave ?: return true
        pendingSave = null
        val uri = data?.data ?: return true
        if (result != Activity.RESULT_OK || uri.scheme != "content" || owner.isFinished || !save.authorized() || save.audio?.available() == false) return true
        val resolver = owner.parentActivity?.contentResolver ?: return true
        Utilities.globalQueue.postRunnable {
            val message = try {
                save.file.inputStream().use { input ->
                    if (save.audio?.available() == false) return@postRunnable
                    val output = resolver.openOutputStream(uri) ?: throw IOException()
                    output.use {
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (!save.authorized()) return@postRunnable
                            it.write(buffer, 0, count)
                        }
                    }
                }
                "附件已保存"
            } catch (_: IOException) {
                "保存失败，请重试"
            } catch (_: SecurityException) {
                "没有权限写入所选位置"
            }
            AndroidUtilities.runOnUIThread { notice(message) }
        }
        return true
    }

    private fun notice(message: String) {
        if (!owner.isFinished && owner.parentActivity != null) {
            BulletinFactory.of(owner).createSimpleBulletin(R.raw.info, message).show()
        }
    }

    private companion object { const val SAVE_ATTACHMENT = 0x4e53 }
}
