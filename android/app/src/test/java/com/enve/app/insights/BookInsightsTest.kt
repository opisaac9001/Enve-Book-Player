package com.enve.app.insights

import com.enve.app.data.insights.BookAnalysis
import com.enve.app.data.insights.InsightSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookInsightsTest {

    private fun analysis(words: Int, difficulty: Double, sections: List<InsightSection>) = BookAnalysis(
        language = "en",
        words = words,
        sentences = 10,
        dialogue = 0.0,
        rarity = null,
        diversity = 0.5,
        difficulty = difficulty,
        sections = sections,
        histogram = List(7) { 0 },
        samples = emptyList(),
        counts = emptyMap(),
        forms = emptyMap(),
    )

    @Test
    fun zipfCurveRanksCountsDescending() {
        val curve = bookZipfCurve(intArrayOf(5, 1, 3, 0), 160)
        assertEquals(listOf(BookZipfPoint(1, 5), BookZipfPoint(2, 3), BookZipfPoint(3, 1)), curve.points)
        assertEquals(3, curve.distinct)
        assertEquals(9L, curve.uses)
        assertEquals(1.0, curve.topShare, 1e-9)
    }

    @Test
    fun zipfCurveCapsPointsOnLogScale() {
        val curve = bookZipfCurve(IntArray(10_000) { it + 1 }, 50)
        assertTrue(curve.points.size <= 50)
        assertEquals(BookZipfPoint(1, 10_000), curve.points.first())
        assertEquals(BookZipfPoint(10_000, 1), curve.points.last())
        assertTrue(curve.points.zipWithNext().all { (a, b) -> a.rank < b.rank && a.count > b.count })
    }

    @Test
    fun zipfCurveHandlesEmptyCounts() {
        val curve = bookZipfCurve(IntArray(0), 160)
        assertTrue(curve.points.isEmpty())
        assertEquals(0, curve.distinct)
    }

    @Test
    fun trajectoryDownsamplesAndDropsNonFinite() {
        assertEquals(listOf(0.1, 0.3), bookTrajectory(listOf(0.1, Double.NaN, 0.3), 200))
        val reduced = bookTrajectory(List(1000) { it / 1000.0 }, 200)
        assertEquals(200, reduced.size)
        assertEquals(0.002, reduced.first(), 1e-9)
        assertTrue(reduced.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun histogramMedianBin() {
        assertEquals(1, bookHistogramMedianBin(listOf(0, 10, 0, 0, 0, 0, 0)))
        assertEquals(1, bookHistogramMedianBin(listOf(1, 1, 1, 1, 0, 0, 0)))
        assertEquals(3, bookHistogramMedianBin(listOf(1, 1, 1, 5, 0, 0, 1)))
        assertNull(bookHistogramMedianBin(List(7) { 0 }))
    }

    @Test
    fun estimatedMinutesUseSectionsOrWholeBook() {
        val sections = listOf(InsightSection("A", 1000, 50.0, emptyList()), InsightSection("B", 1000, 100.0, emptyList()))
        assertEquals(4.0 + 4.8, bookEstimatedMinutes(analysis(2000, 75.0, sections), 250), 1e-9)
        assertEquals(10.0, bookEstimatedMinutes(analysis(2500, 50.0, emptyList()), 250), 1e-9)
    }
}
