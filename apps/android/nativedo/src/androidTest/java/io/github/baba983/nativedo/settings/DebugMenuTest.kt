package io.github.baba983.nativedo.settings

import io.github.baba983.nativedo.core.web.DiscourseTopicLink
import io.github.baba983.nativedo.debug.DebugTopicFixtures
import io.github.baba983.nativedo.debug.DebugTopicInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugMenuTest {
    @Test fun debugJumpsRespectTheSiteAndOptionalFloor() {
        val base = "https://linux.do/"
        assertTrue(DebugTools.load()!!.isAvailable)
        assertEquals(DiscourseTopicLink(101, 0), DebugTopicInput.parse(" 101 ", base))
        val floor = DebugTopicFixtures.entries().first { it.floor > 0 }
        val expected = DiscourseTopicLink(floor.topicId, floor.floor)
        assertEquals(expected, DebugTopicInput.parse("${base}t/slug/${floor.topicId}/${floor.floor}", base))
        assertEquals(expected, DebugTopicInput.parse("nativedo://topic/${floor.topicId}/${floor.floor}", base))
        for (bad in listOf("0", "-1", "9223372036854775808", "https://example.org/t/a/101/4",
                "https://linux.do@example.org/t/a/101", "nativedo://topic/101/-2")) {
            assertNull(bad, DebugTopicInput.parse(bad, base))
        }
    }
}
