package com.enve.hearth.detail

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailSeriesTest {

    private fun book(
        id: String,
        number: String?,
        finished: Boolean = false,
        type: AppMediaType = AppMediaType.EBOOK,
        title: String = "Book $id",
        connection: String? = null,
    ) = Book(
        id = id,
        title = title,
        seriesName = "Saga",
        seriesNumber = number,
        isFinished = finished,
        mediaType = type,
        connectionId = connection,
    )

    private fun SeriesRun.shape(): List<String> = slots.map { slot ->
        when (slot) {
            is SeriesSlot.Missing -> "-${slot.whole}"
            is SeriesSlot.Installment -> slot.number?.let(::seriesNumberLabel) ?: "?"
        }
    }

    @Test
    fun fractionalInstallmentsKeepReadingOrder() {
        val run = seriesRun(book("1", "1"), listOf(book("2", "2"), book("1.5", "1.5"), book("0.5", "0.5"), book("1.25", "1.25")))
        assertEquals(listOf("0.5", "1", "1.25", "1.5", "2"), run.shape())
    }

    @Test
    fun onlyShortGapsAreShownEvenWhenVolumesUseYears() {
        val current = book("first", "2")
        val other = listOf("2", "3⅔", "4", "2000", "2002").map { book(it, it) }
        val gaps = seriesRun(current, other).slots.filterIsInstance<SeriesSlot.Missing>()
        assertEquals(listOf(1, 3, 2001), gaps.map { it.whole })
        assertEquals(3 + 2.0 / 3, seriesNumber("Book 3⅔")!!, 0.0)
        assertEquals(0.875, seriesNumber("⅞")!!, 0.0)
        assertEquals(0.1, seriesNumber("⅒")!!, 0.0)
    }

    @Test
    fun nextUnreadSkipsUnavailableVolumesAndPrefersReachableCopies() {
        val first = book("one", "1", connection = "home")
        val second = book("two", "2")
        val third = book("three", "3", connection = "home")
        val copy = book("three", "3", connection = "other")
        val blocked = setOf(second.uniqueKey, third.uniqueKey)
        val run = seriesRun(first, listOf(second, third, copy), unavailableKeys = blocked)
        val next = run.slots[run.nextUnreadIndex!!] as SeriesSlot.Installment
        assertEquals(copy, next.representative(first, blocked))
        assertNull(seriesRun(first, listOf(second, third), unavailableKeys = blocked).nextUnreadIndex)
    }

    @Test
    fun incompleteResultsHideMissingIndicators() {
        val current = book("1", "1")
        val others = listOf(book("4", "4"))
        assertEquals(listOf("1", "-2", "-3", "4"), seriesRun(current, others).shape())
        assertEquals(listOf("1", "4"), seriesRun(current, others, complete = false).shape())
    }

    @Test
    fun duplicatesAcrossAccountsShareOneSlotAndNeverCountAsMissing() {
        val current = book("1", "1", connection = "home")
        val run = seriesRun(
            current,
            listOf(
                book("2-work", "2", connection = "work"),
                book("2-home", "Book 2", connection = "home"),
                book("3", "3.0", connection = "work"),
                book("3-copy", "3", connection = "home"),
            ),
        )
        assertEquals(listOf("1", "2", "3"), run.shape())
        val second = run.slots[1] as SeriesSlot.Installment
        assertEquals("2-home", second.representative(current).id)
        assertEquals("3-copy", (run.slots[2] as SeriesSlot.Installment).representative(current).id)
    }

    @Test
    fun unnumberedDuplicatesJoinTheirNumberedTitle() {
        val current = book("1", "1", title = "Opening")
        val run = seriesRun(
            current,
            listOf(
                book("1-audio", null, type = AppMediaType.AUDIOBOOK, title = " opening "),
                book("x", null, title = "Side Story"),
                book("x-copy", null, title = "side story"),
            ),
        )
        assertEquals(listOf("1", "?"), run.shape())
        assertEquals(2, (run.slots[0] as SeriesSlot.Installment).books.size)
        assertEquals(2, (run.slots[1] as SeriesSlot.Installment).books.size)
    }

    @Test
    fun nextUnreadSkipsFinishedDuplicates() {
        val current = book("1", "1")
        val run = seriesRun(current, listOf(book("2", "2", finished = true), book("2-copy", "2"), book("3", "3")))
        val next = run.slots[run.nextUnreadIndex!!] as SeriesSlot.Installment
        assertEquals(3.0, next.number!!, 0.0)
    }

    @Test
    fun seriesNumberReadsLeadingDecimalFromLooseLabels() {
        assertEquals(3.0, seriesNumber("Book 3")!!, 0.0)
        assertEquals(2.5, seriesNumber("2.5")!!, 0.0)
        assertEquals(2.5, seriesNumber("2½")!!, 0.0)
        assertEquals(2.5, seriesNumber("2 1/2")!!, 0.0)
        assertEquals(2.5, seriesNumber("2,5")!!, 0.0)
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
