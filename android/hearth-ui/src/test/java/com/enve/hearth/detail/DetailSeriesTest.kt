package com.enve.hearth.detail

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailSeriesTest {

    private fun book(id: String, number: String?, finished: Boolean = false, type: AppMediaType = AppMediaType.EBOOK) =
        Book(id = id, title = "Book $id", seriesName = "Saga", seriesNumber = number, isFinished = finished, mediaType = type)

    @Test
    fun seriesNumberReadsLeadingDecimalFromLooseLabels() {
        assertEquals(3.0, seriesNumber("Book 3")!!, 0.0)
        assertEquals(2.5, seriesNumber("2.5")!!, 0.0)
        assertNull(seriesNumber("Prequel"))
        assertNull(seriesNumber(null))
        assertEquals("2.5", seriesNumberLabel(2.5))
        assertEquals("4", seriesNumberLabel(4.0))
    }

    @Test
    fun runLeavesGapsForMissingWholeInstallmentsOnly() {
        val current = book("2", "2")
        val run = seriesRun(current, listOf(book("4", "4"), book("2.5", "2.5")))
        val shape = run.slots.map { slot ->
            when (slot) {
                is SeriesSlot.Missing -> "-${slot.whole}"
                is SeriesSlot.Installment -> seriesNumberLabel(slot.number!!)
            }
        }
        assertEquals(listOf("-1", "2", "2.5", "-3", "4"), shape)
        assertEquals(1, run.currentIndex)
    }

    @Test
    fun nextUnreadFollowsTheCurrentBookAndSkipsFinishedOrMissing() {
        val current = book("1", "1")
        val run = seriesRun(current, listOf(book("2", "2", finished = true), book("4", "4"), book("5", "5")))
        assertEquals(5, run.slots.size)
        val next = run.slots[run.nextUnreadIndex!!] as SeriesSlot.Installment
        assertEquals("4", next.books.single().id)
    }

    @Test
    fun nextUnreadWrapsToEarlierInstallmentWhenNothingFollows() {
        val current = book("3", "3")
        val run = seriesRun(current, listOf(book("1", "1", finished = true), book("2", "2")))
        val next = run.slots[run.nextUnreadIndex!!] as SeriesSlot.Installment
        assertEquals("2", next.books.single().id)
    }

    @Test
    fun linkedEditionsShareOneInstallmentAndPreferTheCurrentMediaType() {
        val current = book("e1", "1")
        val audio = book("a1", "1", finished = true, type = AppMediaType.AUDIOBOOK)
        val ebookTwo = book("e2", "2")
        val audioTwo = book("a2", "2", type = AppMediaType.AUDIOBOOK)
        val run = seriesRun(current, listOf(audio, audioTwo, ebookTwo))
        val first = run.slots[0] as SeriesSlot.Installment
        assertEquals(2, first.books.size)
        assertTrue(first.isFinished())
        assertEquals(current, first.representative(current))
        assertEquals(ebookTwo, (run.slots[1] as SeriesSlot.Installment).representative(current))
    }

    @Test
    fun unnumberedBooksTrailAndHugeSpansSkipGapFilling() {
        val current = book("1", "1")
        val run = seriesRun(current, listOf(book("x", null), book("2020", "2020")))
        assertTrue(run.slots.none { it is SeriesSlot.Missing })
        assertNull(run.slots.last().number)
        assertTrue(run.hasNumbers)
        assertFalse(seriesRun(book("a", null), listOf(book("b", null))).hasNumbers)
    }
}
