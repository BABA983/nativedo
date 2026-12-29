package io.github.baba983.nativedo.notifications

import io.github.baba983.nativedo.core.model.NotificationItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class NotificationsTest {
    private val item = NotificationItem(412, 2, false, "", actorUsername = "alice")
    private val base = "https://linux.do/"

    @Test
    fun listAndShadeKeepTheFloorThreadAndReaderOfEachDestination() {
        val chat = item.copy(type = 29, chatChannelId = 71, chatMessageId = 9002)
        for ((notification, path) in listOf(
            item.copy(topicId = 101, postNumber = 3) to "t/101/3",
            item.copy(topicId = 101, postNumber = 0) to "t/101",
            chat to "chat/c/-/71/9002",
            chat.copy(chatThreadId = 23) to "chat/c/-/71/t/23/9002",
            item.copy(type = 12, badgeId = 15, badgeSlug = "member") to "badges/15/member?username=baba",
            item.copy(type = 800) to "u/alice",
            item.copy(type = 19) to "u/baba/notifications/likes-received?acting_username=alice",
            item.copy(type = 24, url = "/t/111/4") to "t/111/4",
        )) {
            assertEquals(base + path, DiscourseNotifications.destination(notification, "baba", base))
            assertEquals(1, DiscourseNotifications.row(notification).unread_count)
            assertEquals(0, DiscourseNotifications.row(DiscourseNotifications.markedRead(notification)).unread_count)
        }
    }

    @Test
    fun noDestinationForMissingTopicsOrForeignReminders() {
        assertNull(DiscourseNotifications.destination(item, "baba", base))
        for (url in listOf("https://elsewhere.test/t/1", "http://linux.do/t/1", "https://linux.do:444/t/1",
            "https://alice@linux.do/t/1", "javascript:alert(1)")) {
            assertNull(DiscourseNotifications.destination(item.copy(type = 24, url = url), "baba", base))
        }
    }
}
