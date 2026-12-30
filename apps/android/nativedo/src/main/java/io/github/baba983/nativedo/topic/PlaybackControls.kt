package io.github.baba983.nativedo.topic

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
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
import org.telegram.ui.Components.MediaActionDrawable
import org.telegram.ui.Components.RadialProgress2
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
internal class PlaybackControls(
    context: Context,
    private val url: String,
    private val pending: MutableMap<String, Float>,
) : LinearLayout(context), Player.Listener {
    private val accent = Theme.getColor(Theme.key_chat_inAudioSeekbarFill)
    private val toggle = object : ImageButton(context) {
        val ring = RadialProgress2(this).apply {
            setColorKeys(Theme.key_chat_inLoader, Theme.key_chat_inLoaderSelected,
                Theme.key_chat_inMediaIcon, Theme.key_chat_inMediaIconSelected)
        }

        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            ring.setPressed(pressed, false)
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            ring.setProgressRect(0, 0, width, height)
            ring.draw(canvas)
        }
    }
    private var loader: FfmpegAudioWaveformLoader? = null
    private var wave: SeekBarWaveform? = null
    private val seek = object : SeekBarView(context) {
        override fun isDragging() = wave?.isDragging == true || super.isDragging()

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
            if (wave == null || super.isDragging()) super.onInterceptTouchEvent(ev) else false

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val bars = wave ?: return super.onTouchEvent(event)
            if (super.isDragging()) return super.onTouchEvent(event)
            if (!isEnabled || width <= dp(24f)) return false
            val action = event.actionMasked
            val x = (event.x - dp(12f)).coerceIn(0f, (width - dp(24f)).toFloat())
            bars.setSize(width - dp(24f), height)
            if (action == MotionEvent.ACTION_DOWN) bars.setProgress(progress)
            if (!bars.onTouch(action, x, event.y)) return bars.isDragging
            if (bars.isDragging && bars.isStartDraging) setProgress(bars.progress)
            if (action == MotionEvent.ACTION_UP && !bars.isStartDraging) togglePlayback()
            update()
            return true
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val bars = wave ?: return super.onDraw(canvas)
            canvas.save()
            canvas.translate(dp(12f).toFloat(), 0f)
            bars.setSize((width - dp(24f)).coerceAtLeast(0), height)
            if (!bars.isDragging) bars.setProgress(progress)
            bars.draw(canvas, this)
            canvas.restore()
        }
    }
    private val time = TextView(context)
    private val tick = Runnable { update() }
    var start: (() -> Unit)? = null
    /** Told when the row comes on screen and leaves it; the player outlives the row. */
    var shown: ((Boolean) -> Unit)? = null
    var loading = false
        set(value) {
            field = value
            update()
        }
    var player: Player? = null
        set(value) {
            if (field !== value) wave?.onTouch(MotionEvent.ACTION_CANCEL, 0f, 0f)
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
            val bytes = ByteArray((count * 5 + 7) / 8)
            for (i in 0 until count) {
                val value = samples[i] * 31 / peak
                val index = i * 5 / 8
                val offset = i * 5 % 8
                val spill = (offset - 3).coerceAtLeast(0)
                bytes[index] = (bytes[index].toInt() or ((value shr spill) shl offset)).toByte()
                if (spill > 0) bytes[index + 1] = (value and ((1 shl spill) - 1)).toByte()
            }
            val bars = wave ?: SeekBarWaveform(context).apply {
                setParentView(seek)
                setDelegate { fraction ->
                    if (isStartDraging) seekTo(fraction)
                }
                setColors(Theme.multAlpha(accent, .3f), accent, accent)
            }
            bars.setWaveform(bytes)
            wave = bars
            seek.invalidate()
        }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        toggle.background = null
        toggle.setOnClickListener {
            val current = player
            if (current == null) start?.invoke() else current.playWhenReady = !current.playWhenReady
        }
        addView(toggle, LayoutParams(dp(44f), dp(44f)))
        seek.setColors(Theme.multAlpha(accent, .3f), accent)
        seek.setReportChanges(true)
        seek.setDelegate(object : SeekBarView.SeekBarViewDelegate {
            override fun onSeekBarDrag(stop: Boolean, progress: Float) {
                if (stop) seekTo(progress)
                update()
            }

            override fun onSeekBarPressed(pressed: Boolean) {
                // On cancellation Telegram resets its dragging flag after this callback.
                if (!pressed && isAttachedToWindow) post(tick)
            }

            override fun getContentDescription(): String {
                val current = player ?: return pendingLabel() ?: "未播放"
                val total = current.duration
                if (total <= 0) return pendingLabel() ?: "加载中"
                val position = if (seek.isDragging) (seek.progress * total).toLong() else current.currentPosition
                fun spoken(ms: Long) = "${ms / 60000} 分 ${ms / 1000 % 60} 秒"
                return "已播放 ${spoken(position)}，共 ${spoken(total)}"
            }
        })
        addView(seek, LayoutParams(0, dp(44f), 1f))
        time.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        time.setTextColor(Theme.getColor(Theme.key_chat_inAudioDurationText))
        time.textSize = 12f
        time.setPadding(0, 0, dp(6f), 0)
        addView(time)
        update()
    }

    fun togglePlayback() = toggle.performClick()

    private fun seekTo(progress: Float) {
        if (!progress.isFinite()) return
        val fraction = progress.coerceIn(0f, 1f)
        val current = player
        if (current == null) pending[url] = fraction else SiteAudio.get().seek(current, fraction)
    }

    private val pendingProgress get() = if (player == null) pending[url] else SiteAudio.get().pendingSeek

    private fun pendingLabel(): String? {
        val fraction = if (seek.isDragging) seek.progress else pendingProgress
        return if (fraction != null) "${(fraction * 100).toInt()}%" else if (loading) "加载中" else null
    }

    private fun update() {
        removeCallbacks(tick)
        val current = player
        val playing = current != null && current.playWhenReady
        // Resolution has no byte count. ChatMessageCell's cancel arc needs no percentage.
        val icon = when {
            loading -> MediaActionDrawable.ICON_CANCEL
            playing -> MediaActionDrawable.ICON_PAUSE
            else -> MediaActionDrawable.ICON_PLAY
        }
        toggle.ring.setIcon(icon, true, isAttachedToWindow && !loading && toggle.ring.icon != MediaActionDrawable.ICON_CANCEL)
        toggle.contentDescription = if (loading) "取消播放" else if (playing) "暂停" else "播放"
        val duration = (current?.duration ?: 0).coerceAtLeast(0)
        val position = if (seek.isDragging) (seek.progress * duration).toLong()
            else (current?.currentPosition ?: 0).coerceIn(0, duration)
        if (!seek.isDragging) seek.setProgress(if (duration > 0) position.toFloat() / duration else pendingProgress ?: 0f)
        seek.setBufferedProgress((current?.bufferedPercentage ?: 0) / 100f)
        time.text = when {
            duration <= 0 -> pendingLabel() ?: if (current == null) "--:--" else "加载中"
            else -> "${clock(position)} / ${clock(duration)}"
        }
        if (playing && isAttachedToWindow) postDelayed(tick, 250)
    }

    private fun clock(ms: Long) = "${ms / 60000}:${(ms / 1000 % 60).toString().padStart(2, '0')}"

    override fun onEvents(player: Player, events: Player.Events) = update()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        toggle.ring.onAttachedToWindow()
        shown?.invoke(true)
        update()
    }

    override fun onDetachedFromWindow() {
        toggle.ring.onDetachedFromWindow()
        loader?.destroy()
        loader = null
        removeCallbacks(tick)
        shown?.invoke(false)
        super.onDetachedFromWindow()
    }
}
