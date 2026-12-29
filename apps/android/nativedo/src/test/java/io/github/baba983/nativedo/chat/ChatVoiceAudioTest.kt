package io.github.baba983.nativedo.chat

import io.github.baba983.nativedo.core.model.ChatMessage
import io.github.baba983.nativedo.core.model.ChatMessageUpload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class ChatVoiceAudioTest {

    private fun message(vararg uploads: ChatMessageUpload) = ChatMessage(id = 9001L, uploads = uploads.toList())

    private fun upload(id: Long, url: String, name: String, extension: String) =
        ChatMessageUpload(id = id, url = url, filename = name, extension = extension)

    @Test
    fun cookedOrderAndMissingUploadsSurviveWithoutDuplicateOrSwappedClips() {
        val uploads = message(
            upload(1, "/1.m4a", "", "m4a"), upload(2, "/2.m4a", "second.m4a", "m4a"),
            upload(3, "/3.png", "photo.png", "png"), upload(4, "/4.mp4", "movie.mp4", "mp4"),
            upload(5, "/5.zip", "archive.zip", "zip"), upload(6, "javascript:void(0)", "bad", "zip"),
        )
        val html = ChatVoiceAudio.withUploads("<audio><source src='/2.m4a'></audio><img src='/3.png'>", uploads, "https://linux.do/")
        val body = org.jsoup.Jsoup.parseBodyFragment(html, "https://linux.do/")
        assertEquals(listOf("https://linux.do/2.m4a", "https://linux.do/1.m4a"), body.select("audio").eachAttr("abs:src"))
        assertEquals("second.m4a", body.selectFirst("audio")!!.attr("title"))
        assertEquals(1, body.select("img").size)
        assertEquals("https://linux.do/4.mp4", body.select("video").attr("abs:src"))
        assertEquals(listOf("archive.zip"), body.select("a.attachment").eachText())
    }

    @Test
    fun onlyTheMatchingUploadSuppliesASafeVoiceFilename() {
        val base = "https://linux.do/"
        val uploads = message(
            upload(1, "/take", "../private\\voice.m4a", "m4a"),
            upload(2, "/other", "wrong.mp4", "m4a"),
            upload(3, "/broken", "line\nbreak.m4a", "m4a"),
            upload(0, "/unconfirmed", "pending.m4a", "m4a"),
        )
        assertEquals("voice.m4a", ChatVoiceAudio.uploadName(uploads, base, base + "take"))
        for (path in listOf("other", "broken", "unconfirmed", "missing", "take?different=1")) {
            assertNull(ChatVoiceAudio.uploadName(uploads, base, base + path))
        }
    }
}
