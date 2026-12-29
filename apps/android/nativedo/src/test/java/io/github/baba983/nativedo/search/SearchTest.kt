package io.github.baba983.nativedo.search

import io.github.baba983.nativedo.core.network.SearchResponseDto
import io.github.baba983.nativedo.core.network.toModel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    @Test fun twoPostsInOneTopicKeepSeparateTargetsAndEitherStreamCanHaveAnotherPage() {
        val result = Json.decodeFromString<SearchResponseDto>("""
            {"topics":[{"id":202}],"posts":[
              {"id":71,"topic_id":101,"post_number":8},
              {"id":19,"topic_id":101,"post_number":2}],
             "grouped_search_result":{"more_posts":true,"more_topics":false}}
        """).toModel()
        assertEquals(202L, result.topics.single().id)
        assertEquals(listOf(101L to 8, 101L to 2), result.posts.map { it.id to it.targetPostNumber })
        assertNotEquals(result.posts.first().rowIdentity, result.posts.last().rowIdentity)
        assertTrue(result.hasMore)
        assertTrue(Json.decodeFromString<SearchResponseDto>(
            """{"grouped_search_result":{"more_topics":true,"more_posts":null}}""").toModel().hasMore)
        assertFalse(SearchResponseDto().toModel().hasMore)
    }
}
