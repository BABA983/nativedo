package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.web.DiscourseLinks
import io.github.baba983.nativedo.core.web.DiscourseTopicLink
import io.github.baba983.nativedo.core.web.parseSameOriginTopicLink
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class TopicCookedSemanticsTest {
    private val base = "https://linux.do/"

    private fun body(html: String) = Jsoup.parseBodyFragment(DiscoursePostBody.segments(html).single().html).body()

    @Test fun readerKeepsMediaOrderAndDownloadRestrictionsWithoutExposingStreamLinks() {
        val reader = ReaderMedia(base + "t/12/1")
        val html = reader.prepare("""
            <p>Before</p><video controlslist="NoDownload" poster="/private.png">
            <source src="/clip.mp4?private=1"></video><p>After</p>
            <audio><source src="sound.m4a"></audio><iframe src="/embed"></iframe>
            <a data-reader-media="0" href="/ordinary">ordinary</a>
        """, base)
        val body = Jsoup.parse(html).body()
        assertEquals(listOf("Before", "［播放视频］", "After", "［播放音频］", "［回原帖查看嵌入内容］", "ordinary"),
            body.children().eachText())
        assertEquals(3, body.select("a[data-reader-media]").size)
        assertFalse("private" in html || "sound" in html)
        val video = (reader.actions[0] as ReaderMedia.Action.Video).clip
        assertEquals(base + "clip.mp4?private=1", video.url)
        assertFalse(video.allowDownload)
        assertNull(video.cover)
        assertEquals(ReaderMedia.Action.Audio(base + "sound.m4a"), reader.actions[1])
        assertEquals(ReaderMedia.Action.Original, reader.actions[2])
    }

    @Test fun readerDropsConcealedAndInvalidMediaBeforeExtractingFallbackText() {
        val reader = ReaderMedia(base + "t/12/1")
        val html = reader.prepare("""
            <audio hidden src="/private.mp3">private</audio>
            <div class="spoiler"><video src="/private.mp4"></video></div>
            <details><summary>Fold</summary><audio src="/private.mp3"></audio>
            <video src="/private.mp4"><a href="/private">private</a></video></details>
            <audio src="javascript:private"></audio><video src="file:///private">private</video>
            <video src="https://private@example.com/clip"></video><object data="data:text/plain,private"></object>
        """, base)
        assertFalse("private" in html)
        assertTrue(reader.actions.isEmpty())
    }

    @Test
    fun videoDownloadPolicyBelongsToThePostEvenWhenTheSameUrlAppearsInATable() {
        val restricted = DiscourseImageBridge.prepare(body("<video controlslist='nofullscreen NoDownload' src='/clip.mp4'></video>").html(), base)
        val other = DiscourseImageBridge.prepare("<table><tr><td><video src='/clip.mp4'></video></td></tr></table>", base)
        val table = other.tableVideos.getValue(base + "clip.mp4")
        assertEquals(table.id, restricted.videos.single().id)
        assertTrue(table.allowDownload)
        assertFalse(restricted.videos.single().allowDownload)
    }

    @Test
    fun postLinksOnlyRouteWithinTheConfiguredOrigin() {
        for (path in listOf("t/101", "t/welcome/101")) {
            assertEquals(DiscourseTopicLink(101, 0), parseSameOriginTopicLink(base + path, base))
            assertEquals(DiscourseTopicLink(101, 3), parseSameOriginTopicLink("/$path/3?q=1#post", base))
        }
        assertEquals(99, DiscourseLinks.feedLink("/c/domestic/sub/99?order=views", base)?.category?.id)
        assertEquals(9001L, DiscourseLinks.chatLink("/chat/c/-/71/9001", base)?.messageId)
        for (origin in listOf("http://linux.do", "https://linux.do:444", "//linux.do.evil.test", "https://x@linux.do")) {
            assertNull(parseSameOriginTopicLink("$origin/t/101/3", base))
            assertNull(DiscourseLinks.feedLink("$origin/tag/原创", base))
            assertNull(DiscourseLinks.chatLink("$origin/chat/channel/71", base))
        }
    }

    @Test
    fun audioSplitsTextAndUnsafeEmbedsStayVisibleButInert() {
        val post = body("<p>before<br><audio src='/song.mp3'></audio><br>after</p>" +
            "<iframe src='/player/42' title='演示'></iframe><iframe src='/clip.mp4?v=2'></iframe>" +
            "<iframe src='javascript:alert(1)'></iframe><embed src='data:text/html,unsafe'><object></object>")
        assertEquals(listOf("before", "播放音频 · song.mp3", "after"), post.select("p").eachText())
        assertEquals("/song.mp3", post.select("a[data-post-audio]").single().attr("href"))
        assertEquals(listOf("/song.mp3", "/player/42"), post.select("a").eachAttr("href"))
        assertEquals("演示", post.select("a").last()!!.text())
        assertEquals("/clip.mp4?v=2", post.select("video").single().attr("src"))
        for (label in listOf("javascript:alert(1)", "data:text/html,unsafe", "没有可用链接")) {
            assertTrue(post.text().contains(label))
        }
    }

    @Test
    fun spoilerKeepsItsParagraphsMarkupAndConcealedMedia() {
        val post = body("<p>above</p><div class='spoiler'><p>secret <b>bold</b><img class='emoji' src='/e'></p>" +
            "<table><tr><td><img src='/hidden'></td></tr></table><video src='/clip'></video>" +
            "<p><a class='attachment' href='/secret.pdf'>secret.pdf</a></p></div><p>below</p>")
        assertEquals(listOf("above", "below"), post.select("body > p").eachText())
        assertEquals("bold", post.select("spoiler b").text())
        assertEquals(1, post.select("spoiler img.emoji").size)
        assertEquals(2, post.select("td img[data-spoiler],video[data-spoiler]").size)
        assertEquals("secret.pdf", post.select("spoiler .attachment").text())
    }

    @Test
    fun quoteLinksToFloorAndCodeKeepsWhitespace() {
        val post = body("<aside class='quote' data-post='23' data-topic='901'><div class='title'>" +
            "<img class='avatar' src='/face'>Alice:<span class='quote-controls'>ignore</span></div>" +
            "<blockquote>quoted</blockquote></aside><pre><code class='lang-kotlin'>a\n  b\n</code></pre>" +
            "<pre><code class='lang-auto'>plain</code></pre>")
        val source = post.select("blockquote cite a").single()
        assertEquals("Alice", source.text())
        assertEquals("/t/901/23", source.attr("href"))
        assertTrue(post.select("img").isEmpty())
        assertEquals("kotlin", post.select("pre")[0].attr("language"))
        assertEquals("a\n  b\n", post.select("code")[0].wholeText())
        assertFalse(post.select("pre")[1].hasAttr("language"))
    }

    @Test
    fun onlyMatchingBareLinksGiveWayToCards() {
        val post = body("<p><a href='/plain'>inline</a></p>" + (1..2).joinToString("") {
            "<p><a class='onebox' href='/page$it'>bare</a></p><aside class='onebox' data-onebox-src='/page$it'>" +
                "<header><a href='/publisher'>Publisher</a></header><h3>Title $it</h3><p>Description</p>" +
                "<img width='32' height='32' src='/icon'><img width='600' height='300' src='/banner$it'></aside>"
        })
        assertEquals(listOf("p", "blockquote", "blockquote"), post.children().map { it.tagName() })
        assertEquals("inline", post.child(0).text())
        for (i in 1..2) {
            val card = post.child(i)
            assertEquals("Publisher Title $i Description", card.text())
            assertEquals(listOf("/page$i", "/page$i"), card.select("a").eachAttr("href"))
            assertEquals("/banner$i", card.select("img").single().attr("src"))
        }
    }

    @Test
    fun downloadHintsOutrankLightboxesAndUnsortedSrcsetButNotOrdinaryNavigation() {
        val post = body("<a class='lightbox' href='/wrong'><img data-download-href='/file' src='/preview'></a>" +
            "<a class='lightbox' href='/wrong' data-download-href='/anchor'><img src='/preview'></a>" +
            "<img srcset='/wide 1600w, /small 640w' src='/preview'>" +
            "<a href='/destination'><img src='/picture'></a>")
        assertEquals(listOf("file", "anchor", "wide", "picture").map { base + it },
            post.select("img").map { DiscourseImageBridge.originalSource(it, base) })
    }

    @Test
    fun datesReadOnTheReadersOwnClock() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val now = java.time.ZonedDateTime.of(2026, 12, 23, 20, 0, 0, 0, zone).toInstant()
        fun said(attributes: String) = org.jsoup.Jsoup.parseBodyFragment(
            "<p><span class='discourse-local-date' $attributes>raw</span></p>").body()
            .also { DiscourseDates.localize(it, now, zone) }.text()
        assertEquals("今天 23:30", said("data-date='2026-12-23' data-time='15:30:00' data-timezone='UTC'"))
        assertEquals("the next day here", "明天 07:30",
            said("data-date='2026-12-23' data-time='18:30:00' data-timezone='America/New_York'"))
        assertEquals("昨天", said("data-date='2026-12-22' data-timezone='Asia/Shanghai'"))
        assertEquals("2027年1月2日 09:05", said("data-date='2027-01-02' data-time='09:05:00' data-timezone='Asia/Shanghai'"))
        assertEquals("a day is the author's own", "2027年1月2日 (Paris)", said("data-date='2027-01-02' data-timezone='Europe/Paris'"))
        assertEquals("2027年1月2日 02:05 (London)",
            said("data-date='2027-01-02' data-time='10:05:00' data-timezone='Asia/Shanghai' data-displayed-timezone='Europe/London'"))
        assertEquals("01/02 星期六", said("data-date='2027-01-02' data-timezone='Asia/Shanghai' data-format='MM/DD dddd'"))
        assertEquals("3 天", said("data-date='2026-12-26' data-time='20:00:00' data-timezone='Asia/Shanghai' data-countdown='true'"))
        assertEquals("日期已过", said("data-date='2026-12-01' data-countdown='true'"))
        assertEquals("the next time round", "2026年12月29日 20:00",
            said("data-date='2026-12-01' data-time='20:00:00' data-timezone='Asia/Shanghai' data-recurring='1.weeks'"))
        assertEquals("raw", said("data-date='soon'"))

        val range = org.jsoup.Jsoup.parseBodyFragment("<p>" +
            "<span class='discourse-local-date' data-range='from' data-date='2027-01-02' data-time='10:00:00' data-timezone='Asia/Shanghai'>a</span>→" +
            "<span class='discourse-local-date' data-range='to' data-date='2027-01-02' data-time='11:30:00' data-timezone='Asia/Shanghai'>b</span></p>").body()
        DiscourseDates.localize(range, now, zone)
        assertEquals("2027年1月2日 10:00→11:30", range.text())
    }
}
