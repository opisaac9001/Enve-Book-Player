package com.enve.app.data.librarian

import com.enve.core.data.model.Chapter
import com.enve.engine.playback.ReadAloudLyricLine
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class StorySnapshotTest {
    private val book = EbookContext(
        EbookContextManifest("book", BookContextStatus.READY, 1, 1, 3),
        listOf("June met Otto.", "June left. A stranger came. June returned.", "Later secret.").mapIndexed { i, text ->
            EbookContextChunk("$i", "book", "Part $i", "$i.xhtml", i, i / 3.0, (i + 1) / 3.0, text)
        },
    )

    @Test fun onlyKnownFactsReachTheGuide() {
        val anchor = LibrarianReadingAnchor("1.xhtml", "A stranger")
        val story = StorySnapshot.reading(book, anchor, 1.0)
        assertEquals("Part 0", story.lastChapter)
        assertEquals("June met Otto. June left.", story.passage)
        assertFalse(story.toString().contains("stranger"))
        assertFalse(story.toString().contains("secret"))
        assertEquals(1, StorySnapshot.reading(book, anchor.copy(highlight = "June"), 1.0).sections.size)
        assertTrue(StorySnapshot.reading(book, anchor.copy(href = "other"), 1.0).sections.isEmpty())
        assertEquals(1, StorySnapshot.reading(book, null, 0.5).sections.size)
    }

    @Test fun partiallyHeardSentencesAndUpcomingTitlesAreExcluded() {
        val lines = (0..9).map { ReadAloudLyricLine("$it", "Line $it.", it, it * 1000L, it * 1000L + 1000) }
        val chapters = listOf(Chapter(0, "Start", 0, 4), Chapter(1, "Next", 4, 9), Chapter(2, "Final", 9, 10))
        val story = StorySnapshot.listening(lines, chapters, 8550)
        assertEquals("Start", story.lastChapter)
        assertEquals("Line 2. Line 3. Line 4. Line 5. Line 6. Line 7.", story.passage)
        assertFalse(story.toString().contains("Line 8"))
        assertFalse(story.toString().contains("Final"))
    }

    @Test fun rewindHidesLaterTurnsAndPreservesLegacyHistory() {
        val legacy = Json.decodeFromString<LibrarianMessage>("""{"role":"USER","text":"unknown position"}""")
        val turns = listOf(legacy, legacy.copy(progress = 0.2), legacy.copy(progress = 0.8))
        assertEquals(listOf(turns[1]), turns.visibleThrough(0.2))
        assertTrue(turns.visibleThrough(0.0).isEmpty())
        assertEquals(turns, turns.visibleThrough(1.0))
    }
}
