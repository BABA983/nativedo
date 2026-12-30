package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.media.isAudioUpload
import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/** Keep stream addresses out of RichHtml, copied links and accessibility labels. */
internal class ReaderMedia(private val address: String) {
    sealed interface Action {
        data class Audio(val url: String) : Action
        data class Video(val clip: PostVideo) : Action
        object Original : Action
    }

    val actions = mutableListOf<Action>()

    fun prepare(html: String, base: String): String {
        val doc = Jsoup.parseBodyFragment(html, base)
        doc.select("[data-reader-media]").removeAttr("data-reader-media")
        // The ordinary embed conversion replaces audio with an anchor, losing its own hidden
        // and controlslist attributes. Check the original tree before that or quote extraction.
        for (hidden in doc.select("spoiler, .spoiler, [data-spoiler], [hidden]")) {
            if (hidden.ownerDocument() == null) continue
            (hidden.closest("a") ?: hidden).replaceWith(TextNode("［隐藏内容］"))
        }
        for (media in doc.select("video, audio, iframe, embed, object")) {
            if (media.ownerDocument() == null) continue
            val node = media.closest("a") ?: media
            if (media.closest("details:not([open])") != null) {
                node.replaceWith(TextNode("［隐藏媒体］"))
                continue
            }
            val source = DiscoursePostBody.embedSource(media).trim()
            val uri = runCatching { URI(base).resolve(URI(source)) }.getOrNull()
            val url = uri?.toString()?.toHttpUrlOrNull()
            if (source.isEmpty() || source.startsWith('#') || url == null || uri.rawUserInfo != null || uri.host == null) {
                node.replaceWith(TextNode("［媒体不可用］"))
                continue
            }
            val type = media.attr("type").lowercase()
            val tag = media.normalName()
            val action = when {
                tag == "audio" || (tag != "video" && isAudioUpload(type, uri.path)) -> Action.Audio(url.toString())
                tag == "video" || type.startsWith("video/") || uri.path.substringAfterLast('.').lowercase() in
                    setOf("mp4", "mov", "webm", "m4v") -> {
                    media.attr("src", url.toString()).removeAttr("poster").empty()
                    DiscourseImageBridge.postVideo(media, base)?.let { Action.Video(it) } ?: Action.Original
                }
                else -> Action.Original
            }
            val label = when (action) {
                is Action.Audio -> "播放音频"
                is Action.Video -> "播放视频"
                Action.Original -> "回原帖查看嵌入内容"
            }
            node.replaceWith(Element("a").attr("href", address).attr("data-reader-media", actions.size.toString())
                .text("［$label］"))
            actions += action
        }
        return DiscoursePostBody.segments(doc, emptyMap()).joinToString("") {
            if (it.isPoll) "<p>［投票 · 请返回主题参与］</p>" else it.html
        }
    }
}
