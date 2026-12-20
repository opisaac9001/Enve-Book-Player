package com.enve.hearth.detail

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryDownloadState
import com.enve.engine.library.LibraryDownloadStatus
import com.enve.hearth.library.EditionFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DetailFormatRowsTest {
    private val audio = Book(id = "1", title = "Dune", source = BookSource.AUDIOBOOKSHELF, connectionId = "abs", mediaType = AppMediaType.AUDIOBOOK)
    private val ebook = Book(id = "9", title = "Dune", source = BookSource.KOMGA, connectionId = "komga", mediaType = AppMediaType.EBOOK)

    @Test
    fun audiobookListsEachEditionWithItsOwnBook() {
        val rows = detailFormatRows(audio, null, ebook, readingEnabled = true)
        assertEquals(listOf(EditionFormat.LISTEN, EditionFormat.READ), rows.map { it.format })
        assertSame(audio, rows[0].book)
        assertSame(ebook, rows[1].book)
    }

    @Test
    fun ebookPutsReadFirstAndReadAlongUsesNarratedEdition() {
        val narrated = audio.copy(readAlongAvailable = true)
        val rows = detailFormatRows(ebook, narrated, null, readingEnabled = true)
        assertEquals(listOf(EditionFormat.READ, EditionFormat.LISTEN, EditionFormat.READ_ALONG), rows.map { it.format })
        assertSame(narrated, rows[2].book)
    }

    @Test
    fun readingDisabledHidesReadRow() {
        assertEquals(listOf(EditionFormat.LISTEN), detailFormatRows(audio, null, ebook, readingEnabled = false).map { it.format })
    }

    @Test
    fun resumeLinesStayPerEdition() {
        assertEquals("Not started", formatResumeLine(audio, EditionFormat.LISTEN))
        assertEquals("40% read", formatResumeLine(ebook.copy(epubProgress = 0.4f), EditionFormat.READ))
        assertEquals("Finished", formatResumeLine(audio.copy(isFinished = true), EditionFormat.LISTEN))
        assertEquals("Not started", formatResumeLine(audio.copy(epubProgress = 0.4f), EditionFormat.LISTEN))
    }

    @Test
    fun downloadStatusMapsToControls() {
        assertEquals(FormatDownloadAction.START, formatDownload(audio, LibraryDownloadState(), canDownload = true)?.action)
        assertNull(formatDownload(audio, LibraryDownloadState(), canDownload = false))
        assertEquals(
            FormatDownloadAction.CANCEL,
            formatDownload(audio, LibraryDownloadState(LibraryDownloadStatus.DOWNLOADING, 0.5f), canDownload = true)?.action,
        )
        assertEquals("Downloading 50%", formatDownload(audio, LibraryDownloadState(LibraryDownloadStatus.DOWNLOADING, 0.5f), true)?.label)
        assertEquals(FormatDownloadAction.REMOVE, formatDownload(audio.copy(isDownloaded = true), LibraryDownloadState(), true)?.action)
        assertEquals(FormatDownloadAction.RETRY, formatDownload(audio, LibraryDownloadState(LibraryDownloadStatus.FAILED), true)?.action)
        assertEquals(FormatDownloadAction.NONE, formatDownload(audio.copy(source = BookSource.LOCAL), LibraryDownloadState(), true)?.action)
    }
}
