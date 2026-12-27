package com.enve.core.data.model

import com.enve.core.data.local.KeepNextOfflineSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class KeepNextOfflinePolicyTest {
    @Test
    fun seriesCandidatesFollowFractionalOrderAndSkipFinishedBooks() {
        val books = listOf(
            book("three", sequence = "3"),
            book("one", sequence = "1"),
            book("two-and-a-half", sequence = "2.5"),
            book("two", sequence = "2"),
            book("four", sequence = "4", finished = true),
        )

        val candidates = KeepNextOfflinePolicy.seriesCandidates(books[3], books)

        assertEquals(listOf("two-and-a-half", "three"), candidates.map(Book::id))
    }

    @Test
    fun downloadsAndAutoplayFollowTheSameNumberedVolumesEvenWhenCurrentIsMissingFromCache() {
        val current = book("current", "2")
        val books = listOf(
            book("later", "2.5"), book("next", " 2.25 "), book("another edition", "2.0"),
            book("read", "2.1").copy(serverReadStatus = "read"),
            book("completed", "2.2").copy(readStatus = ReadStatus.COMPLETED),
            book("near end", "2.21").copy(duration = 100, currentTime = 99),
            book("unknown"), book("invalid", "Infinity"), book("next", "2.25"),
            book("other edition", "2.250"), book("third", "3"),
        )
        val upcoming = KeepNextOfflinePolicy.seriesCandidates(current, books)
        assertEquals(listOf("next", "later", "third"), upcoming.map(Book::id))
        assertEquals(upcoming, SeriesAutoAdvancePolicy.candidates(current, books))
    }

    @Test
    fun unnumberedSeriesStillUseNaturalOrderForOfflineOnly() {
        val current = book("Volume 2")
        val books = listOf(book("Volume 10"), current, book("Volume 1"), book("Volume 3"))
        assertEquals(listOf("Volume 3", "Volume 10"), KeepNextOfflinePolicy.seriesCandidates(current, books).map(Book::id))
        assertEquals(emptyList<Book>(), SeriesAutoAdvancePolicy.candidates(current, books))
    }

    @Test
    fun seriesCandidatesStayWithinTheCurrentLibraryAndConnection() {
        val current = book("current", sequence = "1")
        val books = listOf(
            current,
            book("next", sequence = "2"),
            book("other-library", sequence = "3", libraryId = "other"),
            book("other-connection", sequence = "4", connectionId = "other"),
        )

        assertEquals(
            listOf("next"),
            KeepNextOfflinePolicy.seriesCandidates(current, books).map(Book::id),
        )
    }

    @Test
    fun aLaterDownloadDoesNotShrinkTheImmediateOfflineWindow() {
        val candidates = listOf("two", "three", "four", "five").map { book(it) }

        val needed = KeepNextOfflinePolicy.downloadsNeeded(
            candidates = candidates,
            targetCount = 3,
            isKeptOffline = { it.id == "five" },
        )

        assertEquals(listOf("two", "three", "four"), needed.map(Book::id))
    }

    @Test
    fun ebookCompanionsStayInsideTheAudiobookWindow() {
        val candidates = listOf(
            book("two", hasEbook = true),
            book("three"),
            book("four", hasEbook = true, readAlong = true),
            book("five", hasEbook = true),
        )

        val needed = KeepNextOfflinePolicy.ebookCompanionsNeeded(
            candidates = candidates,
            targetCount = 3,
            isKeptOffline = { false },
        )

        assertEquals(listOf("two"), needed.map(Book::id))
    }

    @Test
    fun ebookCompanionsKeepIdentityAndUseTheEbookFormat() {
        val source = book("two", hasEbook = true).copy(primaryFileType = "M4B")

        val companion = KeepNextOfflinePolicy.ebookCompanionsNeeded(
            candidates = listOf(source),
            targetCount = 1,
            isKeptOffline = { false },
        ).single()

        assertEquals(source.uniqueKey, companion.uniqueKey)
        assertEquals(source.libraryId, companion.libraryId)
        assertEquals(AppMediaType.EBOOK, companion.mediaType)
        assertNull(companion.primaryFileType)
    }

    @Test
    fun ebookCompanionsSkipCopiesAlreadyKeptOffline() {
        val candidates = listOf(book("two", hasEbook = true), book("three", hasEbook = true))

        val needed = KeepNextOfflinePolicy.ebookCompanionsNeeded(
            candidates = candidates,
            targetCount = 2,
            isKeptOffline = { it.id == "two" && it.mediaType == AppMediaType.EBOOK },
        )

        assertEquals(listOf("three"), needed.map(Book::id))
    }

    @Test
    fun unsupportedPersistedCountsReturnToTheDefault() {
        assertEquals(5, KeepNextOfflineSettings.normalizeCount(5))
        assertEquals(1, KeepNextOfflineSettings.normalizeCount(4))
    }

    @Test
    fun explicitCompanionPreservesItsOwnSourceAndIsQueuedOnce() {
        val books = listOf(book("two", hasEbook = true), book("three"))
        val linked = book("ebook", connectionId = "reader").copy(
            source = BookSource.BOOKORBIT, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB",
        )
        val needed = KeepNextOfflinePolicy.ebookCompanionsNeeded(
            books, 2, books.associate { it.uniqueKey to linked },
        ) { false }
        assertEquals(listOf(linked), needed)
    }

    @Test
    fun ebookCompanionsAreOffByDefault() {
        assertFalse(KeepNextOfflineSettings().includeEbookCompanions)
    }

    private fun book(
        id: String,
        sequence: String? = null,
        finished: Boolean = false,
        libraryId: String = "library",
        connectionId: String = "connection",
        hasEbook: Boolean = false,
        readAlong: Boolean = false,
    ) = Book(
        id = id,
        title = id,
        seriesName = "Series",
        seriesNumber = sequence,
        isFinished = finished,
        libraryId = libraryId,
        connectionId = connectionId,
        source = BookSource.AUDIOBOOKSHELF,
        mediaType = AppMediaType.AUDIOBOOK,
        hasEbook = hasEbook,
        readAlongAvailable = readAlong,
    )
}
