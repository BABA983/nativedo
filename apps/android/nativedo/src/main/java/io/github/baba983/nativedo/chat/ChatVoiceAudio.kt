package io.github.baba983.nativedo.chat

import io.github.baba983.nativedo.core.media.isAudioUpload
import io.github.baba983.nativedo.core.model.ChatMessage
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup

object ChatVoiceAudio {
    @JvmStatic
    fun uploadName(message: ChatMessage, baseUrl: String, url: String): String? {
        val site = baseUrl.toHttpUrl()
        val upload = message.uploads.firstOrNull {
            it.id > 0 && it.url.isNotBlank() && site.resolve(it.url)?.toString() == url
        } ?: return null
        val name = upload.filename.substringAfterLast('/').substringAfterLast('\\')
        return name.takeIf { isAudioUpload(null, it) && it.none(Char::isISOControl) }
    }

    @JvmStatic
    fun withUploads(html: String?, message: ChatMessage, baseUrl: String): String {
        if (message.uploads.isEmpty()) return html.orEmpty()
        val site = baseUrl.toHttpUrl()
        val doc = Jsoup.parseBodyFragment(html.orEmpty(), baseUrl)
        doc.outputSettings().prettyPrint(false)
        val body = doc.body()
        val seen = mutableSetOf<String>()
        for (upload in message.uploads) {
            val url = site.resolve(upload.url.takeIf { it.isNotBlank() } ?: continue)?.toString() ?: continue
            if (!seen.add(url)) continue
            val existing = body.select("[src], a[href]").firstOrNull {
                val attr = if (it.tagName() == "a") "href" else "src"
                it.absUrl(attr) == url || it.attr(attr) == upload.shortUrl?.takeIf(String::isNotBlank)
            }
            val ext = upload.extension.ifBlank { upload.filename.substringAfterLast('.') }.lowercase()
            val name = upload.filename.ifBlank { url.substringBefore('?').substringAfterLast('/') }
            if (isAudioUpload(null, "audio.$ext")) {
                val audio = when (existing?.tagName()) {
                    null -> body.appendElement("p").appendElement("audio")
                    "source" -> existing.parent() ?: continue
                    "a" -> existing.tagName("audio").removeAttr("href").removeAttr("class")
                    "audio" -> existing
                    else -> continue
                }
                audio.empty().attr("src", url).attr("title", name)
            } else if (existing == null) {
                val element = when (ext) {
                    "jpg", "jpeg", "webp", "gif", "png", "avif" -> body.appendElement("img").attr("alt", name)
                    "mp4", "mov", "webm", "m4v" -> body.appendElement("video")
                    else -> {
                        body.appendElement("a").addClass("attachment").attr("href", url).text(name)
                        continue
                    }
                }
                element.attr("src", url)
                if (upload.width > 0 && upload.height > 0) {
                    element.attr("width", upload.width.toString()).attr("height", upload.height.toString())
                }
            }
        }
        return body.html()
    }
}
