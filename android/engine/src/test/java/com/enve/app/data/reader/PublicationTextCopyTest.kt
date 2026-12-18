package com.enve.app.data.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicationTextCopyTest {
    private val readingOrder = listOf("cover.xhtml", "ch1.xhtml", "ch2.xhtml", "ch3.xhtml", "notes.xhtml")

    @Test
    fun chaptersFollowTheReadingOrderAndCollapseSharedSections() {
        val chapters = PublicationTextCopy.chapters(
            readingOrder,
            listOf(
                TocLine("ch1.xhtml", "  One\n  Begins ", 0),
                TocLine("ch1.xhtml#part-2", "One, part two", 1),
                TocLine("missing.xhtml", "Unknown", 0),
                TocLine("ch3.xhtml#start", "Three", 0),
                TocLine("ch2.xhtml", "Two out of order", 0),
                TocLine("notes.xhtml", "Notes", 0),
            ),
        )
        assertEquals(
            listOf(CopyChapter("One Begins", 1, 0), CopyChapter("Three", 3, 0), CopyChapter("Notes", 4, 0)),
            chapters,
        )
    }

    @Test
    fun chapterRangesAreInclusive() {
        val chapters = listOf(CopyChapter("One", 1, 0), CopyChapter("Two", 2, 0), CopyChapter("Three", 3, 0))
        assertEquals(1 until 2, PublicationTextCopy.sections(chapters, 0, 0, sectionCount = 5))
        assertEquals(1 until 3, PublicationTextCopy.sections(chapters, 0, 1, sectionCount = 5))
        assertEquals(2 until 5, PublicationTextCopy.sections(chapters, 1, 2, sectionCount = 5))
    }

    @Test
    fun invalidChapterRangesAreRejected() {
        val chapters = listOf(CopyChapter("One", 1, 0), CopyChapter("Two", 2, 0))
        assertThrows(IllegalArgumentException::class.java) { PublicationTextCopy.sections(chapters, 1, 0, 3) }
        assertThrows(IllegalArgumentException::class.java) { PublicationTextCopy.sections(chapters, 0, 2, 3) }
        assertThrows(IllegalArgumentException::class.java) { PublicationTextCopy.sections(emptyList(), 0, 0, 3) }
    }

    @Test
    fun plainTextKeepsParagraphsAndLineBreaks() {
        val html = """
            <html><head><title>Ignored</title></head><body>
              <h1>Chapter   One</h1>
              <p>First <em>line</em><br/>second line</p>
              <div><p>Nested&nbsp; paragraph.</p></div>
              <p>   </p>
              <p>Last.</p>
            </body></html>
        """.trimIndent()
        assertEquals(
            "Chapter One\n\nFirst line\nsecond line\n\nNested paragraph.\n\nLast.",
            PublicationTextCopy.plainText(html),
        )
    }
}
