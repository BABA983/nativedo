package io.github.baba983.nativedo.chat

import io.github.baba983.nativedo.app.ShellFixture
import io.github.baba983.nativedo.profile.ProfileActionsView
import io.github.baba983.nativedo.profile.ProfileFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

internal class ProfileChatTest : ShellFixture() {
    private val direct = "chat/api/direct-message-channels.json"

    private fun openFrom(channelId: Long) {
        site.serveFixture(direct, "chat-direct-message-channel.json")
        site.serveFixture("chat/api/channels/302.json", "chat-direct-message-channel.json")
        site.serveJson("chat/api/channels/302/messages.json", """{"messages":[],"meta":{}}""")
        site.serveFixture("chat/api/channels/71.json", "chat-channel.json")
        site.serveFixture("chat/api/channels/71/messages.json", "chat-messages.json")
        site.serveJson("u/carol.json", """{"user":{"id":13,"username":"carol","can_chat_user":true}}""")
        site.serveFixture("u/carol/summary.json", "user-summary.json")
        launch()
        await("home") { "latest.json" in site.requestPaths }
        scenario.onActivity { it.present(ChatChannelFragment.forChannel(channelId, "carol")) }
        await("composer") { (page as? ChatChannelFragment)?.isComposerShown() == true }
        scenario.onActivity {
            (it.page as ChatChannelFragment).setComposerTextForTest("unsent draft")
            it.present(ProfileFragment.forUser("carol", "Carol"))
        }
        await("chat action") { (page as? ProfileFragment)?.hasAction(ProfileActionsView.KEY_CHAT) == true }
    }

    @Test fun sameChannelResumesTheOriginalComposer() {
        openFrom(302)
        lateinit var original: ChatChannelFragment
        scenario.onActivity {
            original = it.layout.backgroundFragment as ChatChannelFragment
            val profile = it.page as ProfileFragment
            repeat(2) { profile.onActionClicked(ProfileActionsView.KEY_CHAT, 0f, 0f) }
        }
        await("conversation") { page is ChatChannelFragment }
        scenario.onActivity {
            assertSame(original, it.page)
            assertEquals("unsent draft", original.composerTextForTest())
            assertEquals(2, it.layout.fragmentStack.size)
            assertEquals(1, site.requestBodiesFor(direct).size)
        }
    }

    @Test fun anotherChannelWithTheSameTitleKeepsTheProfileOnTheStack() {
        openFrom(71)
        scenario.onActivity { (it.page as ProfileFragment).onActionClicked(ProfileActionsView.KEY_CHAT, 0f, 0f) }
        await("direct conversation") { (page as? ChatChannelFragment)?.isChannel(302) == true }
        scenario.onActivity {
            assertEquals(4, it.layout.fragmentStack.size)
            check(it.layout.backgroundFragment is ProfileFragment)
        }
    }
}
