package io.github.baba983.nativedo.topic

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.Player
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.PlayPauseDrawable
import org.telegram.ui.Components.SeekBarView

/** Shared by the in-bubble audio row and the video surface. */
internal class PlaybackControls(context: Context, video: Boolean) : LinearLayout(context), Player.Listener {
    private val accent = if (video) Color.WHITE else Theme.getColor(Theme.key_chat_inAudioSeekbarFill)
    private val icon = PlayPauseDrawable(28)
    private val toggle = ImageButton(context)
    private val seek = SeekBarView(context)
    private val time = TextView(context)
    private val tick = Runnable { update() }
    var start: (() -> Unit)? = null
    var stop: (() -> Unit)? = null
    var player: Player? = null
        set(value) {
            field?.removeListener(this)
            field = value
            value?.addListener(this)
            update()
        }

    init {
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        if (video) setBackgroundColor(0x77000000)
        icon.setParent(toggle)
        icon.setColor(if (video) Color.WHITE else Theme.getColor(Theme.key_chat_inMediaIcon))
        toggle.setImageDrawable(icon)
        toggle.background = if (video) Theme.createSelectorDrawable(0x44ffffff) else
            Theme.createCircleDrawable(dp(44f), Theme.getColor(Theme.key_chat_inLoader))
        toggle.setOnClickListener {
            val current = player
            if (current == null) start?.invoke()
            else if (current.playbackState == Player.STATE_ENDED) {
                current.seekTo(0)
                current.play()
            } else current.playWhenReady = !current.playWhenReady
        }
        addView(toggle, LayoutParams(dp(44f), dp(44f)))
        seek.setColors(Theme.multAlpha(accent, .3f), accent)
        seek.setDelegate { _, progress ->
            player?.let { if (it.duration > 0) it.seekTo((progress * it.duration).toLong()) }
        }
        addView(seek, LayoutParams(0, dp(44f), 1f))
        time.setTextColor(if (video) Color.WHITE else Theme.getColor(Theme.key_chat_inAudioDurationText))
        time.textSize = 12f
        time.setPadding(0, 0, dp(6f), 0)
        addView(time)
        update()
    }

    fun togglePlayback() = toggle.performClick()

    private fun update() {
        removeCallbacks(tick)
        val current = player
        val playing = current != null && current.playWhenReady && current.playbackState != Player.STATE_ENDED
        icon.setPause(playing)
        toggle.contentDescription = if (playing) "暂停" else "播放"
        val duration = current?.duration ?: 0
        val position = (current?.currentPosition ?: 0).coerceAtMost(duration.coerceAtLeast(0))
        if (!seek.isDragging) seek.setProgress(if (duration > 0) position.toFloat() / duration else 0f)
        seek.setBufferedProgress((current?.bufferedPercentage ?: 0) / 100f)
        time.text = when {
            current == null -> "--:--"
            duration <= 0 -> "加载中"
            else -> "${clock(position)} / ${clock(duration)}"
        }
        if (playing && isAttachedToWindow) postDelayed(tick, 250)
    }

    private fun clock(ms: Long) = "${ms / 60000}:${(ms / 1000 % 60).toString().padStart(2, '0')}"

    override fun onEvents(player: Player, events: Player.Events) = update()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        update()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        stop?.invoke()
        super.onDetachedFromWindow()
    }
}
