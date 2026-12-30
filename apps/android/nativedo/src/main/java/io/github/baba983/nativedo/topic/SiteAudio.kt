package io.github.baba983.nativedo.topic

import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.hooks.NativeDoHooks
import io.github.baba983.nativedo.sessionui.SessionUi
import java.io.File
import kotlinx.coroutines.Job
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.MediaController
import org.telegram.messenger.MessageObject
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.BulletinFactory

/**
 * Where a track came from: its name in the player strip, and what a tap on the strip opens. [open]
 * outlives the screen that made it, so it must capture values and never that screen.
 */
class AudioSource(val author: String, val title: String, val open: (BaseFragment) -> Unit)

/**
 * The app's one audio player. Rows and strips come and go with their screens; the track belongs to
 * the app until it ends, the reader closes it or the account changes.
 *
 * <p>It stands where upstream's own controller does (NativeDoHooks.mediaController), presenting the
 * track as a voice message, so Telegram's strip shows and drives it unchanged and Telegram's viewer
 * silences it. Everything about upstream's own messages still goes to upstream.</p>
 */
class SiteAudio private constructor() : MediaController() {

    private class Track(val url: String, val file: File?, val source: AudioSource, message: TLRPC.Message) :
        MessageObject(UserConfig.selectedAccount, message, false, false) {
        override fun isVoice() = true
        override fun getMusicAuthor(unknown: Boolean) = source.author
        override fun getMusicTitle(unknown: Boolean) = source.title
    }

    internal var playerForTest: (() -> Player)? = null
    private var track: Track? = null
    private var player: Player? = null
    internal var pendingSeek: Float? = null
        private set
    private var session: Job? = null
    /** The rows on screen and the address each one plays. */
    private val rows = LinkedHashMap<PlaybackControls, String>()
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val current = track ?: return
            val active = player ?: return
            if (active.duration > 0) {
                current.audioProgress = (active.currentPosition.toFloat() / active.duration).coerceIn(0f, 1f)
                post(NotificationCenter.messagePlayingProgressDidChanged, current.id, current.audioProgress)
            }
            if (active.playWhenReady) handler.postDelayed(this, 250)
        }
    }

    internal fun seek(audio: Player, fraction: Float) {
        if (audio !== player) return
        pendingSeek = fraction
        applySeek(audio)
    }

    private fun applySeek(audio: Player) {
        val fraction = pendingSeek ?: return
        if (audio.duration <= 0) return
        pendingSeek = null
        audio.seekTo((fraction * audio.duration).toLong())
    }

    fun play(url: String, file: File?, source: AudioSource, startAt: Float? = null) {
        stop()
        val context = ApplicationLoader.applicationContext
        val message = TLRPC.TL_message().apply {
            id = TRACK_ID
            this.message = ""
            peer_id = TLRPC.TL_peerUser()
            from_id = TLRPC.TL_peerUser()
        }
        val started = Track(url, file, source, message)
        val audio = playerForTest?.invoke() ?: mediaPlayer(context)
        track = started
        player = audio
        pendingSeek = startAt
        audio.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (track === started) applySeek(audio)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (track !== started) return
                handler.removeCallbacks(tick)
                tick.run()
                post(NotificationCenter.messagePlayingPlayStateChanged, started.id)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (track !== started) return
                if (state == Player.STATE_READY) {
                    applySeek(audio)
                    rows.keys.forEach(::sync)
                }
                if (state == Player.STATE_ENDED) stop()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (track !== started) return
                stop()
                val screen = NativeDoHooks.getSafeLastFragment() ?: return
                BulletinFactory.of(screen)
                    .createSimpleBulletin(R.raw.info, "音频播放失败，可长按链接打开原地址").show()
            }
        })
        val container = NativeDo.container(context)
        val owner = SessionUi.identity(container.sessionCoordinator.sessionState.value)
        session = SessionUi.observe(container) { if (SessionUi.identity(it) != owner) stop() }
        audio.setAudioAttributes(AudioAttributes.DEFAULT, true)
        audio.setPlaybackSpeed(getPlaybackSpeed(false))
        audio.setMediaItem(if (file == null) MediaItem.fromUri(url) else MediaItem.fromUri(android.net.Uri.fromFile(file)))
        audio.prepare()
        applySeek(audio)
        audio.play()
        rows.keys.forEach(::sync)
        post(NotificationCenter.messagePlayingDidStart, started, null)
    }

    fun pause() {
        player?.pause()
    }

    fun stop() {
        val ended = track ?: return
        val released = player
        track = null
        player = null
        pendingSeek = null
        session?.cancel()
        session = null
        handler.removeCallbacks(tick)
        rows.keys.forEach(::sync)
        released?.release()
        post(NotificationCenter.messagePlayingDidReset, ended.id, false)
    }

    /** A row for [url] came on screen: it shows the track when that is what plays. */
    internal fun show(row: PlaybackControls, url: String) {
        rows[row] = url
        sync(row)
    }

    internal fun hide(row: PlaybackControls) {
        rows.remove(row)
        row.player = null
    }

    /** Opens the post or message the track came from. */
    fun openSource(host: BaseFragment) {
        track?.source?.open?.invoke(host)
    }

    private fun sync(row: PlaybackControls) {
        val current = track?.takeIf { it.url == rows[row] }
        val wanted = if (current == null) null else player
        if (row.player !== wanted) row.player = wanted
        if (current?.file != null && wanted?.playbackState == Player.STATE_READY) row.waveform(current.file)
    }

    private fun post(id: Int, vararg args: Any?) =
        NotificationCenter.getInstance(UserConfig.selectedAccount).postNotificationName(id, *args)

    override fun getPlayingMessageObject(): MessageObject? = track ?: super.getPlayingMessageObject()

    override fun isMessagePaused() = if (track != null) player?.playWhenReady != true else super.isMessagePaused()

    override fun playMessage(message: MessageObject?, silent: Boolean): Boolean {
        if (message != null && message === track) {
            player?.play()
            return true
        }
        stop()
        return super.playMessage(message, silent)
    }

    override fun pauseMessage(message: MessageObject?, smoothFade: Boolean): Boolean {
        if (message == null || message !== track) return super.pauseMessage(message, smoothFade)
        pause()
        return true
    }

    override fun cleanupPlayer(notify: Boolean, stopService: Boolean, byVoiceEnd: Boolean, transferPlayerToPhotoViewer: Boolean) {
        stop()
        super.cleanupPlayer(notify, stopService, byVoiceEnd, transferPlayerToPhotoViewer)
    }

    override fun setPlaybackSpeed(music: Boolean, speed: Float) {
        super.setPlaybackSpeed(music, speed)
        if (!music) player?.setPlaybackSpeed(speed)
    }

    /** Upstream's players announce themselves here when they start with sound. */
    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id == NotificationCenter.playerDidStartPlaying) pause()
        super.didReceivedNotification(id, account, *args)
    }

    companion object {
        /** Not zero, which the strip reads as no message, and no id a list row uses. */
        private const val TRACK_ID = Int.MIN_VALUE

        private val shared = lazy { SiteAudio() }

        @JvmStatic
        fun get(): SiteAudio = shared.value

        @JvmStatic
        fun onBackground() {
            if (shared.isInitialized()) shared.value.pause()
        }
    }
}
