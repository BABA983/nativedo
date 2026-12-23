package io.github.baba983.nativedo.notifications

import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.model.NotificationPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.telegram.messenger.ApplicationLoader

/**
 * Bridges the notifications data layer to the Java fragment, the way
 * [io.github.baba983.nativedo.topic.DiscourseLoader] bridges the topic screens: a suspend call made
 * from Java needs a continuation by hand, so the launch lives here and reports back through
 * callbacks.
 */
object NotificationsLoader {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * One page of the reader's notifications: the first page when both cursor values are null,
     * otherwise the page strictly after that boundary. [types] narrows it to one kind.
     */
    fun page(
        container: AppContainer,
        username: String,
        types: String?,
        beforeCreatedAt: String?,
        beforeId: Long?,
        onLoaded: (NotificationPage) -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            runCatching {
                container.notificationRepository.load(username, beforeCreatedAt, beforeId, types).getOrThrow()
            }
                .onSuccess { page ->
                    // One kind of notification is not the list: the rest is still news.
                    if (beforeId == null && types == null) {
                        SystemNotifications.onListRead(ApplicationLoader.applicationContext, username, page)
                    }
                    onLoaded(page)
                }
                .onFailure(onFailed)
        }
    }

    /**
     * Marks one notification read, or every one of them when [id] is null. The caller moves its own
     * read state on [onDone] alone; [onFailed] carries the site's message for the retry it offers.
     */
    fun markRead(
        container: AppContainer,
        id: Long?,
        onDone: () -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        scope.launch {
            runCatching { container.notificationRepository.markRead(id).getOrThrow() }
                .onSuccess { onDone() }
                .onFailure(onFailed)
        }
    }
}
