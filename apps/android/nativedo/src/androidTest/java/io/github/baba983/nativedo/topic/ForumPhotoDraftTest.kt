package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.app.ShellFixture
import io.github.baba983.nativedo.feature.topic.data.PostEditDraft
import io.github.baba983.nativedo.feature.topic.data.PostEditDraftKey
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.ChatActivityEnterView

internal class ForumPhotoDraftTest : ShellFixture() {
    @Test fun replacementRespectsExistingEditsAndOnlyStagesTheChange() {
        val cooked = "<p><img src='/old.jpg' width='480' height='360'></p>"
        val raw = "**正文**\n![描述|480x360](/old.jpg)"
        site.serveSinglePost(101) { post ->
            post.put("id", 501).put("username", "baba").put("yours", true).put("can_edit", true).put("cooked", cooked)
            site.serveJson("posts/501.json", post.put("raw", raw).toString())
            post.remove("raw")
        }
        site.serveJson("uploads.json", """{"id":2,"url":"/new.jpg","short_url":"upload://new.jpg","width":300,"height":200}""")
        launch()
        await("home") { page is TopicListFragment }
        scenario.onActivity { it.present(TopicFragment.forTopic(101, "Photo")) }
        await("photo row") {
            page is TopicFragment && views(window.decorView).filterIsInstance<ChatMessageCell>().any { it.messageObject.id == 501 }
        }
        val store = container.topicReplyDraftStore
        val key = PostEditDraftKey(site.baseUrl, "baba", 501)
        val kept = PostEditDraft("unfinished", raw)
        val copy = File(context.cacheDir, "edited.jpg")
        lateinit var composer: ChatActivityEnterView
        scenario.onActivity {
            val topic = it.page as TopicFragment
            val children = views(topic.fragmentView)
            val source = children.filterIsInstance<ChatMessageCell>().first { cell -> cell.messageObject.id == 501 }.messageObject
            val image = DiscourseImageBridge.prepare(cooked, site.baseUrl).images.single()
            composer = children.filterIsInstance<ChatActivityEnterView>().single()
            composer.setFieldText("my reply")
            store.saveEdit(key, kept)
            copy.writeText("first")
            topic.replaceForumPhoto(source, image, copy)
            assertFalse(copy.exists())
            assertEquals(kept, store.loadEdit(key))
            store.saveEdit(key, null)
            copy.writeText("second")
            topic.replaceForumPhoto(source, image, copy)
        }
        val expected = "**正文**\n![描述|300x200](upload://new.jpg)"
        await("unsubmitted edit") { composer.fieldText.toString() == expected }
        assertFalse(copy.exists())
        assertEquals(PostEditDraft(expected, raw), store.loadEdit(key))
        assertEquals("my reply", store.load(TopicReplyDraftKey(site.baseUrl, "baba", 101)).raw)
        assertEquals(1, site.requestBodiesFor("uploads.json").size)
        assertTrue(site.requestBodiesFor("posts/501.json").isEmpty())
        assertTrue(site.requestBodiesFor("posts.json").isEmpty())
    }
}
