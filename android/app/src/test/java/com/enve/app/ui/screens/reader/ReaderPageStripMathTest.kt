package com.enve.app.ui.screens.reader

import com.enve.app.viewmodel.ChapterMark
import com.enve.app.viewmodel.PageMark
import com.enve.core.data.model.ReaderAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPageStripMathTest {
    private val chapters = listOf(
        ChapterMark(0f, "Opening"),
        ChapterMark(0.25f, "The Harbor"),
        ChapterMark(0.5f, "Night Crossing"),
        ChapterMark(0.75f, "Landfall"),
    )
    private val printed = listOf(
        PageMark(0f, "[i]"),
        PageMark(0.01f, "ii"),
        PageMark(0.02f, "xii"),
        PageMark(0.05f, "1"),
        PageMark(0.06f, "2"),
    )

    private fun mark(id: String, at: Double, note: String = "") =
        ReaderAnnotation(id = id, bookId = "book", totalProgression = at, note = note)

    @Test
    fun liftingTheFingerShiftsIntoSlowerGears() {
        assertEquals(ReaderStripGear.FULL, ReaderStripGear.forLift(-30f, 40f))
        assertEquals(ReaderStripGear.FULL, ReaderStripGear.forLift(39f, 40f))
        assertEquals(ReaderStripGear.HALF, ReaderStripGear.forLift(41f, 40f))
        assertEquals(ReaderStripGear.QUARTER, ReaderStripGear.forLift(81f, 40f))
        assertEquals(ReaderStripGear.FINE, ReaderStripGear.forLift(500f, 40f))
        assertEquals(0.1f, ReaderStripGear.FINE.rate, 0f)
    }

    @Test
    fun fisheyeKeepsTheFocusAndEdgesFixedAndStaysMonotonic() {
        assertEquals(0.4f, ReaderPageStripMath.fisheye(0.4f, 0.4f, 2f), 1e-6f)
        assertEquals(0f, ReaderPageStripMath.fisheye(0f, 0.4f, 2f), 1e-6f)
        assertEquals(1f, ReaderPageStripMath.fisheye(1f, 0.4f, 2f), 1e-6f)
        assertEquals(0.3f, ReaderPageStripMath.fisheye(0.3f, 0.4f, 0f), 1e-6f)
        var previous = -1f
        for (i in 0..100) {
            val warped = ReaderPageStripMath.fisheye(i / 100f, 0.63f, 1.8f)
            assertTrue(warped >= previous)
            previous = warped
        }
        assertTrue(ReaderPageStripMath.fisheye(0.45f, 0.4f, 2f) - 0.4f > 0.05f)
    }

    @Test
    fun slowerDragsFanWiderThanFastOnes() {
        val slow = ReaderPageStripMath.fanStrength(0.1f, ReaderStripGear.FULL)
        val fast = ReaderPageStripMath.fanStrength(3f, ReaderStripGear.FULL)
        val fine = ReaderPageStripMath.fanStrength(3f, ReaderStripGear.FINE)
        assertTrue(slow > fast)
        assertTrue(fine > fast)
    }

    @Test
    fun longBooksSampleFewerLeaves() {
        assertEquals(40, ReaderPageStripMath.leafCount(400f, 4f, 40))
        assertEquals(100, ReaderPageStripMath.leafCount(400f, 4f, 9000))
    }

    @Test
    fun chapterNavigationRewindsToTheCurrentStartBeforeThePreviousChapter() {
        assertEquals(0.5f, ReaderPageStripMath.previousChapterStart(0.6f, chapters))
        assertEquals(0.25f, ReaderPageStripMath.previousChapterStart(0.5f, chapters))
        assertEquals(0.75f, ReaderPageStripMath.nextChapterStart(0.6f, chapters))
        assertNull(ReaderPageStripMath.nextChapterStart(0.8f, chapters))
        assertEquals(40, ReaderPageStripMath.chapterPercent(0.6f, chapters))
    }

    @Test
    fun pageEntryHonorsPrintedRomanNumeralsAndLocations() {
        assertEquals(0.02f, ReaderPageStripMath.pageTarget("XII", printed, 5))
        assertEquals(0f, ReaderPageStripMath.pageTarget("i", printed, 5))
        assertEquals(0.05f, ReaderPageStripMath.pageTarget("1", printed, 5))
        assertNull(ReaderPageStripMath.pageTarget("3", printed, 5))
        assertEquals(0.5f, ReaderPageStripMath.pageTarget("50%", printed, 5)!!, 1e-6f)
        val location = ReaderPageStripMath.pageTarget("120", emptyList(), 300)!!
        assertEquals(119, (location * 300).toInt())
        assertNull(ReaderPageStripMath.pageTarget("301", emptyList(), 300))
        assertNull(ReaderPageStripMath.pageTarget("", emptyList(), 300))
    }

    @Test
    fun previewPrefersPrintedPagesAndFallsBackToChapterPercent() {
        val printedPreview = ReaderPageStripMath.destination(0.021f, 0f, chapters, printed, 5, null, false)
        assertEquals("Opening", printedPreview.title)
        assertTrue(printedPreview.detail.startsWith("Page xii"))
        val reflowed = ReaderPageStripMath.destination(0.6f, 0.1f, chapters, emptyList(), 1000, 90, false)
        assertEquals("Night Crossing", reflowed.title)
        assertTrue(reflowed.detail.startsWith("40% of chapter · 60%"))
        assertTrue(reflowed.detail.endsWith("50 min ahead"))
    }

    @Test
    fun spoilerSafePreviewHidesOnlyUpcomingChapterNames() {
        val ahead = ReaderPageStripMath.destination(0.8f, 0.3f, chapters, emptyList(), 1000, null, true)
        assertEquals("Chapter 4", ahead.title)
        val behind = ReaderPageStripMath.destination(0.1f, 0.3f, chapters, emptyList(), 1000, null, true)
        assertEquals("Opening", behind.title)
    }

    @Test
    fun nearbyBookmarksMergeIntoOneTab() {
        val clusters = ReaderPageStripMath.clusters(
            listOf(mark("a", 0.10), mark("b", 0.11), mark("c", 0.50), ReaderAnnotation(id = "d", bookId = "book")),
            0.03f,
        )
        assertEquals(2, clusters.size)
        assertEquals(listOf("a", "b"), clusters[0].marks.map { it.id })
        assertEquals(0.105f, clusters[0].center, 1e-6f)
        assertEquals(listOf("c"), clusters[1].marks.map { it.id })
    }

    @Test
    fun crossingDetectionIgnoresStationaryMoves() {
        assertTrue(ReaderPageStripMath.crossesMark(0.2f, 0.3f, listOf(0.25f)))
        assertTrue(ReaderPageStripMath.crossesMark(0.3f, 0.2f, listOf(0.25f)))
        assertFalse(ReaderPageStripMath.crossesMark(0.25f, 0.25f, listOf(0.25f)))
    }

    @Test
    fun bookmarkRibbonAttachesToTheSavedPosition() {
        val marks = listOf(mark("a", 41.0 / 300.0))
        assertEquals("a", ReaderPageStripMath.markOnPage(marks, 42, 300, emptyList())?.id)
        assertNull(ReaderPageStripMath.markOnPage(marks, 43, 300, emptyList()))
        assertEquals("a", ReaderPageStripMath.markOnPage(listOf(mark("a", 0.055)), 4, 5, printed)?.id)
    }

    @Test
    fun readingFractionUsesExactPositions() {
        assertEquals(0.05f, ReaderPageStripMath.readingFraction(5, 4, 5, printed), 1e-6f)
        assertEquals(41f / 300f, ReaderPageStripMath.readingFraction(13, 42, 300, emptyList()), 1e-6f)
        assertEquals(0.13f, ReaderPageStripMath.readingFraction(13, 0, 0, emptyList()), 1e-6f)
    }
}
