package com.enve.app.insights

import com.enve.app.data.insights.BookAnalysis
import com.enve.app.data.insights.InsightBook
import com.enve.app.data.insights.InsightSection
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryInsightsTest {

    private fun insight(
        id: String,
        author: String? = null,
        series: String? = null,
        number: String? = null,
        published: String? = null,
        finished: Boolean = false,
        status: ReadStatus = ReadStatus.UNREAD,
        words: Int = 1000,
        difficulty: Double = 50.0,
        rarity: Double? = 0.1,
        sections: List<InsightSection> = emptyList(),
        histogram: List<Int> = List(7) { 0 },
    ) = InsightBook(
        book = Book(
            id = id,
            title = id,
            author = author,
            seriesName = series,
            seriesNumber = number,
            publishedDate = published,
            isFinished = finished,
            readStatus = status,
        ),
        analysis = BookAnalysis(
            language = "en",
            words = words,
            sentences = 100,
            dialogue = 0.2,
            rarity = rarity,
            diversity = 0.4,
            difficulty = difficulty,
            sections = sections,
            histogram = histogram,
            samples = emptyList(),
            counts = emptyMap(),
            forms = emptyMap(),
        ),
    )

    private fun section(words: Int) = InsightSection(title = "s$words", words = words, difficulty = 50.0, terms = emptyList())

    @Test
    fun valuesSkipEmptyAnalysisAndMissingMeasures() {
        assertNull(libraryInsightValue(insight("a", words = 0), LibraryInsightMetric.Difficulty))
        assertNull(libraryInsightValue(insight("a", rarity = null), LibraryInsightMetric.Rarity))
        assertNull(libraryInsightValue(insight("a"), LibraryInsightMetric.ChapterLength))
        val chapters = insight("a", sections = listOf(section(100), section(300), section(0)))
        assertEquals(200.0, libraryInsightValue(chapters, LibraryInsightMetric.ChapterLength)!!, 1e-9)
    }

    @Test
    fun bookRankingSortsBothDirectionsWithTitleTieBreak() {
        val books = listOf(insight("b", difficulty = 40.0), insight("a", difficulty = 40.0), insight("c", difficulty = 70.0))
        val descending = libraryInsightRanking(books, LibraryInsightMetric.Difficulty, LibraryInsightGroup.Books, ascending = false)
        assertEquals(listOf("c", "a", "b"), descending.map { it.label })
        val ascending = libraryInsightRanking(books, LibraryInsightMetric.Difficulty, LibraryInsightGroup.Books, ascending = true)
        assertEquals(listOf("a", "b", "c"), ascending.map { it.label })
    }

    @Test
    fun authorRankingIsWordWeightedAndCaseInsensitive() {
        val books = listOf(
            insight("a1", author = "Ann Lee", words = 3000, difficulty = 80.0),
            insight("a2", author = " ann lee ", words = 1000, difficulty = 40.0),
            insight("b1", author = "Bo Park", words = 1000, difficulty = 60.0),
            insight("none", author = " "),
        )
        val rows = libraryInsightRanking(books, LibraryInsightMetric.Difficulty, LibraryInsightGroup.Authors, ascending = false)
        assertEquals(listOf("Ann Lee", "Bo Park"), rows.map { it.label })
        assertEquals(70.0, rows.first().value, 1e-9)
        assertEquals(listOf("a1", "a2"), rows.first().books.map { it.book.id })
    }

    @Test
    fun wordCountGroupsUseBookAverage() {
        val books = listOf(
            insight("a", series = "Saga", words = 1000),
            insight("b", series = "Saga", words = 3000),
        )
        val rows = libraryInsightRanking(books, LibraryInsightMetric.WordCount, LibraryInsightGroup.Series, ascending = false)
        assertEquals(2000.0, rows.single().value, 1e-9)
    }

    @Test
    fun decadesParseYearsAndRejectImplausibleDates() {
        assertEquals(1980, libraryInsightDecade("1987-05-01", 2026))
        assertEquals(2000, libraryInsightDecade("c. 2003", 2026))
        assertNull(libraryInsightDecade("12345", 2026))
        assertNull(libraryInsightDecade("3020", 2026))
        assertNull(libraryInsightDecade(null, 2026))
        val rows = libraryInsightRanking(
            listOf(insight("a", published = "1991"), insight("b", published = "1999"), insight("c")),
            LibraryInsightMetric.Difficulty,
            LibraryInsightGroup.Decades,
            ascending = false,
            year = 2026,
        )
        assertEquals(listOf("1990s"), rows.map { it.label })
        assertEquals(2, rows.single().books.size)
    }

    @Test
    fun matchedDifficultyUsesFinishedBooksOnly() {
        val books = listOf(
            insight("a", finished = true, difficulty = 30.0),
            insight("b", status = ReadStatus.COMPLETED, difficulty = 50.0),
            insight("c", difficulty = 90.0),
        )
        assertEquals(40.0, libraryInsightMatchedDifficulty(books)!!, 1e-9)
        assertNull(libraryInsightMatchedDifficulty(listOf(insight("c"))))
        assertEquals(50.0, libraryInsightMedianDifficulty(books)!!, 1e-9)
    }

    @Test
    fun nearestPicksClosestUnfinishedBooks() {
        val books = listOf(
            insight("done", finished = true, difficulty = 50.0),
            insight("a", difficulty = 10.0),
            insight("b", difficulty = 45.0),
            insight("c", difficulty = 56.0),
            insight("d", difficulty = 90.0),
        )
        val candidates = libraryInsightCandidates(books)
        assertEquals(listOf("a", "b", "c", "d"), candidates.map { it.first.book.id })
        assertEquals(listOf("b", "c", "a"), libraryInsightNearest(candidates, 50.0, 3).map { it.first.book.id })
        assertEquals(listOf("d", "c"), libraryInsightNearest(candidates, 100.0, 2).map { it.first.book.id })
        assertTrue(libraryInsightNearest(emptyList(), 50.0, 3).isEmpty())
    }

    @Test
    fun trendsNeedTwoNumberedVolumesInOrder() {
        val books = listOf(
            insight("s2", series = "Saga", number = "#2", difficulty = 60.0),
            insight("s1", series = "Saga", number = "1", difficulty = 50.0),
            insight("s?", series = "Saga", number = null),
            insight("o1", series = "Solo", number = "1"),
        )
        val trends = libraryInsightTrends(books, LibraryInsightMetric.Difficulty)
        assertEquals(listOf("Saga"), trends.map { it.series })
        assertEquals(listOf(1.0, 2.0), trends.single().points.map { it.number })
    }

    @Test
    fun fingerprintsCompareAuthorsWithLibrary() {
        assertTrue(libraryInsightFingerprints(listOf(insight("a", author = "Solo"))).isEmpty())
        val prints = libraryInsightFingerprints(
            listOf(
                insight("a", author = "Ann", difficulty = 75.0),
                insight("b", author = "Bo", difficulty = 25.0),
            ),
        )
        val ann = prints.first { it.author == "Ann" }
        val difficulty = ann.traits.first { it.metric == LibraryInsightMetric.Difficulty }
        assertEquals(0.5, difficulty.relative, 1e-9)
        assertTrue(ann.traits.none { it.metric == LibraryInsightMetric.WordCount })
    }

    @Test
    fun summaryTotalsIgnoreMalformedHistograms() {
        val summary = libraryInsightSummary(
            listOf(
                insight("a", author = "Ann", series = "Saga", finished = true, histogram = listOf(1, 2, 3, 4, 5, 6, 7)),
                insight("b", author = "ann", histogram = listOf(1, 1)),
            ),
        )
        assertEquals(2, summary.books)
        assertEquals(2000L, summary.words)
        assertEquals(1, summary.authors)
        assertEquals(1, summary.series)
        assertEquals(1, summary.finished)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L), summary.histogram)
    }
}
