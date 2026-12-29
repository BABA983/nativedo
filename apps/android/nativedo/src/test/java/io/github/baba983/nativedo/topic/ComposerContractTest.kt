package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.media.absoluteUploadUrl
import io.github.baba983.nativedo.core.media.replyMarkupInsertion
import io.github.baba983.nativedo.core.media.replyUploadMarkup
import io.github.baba983.nativedo.core.model.MentionCandidate
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraftKey
import io.github.baba983.nativedo.feature.topic.data.PostEditDraftKey
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraftKey
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerContractTest {
    @Test fun onlyTheCurrentTokenCanBeCompleted() {
        for (text in listOf("me@example", "https://site/@me", "`@me", "```js\n:sm", "upload://x/:sm", ":smile:")) {
            assertNull(text, mentionTokenAt(text, text.length))
        }
        val text = "@first @albert end"
        val token = requireNotNull(mentionTokenAt(text, 10))
        assertEquals("al", token.query)
        assertEquals("@first @alice end", text.replaceRange(token.start, token.end,
            requireNotNull(mentionInsertion(text, token, "alice"))))
        assertNull(mentionInsertion(text.replace("al", "bo"), token, "alice"))
        val emoji = "前 :smile后"
        val code = requireNotNull(mentionTokenAt(emoji, 5))
        assertEquals("前 :smile:后", emoji.replaceRange(code.start, code.end,
            requireNotNull(mentionInsertion(emoji, code, "smile"))))
    }

    @Test fun remotePeopleAndGroupsLeadAndLocalsFillOnlyTheRemainingSlots() {
        val remote = listOf(MentionCandidate("team", isGroup = true), MentionCandidate("Alice"))
        val local = listOf(MentionCandidate("alice"), MentionCandidate("bob")) +
            (1..25).map { MentionCandidate("al$it") }
        assertEquals(remote + local.subList(2, 20), mentionMerge(local, remote, "al"))
    }

    @Test fun replyEditPrivateAndWebDraftsCannotShareStorage() {
        val reply = TopicReplyDraftKey("https://site", "alice", 42)
        val pm = PrivateMessageDraftKey(reply.baseUrl, reply.username, "bob")
        val topic = NewTopicDraftKey(reply.baseUrl, reply.username)
        val keys = listOf(reply.preferencePrefix(), reply.copy(topicId = 43).preferencePrefix(),
            reply.copy(username = "bob").preferencePrefix(), reply.copy(rootPostNumber = 2).preferencePrefix(),
            reply.copy(baseUrl = "https://other").preferencePrefix(), pm.preferencePrefix(),
            pm.copy(recipient = "eve").preferencePrefix(), pm.copy(siteDraft = "web").preferencePrefix(),
            topic.preferencePrefix(), topic.copy(siteDraft = "web").preferencePrefix(),
            PostEditDraftKey(reply.baseUrl, reply.username, 42).preferencePrefix())
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(pm.preferencePrefix(), pm.copy(recipient = " Bob ").preferencePrefix())
    }

    @Test fun uploadedFilesUseTheSiteHandleOrTheResolvedFallback() {
        val url = requireNotNull(absoluteUploadUrl("https://site/", "/uploads/x"))
        assertEquals("![x.png|640x320](upload://x)",
            replyUploadMarkup("x.png", "upload://x", url, "image/png", 640, 320, null))
        assertEquals("![x.png](https://site/uploads/x)",
            replyUploadMarkup("x.png", null, url, "image/png", 640, 0, null))
        assertEquals("![x.mp4](upload://movie)",
            replyUploadMarkup("x.mp4", "upload://movie", url, "video/mp4", 0, 0, null))
        val file = replyUploadMarkup("[a|b].zip", null, url, "application/zip", 0, 0, "12 KB")
        assertEquals("[ab.zip|attachment](https://site/uploads/x) (12 KB)", file)
        assertEquals("\n$file\n", replyMarkupInsertion("draft", 4, 1, file))
        assertEquals("$file\n", replyMarkupInsertion("a\nb", 2, 3, file))
    }

    @Test fun pollSettingsAndNonEmptyOptionsBecomeSiteMarkdown() {
        for (multiple in listOf(true, false)) {
            val kind = if (multiple) "multiple" else "regular"
            assertEquals("[poll type=$kind results=always chartType=bar]\n# Where?\n* Here\n* There\n[/poll]",
                DiscoursePollComposer.raw(" Where? ", listOf("Here", " ", " There "), multiple))
        }
    }
}
