package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.model.Post
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class ForumPhotoEditTest {
    private val path = "/original/4X/0/a/0/0a0d4c49be3e59fc7f78f087ead583ea2da0f884.png"
    private val source = "https://cdn3.ldstatic.com$path"
    private val short = "upload://1qVgsJhnPLkjwiqqCcUhIxlfyEk.png"
    private val image = "![截图|800x600,50%]($short)"
    private val upload = "![edited.jpg|400x120](upload://new.jpg)"
    private val post = Post(42, authorUsername = "alice", yours = true, canEdit = true, raw = image,
        cookedHtml = "<a class='lightbox' href='$source'><img src='/preview.jpg'></a>")

    private fun find(value: Post) = ForumPhotoEdit.find(value, "alice", source, "https://linux.do/")

    @Test fun preservesLinksFormattingCaptionAndScaleWhileReplacingOnlyTheMatchingImage() {
        val prefix = "  **标题**  \r\n[下载]($short) ![另一张](upload://other.jpg)\n"
        for (url in listOf(short, source, "/uploads/default$path")) {
            val edit = find(post.copy(raw = prefix + image.replace(short, url) + "\n\n"))!!
            assertEquals(prefix + "![截图|400x120,50%](upload://new.jpg)\n\n", edit.replace(upload))
            assertNull(edit.replace("[edited|attachment](upload://file.zip)"))
        }
    }

    @Test fun rejectsNonImagesAmbiguousSourcesAndUnrelatedHosts() {
        for (raw in listOf("", "`$image`", "\\$image", "    $image", "```md\n$image\n```", "[link]($short)",
            "$image ![second]($source)", "$image ![ref][id]\n\n[id]: $source", "![fake](https://other.com$path)",
            image.replace("1qV", "1Qv"))) assertNull(raw, find(post.copy(raw = raw)))
        for (html in listOf("", post.cookedHtml.repeat(2), "<aside class='quote'>${post.cookedHtml}</aside>")) {
            assertNull(find(post.copy(cookedHtml = html)))
        }
    }

    @Test fun requiresTheSameOwnerAndCurrentPermission() {
        for (denied in listOf(post.copy(yours = false), post.copy(canEdit = false),
            post.copy(isDeleted = true), post.copy(authorUsername = "bob"))) assertNull(find(denied))
    }
}
