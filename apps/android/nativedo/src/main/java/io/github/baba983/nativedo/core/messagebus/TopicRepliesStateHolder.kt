package io.github.baba983.nativedo.core.messagebus

import io.github.baba983.nativedo.core.network.TopicPostEvent
import io.github.baba983.nativedo.core.network.decodeTopicPostEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull

/**
 * The replies that arrive in, or leave, one open topic: the `created`, `deleted` and
 * `destroyed` events the site publishes on `/topic/{id}`. Its other events are ignored.
 *
 * <p>Like [ChatListStateHolder] it follows the session's running client and carries its position to
 * the next one, so a reconnect neither drops nor replays a reply. [Listener] is called on the main
 * thread; replies by people the reader ignores are dropped here, as the site's own page does.</p>
 */
class TopicRepliesStateHolder(
    private val session: MessageBusSession,
    topicId: Long,
    private var position: Long,
    private val listener: Listener,
) : AutoCloseable {

    interface Listener {
        fun onReply(event: TopicPostEvent)

        fun onReplyGone(postId: Long)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val channel = "/topic/$topicId"
    private var client: MessageBusClient? = null
    private val busListener: MessageBusListener = { message -> onBusMessage(message) }

    init {
        scope.launch { session.runningClientFlow.collect { attach(it) } }
    }

    override fun close() {
        scope.cancel()
        attach(null)
    }

    private fun attach(next: MessageBusClient?) {
        if (next === client) return
        client?.let { old ->
            old.lastIdOf(channel)?.let { position = it }
            old.unsubscribe(channel, busListener)
        }
        client = next
        next?.subscribe(channel, position, busListener)
    }

    /** Runs on the poller's dispatcher: decodes there, then hands the event to the main thread. */
    private fun onBusMessage(message: MessageBusMessage) {
        if (message.data == JsonNull) return
        val event = decodeTopicPostEvent(message.data) ?: return
        scope.launch {
            when (event.type) {
                "created" ->
                    if (session.ignoredUsernames.none { it.equals(event.username, ignoreCase = true) }) {
                        listener.onReply(event)
                    }
                "deleted", "destroyed" -> listener.onReplyGone(event.id)
            }
        }
    }
}
