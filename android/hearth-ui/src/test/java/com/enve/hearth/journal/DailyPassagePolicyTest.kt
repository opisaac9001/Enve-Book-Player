package com.enve.hearth.journal

import com.enve.core.data.local.DailyPassagePreferences
import com.enve.core.data.local.DailyPassageSource
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class DailyPassagePolicyTest {
    private val book = book("atlas")
    private val other = book("passage")
    private val day = LocalDate.of(2026, 7, 29)
    private val highlights = DailyPassagePreferences(source = DailyPassageSource.HIGHLIGHTS, seed = "profile-a")
    private val many = (0 until 50).map { annotation("h$it", "2025-01-01T10:00:00Z", "Passage $it") }

    @Test
    fun quotesRemainTheDefaultAndNeverSelectAPersonalPassage() {
        assertEquals(DailyPassageSource.QUOTES, DailyPassagePreferences().source)
        assertNull(DailyPassagePolicy.select(DailyPassagePreferences(seed = "profile-a"), day, ZoneOffset.UTC, listOf(book to many)))
    }

    @Test
    fun selectionIsStableForAProfileAndDayWhateverTheInputOrder() {
        val first = DailyPassagePolicy.select(highlights, day, ZoneOffset.UTC, listOf(book to many))
        val second = DailyPassagePolicy.select(highlights, day, ZoneOffset.UTC, listOf(book to many.reversed()))

        assertEquals(first?.id, second?.id)
        assertTrue(first != null)
    }

    @Test
    fun selectionChangesByDayAndByProfile() {
        val days = (0L until 30L).map(day::plusDays)
        fun picks(seed: String) = days.map { DailyPassagePolicy.select(highlights.copy(seed = seed), it, ZoneOffset.UTC, listOf(book to many))?.id }

        assertTrue(picks("profile-a").toSet().size > 1)
        assertNotEquals(picks("profile-a"), picks("profile-b"))
        assertEquals(picks("profile-a"), picks("profile-a"))
    }

    @Test
    fun removingAnotherPassageKeepsTodaysPickAndRemovingThePickMovesOn() {
        val picked = DailyPassagePolicy.select(highlights, day, ZoneOffset.UTC, listOf(book to many))!!
        val unrelated = many.first { it.id != picked.id }

        val withoutUnrelated = DailyPassagePolicy.select(highlights, day, ZoneOffset.UTC, listOf(book to many - unrelated))
        val deleted = many.map { if (it.id == picked.id) it.copy(deletedAt = 1L) else it }
        val afterDeletion = DailyPassagePolicy.select(highlights, day, ZoneOffset.UTC, listOf(book to deleted))

        assertEquals(picked.id, withoutUnrelated?.id)
        assertNotEquals(picked.id, afterDeletion?.id)
        assertTrue(afterDeletion != null)
    }

    @Test
    fun bookmarksAudioNotesAndBlankSelectionsAreNeverShown() {
        val entries = listOf(
            annotation("bookmark", "2025-01-01T10:00:00Z", "Marked", kind = AnnotationKind.BOOKMARK),
            annotation("audio", "2025-01-01T10:00:00Z", "Heard", media = AnnotationMedia.AUDIOBOOK),
            annotation("timed", "2025-01-01T10:00:00Z", "Heard", audioMs = 5_000L),
            annotation("blank", "2025-01-01T10:00:00Z", "   "),
        )

        assertNull(DailyPassagePolicy.select(highlights, day, ZoneOffset.UTC, listOf(book to entries)))
    }

    @Test
    fun dismissalHidesOnlyThatLocalDay() {
        val dismissed = highlights.copy(dismissedDay = day)

        assertNull(DailyPassagePolicy.select(dismissed, day, ZoneOffset.UTC, listOf(book to many)))
        assertTrue(DailyPassagePolicy.select(dismissed, day.plusDays(1), ZoneOffset.UTC, listOf(book to many)) != null)
    }

    @Test
    fun excludedPassagesAndBooksAreSkipped() {
        val kept = annotation("kept", "2025-01-01T10:00:00Z", "Kept")
        val hidden = annotation("hidden", "2025-01-01T10:00:00Z", "Hidden")
        val elsewhere = annotation("elsewhere", "2025-01-01T10:00:00Z", "Elsewhere")
        val preferences = highlights.copy(excludedPassageIds = setOf("hidden"), excludedBookKeys = setOf(other.uniqueKey))

        val picks = (0L until 20L).map {
            DailyPassagePolicy.select(preferences, day.plusDays(it), ZoneOffset.UTC, listOf(book to listOf(kept, hidden), other to listOf(elsewhere)))?.id
        }

        assertEquals(setOf("kept"), picks.toSet())
    }

    @Test
    fun onThisDayUsesTheLocalCalendarDateOfEarlierYears() {
        val pacific = ZoneId.of("America/Los_Angeles")
        val preferences = highlights.copy(source = DailyPassageSource.ON_THIS_DAY)
        val entries = listOf(
            annotation("two-years", "2024-03-10T06:30:00Z", "Late evening on the ninth"),
            annotation("this-year", "2026-03-09T18:00:00Z", "Too recent"),
            annotation("other-day", "2024-05-01T18:00:00Z", "Another day"),
        )

        val local = DailyPassagePolicy.select(preferences, LocalDate.of(2026, 3, 9), pacific, listOf(book to entries))
        val utc = DailyPassagePolicy.select(preferences, LocalDate.of(2026, 3, 9), ZoneOffset.UTC, listOf(book to entries))

        assertEquals("two-years", local?.id)
        assertEquals(2, local?.yearsAgo)
        assertNull(utc)
    }

    @Test
    fun leapDayHighlightsReturnOnTheTwentyEighthOfCommonYears() {
        val leap = LocalDate.of(2024, 2, 29)

        assertEquals(2, DailyPassagePolicy.yearsAgo(leap, LocalDate.of(2026, 2, 28)))
        assertEquals(4, DailyPassagePolicy.yearsAgo(leap, LocalDate.of(2028, 2, 29)))
        assertNull(DailyPassagePolicy.yearsAgo(leap, LocalDate.of(2028, 2, 28)))
        assertNull(DailyPassagePolicy.yearsAgo(leap, leap))
    }

    @Test
    fun confirmationRejectsRevokedBooksDeletedPassagesAndNewExclusions() {
        val shown = DailyPassage(book, annotation("kept", "2025-01-01T10:00:00Z", "Kept"))
        val edited = shown.annotation.copy(selectedText = "Kept and extended")

        assertNull(DailyPassagePolicy.confirm(shown, highlights, null, listOf(shown.annotation)))
        assertNull(DailyPassagePolicy.confirm(shown, highlights, book, emptyList()))
        assertNull(DailyPassagePolicy.confirm(shown, highlights, book, listOf(shown.annotation.copy(deletedAt = 5L))))
        assertNull(DailyPassagePolicy.confirm(shown, highlights.copy(excludedPassageIds = setOf("kept")), book, listOf(shown.annotation)))
        assertNull(DailyPassagePolicy.confirm(shown, highlights.copy(excludedBookKeys = setOf(book.uniqueKey)), book, listOf(shown.annotation)))
        assertEquals("Kept and extended", DailyPassagePolicy.confirm(shown, highlights, book, listOf(edited))?.text)
    }

    @Test
    fun onlySavedLocationsCountAsExact() {
        val unlocated = annotation("a", "2025-01-01T10:00:00Z", "Text")

        assertFalse(DailyPassagePolicy.hasExactLocation(unlocated))
        assertTrue(DailyPassagePolicy.hasExactLocation(unlocated.copy(cfi = "epubcfi(/6/4!/4/2)")))
        assertTrue(DailyPassagePolicy.hasExactLocation(unlocated.copy(locatorJson = "{\"href\":\"c1.xhtml\"}")))
        assertFalse(DailyPassagePolicy.hasExactLocation(unlocated.copy(media = AnnotationMedia.PDF.name)))
        assertTrue(DailyPassagePolicy.hasExactLocation(unlocated.copy(media = AnnotationMedia.PDF.name, pdfPage = 12)))
    }

    private fun book(id: String) = Book(id = id, title = id, source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK)

    private fun annotation(
        id: String,
        created: String,
        text: String,
        media: AnnotationMedia = AnnotationMedia.EPUB,
        kind: AnnotationKind = AnnotationKind.HIGHLIGHT,
        audioMs: Long? = null,
    ) = ReaderAnnotation(
        id = id,
        bookId = "book",
        kind = kind.name,
        media = media.name,
        audioPositionMs = audioMs,
        selectedText = text,
        createdAt = Instant.parse(created).toEpochMilli(),
    )
}
