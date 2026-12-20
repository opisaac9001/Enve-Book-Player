package com.enve.app.data.reader

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ComicMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesContinuationTest {

    private fun book(
        id: String,
        number: String?,
        source: BookSource = BookSource.GRIMMORY,
        connectionId: String? = "conn-a",
        type: AppMediaType = AppMediaType.EBOOK,
        format: String? = "EPUB",
        downloaded: Boolean = false,
        finished: Boolean = false,
        hasEbook: Boolean = false,
    ) = Book(
        id = id,
        title = "Saga $id",
        seriesName = "Saga",
        seriesNumber = number,
        source = source,
        connectionId = connectionId,
        mediaType = type,
        primaryFileType = format,
        isDownloaded = downloaded,
        isFinished = finished,
        hasEbook = hasEbook,
    )

    @Test
    fun nextSkipsAGapAndNamesIt() {
        val current = book("1", "1")
        val plan = planSeriesContinuation(current, listOf(current, book("3", "3"), book("4", "4")))!!
        assertEquals("3", plan.next?.id)
        assertEquals(listOf("2"), plan.gaps)
        assertFalse(plan.crossesSource)
        assertTrue(plan.needsDownload)
        assertEquals("Download and read", plan.continueLabel)
        assertEquals(listOf("Book 2 is not in your library", "Downloads before opening"), plan.notes)
    }

    @Test
    fun audiobookOnlyInstallmentIsMarkedUnavailableAndSkipped() {
        val current = book("1", "1", downloaded = true)
        val audio = book("a2", "2", type = AppMediaType.AUDIOBOOK, format = "M4B")
        val plan = planSeriesContinuation(current, listOf(audio, book("3", "3", downloaded = true)))!!
        assertEquals("3", plan.next?.id)
        assertEquals(listOf("#2 Saga a2"), plan.unavailable)
        assertFalse(plan.needsConfirmation)
        assertTrue(plan.hasIssues)
    }

    @Test
    fun audiobookWithCompanionEbookIsReadable() {
        val current = book("1", "1")
        val linked = book("a2", "2", type = AppMediaType.AUDIOBOOK, format = "M4B", hasEbook = true)
        assertEquals("a2", planSeriesContinuation(current, listOf(linked))!!.next?.id)
    }

    @Test
    fun readInstallmentClearsEarlierGapsAndIsSkipped() {
        val current = book("1", "1")
        val plan = planSeriesContinuation(current, listOf(book("3", "3", finished = true), book("4", "4")))!!
        assertEquals("4", plan.next?.id)
        assertTrue(plan.gaps.isEmpty())
    }

    @Test
    fun localSameEditionWinsWithinAnInstallment() {
        val current = book("1", "1")
        val remoteSameShelf = book("2-remote", "2")
        val localOtherShelf = book("2-local", "2", source = BookSource.KOMGA, connectionId = "conn-k", downloaded = true)
        val localSameShelf = book("2-mine", "2", connectionId = "conn-a", downloaded = true, source = BookSource.GRIMMORY)
        assertEquals(
            "2-mine",
            planSeriesContinuation(current, listOf(remoteSameShelf, localOtherShelf, localSameShelf))!!.next?.id,
        )
        val crossing = planSeriesContinuation(current, listOf(remoteSameShelf, localOtherShelf))!!
        assertEquals("2-local", crossing.next?.id)
        assertTrue(crossing.crossesSource)
        assertFalse(crossing.needsDownload)
        assertEquals("Read from Komga", crossing.continueLabel)
    }

    @Test
    fun disabledSourceIsSkippedUnlessAnEditionCanOpen() {
        val current = book("1", "1")
        val unavailable = book("2", "2", connectionId = "disabled")
        val later = book("3", "3")
        val plan = planSeriesContinuation(current, listOf(unavailable, later)) { it.connectionId == "conn-a" }!!
        assertEquals("3", plan.next?.id)
        assertEquals(listOf("#2 Saga 2"), plan.unavailable)
        val duplicate = book("local", "2", downloaded = true)
        val preferred = planSeriesContinuation(current, listOf(unavailable, duplicate, later)) { it.connectionId == "conn-a" }!!
        assertEquals("local", preferred.next?.id)
        assertTrue(preferred.unavailable.isEmpty())
    }

    @Test
    fun sameFormatFamilyBeatsAnotherFormatWhenNeitherIsLocal() {
        val current = book("1", "1", format = "PDF")
        val epub = book("2-epub", "2")
        val pdf = book("2-pdf", "2", format = "PDF")
        assertEquals("2-pdf", planSeriesContinuation(current, listOf(epub, pdf))!!.next?.id)
    }

    @Test
    fun otherProviderNeedsConfirmationAndDownload() {
        val current = book("1", "1")
        val plan = planSeriesContinuation(current, listOf(book("2", "2", source = BookSource.KAVITA, connectionId = "conn-v")))!!
        assertTrue(plan.crossesSource)
        assertTrue(plan.needsConfirmation)
        assertEquals("Download from Kavita and read", plan.continueLabel)
        assertTrue("Continues from Kavita" in plan.notes)
    }

    @Test
    fun streamedKomgaComicDoesNotNeedADownload() {
        val current = book("1", "1", source = BookSource.KOMGA, format = "CBZ")
        val plan = planSeriesContinuation(current, listOf(book("2", "2", source = BookSource.KOMGA, format = "CBZ")))!!
        assertFalse(plan.needsDownload)
        assertFalse(plan.needsConfirmation)
    }

    @Test
    fun endOfOwnedRunReportsOnlyIssues() {
        val current = book("1", "1")
        val audio = book("a3", "3", type = AppMediaType.AUDIOBOOK, format = "M4B")
        val plan = planSeriesContinuation(current, listOf(audio))!!
        assertNull(plan.next)
        assertEquals(listOf("2"), plan.gaps)
        assertEquals(listOf("#3 Saga a3"), plan.unavailable)
        assertEquals(
            listOf("Book 2 is not in your library", "#3 Saga a3 has no readable edition"),
            plan.notes,
        )
        assertNull(planSeriesContinuation(current, listOf(book("0", "0", finished = true))))
    }

    @Test
    fun multipleGapsArePluralised() {
        val current = book("1", "1", downloaded = true)
        val plan = planSeriesContinuation(current, listOf(book("4", "4", downloaded = true)))!!
        assertEquals(listOf("2", "3"), plan.gaps)
        assertEquals(listOf("Books 2, 3 are not in your library"), plan.notes)
    }

    @Test
    fun unnumberedBooksHaveNoContinuation() {
        val current = book("x", null)
        assertNull(planSeriesContinuation(current, listOf(book("y", null))))
        val numbered = book("1", "1")
        assertNull(planSeriesContinuation(numbered, listOf(book("y", null))))
    }

    @Test
    fun comicGapsExcludeReadIssuesAndStopAtVolumeBoundaries() {
        fun issue(n: Int, volume: String = "A") = book("c$n", null, format = "CBZ")
            .copy(comic = ComicMetadata("run", volumeId = volume, issueOrder = n.toDouble()))
        val current = issue(1)
        val run = listOf(current, issue(2).copy(isFinished = true), issue(4))
        assertEquals(listOf("3"), planComicContinuation(current, run)!!.gaps)
        val otherVolume = listOf(current, issue(4, "B"))
        assertTrue(planComicContinuation(current, otherVolume)!!.gaps.isEmpty())
    }

    @Test
    fun comicRunSkipsReadIssuesAndKeepsShelf() {
        val current = book("c1", null, source = BookSource.KAVITA, format = "CBZ")
        val ordered = listOf(
            current,
            book("c2", null, source = BookSource.KAVITA, format = "CBZ", finished = true),
            book("c3", null, source = BookSource.KAVITA, format = "CBZ", downloaded = true),
        )
        val plan = planComicContinuation(current, ordered)!!
        assertEquals("c3", plan.next?.id)
        assertFalse(plan.crossesSource)
        assertFalse(plan.needsConfirmation)
        assertNull(planComicContinuation(ordered.last(), ordered))
    }
}
