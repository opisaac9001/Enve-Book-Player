package com.enve.app.webimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebArticleRefreshTest {
    private val mark = StoryMark("m1", "highlight", "c1", 0.5, 0.25, "Second", "", "", "note", "", "yellow", 5)
    private val story = PortableStory(
        id = "book:00000000-0000-4000-8000-000000000001",
        title = "Article",
        author = "",
        chapters = listOf(StorySection("c1", "Article", "First paragraph.\n\nSecond paragraph.", null, false)),
        follow = null,
        marks = listOf(mark),
        rules = emptyList(),
        modified = 10,
        cover = null,
        source = "https://example.com/post",
    )

    @Test
    fun unchangedArticleOffersNothing() {
        assertEquals(WebArticleRefresh.Unchanged, WebArticleRefresh.compare(story, "First  paragraph.\n\n\nSecond paragraph.\n"))
    }

    @Test
    fun rewrittenOrShortenedArticleIsBlocked() {
        assertTrue(WebArticleRefresh.compare(story, "First paragraph.\n\nSecond paragraph, revised.") is WebArticleRefresh.Blocked)
        assertTrue(WebArticleRefresh.compare(story, "First paragraph.") is WebArticleRefresh.Blocked)
        assertTrue(WebArticleRefresh.compare(story, "First paragraph.\n\nSecond paragraph. More") is WebArticleRefresh.Blocked)
    }

    @Test
    fun appendedParagraphsBecomeNewChapterKeepingMarks() {
        val result = WebArticleRefresh.compare(story, "First paragraph.\n\nSecond paragraph.\n\nThird.\n\nFourth.") as WebArticleRefresh.Append
        assertEquals(2, result.paragraphs)
        assertEquals(story.chapters, result.updated.chapters.dropLast(1))
        assertEquals("Third.\n\nFourth.", result.updated.chapters.last().text)
        assertTrue(result.updated.chapters.last().id.startsWith("local-"))
        assertTrue(StoryBookIds.validSection(result.updated.chapters.last().id, followed = true))
        assertEquals(story.marks, result.updated.marks)
        assertEquals(story.id, result.updated.id)
        assertTrue(result.updated.modified > story.modified)
        val again = WebArticleRefresh.compare(story, "First paragraph.\n\nSecond paragraph.\n\nThird.\n\nFourth.") as WebArticleRefresh.Append
        assertEquals(result.updated.chapters.last().id, again.updated.chapters.last().id)
    }

    @Test
    fun repeatRefreshJoinsAppendedChapters() {
        val first = (WebArticleRefresh.compare(story, "First paragraph.\n\nSecond paragraph.\n\nThird.") as WebArticleRefresh.Append).updated
        assertEquals(WebArticleRefresh.Unchanged, WebArticleRefresh.compare(first, "First paragraph.\n\nSecond paragraph.\n\nThird."))
        val second = WebArticleRefresh.compare(first, "First paragraph.\n\nSecond paragraph.\n\nThird.\n\nFourth.") as WebArticleRefresh.Append
        assertEquals(1, second.paragraphs)
        assertEquals("Fourth.", second.updated.chapters.last().text)
        assertEquals(3, second.updated.chapters.map { it.id }.toSet().size)
    }

    @Test
    fun onlyOrdinaryWebImportsAreEligible() {
        assertEquals("example.com", WebArticleRefresh.source(story)?.host)
        assertNull(WebArticleRefresh.source(story.copy(source = null)))
        assertNull(WebArticleRefresh.source(story.copy(source = "file:///tmp/a")))
        assertNull(WebArticleRefresh.source(story.copy(follow = StorySubscription("feed", "https://example.com", null, false, "", emptyList()))))
    }
}
