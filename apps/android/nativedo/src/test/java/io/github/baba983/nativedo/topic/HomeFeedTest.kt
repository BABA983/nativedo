package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.network.TopicListResponseDto
import io.github.baba983.nativedo.core.network.toModel
import io.github.baba983.nativedo.settings.HomeFeedSettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeFeedTest {
    @Test fun topPeriodAndPerTopicFlagsSurviveMapping() {
        val page = Json.decodeFromString<TopicListResponseDto>("""
            {"topic_list":{"more_topics_url":"/top.json?period=weekly&page=1","topics":[
              {"id":11,"archived":true,"notification_level":0,"tags":["ai","llm"]},
              {"id":12,"closed":true,"notification_level":1,"unread_posts":5},
              {"id":13,"notification_level":2,"unread_posts":7}]}}
        """).toModel()
        assertEquals("/top.json?period=weekly&page=1", page.moreTopicsUrl)
        assertEquals(listOf(true, true, false), page.topics.map { it.isClosed })
        assertEquals(listOf(true, false, false), page.topics.map { it.isMuted })
        assertEquals(listOf("ai", "llm"), page.topics.first().tags)
        assertEquals(listOf(0, 0, 7), page.topics.map { it.unreadCount })
        assertEquals("最新", HomeFeedSettings.label("unknown"))
        assertEquals("排行", HomeFeedSettings.label("top"))
    }
}
