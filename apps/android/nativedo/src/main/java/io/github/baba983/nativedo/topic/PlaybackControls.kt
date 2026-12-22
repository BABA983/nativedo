package io.github.baba983.nativedo.topic

import android.content.Context
import android.view.Gravity
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import io.github.baba983.nativedo.app.NativeDo
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.PlayPauseDrawable
import org.telegram.ui.Components.SeekBarView
import org.telegram.ui.Components.SeekBarWaveform
import org.telegram.ui.Stories.recorder.FfmpegAudioWaveformLoader

/** The signed-in client every site stream is read with: audio rows here, clips in PhotoViewer. */
internal fun siteMediaSource(context: Context) = OkHttpDataSource.Factory(NativeDo.container(context).imageOkHttpClient)
    .setDefaultRequestProperties(mapOf("Accept" to "video/*,audio/*,*/*"))

internal fun mediaPlayer(context: Context) = ExoPlayer.Builder(context)
    .setMediaSourceFactory(DefaultMediaSourceFactory(
        androidx.media3.datasource.DefaultDataSource.Factory(context, siteMediaSource(context))))
    // Keep recent samples for short backwards seeks, never a persistent copy of private media.
    .setLoadControl(DefaultLoadControl.Builder().setBackBuffer(30_000, true).build())
    .build()

/** The in-bubble audio row. */
internal class PlaybackControls(context: Context) : LinearLayout(context), Player.Listener {
    private val accent = Theme.getColor(Theme.key_chat_inAudioSeekbarFill)
    private val icon = PlayPauseDrawable(28)
    private val toggle = ImageButton(context)
    private var loader: FfmpegAudioWaveformLoader? = null
    private var wave: SeekBarWaveform? = null
    private val seek = object : SeekBarView(context) {
        override fun onDraw(canvas: android.graphics.Canvas) {
            val bars = wave ?: return super.onDraw(canvas)
            canvas.save()
            canvas.translate(dp(12f).toFloat(), 0f)
            bars.setSize((width - dp(24f)).coerceAtLeast(0), height)
            bars.setProgress(progress)
            bars.draw(canvas, this)
            canvas.restore()
        }
    }
    private val time = TextView(context)
    private val tick = Runnable { update() }
    var start: (() -> Unit)? = null
    var stop: (() -> Unit)? = null
    var loading = false
        set(value) {
            field = value
            update()
        }
    var player: Player? = null
        set(value) {
            field?.removeListener(this)
            field = value
            value?.addListener(this)
            loading = false
        }

    fun waveform(file: java.io.File) {
        if (loader != null || wave != null) return
        val samples = ShortArray(96)
        var count = 0
        loader = FfmpegAudioWaveformLoader(file.path, samples.size) { chunk, length ->
            if (loader == null || count >= samples.size) return@FfmpegAudioWaveformLoader
            val size = minOf(length, samples.size - count)
            chunk.copyInto(samples, count, 0, size)
            count += size
            val peak = samples.max().toInt()
            if (peak <= 0) return@FfmpegAudioWaveformLoader
            // SeekBarWaveform reads five bits per bar, high part first across byte boundaries.
            val bytes = ByteArray(count * 5 / 8)
            for (i in 0 until count) {
                val value = samples[i] * 31 / peak
                val index = i * 5 / 8
                val offset = i * 5 % 8
                val spill = (offset - 3).coerceAtLeast(0)
                bytes[index] = (bytes[index].toInt() or ((value shr spill) shl offset)).toByte()
                if (spill > 0) bytes[index + 1] = (value and ((1 shl spill) - 1)).toByte()
            }
            wave = SeekBarWaveform(context).apply {
                setParentView(seek)
                setDelegate { }
                setColors(Theme.multAlpha(accent, .3f), accent, accent)
                setWaveform(bytes)
            }
            seek.invalidate()
        }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        icon.setParent(toggle)
        icon.setColor(Theme.getColor(Theme.key_chat_inMediaIcon))
        toggle.setImageDrawable(icon)
        toggle.background = Theme.createCircleDrawable(dp(44f), Theme.getColor(Theme.key_chat_inLoader))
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
        time.setTextColor(Theme.getColor(Theme.key_chat_inAudioDurationText))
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
        toggle.contentDescription = if (loading) "取消播放" else if (playing) "暂停" else "播放"
        val duration = current?.duration ?: 0
        val position = (current?.currentPosition ?: 0).coerceAtMost(duration.coerceAtLeast(0))
        if (!seek.isDragging) seek.setProgress(if (duration > 0) position.toFloat() / duration else 0f)
        seek.setBufferedProgress((current?.bufferedPercentage ?: 0) / 100f)
        time.text = when {
            loading -> "加载中"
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
        loader?.destroy()
        loader = null
        removeCallbacks(tick)
        stop?.invoke()
        super.onDetachedFromWindow()
    }
}
