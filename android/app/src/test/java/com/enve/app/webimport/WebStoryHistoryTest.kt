package com.enve.app.webimport

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebStoryHistoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun revision(href: String, at: Long, text: String = "Text $href at $at") = WebStoryChapterRevision(href, "Title $href", at, text)

    @Test
    fun retainKeepsNewestVersionsPerChapterWithinBookLimits() {
        val all = (1L..8L).map { revision("a.xhtml", it) } + (1L..3L).map { revision("b.xhtml", it) }
        val kept = WebStoryHistory.retain(all, WebStoryHistory.Limits(perChapter = 3, perBook = 5, maxChars = Long.MAX_VALUE))

        assertEquals(5, kept.size)
        assertEquals(listOf(8L, 7L, 6L), kept.filter { it.href == "a.xhtml" }.map { it.savedAt })
        assertEquals(listOf(3L, 2L), kept.filter { it.href == "b.xhtml" }.map { it.savedAt })
    }

    @Test
    fun retainDropsDuplicateTextAndRespectsCharacterBudget() {
        val all = listOf(
            revision("a.xhtml", 3, "same"),
            revision("a.xhtml", 2, "same"),
            revision("b.xhtml", 1, "x".repeat(50)),
        )
        val kept = WebStoryHistory.retain(all, WebStoryHistory.Limits(perChapter = 5, perBook = 10, maxChars = 20))

        assertEquals(listOf(revision("a.xhtml", 3, "same")), kept)
    }

    @Test
    fun recordsAndReadsBoundedHistory() = runBlocking {
        val history = WebStoryHistory(folder.newFolder("history"), WebStoryHistory.Limits(perChapter = 2))
        history.record("book-1", listOf(revision("a.xhtml", 1)))
        history.record("book-1", listOf(revision("a.xhtml", 2)))
        history.record("book-1", listOf(revision("a.xhtml", 3)))

        assertEquals(listOf(3L, 2L), history.revisions("book-1").map { it.savedAt })
        assertTrue(history.revisions("book-2").isEmpty())
        assertTrue(history.revisions("../book-1").isEmpty())
    }

    @Test
    fun readableKeepsParagraphBreaks() {
        val text = WebStoryHistory.readable("<html><body><h2>Chapter</h2><p>First  line.</p><p>Second.</p></body></html>")

        assertEquals("Chapter\n\nFirst line.\n\nSecond.", text)
    }

    @Test
    fun sampleStartsNearTheFirstDifference() {
        val shared = "word ".repeat(100)
        val (before, after) = WebStoryRevisionPreview.sample(shared + "old ending", shared + "new ending")

        assertTrue(before.endsWith("old ending"))
        assertTrue(after.endsWith("new ending"))
        assertTrue(before.length < shared.length)
    }
}
