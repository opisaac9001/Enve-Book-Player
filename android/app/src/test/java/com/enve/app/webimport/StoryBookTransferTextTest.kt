package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryBookTransferTextTest {
    @Test
    fun plainTextSurvivesEpubRoundTrip() {
        val text = "First <line> & more\nsecond line\n\n\n\nNext   paragraph\r\n"
        val document = WebStoryEpubWriter.chapterDocument("Title", StoryBookText.xhtml(text), "en", null)

        assertEquals("First <line> & more\nsecond line\n\nNext paragraph", StoryBookText.plain(document))
        assertEquals(StoryBookText.plain(document), StoryBookText.roundTrip(text))
        assertEquals(StoryBookText.roundTrip(text), StoryBookText.roundTrip(StoryBookText.roundTrip(text)))
    }

    @Test
    fun plainTextDropsHeadingAndSourceLink() {
        val document = WebStoryEpubWriter.chapterDocument(
            "Chapter 1",
            "<p>Body</p><blockquote><p>Quote</p></blockquote>",
            "en",
            "https://example.com/".toHttpUrl(),
        )

        assertEquals("Body\n\nQuote", StoryBookText.plain(document))
    }

    @Test
    fun digestTracksChapterContentOnly() {
        val base = listOf(Triple("1001", "One", "Text"))

        assertEquals(StoryBookText.digest(base), StoryBookText.digest(listOf(Triple("1001", "One", "Text"))))
        assertFalse(StoryBookText.digest(base) == StoryBookText.digest(listOf(Triple("1001", "One", "Text!"))))
        assertFalse(StoryBookText.digest(base) == StoryBookText.digest(listOf(Triple("1002", "One", "Text"))))
    }

    @Test
    fun followedIdsUseCanonicalSourceIdentity() {
        assertEquals(
            "royalroad:12345",
            StoryBookIds.followed(WebStoryFollowKind.ROYAL_ROAD, "https://www.royalroad.com/fiction/12345/some-story", null),
        )
        assertEquals(
            "forum:forums.spacebattles.com:998877",
            StoryBookIds.followed(WebStoryFollowKind.FORUM, "https://forums.spacebattles.com/threads/a-story.998877/reader/", null),
        )
        assertEquals(
            "feed:https://example.com/feed.xml",
            StoryBookIds.followed(WebStoryFollowKind.FEED, "https://example.com/", "https://example.com/feed.xml"),
        )
        assertNull(StoryBookIds.followed(WebStoryFollowKind.ROYAL_ROAD, "https://example.com/fiction/1", null))
    }

    @Test
    fun portableIdsAreValidated() {
        val uuid = "0f8fad5b-d9cb-469f-a165-70867728950e"

        assertEquals("book:$uuid", StoryBookIds.book(uuid.uppercase()))
        assertEquals(uuid, StoryBookIds.packageId("book:$uuid"))
        assertTrue(StoryBookIds.valid("book:$uuid"))
        assertTrue(StoryBookIds.valid("royalroad:42"))
        assertTrue(StoryBookIds.valid("forum:forums.sufficientvelocity.com:12"))
        assertTrue(StoryBookIds.valid("feed:https://example.com/feed.xml"))
        assertTrue(StoryBookIds.valid("still:abc-1"))
        assertFalse(StoryBookIds.valid("book:${uuid.uppercase()}"))
        assertFalse(StoryBookIds.valid("feed:https://user:pass@example.com/feed"))
        assertFalse(StoryBookIds.valid("royalroad:0"))
        assertFalse(StoryBookIds.valid("../escape"))
    }

    @Test
    fun followedSectionIdsMustBeSafe() {
        assertTrue(StoryBookIds.validSection("1001", followed = true))
        assertTrue(StoryBookIds.validSection("local-0f8fad5b-d9cb-469f-a165-70867728950e", followed = true))
        assertFalse(StoryBookIds.validSection("a/b", followed = true))
        assertTrue(StoryBookIds.validSection("remote chapter", followed = false))
        assertFalse(StoryBookIds.validSection("", followed = false))
    }

    @Test
    fun textSectionsKeepSavedIdsAndAvoidCollisions() {
        val hrefs = (0 until 4).map(WebStoryPackage::chapterHref)
        val saved = mapOf(hrefs[0] to "c3", hrefs[1] to "remote-b")

        assertEquals(listOf("c3", "remote-b", "c3-1", "c4"), StoryBookIds.textSections(hrefs, saved))
        assertEquals(listOf("c1", "c2", "c3", "c4"), StoryBookIds.textSections(hrefs, emptyMap()))
    }
}
