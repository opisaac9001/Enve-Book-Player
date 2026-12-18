package com.enve.hearth.home

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingPaceTest {

    private val book = Book(id = "e", title = "Story", mediaType = AppMediaType.EBOOK, readProgress = 0.5f, pageCount = 300)

    private fun session(index: Int, minutes: Long, gained: Float, key: String = book.uniqueKey, media: AppMediaType = AppMediaType.EBOOK) =
        HistorySession(
            id = "s$index",
            bookId = book.id,
            bookKey = key,
            source = BookSource.LOCAL,
            mediaType = media,
            startTimeMs = index * 10_000_000L,
            endTimeMs = index * 10_000_000L + minutes * 60_000,
            activeDurationSeconds = minutes * 60,
            startProgress = 0.1f * index,
            endProgress = 0.1f * index + gained,
        )

    @Test
    fun paceNeedsEnoughSessionsAndTime() {
        assertNull(observedReadingPace(book.uniqueKey, listOf(session(1, 10, 0.01f), session(2, 10, 0.01f))))
        assertNull(observedReadingPace(book.uniqueKey, listOf(session(1, 2, 0.002f), session(2, 2, 0.002f), session(3, 2, 0.002f))))
        val pace = observedReadingPace(book.uniqueKey, listOf(session(1, 10, 0.01f), session(2, 10, 0.02f), session(3, 10, 0.03f)))
        assertEquals(0.002, pace!!.progressPerMinute, 1e-6)
        assertEquals(3, pace.sessions)
    }

    @Test
    fun paceIgnoresOtherBooksAudioJumpsAndDuplicates() {
        val sessions = listOf(
            session(1, 10, 0.01f),
            session(1, 10, 0.01f).copy(id = "dup"),
            session(2, 10, 0.01f),
            session(3, 10, 0.9f),
            session(4, 10, 0.01f, key = "other"),
            session(5, 10, 0.01f, media = AppMediaType.AUDIOBOOK),
        )
        assertNull(observedReadingPace(book.uniqueKey, sessions))
        assertEquals(setOf(book.uniqueKey), observedReadingPaces(listOf(book.uniqueKey, "missing"), sessions + session(6, 10, 0.01f)).keys)
    }

    @Test
    fun ebookChoicesUseObservedPaceAndFinishWhenTheBudgetAllows() {
        val pace = mapOf(book.uniqueKey to ObservedReadingPace(0.01, 3))
        assertEquals(
            listOf(TimedChoice(book, 0, 15, 1f, reachProgress = 0.65f, pages = 45)),
            timedChoices(listOf(book), 15, 1f, paces = pace),
        )
        val nearEnd = book.copy(readProgress = 0.8f)
        assertEquals(
            listOf(TimedChoice(nearEnd, 0, 20, 1f, reachProgress = 1f, pages = 60)),
            timedChoices(listOf(nearEnd), 30, 1f, paces = pace),
        )
    }

    @Test
    fun ebooksWithoutHistoryAreNotOffered() {
        assertTrue(timedCandidates(listOf(book)).isEmpty())
        assertTrue(timedChoices(listOf(book), 60, 1f).isEmpty())
        assertTrue(timedCandidates(listOf(book.copy(isFinished = true)), mapOf(book.uniqueKey to ObservedReadingPace(0.01, 3))).isEmpty())
    }

    @Test
    fun timedChoiceDetailDescribesReadingAndListening() {
        assertEquals("Read to about 65% · about 45 pages · about 15 min at your pace", timedChoiceDetail(TimedChoice(book, 0, 15, 1f, 0.65f, 45)))
        assertEquals("Finish the book · about 10 min at your pace", timedChoiceDetail(TimedChoice(book, 0, 10, 1f, 1f)))
        assertEquals("2 chapters · about 8 min at 2×", timedChoiceDetail(TimedChoice(book, 2, 8, 2f)))
    }
}
