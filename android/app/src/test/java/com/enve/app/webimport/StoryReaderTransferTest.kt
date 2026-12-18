package com.enve.app.webimport

import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.ReaderAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryReaderTransferTest {
    private val id = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val paths = StorySectionPaths(mapOf("OEBPS/chapter 1.xhtml" to "1001", "OEBPS/chapter2.xhtml" to "1002"))

    private fun mark(
        kind: String = "highlight",
        chapter: String = "1002",
        quote: String = "the bell",
        modified: Long = 2_000L,
    ) = StoryMark(
        id = id, kind = kind, chapter = chapter, fraction = 0.25, percent = 0.6,
        quote = quote, before = "rang ", after = " twice", note = "remember", title = "Two",
        color = "#A5D6A7", modified = modified,
    )

    @Test
    fun sectionPathsMatchReadiumHrefs() {
        assertEquals("1001", paths.section("/OEBPS/chapter%201.xhtml#p3"))
        assertEquals("OEBPS/chapter2.xhtml", paths.href("1002"))
        assertThrows(StoryTransferException::class.java) { paths.section("OEBPS/missing.xhtml") }
        assertThrows(StoryTransferException::class.java) { paths.href("c9") }
    }

    @Test
    fun locatorRoundTripsThroughStoryPosition() {
        val position = storyPosition(storyLocator("OEBPS/chapter2.xhtml", mark()))!!
        assertEquals("OEBPS/chapter2.xhtml", position.href)
        assertEquals(0.25, position.fraction, 0.0)
        assertEquals(0.6, position.percent!!, 0.0)
        assertEquals("the bell", position.quote)
        assertEquals("rang ", position.before)
        assertEquals(" twice", position.after)
    }

    @Test
    fun newMarkBecomesDirtyAnnotationAndExportsBack() {
        val row = mergedAnnotation(mark(), "local-abc", "OEBPS/chapter2.xhtml", null, 5_000L)!!
        assertEquals(id, row.id)
        assertEquals(AnnotationKind.HIGHLIGHT.name, row.kind)
        assertEquals("#A5D6A7", row.colorHex)
        assertEquals("remember", row.note)
        assertEquals(2_000L, row.updatedAt)
        assertTrue(row.syncDirty)

        val exported = row.storyMark(paths)
        assertEquals(mark(), exported)
    }

    @Test
    fun newerLocalAndDeletedRowsAreKept() {
        val local = ReaderAnnotation(id = id, bookId = "local-abc", updatedAt = 9_000L)
        assertNull(mergedAnnotation(mark(), "local-abc", "OEBPS/chapter2.xhtml", local, 10_000L))
        val deleted = local.copy(updatedAt = 3_000L, deletedAt = 3_000L)
        assertNull(mergedAnnotation(mark(), "local-abc", "OEBPS/chapter2.xhtml", deleted, 10_000L))
    }

    @Test
    fun unchangedAnchorKeepsNativeLocatorAndSyncState() {
        val first = mergedAnnotation(mark(), "local-abc", "OEBPS/chapter2.xhtml", null, 5_000L)!!
            .copy(cssSelector = "#p4", syncDirty = false)
        assertNull(mergedAnnotation(mark(), "local-abc", "OEBPS/chapter2.xhtml", first, 5_000L))
        val moved = mergedAnnotation(mark(quote = "the gong", modified = 3_000L), "local-abc", "OEBPS/chapter2.xhtml", first, 5_000L)!!
        assertNull(moved.cssSelector)
        assertEquals("the gong", moved.selectedText)
        assertTrue(moved.syncDirty)
    }

    @Test
    fun idsAreCanonicalLowercaseUuids() {
        assertEquals(id, canonicalUuid(id.uppercase()))
        assertNull(canonicalUuid("1-2-3-4-5"))
        assertEquals(portableId("legacy"), portableId("legacy"))
        assertEquals(portableId("legacy"), canonicalUuid(portableId("legacy")))
    }
}
