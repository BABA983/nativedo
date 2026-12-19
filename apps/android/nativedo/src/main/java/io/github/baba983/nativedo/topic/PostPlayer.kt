package io.github.baba983.nativedo.topic

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import io.github.baba983.nativedo.R
import io.github.baba983.nativedo.app.NativeDo
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.tgnet.tl.TL_iv
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.messenger.R as TgR

internal fun mediaPlayer(context: Context) = ExoPlayer.Builder(context)
    .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(NativeDo.container(context).imageOkHttpClient)
        .setDefaultRequestProperties(mapOf("Accept" to "video/*,audio/*,*/*"))))
    // Keep recent samples for short backwards seeks, never a persistent copy of private media.
    .setLoadControl(DefaultLoadControl.Builder().setBackBuffer(30_000, true).build())
    .build()

/** The cell still owns measurement and the poster. Only the playing block gets a surface. */
internal class PostPlayer(
    private val owner: BaseFragment,
    private val cell: ChatMessageCell,
    private val block: TL_iv.PageBlock,
    private val stop: () -> Unit,
    private val failed: () -> Unit,
) : ViewTreeObserver.OnPreDrawListener, Player.Listener {
    private val message = cell.messageObject
    private val list = cell.parent as ViewGroup
    private val host = list.parent as ViewGroup
    private val activity = checkNotNull(owner.parentActivity)
    private val view = LayoutInflater.from(activity).inflate(R.layout.post_player, host, false) as PlayerView
    private val offset = IntArray(2)
    private val clip = Rect()
    private var fullscreen: Dialog? = null
    private val mute = ImageButton(activity)
    private val player = mediaPlayer(activity)

    fun start(url: String) {
        player.addListener(this)
        view.player = player
        view.setFullscreenButtonClickListener { expand ->
            if (expand) expand() else fullscreen?.dismiss()
        }
        mute.setColorFilter(Color.WHITE)
        mute.setBackgroundResource(android.R.drawable.list_selector_background)
        mute.setOnClickListener { setMuted(player.volume > 0f) }
        view.addView(mute, FrameLayout.LayoutParams(dp(44f), dp(44f), Gravity.TOP or Gravity.END))
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { mute.visibility = it })
        setMuted(true)
        attach()
        host.viewTreeObserver.addOnPreDrawListener(this)
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        player.play()
        view.showController()
    }

    private fun setMuted(muted: Boolean) {
        player.volume = if (muted) 0f else 1f
        player.setAudioAttributes(AudioAttributes.DEFAULT, !muted)
        mute.setImageResource(if (muted) TgR.drawable.media_unmute else TgR.drawable.media_mute)
        mute.contentDescription = if (muted) "开启声音" else "静音"
    }

    private fun attach() {
        host.addView(view, host.indexOfChild(list) + 1, ViewGroup.LayoutParams(1, 1))
        view.setFullscreenButtonState(false)
        position()
    }

    private fun expand() {
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        fullscreen = dialog
        host.removeView(view)
        view.clipBounds = null
        view.translationX = 0f
        view.translationY = 0f
        dialog.setContentView(view, ViewGroup.LayoutParams(-1, -1))
        dialog.setOnDismissListener {
            if (fullscreen !== dialog) return@setOnDismissListener
            fullscreen = null
            (view.parent as ViewGroup).removeView(view)
            attach()
        }
        dialog.show()
        setMuted(false)
    }

    override fun onPreDraw(): Boolean {
        if (fullscreen == null && !position()) stop()
        return true
    }

    private fun position(): Boolean {
        if (cell.parent !== list || cell.messageObject !== message || !cell.isShown) return false
        val receiver = message.richLayout?.findMediaImageReceiver(block, offset) ?: return false
        val x = cell.x + cell.textX + offset[0] + receiver.imageX
        val y = cell.y + cell.textY + offset[1] + receiver.imageY
        val w = receiver.imageWidth.toInt()
        val h = receiver.imageHeight.toInt()
        clip.set(list.paddingLeft, list.paddingTop, list.width - list.paddingRight, list.height - list.paddingBottom)
        clip.offset(-x.toInt(), -y.toInt())
        if (!clip.intersect(0, 0, w, h)) return false
        view.x = list.x + x
        view.y = list.y + y
        view.clipBounds = clip
        val params = view.layoutParams
        if (params.width != w || params.height != h) {
            params.width = w
            params.height = h
            view.layoutParams = params
        }
        return true
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) { view.keepScreenOn = isPlaying }

    override fun onPlayerError(error: PlaybackException) {
        stop()
        if (!owner.isFinished && !owner.isPaused && cell.messageObject === message) failed()
    }

    fun release() {
        host.viewTreeObserver.removeOnPreDrawListener(this)
        val dialog = fullscreen
        fullscreen = null
        dialog?.dismiss()
        (view.parent as? ViewGroup)?.removeView(view)
        view.player = null
        player.removeListener(this)
        player.release()
    }
}
