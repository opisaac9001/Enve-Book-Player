package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.webimport.WebStoryImportException.Reason
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.TimeUnit

class WebFeedsTest {
    private val base = "https://blog.example/".toHttpUrl()
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val day = TimeUnit.DAYS.toMillis(1)

    @Test
    fun rssAtomAndRdfItemsAreRead() {
        val rss = """<?xml version="1.0"?><rss version="2.0"><channel><title>Notes</title>
            <item><title>Second &amp; last</title><link>/posts/2#top</link><guid>post-2</guid><pubDate>Wed, 02 Dec 2026 10:00:00 GMT</pubDate></item>
            <item><title>No link</title><guid>x</guid></item>
            <item><title>First</title><link>https://user:pw@blog.example/posts/1</link></item>
            </channel></rss>"""
        val items = WebFeeds.parse(rss, base)
        assertEquals(listOf("Second & last"), items.map { it.title })
        assertEquals("https://blog.example/posts/2", items.single().link.toString())
        assertEquals("post-2", items.single().id)
        assertEquals(Instant.parse("2026-12-02T10:00:00Z").toEpochMilli(), items.single().publishedAt)

        val atom = """<feed xmlns="http://www.w3.org/2005/Atom"><title>Notes</title>
            <entry><title type="html">&lt;b&gt;Bold&lt;/b&gt; entry</title><link rel="replies" href="/c/1"/><link rel="alternate" href="/posts/9"/>
            <id>tag:blog.example,2026:9</id><updated>2026-12-03T08:00:00+01:00</updated></entry></feed>"""
        val entry = WebFeeds.parse(atom, base).single()
        assertEquals("Bold entry", entry.title)
        assertEquals("https://blog.example/posts/9", entry.link.toString())
        assertEquals(Instant.parse("2026-12-03T07:00:00Z").toEpochMilli(), entry.publishedAt)

        val rdf = """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns="http://purl.org/rss/1.0/">
            <item><title>Rdf</title><link>https://blog.example/r</link></item></rdf:RDF>"""
        assertEquals("https://blog.example/r", WebFeeds.parse(rdf, base).single().id)

        val error = assertThrows(WebStoryImportException::class.java) { WebFeeds.parse("<html><body>Nope</body></html>", base) }
        assertEquals(Reason.FEED_UNREADABLE, error.reason)
    }

    @Test
    fun discoverySkipsCommentFeedsAndCredentials() {
        val doc = Jsoup.parse(
            """<html><head>
            <link rel="alternate" type="application/rss+xml" title="Comments Feed" href="/comments/feed">
            <link rel="alternate" type="text/html" href="/other">
            <link rel="alternate" type="application/atom+xml" href="https://user:pw@blog.example/feed">
            <link rel="alternate" type="application/atom+xml" title="Posts" href="/atom.xml">
            </head></html>""",
            base.toString(),
        )
        assertEquals("https://blog.example/atom.xml", WebFeeds.discover(doc).toString())
        assertNull(WebFeeds.discover(Jsoup.parse("<html></html>", base.toString())))
    }

    @Test
    fun threadmarkFeedYieldsPostIds() {
        val xml = """<rss version="2.0"><channel>
            <item><title>Part 2</title><link>https://forums.spacebattles.com/threads/x.1/post-222</link><guid>https://forums.spacebattles.com/posts/222/</guid>
            <pubDate>Wed, 02 Dec 2026 10:00:00 +0000</pubDate></item>
            <item><title>Part 1</title><link>https://forums.spacebattles.com/threads/x.1/#post-111</link></item>
            <item><title>Not a post</title><link>https://forums.spacebattles.com/threads/x.1/</link></item>
            </channel></rss>"""
        val marks = WebFeeds.threadmarks(xml, "https://forums.spacebattles.com/threads/x.1/threadmarks.rss".toHttpUrl())
        assertEquals(listOf("post-222", "post-111"), marks.map { it.postId })
    }

    @Test
    fun keysAreStableCompactAndDistinct() {
        val key = WebFeeds.key("https://blog.example/posts/1")
        assertEquals(key, WebFeeds.key("https://blog.example/posts/1"))
        assertNotEquals(key, WebFeeds.key("https://blog.example/posts/2"))
        assertTrue(Regex("[a-z0-9]{1,32}").matches(key))
    }

    @Test
    fun scheduleFollowsThePublishingPaceAndBacksOffOnFailure() {
        val now = Instant.parse("2026-12-11T00:00:00Z").toEpochMilli()
        val pace = WebStoryCheckSchedule.pace(listOf(now - 2 * day, now - 4 * day, now - 6 * day, now - 2 * day))
        assertEquals(WebStoryCheckSchedule.Pace(now - 2 * day, 2 * day), pace)
        assertEquals(WebStoryCheckSchedule.Pace(null, null), WebStoryCheckSchedule.pace(emptyList()))

        assertEquals(12 * hour, WebStoryCheckSchedule.nextDelay(now, null, null, failures = 0))
        assertEquals(12 * hour, WebStoryCheckSchedule.nextDelay(now, now + day, hour, failures = 0))
        assertEquals(3 * hour, WebStoryCheckSchedule.nextDelay(now, now - hour, hour, failures = 0))
        assertEquals(day, WebStoryCheckSchedule.nextDelay(now, now - day, 4 * day, failures = 0))
        assertEquals(30 * day, WebStoryCheckSchedule.nextDelay(now, now - 365 * day, null, failures = 0))
        assertEquals(listOf(hour, 2 * hour, 4 * hour, 8 * hour, 16 * hour, day, day), (1..7).map { WebStoryCheckSchedule.nextDelay(now, null, null, it) })

        val follow = WebStoryFollow("local-1", WebStoryFollowKind.ROYAL_ROAD, "Story", "https://www.royalroad.com/fiction/1")
        assertTrue(WebStoryCheckSchedule.isDue(follow, now))
        val failed = WebStoryCheckSchedule.failed(WebStoryCheckSchedule.failed(follow, "Down", now), "Down", now)
        assertEquals(2, failed.failures)
        assertEquals(now + 2 * hour, failed.nextAt)
        assertFalse(WebStoryCheckSchedule.isDue(failed, now + hour))
        val recovered = WebStoryCheckSchedule.succeeded(failed, now, pace)
        assertEquals(0, recovered.failures)
        assertNull(recovered.error)
        assertEquals(now + 12 * hour, recovered.nextAt)
        assertFalse(WebStoryCheckSchedule.isDue(follow.copy(autoCheck = false), now))
        assertFalse(WebStoryCheckSchedule.isDue(follow.copy(locked = true), now))
        assertNull(WebStoryCheckSchedule.succeeded(follow.copy(locked = true), now).nextAt)
    }
}
