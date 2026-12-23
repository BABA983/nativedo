package io.github.baba983.nativedo.feature.notifications.data

import io.github.baba983.nativedo.core.model.NotificationPage
import io.github.baba983.nativedo.core.network.DiscourseApiClient

/**
 * The reader's own in-app notifications, from Discourse's `notifications.json`; see
 * contracts/discourse/endpoints.md. History is cursor-paged: the site answers with a page plus
 * the `load_more_notifications` cursor for the next one, and rejects an `offset` parameter, so
 * the caller follows the cursor the previous page carried instead of counting rows.
 */
open class NotificationRepository protected constructor() {
    private lateinit var client: DiscourseApiClient

    constructor(client: DiscourseApiClient) : this() {
        this.client = client
    }

    open suspend fun load(
        username: String,
        beforeCreatedAt: String? = null,
        beforeId: Long? = null,
        types: String? = null,
    ): Result<NotificationPage> =
        runCatching {
            client.fetchNotifications(
                username = username,
                beforeCreatedAt = beforeCreatedAt,
                beforeId = beforeId,
                limit = PAGE_SIZE,
                types = types,
            )
        }

    /**
     * Marks notifications read on the site: the one with [id], or all of them when it is null. The
     * caller only moves its own read state once this returns; the badge the server owns is re-read
     * separately.
     */
    open suspend fun markRead(id: Long?): Result<Unit> =
        runCatching {
            client.markNotificationsRead(id)
        }

    companion object {
        /** The page size the site is asked for; its own cap is 60. */
        const val PAGE_SIZE = 30
    }
}
