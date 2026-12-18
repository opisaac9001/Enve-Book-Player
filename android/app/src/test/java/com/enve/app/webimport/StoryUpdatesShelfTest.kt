package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFeedPost
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoryUpdatesShelfTest {

    private val serial = WebStoryFollow(
        bookId = "b",
        kind = WebStoryFollowKind.ROYAL_ROAD,
        title = "Serial",
        sourceUrl = "https://example.com/fiction/1",
        newChapters = 2,
        unreadHrefs = listOf("c3.xhtml", "c4.xhtml"),
    )

    @Test
    fun nextUnreadTitleUsesTheFirstUnreadChapterOnly() {
        val titles = mapOf("c3.xhtml" to "  Three  ", "c4.xhtml" to "Four")
        assertEquals("Three", serial.nextUnreadTitle(titles))
    }

    @Test
    fun nextUnreadTitleIsMissingWithoutALocalTitle() {
        assertNull(serial.nextUnreadTitle(emptyMap()))
        assertNull(serial.nextUnreadTitle(mapOf("c3.xhtml" to " ")))
        assertNull(serial.copy(newChapters = 0, unreadHrefs = emptyList()).nextUnreadTitle(mapOf("c3.xhtml" to "Three")))
    }

    @Test
    fun nextUnreadTitlePrefersPendingFeedPosts() {
        val feed = serial.copy(
            kind = WebStoryFollowKind.FEED,
            pendingPosts = listOf(WebStoryFeedPost("p1", "First post", "https://example.com/p1"), WebStoryFeedPost("p2", "Second", "https://example.com/p2")),
        )
        assertEquals("First post", feed.nextUnreadTitle(emptyMap()))
    }
}
