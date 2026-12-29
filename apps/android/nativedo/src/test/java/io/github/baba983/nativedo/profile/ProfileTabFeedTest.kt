package io.github.baba983.nativedo.profile

import io.github.baba983.nativedo.core.model.UserActionPage
import io.github.baba983.nativedo.core.network.UserActionDto
import io.github.baba983.nativedo.core.network.UserActionsResponseDto
import io.github.baba983.nativedo.core.network.toModel
import io.github.baba983.nativedo.feature.profile.data.ProfileFeedRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileTabFeedTest {
    @Test fun filteredRowsStillAdvanceTheRawOffsetAndFailureRetriesThatPage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val first = CompletableDeferred<UserActionPage>()
            val requests = mutableListOf<Triple<String, String, Int>>()
            val reply = UserActionDto(topicId = 9, title = "Thread", postId = 81, postNumber = 3)
            val repository = object : ProfileFeedRepository() {
                override suspend fun load(username: String, filter: String, offset: Int): Result<UserActionPage> {
                    requests += Triple(username, filter, offset)
                    return when (requests.size) {
                        1 -> Result.success(first.await())
                        2 -> Result.failure(IllegalStateException("offline"))
                        else -> Result.success(UserActionsResponseDto(listOf(reply.copy(postId = 75, postNumber = 2))).toModel())
                    }
                }
            }
            val tab = ProfileTabFeed(repository, "neo", "5")
            tab.load {}
            tab.load {}
            runCurrent()
            assertEquals(listOf(Triple("neo", "5", 0)), requests)
            first.complete(UserActionsResponseDto(listOf(reply) + List(19) { UserActionDto() }).toModel())
            runCurrent()
            assertTrue(tab.hasMore())
            tab.load {}
            runCurrent()
            assertEquals(3, tab.rows().single().targetPostNumber)
            assertTrue(tab.hasMore())
            tab.load {}
            runCurrent()
            assertFalse(tab.hasMore())
            tab.load {}
            runCurrent()
            assertEquals(listOf(0, 20, 20), requests.map { it.third })
            assertEquals(listOf(3, 2), tab.rows().map { it.targetPostNumber })
        } finally {
            Dispatchers.resetMain()
        }
    }
}
