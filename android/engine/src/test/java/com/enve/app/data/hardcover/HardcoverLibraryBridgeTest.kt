package com.enve.app.data.hardcover

import com.enve.app.data.repository.grimmory.grimmoryHardcoverBookId
import com.enve.app.data.repository.grimmory.grimmoryHardcoverSlug
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HardcoverLibraryBridgeTest {
    private val enveOptions = listOf("UNREAD", "WANT_TO_READ", "READING", "ON_HOLD", "REREADING", "READ", "SKIMMED", "ABANDONED")

    private fun book(
        source: BookSource = BookSource.ENVE_LIBRARY,
        mediaType: AppMediaType = AppMediaType.EBOOK,
        status: String? = null,
        readProgress: Float = 0f,
        duration: Long = 0L,
        currentTime: Long = 0L,
        finished: Boolean = false,
        rating: Float? = null,
        hasAudio: Boolean = mediaType == AppMediaType.AUDIOBOOK,
        hasEbook: Boolean = mediaType == AppMediaType.EBOOK,
        lastReadTime: Long = 0L,
    ) = Book(
        id = "1",
        title = "Dune",
        source = source,
        mediaType = mediaType,
        serverReadStatus = status,
        readProgress = readProgress,
        duration = duration,
        currentTime = currentTime,
        isFinished = finished,
        personalRating = rating,
        hasAudio = hasAudio,
        hasEbook = hasEbook,
        lastReadTime = lastReadTime,
        connectionId = "c1",
        hardcoverBookId = 312460,
        hardcoverSlug = "dune",
    )

    @Test fun explicitStatusesMapToHardcoverIds() {
        assertEquals(1, hardcoverLibrarySnapshot(book(status = "WANT_TO_READ"), enveOptions, true).status)
        assertEquals(2, hardcoverLibrarySnapshot(book(status = "reading"), enveOptions, true).status)
        assertEquals(3, hardcoverLibrarySnapshot(book(status = "READ"), enveOptions, true).status)
        assertEquals(4, hardcoverLibrarySnapshot(book(status = "ON_HOLD"), enveOptions, true).status)
        assertEquals(5, hardcoverLibrarySnapshot(book(status = "ABANDONED"), enveOptions, true).status)
    }

    @Test fun explicitUnreadRereadAndUnknownStatusesAreProtected() {
        listOf("UNREAD", "REREADING", "RE_READING", "PARTIALLY_READ", "SKIMMED", "SOMETHING_NEW").forEach { status ->
            val snapshot = hardcoverLibrarySnapshot(book(status = status), enveOptions, true)
            assertNull(status, snapshot.status)
            assertTrue(status, snapshot.protectedStatus)
            assertFalse(status, snapshot.canStatus)
        }
    }

    @Test fun statusIsDerivedWhenProviderHasNone() {
        val reading = hardcoverLibrarySnapshot(book(source = BookSource.AUDIOBOOKSHELF, readProgress = 0.4f), emptyList(), false)
        assertEquals(2, reading.status)
        assertFalse(reading.protectedStatus)
        assertEquals(3, hardcoverLibrarySnapshot(book(finished = true), emptyList(), false).status)
        assertEquals(4, hardcoverLibrarySnapshot(book().copy(readStatus = ReadStatus.ON_HOLD), emptyList(), false).status)
        val empty = hardcoverLibrarySnapshot(book(), emptyList(), false)
        assertNull(empty.status)
        assertFalse(empty.protectedStatus)
    }

    @Test fun writableStatusesFollowProviderOptions() {
        assertEquals(setOf(1, 2, 3, 4, 5), hardcoverWritableStatuses(book(), enveOptions))
        assertEquals(setOf(3), hardcoverWritableStatuses(book(source = BookSource.GRIMMORY), emptyList()))
        assertEquals(setOf(1, 2, 4, 5), hardcoverWritableStatuses(book(hasAudio = true, hasEbook = true), enveOptions))
        assertEquals(emptySet<Int>(), hardcoverWritableStatuses(book(mediaType = AppMediaType.PODCAST), enveOptions))
    }

    @Test fun onlyForwardStatusTransitionsAreAllowed() {
        assertTrue(hardcoverStatusAdvances(null, 1))
        assertTrue(hardcoverStatusAdvances(1, 2))
        assertTrue(hardcoverStatusAdvances(2, 3))
        assertTrue(hardcoverStatusAdvances(4, 2))
        assertFalse(hardcoverStatusAdvances(2, 4))
        assertFalse(hardcoverStatusAdvances(2, 5))
        assertFalse(hardcoverStatusAdvances(2, 1))
        assertFalse(hardcoverStatusAdvances(3, 2))
        assertFalse(hardcoverStatusAdvances(null, 6))
        assertFalse(hardcoverStatusAdvances(6, 2))
    }

    @Test fun grimmoryHalfStarRatingsSurviveAndInboundHalvesAreRejected() {
        assertEquals(3.5, hardcoverLibrarySnapshot(book(rating = 7f / 2f), enveOptions, true).rating!!, 0.0)
        assertNull(hardcoverLibrarySnapshot(book(rating = 0f), enveOptions, true).rating)
        assertEquals(4, hardcoverWholeRating(4.0))
        assertNull(hardcoverWholeRating(3.5))
        assertNull(hardcoverWholeRating(0.0))
        assertNull(hardcoverWholeRating(5.5))
        assertNull(hardcoverWholeRating(Double.NaN))
    }

    @Test fun progressIsWritableOnlyForSingleFormatAudiobooks() {
        val audiobook = book(mediaType = AppMediaType.AUDIOBOOK, duration = 1_000L, currentTime = 250L, lastReadTime = 1_700_000_000_000L)
        val snapshot = hardcoverLibrarySnapshot(audiobook, enveOptions, true)
        assertEquals(0.25, snapshot.progress!!, 0.0)
        assertEquals("2023-11-14T22:13:20Z", snapshot.updatedAt)
        assertTrue(snapshot.canProgress)
        assertFalse(hardcoverLibrarySnapshot(audiobook.copy(hasEbook = true), enveOptions, true).canProgress)
        assertNull(hardcoverLibrarySnapshot(audiobook.copy(hasEbook = true), enveOptions, true).progress)
        assertFalse(hardcoverLibrarySnapshot(audiobook.copy(isFinished = true), enveOptions, true).canProgress)
        assertFalse(hardcoverLibrarySnapshot(book(readProgress = 0.3f), enveOptions, true).canProgress)
    }

    @Test fun progressTimestampIsOmittedWithoutProgress() {
        assertNull(hardcoverLibrarySnapshot(book(lastReadTime = 1_700_000_000_000L), enveOptions, true).updatedAt)
    }

    @Test fun hardcoverIdentifiersPassThrough() {
        val snapshot = hardcoverLibrarySnapshot(book(), enveOptions, true)
        assertEquals(312460, snapshot.hardcoverBookId)
        assertEquals("dune", snapshot.hardcoverSlug)
        assertEquals(312460, grimmoryHardcoverBookId(" 312460 "))
        assertNull(grimmoryHardcoverBookId("dune"))
        assertNull(grimmoryHardcoverBookId("0"))
        assertEquals("dune", grimmoryHardcoverSlug(" dune "))
        assertNull(grimmoryHardcoverSlug(" "))
    }
}
