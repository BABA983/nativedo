package io.github.baba983.nativedo.core.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class DiscourseChatLinkTest {
    @Test
    fun aThreadCannotBeOpenedAsTheSurroundingChannel() {
        val base = "https://linux.do/"
        assertEquals(DiscourseChatLink(71, 9002), DiscourseLinks.chatLink("/chat/c/-/71/9002", base))
        assertNull(DiscourseLinks.chatLink("/chat/c/-/71/t/12/9002", base))
        assertNull(DiscourseLinks.chatLink("/chat/channel/71/t/12", base))
    }
}
