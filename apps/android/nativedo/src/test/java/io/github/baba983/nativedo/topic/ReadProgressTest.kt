package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.model.TopicDetail
import io.github.baba983.nativedo.core.network.SessionRecoveryRequiredException
import io.github.baba983.nativedo.feature.topic.data.TopicReadPositionKey
import io.github.baba983.nativedo.feature.topic.data.TopicReadPositionPersistence
import io.github.baba983.nativedo.feature.topic.data.TopicReadPositionStore
import io.github.baba983.nativedo.feature.topic.data.TopicReadReporter
import io.github.baba983.nativedo.feature.topic.data.TopicRepository
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class ReadProgressTest {
    private val detail = TopicDetail(101, "Topic", posts = emptyList(), highestPostNumber = 6)
    private val reports = mutableListOf<Map<Int, Int>>()
    private val times = mutableListOf<Long>()
    private var saved = 0

    private fun TestScope.reader(answer: suspend (Int) -> Result<Unit> = { Result.success(Unit) }): TopicReadReporter {
        val repository = object : TopicRepository() {
            override suspend fun markTopicRead(topicId: Long, topicTimeMillis: Long, postTimings: Map<Int, Int>): Result<Unit> {
                assertEquals(101L, topicId)
                reports.add(postTimings)
                times.add(topicTimeMillis)
                return answer(reports.size)
            }
        }
        val store = TopicReadPositionStore(object : TopicReadPositionPersistence {
            override fun load(key: TopicReadPositionKey) = saved
            override fun save(key: TopicReadPositionKey, postNumber: Int) { saved = postNumber }
        })
        return TopicReadReporter(101, repository, store, TopicReadPositionKey("site", "reader", 101),
            backgroundScope, clock = { currentTime })
    }

    @Test fun previewOnlyLocatesWhileOpeningCatchesUpAndScrollingBackNeverUnreads() = runTest {
        saved = 4
        val reader = reader()
        val topic = detail.copy(lastReadPostNumber = 2)
        assertEquals(4, reader.openingFloor(topic))
        advanceTimeBy(65_000)
        assertTrue(reports.isEmpty())
        assertEquals(4, reader.start(topic))
        runCurrent()
        assertEquals(listOf(mapOf(3 to 1, 4 to 1)), reports)
        reader.advanceTo(99)
        reader.advanceTo(2)
        advanceTimeBy(249)
        assertEquals(1, reports.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(mapOf(5 to 1, 6 to 1), reports.last())
        assertEquals(6, saved)
        assertTrue(reader.readToTheEnd())
        reader.extendTo(8)
        assertFalse(reader.readToTheEnd())
    }

    @Test fun foregroundDwellIsADeltaForTheVisibleFloorsAndStopsAfterInactivity() = runTest {
        val reader = reader()
        reader.start(detail)
        reader.visibleFloors(listOf(1, 2))
        reader.setForeground(true)
        advanceTimeBy(1537)
        reader.setForeground(false)
        advanceTimeBy(90_000)
        reader.visibleFloors(listOf(2, 3))
        reader.setForeground(true)
        advanceTimeBy(731)
        reader.flush()
        runCurrent()
        assertEquals(listOf(1537L, 731L), times)
        assertEquals(listOf(mapOf(1 to 1537, 2 to 1537), mapOf(2 to 731, 3 to 731)), reports)
        advanceTimeBy(240_000)
        reader.flush()
        runCurrent()
        assertEquals(181_537L, times.sum())
        assertTrue(times.all { it in 1..60_000 })
    }

    @Test fun aTransientFailurePreservesDebtAndWaitsTheFullMinuteEvenAfterResume() = runTest {
        val reader = reader { Result.failure(IOException()) }
        reader.start(detail)
        reader.setForeground(true)
        reader.advanceTo(3)
        reader.onSessionRecovered() // Before the request, so the failure is new evidence.
        advanceTimeBy(250)
        runCurrent()
        reader.setForeground(false)
        advanceTimeBy(59_999)
        reader.setForeground(true)
        reader.advanceTo(8)
        reader.flush()
        runCurrent()
        assertEquals(1, reports.size)
        assertEquals(6, saved)
        advanceTimeBy(1)
        reader.flush()
        runCurrent()
        assertEquals(2, reports.size)
        assertEquals((1..6).toSet(), reports.last().keys)
    }

    @Test fun onlyConfirmedRecoveryReleasesAChallenge() = runTest {
        val reader = reader { Result.failure(SessionRecoveryRequiredException(challenge = true)) }
        reader.start(detail)
        reader.setForeground(true)
        reader.advanceTo(3)
        advanceTimeBy(500)
        reader.setForeground(false)
        reader.setForeground(true)
        reader.advanceTo(6)
        advanceTimeBy(70_000)
        assertEquals(1, reports.size)
        reader.onSessionRecovered()
        runCurrent()
        assertEquals(2, reports.size)
        assertEquals((1..6).toSet(), reports.last().keys)
    }

    @Test fun recoveryDuringChallenge() = recoverDuring(Result.failure(SessionRecoveryRequiredException()))
    @Test fun recoveryDuringOutage() = recoverDuring(Result.failure(IOException()))
    @Test fun recoveryDuringSuccess() = recoverDuring(Result.success(Unit))

    private fun recoverDuring(first: Result<Unit>) = runTest {
        val release = CompletableDeferred<Unit>()
        val reader = reader { attempt ->
            if (attempt == 1) {
                release.await()
                first
            } else Result.failure(SessionRecoveryRequiredException())
        }
        reader.start(detail)
        reader.setForeground(true)
        reader.advanceTo(3)
        advanceTimeBy(500)
        reader.advanceTo(6)
        reader.onSessionRecovered()
        runCurrent()
        assertEquals(1, reports.size)
        release.complete(Unit)
        runCurrent()
        assertEquals(2, reports.size)
        assertEquals((if (first.isSuccess) 4..6 else 1..6).toSet(), reports.last().keys)
        reader.flush()
        advanceTimeBy(70_000)
        assertEquals("the newer challenge must block", 2, reports.size)
    }
}
