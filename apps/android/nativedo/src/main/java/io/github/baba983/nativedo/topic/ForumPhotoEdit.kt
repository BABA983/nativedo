package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.model.Post
import java.math.BigInteger
import java.net.URI
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Image
import org.commonmark.parser.Parser
import org.jsoup.Jsoup

/** Only splice an inline image in the site's source. Never serialize the rest of the document. */
internal class ForumPhotoEdit private constructor(private val raw: String, private val image: MatchResult) {
    fun replace(markup: String): String? {
        val upload = inline.matchEntire(markup) ?: return null
        val url = upload.groupValues[2]
        if (!short.matches(url) && !url.startsWith("https://") && !url.startsWith("http://")) return null
        val label = image.groupValues[1]
        val size = dimensions.find(upload.groupValues[1])?.value.orEmpty()
        val updated = if (size.isEmpty()) label else dimensions.replace(label) { size }
        return raw.replaceRange(image.range, "![$updated]($url)").takeUnless { it == raw }
    }

    companion object {
        private val inline = Regex("""!\[([^\[\]\r\n]*)]\(([^\s()<>\\]+)\)""")
        private val dimensions = Regex("""\|\d+x\d+(?=,|$)""")
        private val short = Regex("""upload://([a-zA-Z0-9]+)\.[a-zA-Z0-9]+""")
        private val original = Regex("""(?:/uploads/[^/]+)?/original/\d+X/(?:[a-f0-9]/){0,8}([a-f0-9]{40})\.[a-zA-Z0-9]+""")
        private val download = Regex("""/uploads/short-url/([a-zA-Z0-9]+)\.[a-zA-Z0-9]+""")
        private val parser = Parser.builder().build()

        // Discourse Upload.short_url_basename encodes the SHA-1 as an integer, lowercase first.
        private fun uploadId(url: URI, site: URI): String? {
            if (url.rawAuthority != site.rawAuthority &&
                !(site.host == "linux.do" && url.host?.endsWith(".ldstatic.com") == true)) return null
            val path = url.rawPath ?: return null
            download.matchEntire(path)?.let { return it.groupValues[1] }
            val sha = original.matchEntire(path)?.groupValues?.get(1) ?: return null
            var number = BigInteger(sha, 16)
            val radix = BigInteger.valueOf(62)
            return buildString {
                do {
                    val (quotient, digit) = number.divideAndRemainder(radix)
                    append("0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"[digit.toInt()])
                    number = quotient
                } while (number.signum() != 0)
                reverse()
            }
        }

        @JvmStatic fun find(post: Post, account: String, source: String, baseUrl: String): ForumPhotoEdit? {
            if (!post.yours || !post.canEdit || post.isDeleted || account.isBlank() ||
                !account.equals(post.authorUsername, ignoreCase = true) || post.raw.isBlank()) return null
            val site = URI(baseUrl)
            val target = runCatching { URI(source) }.getOrNull() ?: return null
            if (target.host == null || target.scheme !in listOf("http", "https")) return null
            val id = uploadId(target, site)
            fun matches(url: String): Boolean {
                if (url.startsWith("upload://")) return id != null && short.matchEntire(url)?.groupValues?.get(1) == id
                val resolved = runCatching { site.resolve(url) }.getOrNull() ?: return false
                return resolved == target || (id != null && uploadId(resolved, site) == id)
            }

            val cooked = Jsoup.parseBodyFragment(post.cookedHtml).select("img").singleOrNull {
                DiscourseImageBridge.originalSource(it, baseUrl)?.let(::matches) == true
            } ?: return null
            if (cooked.closest("aside.quote, blockquote, pre, code") != null) return null

            // CommonMark 0.13 has no source spans. Probe the exact splice so code, escapes,
            // reference images and a second spelling of the same upload cannot fool a text search.
            val candidate = inline.findAll(post.raw).singleOrNull { matches(it.groupValues[2]) } ?: return null
            val marker = "upload://nativedoCandidate"
            if (marker in post.raw) return null
            val probe = post.raw.replaceRange(candidate.groups[2]!!.range, marker)
            var marked = false
            var duplicate = false
            parser.parse(probe).accept(object : AbstractVisitor() {
                override fun visit(image: Image) {
                    if (image.destination == marker) marked = true
                    else if (matches(image.destination)) duplicate = true
                    super.visit(image)
                }
            })
            return if (marked && !duplicate) ForumPhotoEdit(post.raw, candidate) else null
        }
    }
}
