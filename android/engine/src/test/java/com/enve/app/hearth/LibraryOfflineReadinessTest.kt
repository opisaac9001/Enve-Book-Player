package com.enve.app.hearth

import com.enve.app.data.offline.offlineDownloadKey
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.engine.library.LibraryOfflineReadiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryOfflineReadinessTest {

    private val connection = ProviderConnection(
        id = "abs-1",
        source = BookSource.AUDIOBOOKSHELF,
        name = "Home",
        serverUrl = "https://example.invalid",
        username = "reader",
    )

    @Test
    fun downloadedAudiobookIsListenReadyButNotReadReady() {
        val book = Book(id = "a", title = "A", source = BookSource.AUDIOBOOKSHELF, connectionId = "abs-1", hasEbook = true)

        val readiness = book.offlineReadiness(setOf(book.offlineDownloadKey), emptySet(), listOf(connection), profileServerSync = true)

        assertEquals(LibraryOfflineReadiness(listen = true, read = false, server = true, serverWrites = true), readiness)
    }

    @Test
    fun downloadedReadAloudEpubCarriesBothMedia() {
        val book = Book(
            id = "s",
            title = "S",
            source = BookSource.STORYTELLER,
            mediaType = AppMediaType.EBOOK,
            readAlongAvailable = true,
        )

        val readiness = book.offlineReadiness(emptySet(), setOf(book.offlineDownloadKey), emptyList(), profileServerSync = true)

        assertEquals(LibraryOfflineReadiness(listen = true, read = true), readiness)
    }

    @Test
    fun downloadedPlainEbookDoesNotClaimAudio() {
        val book = Book(id = "e", title = "E", source = BookSource.AUDIOBOOKSHELF, mediaType = AppMediaType.EBOOK, hasAudio = true)

        val readiness = book.offlineReadiness(emptySet(), setOf(book.offlineDownloadKey), emptyList(), profileServerSync = true)

        assertEquals(LibraryOfflineReadiness(listen = false, read = true), readiness)
    }

    @Test
    fun localBooksAreReadyForTheirOwnMediaWithoutAServer() {
        val book = Book(id = "l", title = "L", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK)

        val readiness = book.offlineReadiness(emptySet(), emptySet(), listOf(connection), profileServerSync = true)

        assertEquals(LibraryOfflineReadiness(listen = false, read = true), readiness)
    }

    @Test
    fun disabledOrOtherConnectionsDoNotCountAsServerAccess() {
        val book = Book(id = "a", title = "A", source = BookSource.AUDIOBOOKSHELF, connectionId = "abs-1")
        val unscoped = book.copy(connectionId = null)

        assertFalse(book.offlineReadiness(emptySet(), emptySet(), emptyList(), true).server)
        assertFalse(book.offlineReadiness(emptySet(), emptySet(), listOf(connection.copy(id = "abs-2")), true).server)
        assertFalse(unscoped.offlineReadiness(emptySet(), emptySet(), listOf(connection.copy(source = BookSource.KOMGA)), true).server)
        assertTrue(unscoped.offlineReadiness(emptySet(), emptySet(), listOf(connection), true).server)
    }

    @Test
    fun profileWithoutServerSyncKeepsAccessButBlocksServerWrites() {
        val book = Book(id = "a", title = "A", source = BookSource.AUDIOBOOKSHELF, connectionId = "abs-1")

        val readiness = book.offlineReadiness(emptySet(), emptySet(), listOf(connection), profileServerSync = false)

        assertTrue(readiness.server)
        assertFalse(readiness.serverWrites)
    }

    @Test
    fun availabilityRespectsReadingMode() {
        val readOnly = LibraryOfflineReadiness(read = true)

        assertTrue(readOnly.availableOffline(readingEnabled = true))
        assertFalse(readOnly.availableOffline(readingEnabled = false))
        assertFalse(readOnly.canListen)
        assertTrue(LibraryOfflineReadiness(server = true).canListen)
    }
}
