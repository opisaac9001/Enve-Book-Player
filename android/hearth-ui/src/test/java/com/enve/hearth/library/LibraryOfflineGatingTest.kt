package com.enve.hearth.library

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryOfflineReadiness
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryOfflineGatingTest {

    private val audiobook = Book(id = "a", title = "A", source = BookSource.AUDIOBOOKSHELF)
    private val ebook = Book(id = "e", title = "E", source = BookSource.KOMGA, mediaType = AppMediaType.EBOOK, readAlongAvailable = true)

    @Test
    fun openingFollowsReadingMode() {
        assertTrue(libraryOpenListens(audiobook, readingEnabled = true))
        assertFalse(libraryOpenListens(ebook, readingEnabled = true))
        assertTrue(libraryOpenListens(ebook, readingEnabled = false))
    }

    @Test
    fun openingNeedsTheChosenMediumOfflineOrAServer() {
        val textOnly = LibraryOfflineReadiness(read = true)

        assertTrue(libraryOpenAllowed(textOnly, listen = false))
        assertFalse(libraryOpenAllowed(textOnly, listen = true))
        assertTrue(libraryOpenAllowed(LibraryOfflineReadiness(server = true), listen = true))
        assertTrue(libraryOpenAllowed(null, listen = true))
    }

    @Test
    fun downloadedFilterIsMediaAware() {
        val textOnly = LibraryOfflineReadiness(read = true)

        assertTrue(isDownloadedForMode(ebook, textOnly, readingEnabled = true))
        assertFalse(isDownloadedForMode(ebook, textOnly, readingEnabled = false))
        assertTrue(isDownloadedForMode(ebook, LibraryOfflineReadiness(listen = true, read = true), readingEnabled = false))
        assertFalse(isDownloadedForMode(audiobook, LibraryOfflineReadiness(server = true), readingEnabled = true))
        assertFalse(isDownloadedForMode(audiobook, null, readingEnabled = true))
    }

    @Test
    fun localFilesAreNotListedAsDownloads() {
        val local = Book(id = "l", title = "L", source = BookSource.LOCAL)

        assertFalse(isDownloadedForMode(local, LibraryOfflineReadiness(listen = true), readingEnabled = true))
    }
}
