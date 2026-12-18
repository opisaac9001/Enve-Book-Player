package com.enve.app.webimport

import com.enve.app.webimport.WebStoryImportException.Reason
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

class RoyalRoadSourceTest {
    private val fiction = "https://www.royalroad.com/fiction/77/the-long-road".toHttpUrl()

    private fun page(entries: String) = Jsoup.parse(
        "<html><body><script>\nwindow.fictionId = 77;\nwindow.chapters = [$entries];\n</script></body></html>",
        fiction.toString(),
    )

    private fun entry(id: Long, fictionId: Long = 77, extra: String = "") =
        """{"id":$id,"title":"Chapter $id","url":"/fiction/$fictionId/the-long-road/chapter/$id/part","date":"2026-11-01T08:00:00Z"$extra}"""

    @Test
    fun chapterScriptKeepsOrderAndSkipsLockedChapters() {
        val chapters = RoyalRoadSource.chapters(page(listOf(entry(5), entry(3), entry(9, extra = ",\"isUnlocked\":false")).joinToString(",")), fiction, "77")
        assertEquals(listOf("5", "3"), chapters?.map { it.sourceId })
        assertEquals("https://www.royalroad.com/fiction/77/the-long-road/chapter/3/part", chapters?.get(1)?.url.toString())
        assertEquals(Instant.parse("2026-11-01T08:00:00Z").toEpochMilli(), chapters?.first()?.publishedAt)
    }

    @Test
    fun inconsistentChapterScriptsAreRejected() {
        val broken = listOf(
            listOf(entry(5), entry(6, fictionId = 78)),
            listOf(entry(5), entry(5)),
            listOf(entry(5).replace("\"id\":5", "\"id\":6")),
            listOf(entry(5).replace("/fiction/77", "https://evil.example/fiction/77")),
            listOf(entry(5).replace("\"title\":\"Chapter 5\"", "\"title\":\"  \"")),
        )
        for (entries in broken) {
            val error = assertThrows(WebStoryImportException::class.java) { RoyalRoadSource.chapters(page(entries.joinToString(",")), fiction, "77") }
            assertEquals(entries.toString(), Reason.INDEX_INCOMPLETE, error.reason)
        }
        assertNull(RoyalRoadSource.chapters(Jsoup.parse("<html><body></body></html>", fiction.toString()), fiction, "77"))
    }

    @Test
    fun chapterPageMustMatchItsAddressAndCanonicalLink() {
        val url = "https://www.royalroad.com/fiction/77/x/chapter/5/part".toHttpUrl()
        fun doc(canonical: String) = Jsoup.parse(
            "<html><head><link rel=\"canonical\" href=\"$canonical\"></head><body><div class=\"chapter-content\"><p>Text</p></div></body></html>",
            url.toString(),
        )
        RoyalRoadSource.verifyChapter(doc(url.toString()), url, "77", "5")
        val wrongChapter = assertThrows(WebStoryImportException::class.java) {
            RoyalRoadSource.verifyChapter(doc("https://www.royalroad.com/fiction/77/x/chapter/6/part"), url, "77", "5")
        }
        assertEquals(Reason.CHAPTER_MISMATCH, wrongChapter.reason)
        val wrongFiction = assertThrows(WebStoryImportException::class.java) {
            RoyalRoadSource.verifyChapter(doc(url.toString()), url, "78", "5")
        }
        assertEquals(Reason.CHAPTER_MISMATCH, wrongFiction.reason)
    }

    @Test
    fun syndicationFeedIsReadOldestFirstAndValidated() {
        val feedUrl = RoyalRoadSource.feedUrl(fiction, "77")
        assertEquals("https://www.royalroad.com/syndication/77", feedUrl.toString())
        fun feed(link: String = "https://www.royalroad.com/syndication/77", guid: String = "11") = """
            <?xml version="1.0"?><rss version="2.0"><channel><title>The Long Road</title><link>$link</link>
            <item><title>The Long Road - Dawn</title><link>https://www.royalroad.com/fiction/chapter/11</link><guid>$guid</guid>
            <pubDate>Wed, 02 Dec 2026 10:00:00 GMT</pubDate></item>
            <item><title>The Long Road - Night</title><link>https://www.royalroad.com/fiction/77/x/chapter/10/night</link><guid>10</guid>
            <pubDate>Tue, 01 Dec 2026 10:00:00 GMT</pubDate></item>
            </channel></rss>
        """.trimIndent()

        val items = RoyalRoadSource.parseFeed(feed(), feedUrl, "77")
        assertEquals(listOf("10", "11"), items.map { it.id })
        assertEquals(listOf("Night", "Dawn"), items.map { it.title })

        listOf(feed(link = "https://www.royalroad.com/syndication/78"), feed(guid = "12")).forEach { xml ->
            val error = assertThrows(WebStoryImportException::class.java) { RoyalRoadSource.parseFeed(xml, feedUrl, "77") }
            assertEquals(Reason.FEED_UNREADABLE, error.reason)
        }
    }

    @Test
    fun routeAcceptsOnlyRoyalRoadFictionPaths() {
        assertEquals(RoyalRoadSource.Route("77", "5"), RoyalRoadSource.route("https://royalroad.com/fiction/77/x/chapter/5/part".toHttpUrl()))
        assertEquals(RoyalRoadSource.Route("77", null), RoyalRoadSource.route(fiction))
        assertNull(RoyalRoadSource.route("https://royalroad.com.evil.example/fiction/77".toHttpUrl()))
        assertNull(RoyalRoadSource.route("https://www.royalroad.com/fiction/77/x/reviews/more".toHttpUrl()))
        assertNull(RoyalRoadSource.route("https://www.royalroad.com/fiction/0".toHttpUrl()))
    }
}
