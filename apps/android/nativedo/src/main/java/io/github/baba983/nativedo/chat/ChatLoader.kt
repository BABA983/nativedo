package io.github.baba983.nativedo.chat

import android.content.Context
import android.net.Uri
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.media.PickedMedia
import io.github.baba983.nativedo.core.media.PickedMediaResolver
import io.github.baba983.nativedo.core.model.ChatChannel
import io.github.baba983.nativedo.core.model.ChatChannelPage
import io.github.baba983.nativedo.core.model.ChatMembership
import io.github.baba983.nativedo.core.model.ChatMessagePage
import io.github.baba983.nativedo.core.model.ChatMyChannels
import io.github.baba983.nativedo.core.model.UploadedFile
import io.github.baba983.nativedo.core.session.SessionRequestAuth
import io.github.baba983.nativedo.feature.chat.data.ChatDraftKey
import io.github.baba983.nativedo.feature.chat.data.ChatOutgoing
import io.github.baba983.nativedo.topic.RichCellDelegate.CachedAudio
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.telegram.messenger.AutoDeleteMediaTask
import org.telegram.messenger.FileLoader

/**
 * Bridges the chat data layer to the Java screens, the way
 * [io.github.baba983.nativedo.messages.PrivateMessagesLoader] does: a suspend call made from Java
 * needs a continuation by hand, so the launch lives here and reports back through callbacks.
 */
object ChatLoader {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** One page of public channels from [offset]. */
    fun channels(
        container: AppContainer,
        offset: Int,
        onLoaded: (ChatChannelPage) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            container.chatRepository.channels(offset = offset)
                .onSuccess(onLoaded)
                .onFailure(onFailed)
        }
    }

    /** One channel, with the reader's membership and the live-update seeds. */
    fun channel(
        container: AppContainer,
        channelId: Long,
        onLoaded: (ChatChannel) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            container.chatRepository.channel(channelId)
                .onSuccess(onLoaded)
                .onFailure(onFailed)
        }
    }

    /** One window of a channel's messages. */
    fun messages(
        container: AppContainer,
        channelId: Long,
        targetMessageId: Long?,
        direction: String?,
        fetchFromLastRead: Boolean?,
        onLoaded: (ChatMessagePage) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            container.chatRepository.messages(
                channelId = channelId,
                targetMessageId = targetMessageId,
                direction = direction,
                fetchFromLastRead = fetchFromLastRead,
            ).onSuccess(onLoaded).onFailure(onFailed)
        }
    }

    /** The reader's direct messages and followed channels, with their unread counts. */
    fun myChannels(
        container: AppContainer,
        onLoaded: (ChatMyChannels) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            container.chatRepository.myChannels()
                .onSuccess(onLoaded)
                .onFailure(onFailed)
        }
    }

    /** The direct message with [username], the existing one when there is one. */
    fun directMessage(
        container: AppContainer,
        username: String,
        onOpened: (ChatChannel) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            container.chatRepository.directMessage(username)
                .onSuccess(onOpened)
                .onFailure(onFailed)
        }
    }

    /** Joins the channel; the site decides whether this reader may. */
    fun join(
        container: AppContainer,
        channelId: Long,
        onJoined: (ChatMembership) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            container.chatRepository.join(channelId)
                .onSuccess(onJoined)
                .onFailure(onFailed)
        }
    }

    /**
     * Sends one message and reports the id the site accepted. The ack is not the cooked message, so
     * the screen reads the accepted id back through [messages]; a readback that fails keeps the id.
     * [uploadIds] are uploads this reader already sent to the site through [uploadVoice] (or any
     * `chat-composer` upload); the site enforces ownership and that the channel allows uploads, and
     * [message] may be blank when there are uploads.
     */
    @JvmOverloads
    /** One message write other than a send: a reaction, an edit or a delete. */
    @JvmStatic
    fun write(
        container: AppContainer,
        channelId: Long,
        messageId: Long,
        kind: String,
        value: String?,
        add: Boolean,
        onDone: () -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            val repository = container.chatRepository
            when (kind) {
                "react" -> repository.react(channelId, messageId, value.orEmpty(), add)
                "edit" -> repository.edit(channelId, messageId, value.orEmpty())
                else -> repository.delete(channelId, messageId)
            }.onSuccess { onDone() }.onFailure(onFailed)
        }
    }

    fun report(
        container: AppContainer,
        channelId: Long,
        messageId: Long,
        reasonId: Int,
        message: String?,
        onDone: () -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            container.chatRepository.report(channelId, messageId, reasonId, message)
                .onSuccess { onDone() }
                .onFailure(onFailed)
        }
    }

    fun send(
        container: AppContainer,
        channelId: Long,
        message: String,
        inReplyToId: Long?,
        onSent: (Long) -> Unit,
        onFailed: (Throwable) -> Unit,
        uploadIds: List<Long> = emptyList(),
    ) {
        scope.launch {
            container.chatRepository.send(
                channelId = channelId,
                message = message,
                inReplyToId = inReplyToId,
                uploadIds = uploadIds,
            ).onSuccess(onSent).onFailure(onFailed)
        }
    }

    /** Sends a message the outbox holds; its answer goes to whichever screens show the channel. */
    fun sendOutgoing(
        container: AppContainer,
        key: ChatDraftKey,
        item: ChatOutgoing,
        onUnseenFailure: () -> Unit,
    ) {
        scope.launch {
            container.chatRepository.send(key.channelId, item.text, item.inReplyToId)
                .onSuccess { acceptedId -> container.chatOutbox.settle(key, item, acceptedId, null) }
                .onFailure { error ->
                    if (!container.chatOutbox.settle(key, item, null, error)) onUnseenFailure()
                }
        }
    }

    /**
     * Uploads one file for a chat message (`upload_type=chat-composer`) and reports the upload the
     * site accepted. An upload alone sends nothing: its id is what [send] references through
     * `upload_ids`, and the site checks ownership again on the message write.
     *
     * <p>[name] is the name the reader's picker reported; the private cache copy's own name would
     * otherwise become the file's name on the site.</p>
     */
    fun uploadAttachment(
        container: AppContainer,
        file: File,
        name: String,
        mimeType: String?,
        onProgress: (Float) -> Unit,
        onUploaded: (UploadedFile) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            container.chatRepository.upload(
                file = file,
                mimeType = mimeType,
                onProgress = onProgress,
                filename = name,
            ).onSuccess(onUploaded).onFailure(onFailed)
        }
    }

    /** The voice take's upload: the same `chat-composer` write, with the take's own file name. */
    fun uploadVoice(
        container: AppContainer,
        file: File,
        mimeType: String?,
        onProgress: (Float) -> Unit,
        onUploaded: (UploadedFile) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        uploadAttachment(container, file, file.name, mimeType, onProgress, onUploaded, onFailed)
    }

    /**
     * Copies a picker's [uri] into the app's private cache and reports the copy, so a composer can
     * stage a file it owns a path to. [releasePermission] runs once the copy exists (or failed): the
     * caller's temporary read grant is needed for exactly that long and is never retained.
     *
     * <p>The copy is also fenced to the session it started under. A pick that lands after an account
     * switch deletes its copy and reports a failure instead of handing a stale file to the next
     * reader's draft.</p>
     */
    fun stageAttachment(
        container: AppContainer,
        context: Context,
        uri: Uri,
        releasePermission: Runnable?,
        onStaged: (PickedMedia) -> Unit,
        onFailed: (Throwable) -> Unit,
    ): Job {
        // The copy needs an application context: the screen's own may be gone before it lands.
        val appContext = context.applicationContext
        val generation = container.sessionCoordinator.currentRequestContext().generation
        val owner = container.sessionStore.snapshot()?.username
        return scope.launch {
            // Record ownership before dispatching back: cancellation can drop a withContext result.
            var pending: PickedMedia? = null
            val picked = try {
                try {
                    withContext(Dispatchers.IO) {
                        PickedMediaResolver.resolve(appContext, uri, AutoDeleteMediaTask.usingFilePaths)
                            .also { pending = it }
                    }
                } finally {
                    releasePermission?.run()
                }
            } catch (error: Exception) {
                pending?.discard()
                ensureActive()
                // Provider exception text can include a private path or URI.
                onFailed(if (error is PickedMediaResolver.InsufficientSpace) error else IOException("无法读取所选文件"))
                return@launch
            }
            if (generation != container.sessionCoordinator.currentRequestContext().generation ||
                container.sessionStore.snapshot()?.username != owner
            ) {
                picked.discard()
                onFailed(IOException("登录状态已改变，请重新选择附件"))
                return@launch
            }
            onStaged(picked)
        }
    }

    /**
     * Fetches a received message's audio upload into the app's own cache, with the session-aware
     * client (linux.do serves some uploads to a signed-in reader only), and hands the local file to
     * [onReady]. The device's own player plays that file - never Telegram's account-backed media
     * controller, which has no datacenter here.
     */
    fun receivedAudio(
        container: AppContainer,
        url: String,
        onReady: (CachedAudio) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        val session = container.sessionCoordinator.currentRequestContext()
        val reader = container.sessionStore.snapshot()?.username
        fun authorized() = session.auth == SessionRequestAuth.Authenticated && reader != null &&
            session == container.sessionCoordinator.currentRequestContext() && container.sessionStore.snapshot()?.username == reader
        scope.launch {
            runCatching {
                check(authorized())
                downloadReceivedAudio(container, url, ::authorized).also { check(authorized()) }
            }
                .onSuccess(onReady)
                .onFailure(onFailed)
        }
    }

    private suspend fun downloadReceivedAudio(container: AppContainer, url: String, authorized: () -> Boolean): CachedAudio =
        withContext(Dispatchers.IO) {
            val directory = File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), AUDIO_DIR)
            directory.mkdirs()
            container.imageOkHttpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                check(response.code == 200 && response.header("Content-Range") == null && authorized())
                val body = checkNotNull(response.body)
                val mime = body.contentType()
                check(mime == null || mime.type == "audio" || mime.toString() == "application/octet-stream")
                // Never adopt a URL-only cache hit from another reader or replace an open picker's file.
                val partial = File.createTempFile("voice", ".part", directory)
                try {
                    val size = partial.outputStream().use { output -> body.byteStream().use { it.copyTo(output) } }
                    check(size > 0 && (body.contentLength() < 0 || size == body.contentLength()) && authorized())
                    val name = url.substringBefore('?').substringAfterLast('/').replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(64)
                    val target = File(directory, "${partial.nameWithoutExtension}-$name")
                    check(partial.renameTo(target))
                    val type = if (mime?.type == "audio" && size == body.contentLength()) "audio/${mime.subtype}" else null
                    CachedAudio(target, size, type, authorized)
                } finally {
                    partial.delete()
                }
            }
        }

    /** Mutes or unmutes one channel for the reader. */
    fun mute(
        container: AppContainer,
        channelId: Long,
        muted: Boolean,
        onDone: (ChatMembership) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch { container.chatRepository.mute(channelId, muted).onSuccess(onDone).onFailure(onFailed) }
    }

    /** Advances the reader's last-read position; by default a failure is silent, the marker is not content. */
    @JvmStatic
    @JvmOverloads
    fun markRead(
        container: AppContainer,
        channelId: Long,
        messageId: Long,
        onDone: () -> Unit = {},
        onFailed: (Throwable) -> Unit = {},
    ) {
        scope.launch {
            container.chatRepository.markRead(channelId = channelId, messageId = messageId)
                .onSuccess { onDone() }.onFailure(onFailed)
        }
    }

    /** Where a received audio upload is cached while it exists; private app cache, not user storage. */
    private const val AUDIO_DIR = "chat-audio"
}
