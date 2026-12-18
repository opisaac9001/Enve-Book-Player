package com.enve.app.ui.screens.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfBookNotesTest {
    private val blocks = listOf(
        PdfReflowBlock.Boundary(3),
        PdfReflowBlock.Paragraph(3, "The river bends north past the old mill."),
        PdfReflowBlock.Paragraph(3, "A refrain: the tide comes in."),
        PdfReflowBlock.Boundary(4),
        PdfReflowBlock.Paragraph(4, "A refrain: the tide comes in."),
        PdfReflowBlock.Paragraph(4, "Maps of the estu-\nary show three channels."),
        PdfReflowBlock.Boundary(9),
        PdfReflowBlock.Paragraph(9, "A refrain: the tide comes in."),
    )

    private fun highlight(page: Int, quote: String, placement: PdfMarkPlacement? = null, kept: Boolean = false) =
        PdfMark("id-$page", PdfMarkKind.HIGHLIGHT, page, quote, 1L, placement = placement, kept = kept)

    @Test
    fun uniqueQuoteNearItsPageMatches() {
        val mapping = PdfMarks.map(highlight(3, "The river bends north past the old mill."), blocks)
        assertEquals(PdfMarkMatch.MATCHED, mapping.match)
        assertEquals(1, mapping.block)
        assertFalse(mapping.needsReview)
    }

    @Test
    fun matchingIgnoresHyphenationAndSpacing() {
        val mapping = PdfMarks.map(highlight(4, "Maps of the estuary  show three channels."), blocks)
        assertEquals(PdfMarkMatch.MATCHED, mapping.match)
        assertEquals(5, mapping.block)
    }

    @Test
    fun repeatedTextAcrossNeighbouringPagesIsAmbiguous() {
        val mapping = PdfMarks.map(highlight(4, "A refrain: the tide comes in."), blocks)
        assertEquals(PdfMarkMatch.MATCHED, mapping.match)
        assertEquals(4, mapping.block)
        val offPage = PdfMarks.map(highlight(5, "A refrain: the tide comes in."), blocks)
        assertEquals(PdfMarkMatch.MATCHED, offPage.match)
        val between = PdfMarks.map(highlight(3, "A refrain: the tide comes in."), blocks)
        assertEquals(PdfMarkMatch.MATCHED, between.match)
        assertEquals(2, between.block)
    }

    @Test
    fun ambiguousWithoutAnAnchorMatchNeedsReview() {
        val mapping = PdfMarks.map(highlight(5, "the tide comes in"), blocks.filterNot { it.page == 5 } + PdfReflowBlock.Paragraph(6, "Again the tide comes in."))
        assertEquals(PdfMarkMatch.AMBIGUOUS, mapping.match)
        assertTrue(mapping.needsReview)
        assertEquals(listOf(4, 8), mapping.candidates)
    }

    @Test
    fun reviewedPlacementResolvesAmbiguity() {
        val extended = blocks + PdfReflowBlock.Paragraph(6, "Again the tide comes in.")
        val placement = PdfMarks.placement(extended, 8)
        val mapping = PdfMarks.map(highlight(5, "the tide comes in", placement), extended)
        assertEquals(PdfMarkMatch.MATCHED, mapping.match)
        assertEquals(8, mapping.block)
    }

    @Test
    fun missingTextIsUnmatchedUntilKept() {
        val mapping = PdfMarks.map(highlight(3, "Nothing like this appears anywhere"), blocks)
        assertEquals(PdfMarkMatch.UNMATCHED, mapping.match)
        assertTrue(mapping.needsReview)
        assertFalse(PdfMarks.map(highlight(3, "Nothing like this appears anywhere", kept = true), blocks).needsReview)
    }

    @Test
    fun bookmarksMapToPageBoundaries() {
        val bookmark = PdfMark("b", PdfMarkKind.BOOKMARK, 4, "", 1L)
        assertEquals(3, PdfMarks.map(bookmark, blocks).block)
        assertEquals(PdfMarkMatch.UNMATCHED, PdfMarks.map(bookmark.copy(page = 7), blocks).match)
    }

    @Test
    fun placementCountsParagraphsWithinThePage() {
        assertEquals(PdfMarkPlacement(4, 1), PdfMarks.placement(blocks, 5))
        assertEquals(5, PdfMarks.indexOf(blocks, PdfMarkPlacement(4, 1)))
    }

    @Test
    fun notesRoundTrip() {
        val notes = PdfBookNotes(
            direction = PdfDirectionChoice.RIGHT_TO_LEFT,
            marks = listOf(
                PdfMark("a", PdfMarkKind.BOOKMARK, 2, "", 10L),
                PdfMark("b", PdfMarkKind.HIGHLIGHT, 4, "Tab\there and \\ slash", 11L, PdfBand(0.1f, 0.2f, 0.9f, 0.3f), PdfMarkPlacement(4, 1), kept = false),
                PdfMark("c", PdfMarkKind.HIGHLIGHT, 6, "kept", 12L, kept = true),
            ),
            scans = listOf(PdfScanRange(0, 3, deskew = true, trim = false, recognize = true)),
        )
        assertEquals(notes, PdfMarks.decode(PdfMarks.encode(notes)))
    }

    @Test
    fun scanRangesUseTheLatestMatch() {
        val notes = PdfBookNotes(scans = listOf(PdfScanRange(0, 9, true, true, false), PdfScanRange(4, 5, false, true, false)))
        assertEquals(PdfScanRange(4, 5, false, true, false), notes.scanFor(4))
        assertEquals(PdfScanRange(0, 9, true, true, false), notes.scanFor(8))
        assertEquals(null, notes.scanFor(12))
    }

    @Test
    fun directionChoiceOverridesTheDocument() {
        assertTrue(PdfDirectionChoice.AUTO.rightToLeft(document = true))
        assertFalse(PdfDirectionChoice.LEFT_TO_RIGHT.rightToLeft(document = true))
        assertTrue(PdfDirectionChoice.RIGHT_TO_LEFT.rightToLeft(document = false))
    }
}
