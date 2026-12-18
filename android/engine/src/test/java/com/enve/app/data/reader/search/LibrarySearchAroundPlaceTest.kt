package com.enve.app.data.reader.search

import com.enve.app.data.offline.offlineDownloadKey
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchAroundPlaceTest {

    @Test
    fun collectorKeepsNearestEarlierAndNearestAheadWithBoundedMemoryLateInBook() {
        val collector = AroundPlaceCollector<Int>(limit = 3)
        for (i in 1..500) {
            collector.add(i, EbookSearchPositionRelation.BEFORE_OR_AT)
        }
        for (i in 501..1000) {
            collector.add(i, EbookSearchPositionRelation.AHEAD)
        }

        assertEquals(listOf(498, 499, 500), collector.before)
        assertEquals(listOf(501, 502, 503), collector.ahead)
        assertTrue(collector.unknown.isEmpty())
        assertTrue(collector.hasMoreBefore)
        assertTrue(collector.hasMoreAhead)
        assertFalse(collector.hasMoreUnknown)
        assertEquals(500, collector.totalBeforeCount)
        assertEquals(500, collector.totalAheadCount)
    }

    @Test
    fun readingOrderNormalizesPathsAndHandlesDuplicateFilenamesSafely() {
        val order = SearchReadingOrder(
            listOf(
                "OEBPS/Text/chapter%201.xhtml",
                "OEBPS/Part1/intro.xhtml",
                "OEBPS/Part2/intro.xhtml",
                "OEBPS/Text/epilogue.xhtml",
            ),
        )

        assertEquals(0, order.indexOf("/OEBPS/Text/chapter 1.xhtml#p4"))
        assertEquals(0, order.indexOf("OEBPS/Other/../Text/chapter%201.xhtml?view=1"))
        assertEquals(3, order.indexOf("epilogue.xhtml"))
        assertEquals(1, order.indexOf("OEBPS/Part1/intro.xhtml"))
        assertEquals(2, order.indexOf("OEBPS/Part2/intro.xhtml"))
        assertNull(order.indexOf("intro.xhtml"))
    }

    @Test
    fun classifyHitPositionDistinguishesBeforeAheadAndUnknownSafely() {
        assertEquals(
            EbookSearchPositionRelation.BEFORE_OR_AT,
            classifyHitPosition(2, 0.9, 0.3, savedSpineIndex = 5, savedProgression = 0.2, savedTotalProgression = 0.6),
        )
        assertEquals(
            EbookSearchPositionRelation.AHEAD,
            classifyHitPosition(7, 0.1, 0.8, savedSpineIndex = 5, savedProgression = 0.2, savedTotalProgression = 0.6),
        )
        assertEquals(
            EbookSearchPositionRelation.BEFORE_OR_AT,
            classifyHitPosition(5, 0.2, null, savedSpineIndex = 5, savedProgression = 0.2, savedTotalProgression = null),
        )
        assertEquals(
            EbookSearchPositionRelation.AHEAD,
            classifyHitPosition(5, 0.25, null, savedSpineIndex = 5, savedProgression = 0.2, savedTotalProgression = null),
        )
        assertEquals(
            EbookSearchPositionRelation.UNKNOWN,
            classifyHitPosition(5, 0.25, null, savedSpineIndex = 5, savedProgression = null, savedTotalProgression = null),
        )
        assertEquals(
            EbookSearchPositionRelation.BEFORE_OR_AT,
            classifyHitPosition(10, 0.4, 0.72, savedSpineIndex = null, savedProgression = null, savedTotalProgression = 0.75),
        )
        assertEquals(
            EbookSearchPositionRelation.AHEAD,
            classifyHitPosition(10, 0.4, 0.78, savedSpineIndex = null, savedProgression = null, savedTotalProgression = 0.75),
        )
        assertEquals(
            EbookSearchPositionRelation.UNKNOWN,
            classifyHitPosition(10, 0.4, null, savedSpineIndex = null, savedProgression = null, savedTotalProgression = 0.75),
        )
        assertEquals(
            EbookSearchPositionRelation.UNKNOWN,
            classifyHitPosition(0, 0.0, 0.0, savedSpineIndex = null, savedProgression = null, savedTotalProgression = null),
        )
    }

    @Test
    fun parseSavedReadingPlaceTreatsUnopenedAsNullAndUsesValidCachedProgress() {
        assertNull(parseSavedReadingPlace(null, 0.0))
        assertNull(parseSavedReadingPlace("   ", 0.0))
        assertNull(parseSavedReadingPlace(null, -0.2))
        assertNull(parseSavedReadingPlace(null, Double.NaN))
        assertNull(parseSavedReadingPlace(null, 1.5))

        val fromProgress = parseSavedReadingPlace(null, 0.64)
        assertNotNull(fromProgress)
        assertNull(fromProgress?.href)
        assertEquals(0.64, fromProgress?.totalProgression ?: 0.0, 1e-9)

        val finished = parseSavedReadingPlace(null, 1.0)
        assertNotNull(finished)
        assertEquals(1.0, finished?.totalProgression ?: 0.0, 1e-9)
    }

    @Test
    fun personalSearchGroupsPreservesTitleSearchAndCurrentBookPriority() {
        val first = book("1", "Lantern in the Snow", author = "A. Author")
        val second = book("2", "The Brass Lantern", author = "B. Author")

        val results = personalSearchGroups(
            query = "lantern",
            wholeWords = true,
            titleBooks = listOf(first, second),
            annotations = emptyList(),
            words = emptyList(),
            currentBookKey = second.offlineDownloadKey,
        )

        assertEquals(listOf("2", "1"), results.map { it.book.id })
        assertEquals(PersonalMatchKind.TITLE, results.first().matches.single().kind)
    }

    private fun book(id: String, title: String, author: String? = null) = Book(
        id = id,
        title = title,
        author = author,
        source = BookSource.GRIMMORY,
        mediaType = AppMediaType.EBOOK,
        connectionId = "conn-1",
    )
}
