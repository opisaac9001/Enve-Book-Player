package com.enve.hearth.detail

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryDownloadState
import com.enve.engine.library.LibraryDownloadStatus
import com.enve.engine.library.LibraryOfflineReadiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailOfflineGatesTest {

    private val serverBook = Book(id = "s", title = "Server", source = BookSource.AUDIOBOOKSHELF, connectionId = "abs")
    private val localBook = Book(id = "l", title = "Local", source = BookSource.LOCAL)

    @Test
    fun mediumAccessPrefersOfflineFilesOverServer() {
        val readiness = LibraryOfflineReadiness(listen = true, read = false, server = true)

        assertEquals(MediumAccess.OFFLINE, mediumAccess(readiness, listen = true))
        assertEquals(MediumAccess.SERVER, mediumAccess(readiness, listen = false))
        assertEquals(MediumAccess.UNAVAILABLE, mediumAccess(LibraryOfflineReadiness(), listen = false))
        assertNull(mediumAccess(null, listen = true))
    }

    @Test
    fun summaryIsQuietWhenEverythingStreams() {
        assertNull(detailOfflineSummary(MediumAccess.SERVER, MediumAccess.SERVER, "Ebook"))
        assertNull(detailOfflineSummary(null, null, "Ebook"))
    }

    @Test
    fun summaryNamesEachMediumWhenReadinessDiffers() {
        assertEquals("Available offline", detailOfflineSummary(MediumAccess.OFFLINE, MediumAccess.OFFLINE, "Ebook"))
        assertEquals("Available offline", detailOfflineSummary(MediumAccess.OFFLINE, null, "Ebook"))
        assertEquals(
            "Audio available offline · Ebook needs a connection",
            detailOfflineSummary(MediumAccess.OFFLINE, MediumAccess.SERVER, "Ebook"),
        )
        assertEquals(
            "Audio needs its source enabled · Comic available offline",
            detailOfflineSummary(MediumAccess.UNAVAILABLE, MediumAccess.OFFLINE, "Comic"),
        )
    }

    @Test
    fun localBooksHideServerOnlyActions() {
        val gates = detailActionGates(localBook, LibraryOfflineReadiness(listen = true))

        assertFalse(gates.download)
        assertFalse(gates.serverCollections)
        assertFalse(gates.listeningHistory)
        assertFalse(gates.serverReset)
        assertTrue(gates.delete)
        assertTrue(gates.editMetadata)
        assertTrue(gates.fetchChapters)
    }

    @Test
    fun disabledSourceKeepsOnlyOfflineFriendlyActions() {
        val gates = detailActionGates(serverBook, LibraryOfflineReadiness(listen = true))

        assertFalse(gates.download)
        assertFalse(gates.editMetadata)
        assertFalse(gates.serverCollections)
        assertFalse(gates.delete)
        assertTrue(gates.fetchChapters)
        assertFalse(detailActionGates(serverBook, LibraryOfflineReadiness()).fetchChapters)
    }

    @Test
    fun profileWithoutServerSyncCanDownloadButNotWriteToTheServer() {
        val gates = detailActionGates(serverBook, LibraryOfflineReadiness(server = true, serverWrites = false))

        assertTrue(gates.download)
        assertTrue(gates.fetchChapters)
        assertFalse(gates.editMetadata)
        assertFalse(gates.serverCollections)
        assertFalse(gates.listeningHistory)
        assertFalse(gates.serverReset)
    }

    @Test
    fun serverBooksKeepActionsWhileReadinessLoads() {
        val gates = detailActionGates(serverBook, null)

        assertTrue(gates.download)
        assertTrue(gates.serverReset)
        assertFalse(gates.delete)
    }

    @Test
    fun downloadPillStaysForExistingOrActiveDownloadsWithoutAServer() {
        val gates = detailActionGates(serverBook, LibraryOfflineReadiness())

        assertFalse(showsDownloadPill(serverBook, LibraryDownloadState(), gates))
        assertTrue(showsDownloadPill(serverBook.copy(isDownloaded = true), LibraryDownloadState(), gates))
        assertTrue(showsDownloadPill(serverBook, LibraryDownloadState(status = LibraryDownloadStatus.DOWNLOADING), gates))
    }
}
