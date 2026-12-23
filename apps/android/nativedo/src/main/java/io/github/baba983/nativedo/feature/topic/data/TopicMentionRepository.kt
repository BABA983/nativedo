package io.github.baba983.nativedo.feature.topic.data

import io.github.baba983.nativedo.core.model.MentionCandidate
import io.github.baba983.nativedo.core.model.MentionSearchResult
import io.github.baba983.nativedo.core.network.DiscourseApiClient

class TopicMentionRepository(
    private val client: DiscourseApiClient,
) {
    suspend fun search(term: String, topicId: Long?): Result<MentionSearchResult> = runCatching {
        client.searchMentionUsers(term = term, topicId = topicId)
    }

    suspend fun searchHashtags(term: String): Result<List<MentionCandidate>> = runCatching {
        client.searchHashtags(term)
    }
}
