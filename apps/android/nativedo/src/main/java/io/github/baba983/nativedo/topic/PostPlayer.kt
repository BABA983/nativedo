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
    .setMediaSourceFactory(DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(context,
        OkHttpDataSource.Factory(NativeDo.container(context).imageOkHttpClient)
            .setDefaultRequestProperties(mapOf("Accept" to "video/*,audio/*,*/*")))))
    // Keep recent samples for short backwards seeks, never a persistent copy of private media.
    .setLoadControl(DefaultLoadControl.Builder().setBackBuffer(30_000, true).build())
    .build()

/** The cell still owns measurement and the poster. Only the playing block gets a surface. */
internal class PostPlayer(
    private val owner: BaseFragment,
    private val cell: ChatMessageCell,
    private val block: TL_iv.PageBlock?,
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
    private val controls = PlaybackControls(activity, true)
    private val expandButton = ImageButton(activity)
    private val player = mediaPlayer(activity)
    private val speed = android.widget.TextView(activity)
    private val hide = Runnable { if (player.isPlaying && !controls.isPressed) showControls(false) }

    private fun showControls(show: Boolean) {
        view.removeCallbacks(hide)
        controls.visibility = if (show) View.VISIBLE else View.GONE
        mute.visibility = controls.visibility
        speed.visibility = controls.visibility
        val accessibility = activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        if (show && player.isPlaying && accessibility?.isTouchExplorationEnabled != true) view.postDelayed(hide, 3000)
    }

    fun start(url: String) {
        player.addListener(this)
        view.player = player
        view.useController = false
        controls.player = player
        expandButton.setImageResource(TgR.drawable.iv_fullscreen)
        expandButton.setColorFilter(Color.WHITE)
        expandButton.setBackgroundColor(Color.TRANSPARENT)
        expandButton.setOnClickListener { fullscreen?.dismiss() ?: expand() }
        controls.addView(expandButton, dp(44f), dp(44f))
        view.addView(controls, FrameLayout.LayoutParams(-1, dp(48f), Gravity.BOTTOM))
        view.setOnClickListener { showControls(controls.visibility != View.VISIBLE) }
        speed.gravity = Gravity.CENTER
        speed.setTextColor(Color.WHITE)
        speed.setBackgroundColor(0x66000000)
        speed.text = "1×"
        speed.setOnClickListener {
            val next = when (player.playbackParameters.speed) {
                1f -> 1.25f
                1.25f -> 1.5f
                1.5f -> 2f
                2f -> .75f
                else -> 1f
            }
            player.setPlaybackSpeed(next)
            speed.text = next.toString().removeSuffix(".0") + "×"
            showControls(true)
        }
        view.addView(speed, FrameLayout.LayoutParams(dp(52f), dp(40f), Gravity.TOP or Gravity.START))
        mute.setColorFilter(Color.WHITE)
        mute.setBackgroundResource(android.R.drawable.list_selector_background)
        mute.setOnClickListener { setMuted(player.volume > 0f) }
        view.addView(mute, FrameLayout.LayoutParams(dp(44f), dp(44f), Gravity.TOP or Gravity.END))
        setMuted(true)
        if (block == null) expand() else attach()
        host.viewTreeObserver.addOnPreDrawListener(this)
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        player.play()
    }

    private fun setMuted(muted: Boolean) {
        player.volume = if (muted) 0f else 1f
        player.setAudioAttributes(AudioAttributes.DEFAULT, !muted)
        mute.setImageResource(if (muted) TgR.drawable.media_unmute else TgR.drawable.media_mute)
        mute.contentDescription = if (muted) "开启声音" else "静音"
    }

    private fun attach() {
        view.setPadding(0, 0, 0, 0)
        host.addView(view, host.indexOfChild(list) + 1, ViewGroup.LayoutParams(1, 1))
        expandButton.contentDescription = "全屏"
        position()
    }

    private fun expand() {
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        fullscreen = dialog
        expandButton.contentDescription = "退出全屏"
        host.removeView(view)
        view.clipBounds = null
        view.translationX = 0f
        view.translationY = 0f
        dialog.setContentView(view, ViewGroup.LayoutParams(-1, -1))
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(view) { surface, insets ->
            val safe = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            surface.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        dialog.setOnDismissListener {
            if (fullscreen !== dialog) return@setOnDismissListener
            fullscreen = null
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(view, null)
            (view.parent as ViewGroup).removeView(view)
            if (block == null) stop() else attach()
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
        val receiver = message.richLayout?.findMediaImageReceiver(block ?: return false, offset) ?: return false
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

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        view.keepScreenOn = isPlaying
        showControls(true)
    }

    override fun onPlayerError(error: PlaybackException) {
        stop()
        if (!owner.isFinished && !owner.isPaused && cell.messageObject === message) failed()
    }

    fun release() {
        view.removeCallbacks(hide)
        host.viewTreeObserver.removeOnPreDrawListener(this)
        val dialog = fullscreen
        fullscreen = null
        dialog?.dismiss()
        (view.parent as? ViewGroup)?.removeView(view)
        view.player = null
        controls.player = null
        player.removeListener(this)
        player.release()
    }
}
