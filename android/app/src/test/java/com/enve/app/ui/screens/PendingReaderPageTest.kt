package com.enve.app.ui.screens

import com.enve.core.data.local.PendingProgressPush
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.SyncSnapshot
import org.junit.Assert.*
import org.junit.Test

class PendingReaderPageTest {
    private val book = Book("reading", "A Book", mediaType = AppMediaType.EBOOK, source = BookSource.LOCAL,
        connectionId = "one", primaryFileType = "PDF", epubProgress = 0.25f, epubLocator = "{\"page\":5}").toCachedBook()
    private val pending = PendingProgressPush("reading", BookSource.LOCAL.name, "one", "EBOOK", 0.25f, false, 100)

    @Test fun nativeLibraryRestoresExactOneBasedPagesAndRespectsRewinds() {
        val cached = book.copy(source = BookSource.ENVE_LIBRARY.name, lastReadTime = 100L)
        val snapshot = SyncSnapshot(percentage = 0.85f, locatorJson = """{"page":2}""", updatedAt = 110L, source = "Enve Library")
        assertEquals(1, libraryReaderPage(ReaderFormat.PDF, 20, cached, null, snapshot))
        val reset = snapshot.copy(percentage = 0f, locatorJson = null, isReset = true)
        assertEquals(0, libraryReaderPage(ReaderFormat.PDF, 20, cached, null, reset))
        assertEquals(4, libraryReaderPage(ReaderFormat.PDF, 20, cached, null, reset.copy(updatedAt = 90L)))
        assertEquals(4, libraryReaderPage(ReaderFormat.PDF, 20, cached, null, snapshot.copy(updatedAt = 90L)))
        assertEquals(0, libraryReaderPage(ReaderFormat.CBZ, 20, null, null, snapshot.copy(locatorJson = """{"page":1}""")))
    }

    @Test fun mixedReadingChoosesPagesUsingTheReaderTimeOnly() {
        val cached = book.copy(source = BookSource.ENVE_LIBRARY.name, mediaType = "AUDIOBOOK",
            hasEbook = true, hasAudio = true, lastReadTime = 500L, readProgress = 0.95f,
            epubLocator = """{"page":5,"observedAt":100}""")
        val server = SyncSnapshot(percentage = 0.1f, locatorJson = """{"page":2}""", updatedAt = 200L, source = "Enve Library")
        assertEquals(1, libraryReaderPage(ReaderFormat.PDF, 20, cached, null, server))
        assertEquals(4, libraryReaderPage(ReaderFormat.PDF, 20, cached.copy(lastReadTime = 40L), null, server.copy(updatedAt = 90L)))
        assertEquals(0, libraryReaderPage(ReaderFormat.PDF, 20, cached.copy(epubLocator = null, epubProgress = null), null, null))
        val saved = buildPageLocator(ReaderFormat.CBZ, 4, BookSource.ENVE_LIBRARY)
        assertEquals(4, parseSavedPage(saved, ReaderFormat.CBZ))
        assertTrue(requireNotNull(saved).contains("observedAt"))
        assertEquals("cbz-page:5", buildPageLocator(ReaderFormat.CBZ, 4, BookSource.BOOKORBIT))
    }

    @Test fun pendingRewindRestoresTheAcceptedPageRatherThanTheFurthestPage() {
        assertEquals(4, commandReaderPage(book, pending, ReaderFormat.PDF, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertEquals(4, commandReaderPage(book.copy(primaryFileType = "CBZ", epubLocator = "cbz-page:5"), pending, ReaderFormat.CBZ, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertEquals(0, commandReaderPage(book.copy(epubProgress = 0f, epubLocator = null), pending.copy(percentage = 0f), ReaderFormat.PDF, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
    }

    @Test fun unrelatedOrStaleWritesDoNotOverrideOrdinaryReaderRestore() {
        assertNull(commandReaderPage(book, null, ReaderFormat.PDF, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertNull(commandReaderPage(book, pending.copy(connectionKey = "two"), ReaderFormat.PDF, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertNull(commandReaderPage(book, pending.copy(source = BookSource.AUDIOBOOKSHELF.name), ReaderFormat.PDF, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertNull(commandReaderPage(book, pending.copy(bookId = "other"), ReaderFormat.PDF, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertNull(commandReaderPage(book, pending.copy(percentage = 0.9f), ReaderFormat.PDF, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertNull(commandReaderPage(book, pending.copy(mediaType = "AUDIOBOOK"), ReaderFormat.PDF, 20, book.cacheKey, BookSource.LOCAL.name, "one"))
    }
    @Test fun explicitSharedPageSurvivesLocalOnlyOrAcknowledgedWritesAndUnknownOriginalCount() {
        val marked = book.copy(epubLocator = "{\"page\":5,\"enveSharedPosition\":true}", pageCount = null)
        assertEquals(4, commandReaderPage(marked, null, ReaderFormat.PDF, 100, book.cacheKey, BookSource.LOCAL.name, "one"))
        val start = marked.copy(epubLocator = "{\"enveSharedPosition\":true}", epubProgress = 0f)
        assertEquals(0, commandReaderPage(start, null, ReaderFormat.PDF, 100, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertNull(commandReaderPage(marked, null, ReaderFormat.PDF, 3, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertNull(commandReaderPage(marked, null, ReaderFormat.EPUB, 100, book.cacheKey, BookSource.LOCAL.name, "one"))
        assertNull(commandReaderPage(marked, null, ReaderFormat.PDF, 100, book.cacheKey, BookSource.LOCAL.name, "two"))
        assertNull(commandReaderPage(marked, null, ReaderFormat.PDF, 100, book.cacheKey, BookSource.AUDIOBOOKSHELF.name, "one"))
        assertNull(commandReaderPage(marked.copy(epubLocator = "{\"page\":\"5\",\"enveSharedPosition\":true}"), null,
            ReaderFormat.PDF, 100, book.cacheKey, BookSource.LOCAL.name, "one"))
    }

}
