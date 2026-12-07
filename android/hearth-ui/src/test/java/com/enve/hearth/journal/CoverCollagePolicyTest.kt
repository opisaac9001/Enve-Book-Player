package com.enve.hearth.journal

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverCollagePolicyTest {
    private val start = LocalDate.of(2024, 2, 28)
    private val zone = ZoneOffset.UTC
    private val audio = Book("a", "Audio", source = BookSource.LOCAL, categories = listOf("History", "History"))
    private val ebook = Book("e", "Ebook", source = BookSource.AUDIOBOOKSHELF, mediaType = AppMediaType.EBOOK, categories = listOf("Private genre"))

    @Test
    fun customDatesAndSelectionIncludeOnlyVisibleBookSessions() {
        val through = start.plusDays(1)
        val recording = session(audio, start)
        val entries = listOf(recording, recording.copy(id = "mirror"), session(ebook, through),
            session(audio, through.plusDays(1)), session(audio.copy(id = "deleted"), start),
            session(audio.copy(id = "episode", mediaType = AppMediaType.PODCAST), through))
        val grouped = CoverCollagePolicy.sessions(entries, start, through, Long.MAX_VALUE, zone)
        val books = CoverCollagePolicy.books(grouped, listOf(audio, ebook).associateBy { it.uniqueKey })
        assertEquals(listOf("Audio", "Ebook"), books.map { it.title })
        val selection = CoverCollagePolicy.select(books, setOf(ebook.uniqueKey), zone)
        assertEquals(60L, selection.listening)
        assertEquals(0L, selection.reading)
        assertEquals(mapOf(start to 60L), selection.days)
        assertEquals(listOf("History" to 1), selection.genres)
        assertEquals(listOf(audio.uniqueKey), selection.books.map { it.key })
    }

    @Test
    fun dailyBinsIncludeLeapDayAndLongRangesStayBounded() {
        val jan = LocalDate.of(2024, 1, 1)
        val leap = LocalDate.of(2024, 2, 29)
        val (step, year) = CoverCollagePolicy.activityBins(mapOf(leap to 90L), jan, jan.plusYears(1).minusDays(1))
        assertEquals(1L, step)
        assertEquals(366, year.size)
        assertEquals(90L, year[59])
        val (span, bins) = CoverCollagePolicy.activityBins(mapOf(jan to 20L, leap to 90L), jan.minusYears(30), leap)
        assertTrue(span > 1)
        assertTrue(bins.size <= 366)
        assertEquals(110L, bins.sum())
    }

    @Test
    fun layoutBoundsCoverEveryBook() {
        for (count in listOf(1, 7, 123, 1000)) {
            val columns = CoverCollagePolicy.columns(0, count)
            assertTrue(columns in 1..6)
            val pages = (0 until count).chunked(CoverCollagePolicy.pageSize(columns))
            assertEquals(count, pages.sumOf { it.size })
            assertTrue(pages.all { it.size <= 36 })
        }
    }

    private fun session(book: Book, day: LocalDate): HistorySession {
        val end = day.atTime(12, 0).toInstant(zone).toEpochMilli()
        return HistorySession("${book.id}$end", book.id, book.uniqueKey, source = book.source,
            mediaType = book.mediaType, startTimeMs = end - 60_000L, endTimeMs = end, activeDurationSeconds = 60L)
    }
}
