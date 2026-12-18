package io.github.baba983.nativedo.core.messagebus

import io.github.baba983.nativedo.core.model.ChatChannel
import io.github.baba983.nativedo.core.model.ChatMessage
import io.github.baba983.nativedo.core.network.ChatTrackingUpdate
import io.github.baba983.nativedo.core.network.decodeChatBulkTrackingEvent
import io.github.baba983.nativedo.core.network.decodeChatNewChannelEvent
import io.github.baba983.nativedo.core.network.decodeChatNewMessagesEvent
import io.github.baba983.nativedo.core.network.decodeChatTrackingEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull

/** One change to the reader's chat list, as the site published it. */
sealed interface ChatListEvent {
    /** A message arrived in a watched channel; [fromReader] when the reader sent it themselves. */
    data class NewMessage(val channelId: Long, val message: ChatMessage, val fromReader: Boolean) : ChatListEvent

    /** The reader's counts for one channel changed: they read it here or on another device. */
    data class Tracking(val update: ChatTrackingUpdate) : ChatListEvent

    /** The reader was added to a channel, most often a direct message someone else started. */
    data class NewChannel(val channel: ChatChannel) : ChatListEvent
}

/**
 * The chat list's live updates, the same channels the site's own chat sidebar follows
 * (`chat-subscriptions-manager`): each watched channel's `/chat/{id}/new-messages`, the reader's
 * `/chat/user-tracking-state/{userId}` and its bulk twin, and `/chat/new-channel`.
 *
 * <p>The holder follows [MessageBusSession.runningClientFlow]: it subscribes whichever client is
 * running and moves its subscriptions to a new one, carrying each channel's position over so a
 * reconnect neither drops nor replays what the old client already delivered. With no client
 * (signed out, backgrounded) the list simply stops changing until one runs again. Only thread-free
 * channel messages (`type: channel`) move a row; thread replies stay inside their thread.</p>
 *
 * <p>[watchList], [watchChannel] and [close] are called on the main thread, and [Listener] is
 * called there too.</p>
 */
class ChatListStateHolder @JvmOverloads constructor(
    private val session: MessageBusSession,
    private val listener: Listener,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : AutoCloseable {

    fun interface Listener {
        fun onEvent(event: ChatListEvent)
    }

    /** Every watched channel name and the position its next subscription starts from. */
    private val positions = LinkedHashMap<String, Long>()
    private var trackingPosition: Long = MessageBusClient.INITIAL_LAST_ID
    private var watchingList = false
    private var client: MessageBusClient? = null

    @Volatile
    private var userId: Long? = null

    @Volatile
    private var closed = false

    private val busListener: MessageBusListener = { message -> onBusMessage(message) }

    init {
        scope.launch { session.runningClientFlow.collect { attach(it) } }
    }

    /** Follows the list itself: new channels and the reader's counts, from `me/channels`' positions. */
    fun watchList(newChannelLastId: Long?, trackingLastId: Long?) {
        if (watchingList || closed) return
        watchingList = true
        positions[NEW_CHANNEL] = newChannelLastId ?: MessageBusClient.INITIAL_LAST_ID
        trackingPosition = trackingLastId ?: MessageBusClient.INITIAL_LAST_ID
        client?.let { subscribe(it, NEW_CHANNEL, positions.getValue(NEW_CHANNEL)) }
        client?.let { subscribeTracking(it) }
    }

    /** Follows one channel's new messages from [newMessagesLastId], its `me/channels` position. */
    fun watchChannel(channelId: Long, newMessagesLastId: Long?) {
        val name = newMessagesChannel(channelId)
        if (closed || positions.containsKey(name)) return
        val position = newMessagesLastId ?: MessageBusClient.INITIAL_LAST_ID
        positions[name] = position
        client?.let { subscribe(it, name, position) }
    }

    override fun close() {
        if (closed) return
        closed = true
        detach()
        scope.cancel()
    }

    private fun attach(next: MessageBusClient?) {
        if (closed || next === client) return
        detach()
        client = next
        userId = session.currentUserId
        if (next == null) return
        positions.forEach { (name, position) -> subscribe(next, name, position) }
        if (watchingList) subscribeTracking(next)
    }

    /** Leaves the current client, remembering how far it read each channel for the next one. */
    private fun detach() {
        val old = client ?: return
        for (name in positions.keys.toList()) {
            old.lastIdOf(name)?.let { positions[name] = it }
            old.unsubscribe(name, busListener)
        }
        trackingChannels().forEachIndexed { index, name ->
            if (index == 0) old.lastIdOf(name)?.let { trackingPosition = it }
            old.unsubscribe(name, busListener)
        }
        client = null
    }

    private fun subscribe(target: MessageBusClient, name: String, position: Long) {
        target.subscribe(name, position, busListener)
    }

    private fun subscribeTracking(target: MessageBusClient) {
        trackingChannels().forEach { subscribe(target, it, trackingPosition) }
    }

    private fun trackingChannels(): List<String> {
        val id = userId ?: return emptyList()
        return listOf("/chat/user-tracking-state/$id", "/chat/bulk-user-tracking-state/$id")
    }

    /** Runs on the poller's dispatcher: decodes there, then hands the event to the main thread. */
    private fun onBusMessage(message: MessageBusMessage) {
        if (closed || message.data == JsonNull) return
        val events: List<ChatListEvent> = when {
            message.channel == NEW_CHANNEL ->
                listOfNotNull(decodeChatNewChannelEvent(message.data)?.let { ChatListEvent.NewChannel(it) })
            message.channel.startsWith("/chat/user-tracking-state/") ->
                listOfNotNull(decodeChatTrackingEvent(message.data)?.let { ChatListEvent.Tracking(it) })
            message.channel.startsWith("/chat/bulk-user-tracking-state/") ->
                decodeChatBulkTrackingEvent(message.data).map { ChatListEvent.Tracking(it) }
            else -> listOfNotNull(newMessage(message))
        }
        if (events.isEmpty()) return
        scope.launch {
            if (!closed) events.forEach(listener::onEvent)
        }
    }

    private fun newMessage(message: MessageBusMessage): ChatListEvent? {
        val channelId = NEW_MESSAGES.matchEntire(message.channel)?.groupValues?.get(1)?.toLongOrNull()
            ?: return null
        val event = decodeChatNewMessagesEvent(message.data) ?: return null
        if (event.type != "channel") return null
        val chatMessage = event.message ?: return null
        val reader = userId
        val fromReader = reader != null && chatMessage.user?.id == reader
        return ChatListEvent.NewMessage(channelId, chatMessage, fromReader)
    }

    private companion object {
        const val NEW_CHANNEL = "/chat/new-channel"
        val NEW_MESSAGES = Regex("/chat/(\\d+)/new-messages")

        fun newMessagesChannel(channelId: Long) = "/chat/$channelId/new-messages"
    }
}
