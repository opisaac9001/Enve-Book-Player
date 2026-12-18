package com.enve.app.ui.screens.reader

import com.enve.app.viewmodel.ChapterMark
import com.enve.app.viewmodel.PageMark
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.model.VocabEntry
import com.enve.core.listeningposition.ListeningPositionPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class ReaderNotebookTest {
    private val chapters = listOf(ChapterMark(0f, "One"), ChapterMark(0.5f, "Two"))

    private fun mark(
        id: String,
        kind: AnnotationKind = AnnotationKind.HIGHLIGHT,
        position: Double? = null,
        chapter: String? = null,
        color: String = "#FFF59D",
        text: String = "passage $id",
        note: String = "",
        media: AnnotationMedia = AnnotationMedia.EPUB,
        createdAt: Long = 1L,
        locator: String? = null,
    ) = ReaderAnnotation(
        id = id,
        bookId = "book",
        kind = kind.name,
        media = media.name,
        colorHex = color,
        totalProgression = position,
        chapterId = chapter,
        selectedText = text,
        note = note,
        createdAt = createdAt,
        locatorJson = locator,
    )

    private fun word(id: String, position: Double, locator: String? = "{}", chapter: String? = null) = VocabEntry(
        id = id,
        bookStableId = "book",
        word = "lugubrious",
        sentence = "A lugubrious tune.",
        locator = locator,
        position = position,
        chapterTitle = chapter,
        definitionSnapshot = "mournful\nmore senses",
        lookedUpAt = 5L,
    )

    @Test
    fun entriesFollowReadingOrderAcrossMarksWordsAndVoiceNotes() {
        val voice = VoiceNote("v", "|book", "v.m4a", 4_000, 9L, position = 0.4)
        val items = ReaderNotebook.build(
            annotations = listOf(mark("late", position = 0.9), mark("early", position = 0.1), mark("chaptered", chapter = "Two")),
            words = listOf(word("w", 0.3)),
            voices = listOf(voice),
            chapters = chapters,
        )

        assertEquals(listOf("early", "w", "v", "chaptered", "late"), items.map { it.id })
        assertEquals(0.5, items.first { it.id == "chaptered" }.position!!, 1e-6)
    }

    @Test
    fun locatorProgressionIsUsedWhenTheAnnotationHasNoStoredPosition() {
        val locator = """{"href":"ch1.xhtml","locations":{"progression":0.5,"totalProgression":0.42}}"""
        val item = ReaderNotebook.build(listOf(mark("a", locator = locator)), emptyList(), emptyList(), emptyList()).single()

        assertEquals(0.42, item.position!!, 1e-9)
    }

    @Test
    fun kindsSeparateBookmarksClipsAndNotes() {
        val items = ReaderNotebook.build(
            annotations = listOf(
                mark("b", kind = AnnotationKind.BOOKMARK, position = 0.1),
                mark("c", media = AnnotationMedia.AUDIOBOOK, position = 0.2),
                mark("n", kind = AnnotationKind.NOTE, position = 0.3, color = "#90CAF9"),
                mark("h", position = 0.4, note = "why?"),
            ),
            words = emptyList(),
            voices = emptyList(),
            chapters = emptyList(),
        )

        assertEquals(
            listOf(NotebookKind.BOOKMARK, NotebookKind.CLIP, NotebookKind.NOTE, NotebookKind.HIGHLIGHT),
            items.map { it.kind },
        )
        assertEquals("", items[0].quote)
        assertNull(items[0].colorHex)
        assertEquals(listOf("n", "h"), ReaderNotebook.filter(items, NotebookKind.NOTE, null).map { it.id })
    }

    @Test
    fun meaningFilterMatchesColourIgnoringCaseAndKeepsPlainColoursUnnamed() {
        val items = ReaderNotebook.build(
            annotations = listOf(mark("q", position = 0.1, color = "#f8bbd0"), mark("old", position = 0.2, color = "#123456")),
            words = emptyList(),
            voices = emptyList(),
            chapters = emptyList(),
        )

        assertEquals(listOf("q"), ReaderNotebook.filter(items, null, "#F8BBD0").map { it.id })
        assertEquals("Question", ReaderNotebook.meaningFor("#f8bbd0", ReaderNotebook.defaultMeanings)?.label)
        assertNull(ReaderNotebook.meaningFor("#123456", ReaderNotebook.defaultMeanings))
    }

    @Test
    fun entriesPastTheReadingPositionAreAhead() {
        val items = ReaderNotebook.build(
            annotations = listOf(mark("now", position = 0.3), mark("next", chapter = "Two"), mark("unplaced")),
            words = emptyList(),
            voices = emptyList(),
            chapters = chapters,
        )
        val ahead = items.filter { ReaderNotebook.isAhead(it, 0.3) }.map { it.id }

        assertEquals(listOf("next"), ahead)
        assertFalse(ReaderNotebook.isAhead(items.first { it.id == "next" }, 0.55))
    }

    @Test
    fun recentInksPutTheLatestFirstWithoutDuplicates() {
        val recent = ReaderNotebook.rememberInk(listOf("#A5D6A7", "#FFF59D"), "#fff59d")

        assertEquals(listOf("#FFF59D", "#A5D6A7"), recent)
        assertEquals(
            listOf("#FFF59D", "#A5D6A7", "#90CAF9", "#F8BBD0"),
            ReaderNotebook.recentInks(recent, ReaderNotebook.defaultMeanings),
        )
        val capped = (1..10).fold(emptyList<String>()) { list, n -> ReaderNotebook.rememberInk(list, "#%06X".format(n)) }
        assertEquals(ReaderNotebook.MAX_RECENT_INKS, capped.size)
    }

    @Test
    fun pageReferencesPreferPrintedPagesAndFallBackToPercent() {
        val pages = listOf(PageMark(0f, "i"), PageMark(0.25f, "12"), PageMark(0.5f, "40"))

        assertEquals("p. 12", ReaderNotebook.pageReference(0.3, pages))
        assertEquals("p. 40", ReaderNotebook.pageReference(0.4995, pages))
        assertEquals("63%", ReaderNotebook.pageReference(0.63, emptyList()))
        assertNull(ReaderNotebook.pageReference(null, pages))
    }

    @Test
    fun positionLinksOpenTheSamePlaceInEnve() {
        val locator = """{"href":"text/ch2.xhtml","locations":{"progression":0.25,"totalProgression":0.6}}"""
        val item = ReaderNotebook.build(listOf(mark("a", locator = locator)), emptyList(), emptyList(), emptyList()).single()
        val link = ReaderNotebook.positionLink("Middlemarch", "George Eliot", item)

        assertNotNull(link)
        val data = URI(link).rawQuery.removePrefix("d=")
        val payload = ListeningPositionPayload.decode(String(java.util.Base64.getUrlDecoder().decode(data)))
        assertEquals("Middlemarch", payload.title)
        assertEquals(600_000L, payload.readingLocation?.progressionUnits)
        assertEquals("text/ch2.xhtml", payload.readingLocation?.href)
        assertEquals(250_000L, payload.readingLocation?.resourceProgressionUnits)
    }

    @Test
    fun studyPacketGroupsByChapterWithReferencesAndOnlyListedRecordings() {
        val voice = VoiceNote("v", "|book", "v.m4a", 4_000, 9L, position = 0.6, chapter = "Two", quote = "said nothing")
        val items = ReaderNotebook.build(
            annotations = listOf(
                mark("h", position = 0.1, chapter = "One", color = "#F8BBD0", text = "Who is she?", note = "Check later"),
            ),
            words = listOf(word("w", 0.2, chapter = "One")),
            voices = listOf(voice),
            chapters = chapters,
        )
        val packet = ReaderNotebook.studyPacket(
            title = "Middlemarch",
            author = "George Eliot",
            items = items,
            meanings = ReaderNotebook.defaultMeanings,
            pageMarks = listOf(PageMark(0f, "1"), PageMark(0.55f, "200")),
            recordings = mapOf("v" to "Voice note 1.m4a"),
        )

        assertTrue(packet.startsWith("Middlemarch\nGeorge Eliot\n"))
        assertTrue(packet.indexOf("## One") < packet.indexOf("## Two"))
        assertTrue("Highlight · Question · p. 1" in packet)
        assertTrue("“Who is she?”" in packet)
        assertTrue("Note: Check later" in packet)
        assertTrue("lugubrious — mournful" in packet)
        assertFalse("more senses" in packet)
        assertTrue("Voice note · p. 200" in packet)
        assertTrue("Recording: Voice note 1.m4a" in packet)
        assertTrue("Open in Enve: https://envemedia.com/position/?d=" in packet)
    }

    @Test
    fun trailsTouchEitherEndsBook() {
        val here = TrailEnd("book", "conn", "A", null, "x", 0.1)
        val there = TrailEnd("other", null, "B", null, "y", 0.2)
        val trail = PassageTrail("t", here, there, 1L)

        assertTrue(trail.touches(notebookBookKey("book", "conn")))
        assertTrue(trail.touches(notebookBookKey("other", null)))
        assertFalse(trail.touches(notebookBookKey("book", null)))
    }
}
