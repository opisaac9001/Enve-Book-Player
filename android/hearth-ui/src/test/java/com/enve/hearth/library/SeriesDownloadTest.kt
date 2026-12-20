package com.enve.hearth.library

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.core.data.provider.RemoteCatalogSort
import com.enve.core.data.provider.RemoteCatalogStatus
import com.enve.engine.library.LibraryDownloadState
import com.enve.engine.library.LibraryDownloadStatus
import com.enve.engine.library.RemoteLibraryPage
import com.enve.engine.library.RemoteLibraryRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesDownloadTest {
    private val request = RemoteLibraryRequest(
        catalog = RemoteCatalogRequest(seriesNames = setOf("Saga")),
        source = BookSource.SILO,
        connectionId = "silo",
    )

    private fun book(
        id: String,
        source: BookSource = BookSource.KOMGA,
        downloaded: Boolean = false,
        libraryId: String? = "lib",
        mediaType: AppMediaType = AppMediaType.EBOOK,
    ) = Book(
        id = id,
        title = "Issue $id",
        source = source,
        mediaType = mediaType,
        seriesName = "Saga",
        seriesNumber = id,
        connectionId = "c",
        libraryId = libraryId,
        isDownloaded = downloaded,
    )

    private fun state(status: LibraryDownloadStatus) = LibraryDownloadState(status = status)

    @Test
    fun queueKeepsReadingOrderAndSkipsDownloadedActiveAndUnsupportedWorks() {
        val books = listOf(
            book("1", downloaded = true),
            book("2"),
            book("3"),
            book("4"),
            book("5", source = BookSource.LOCAL),
            book("6"),
            book("7"),
            book("8"),
        )
        val states = mapOf(
            books[2].uniqueKey to state(LibraryDownloadStatus.QUEUED),
            books[3].uniqueKey to state(LibraryDownloadStatus.DOWNLOADING),
            books[5].uniqueKey to state(LibraryDownloadStatus.FAILED),
            books[6].uniqueKey to state(LibraryDownloadStatus.CANCELLED),
            books[7].uniqueKey to state(LibraryDownloadStatus.COMPLETED),
        )

        val queue = seriesDownloadQueue(books, states) { it.source != BookSource.LOCAL }

        assertEquals(listOf("2", "6", "7"), queue.map(Book::id))
    }

    @Test
    fun queueDoesNotRepeatAWorkThatAppearsTwice() {
        val queue = seriesDownloadQueue(listOf(book("1"), book("1"), book("2")), emptyMap()) { true }

        assertEquals(listOf("1", "2"), queue.map(Book::id))
    }

    @Test
    fun summaryCountsEligibleWorksOnly() {
        val books = listOf(book("1", downloaded = true), book("2"), book("3"), book("4"), book("5", source = BookSource.LOCAL))
        val states = mapOf(
            books[1].uniqueKey to state(LibraryDownloadStatus.DOWNLOADING),
            books[2].uniqueKey to state(LibraryDownloadStatus.FAILED),
        )

        val summary = seriesDownloadSummary(SeriesDownloadScope("Saga", books), states, gathering = false) { it.source != BookSource.LOCAL }

        assertEquals(SeriesDownloadSummary(total = 4, downloaded = 1, active = 1, failed = 1), summary)
        assertEquals(2, summary.remaining)
        assertEquals("Download series", summary.actionLabel)
        assertEquals("1 of 4 downloaded · 1 downloading · 1 failed", summary.caption)
        assertTrue(summary.actionEnabled)
    }

    @Test
    fun summaryLabelsFollowAggregateProgress() {
        assertEquals("Downloaded", SeriesDownloadSummary(total = 3, downloaded = 3).actionLabel)
        assertFalse(SeriesDownloadSummary(total = 3, downloaded = 3).actionEnabled)
        assertEquals("Downloading 2", SeriesDownloadSummary(total = 3, downloaded = 1, active = 2).actionLabel)
        assertFalse(SeriesDownloadSummary(total = 3, downloaded = 1, active = 2).actionEnabled)
        assertEquals("Try again", SeriesDownloadSummary(total = 3, downloaded = 2, failed = 1).actionLabel)
        assertEquals("Loading…", SeriesDownloadSummary(total = 3, gathering = true).actionLabel)
        assertFalse(SeriesDownloadSummary(total = 3, gathering = true).actionEnabled)
        val partial = SeriesDownloadSummary(total = 2, downloaded = 2, partial = true)
        assertEquals("Download series", partial.actionLabel)
        assertEquals("2 of 2+ downloaded", partial.caption)
        assertTrue(partial.actionEnabled)
    }

    @Test
    fun seriesRequestKeepsScopeAndDropsNarrowingFilters() {
        val displayed = RemoteLibraryRequest(
            catalog = RemoteCatalogRequest(
                search = "vol",
                mediaType = AppMediaType.EBOOK,
                sort = RemoteCatalogSort.RECENTLY_ADDED,
                genres = setOf("Space"),
                seriesNames = setOf("Saga"),
                status = RemoteCatalogStatus.UNREAD,
            ),
            source = BookSource.SILO,
            libraryId = "silo::comics",
            connectionId = "silo",
            excludedLibraryIds = setOf("silo::hidden"),
        )

        assertEquals(
            displayed.copy(
                catalog = RemoteCatalogRequest(
                    mediaType = AppMediaType.EBOOK,
                    sort = RemoteCatalogSort.RECENTLY_ADDED,
                    seriesNames = setOf("Saga"),
                ),
            ),
            seriesCatalogRequest(displayed, "Saga"),
        )
    }

    @Test
    fun detailsIncludeUnopenedBooksAcrossThreePages() = runBlocking {
        val filter = BookFilter(BookFilterKind.SERIES, "Saga")
        val request = RemoteLibraryRequest(catalog = filter.catalogRequest())
        val all = (1..127).map { book(it.toString(), source = BookSource.SILO) }
        val result = collectRemoteSeries(request) { query, cursor ->
            assertEquals(setOf("Saga"), query.catalog.seriesNames)
            val start = cursor?.get("lib")?.toInt() ?: 0
            val end = minOf(all.size, start + 50)
            RemoteLibraryPage(
                books = all.subList(start, end),
                nextCursors = if (end == all.size) emptyMap() else mapOf("lib" to end.toString()),
            )
        }
        val opened = all[55].copy(epubLocator = "chapter-8", epubProgress = 0.43f)
        val groups = filterTitleGroups(filter, listOf(opened) + result.books, emptyList())
        assertEquals(all.map(Book::id), groups.map { it.primary.id })
        assertEquals(opened, groups[55].primary)
        assertEquals(setOf("Ada North"), BookFilter(BookFilterKind.AUTHOR, "Ada North").catalogRequest().authors)
    }

    @Test
    fun remoteSeriesFollowsEveryLibraryCursorPastTheFirstPage() = runBlocking {
        val calls = mutableListOf<Map<String, String>?>()
        val pages = mapOf<Map<String, String>?, RemoteLibraryPage>(
            null to RemoteLibraryPage(
                books = listOf(book("1", libraryId = "a"), book("2", libraryId = "b")),
                nextCursors = mapOf("a" to "a2", "b" to "b2"),
            ),
            mapOf("a" to "a2", "b" to "b2") to RemoteLibraryPage(
                books = listOf(book("3", libraryId = "a"), book("4", libraryId = "b")),
                nextCursors = mapOf("a" to "a3"),
            ),
            mapOf("a" to "a3") to RemoteLibraryPage(books = listOf(book("5", libraryId = "a"))),
        )

        val result = collectRemoteSeries(request) { _, cursors ->
            calls += cursors
            pages.getValue(cursors)
        }

        assertTrue(result.complete)
        assertEquals(listOf("1", "2", "3", "4", "5"), result.books.map(Book::id))
        assertEquals(3, calls.size)
    }

    @Test
    fun remoteSeriesStopsOnARepeatedCursorAndReportsItIncomplete() = runBlocking {
        var calls = 0

        val result = collectRemoteSeries(request) { _, _ ->
            calls += 1
            RemoteLibraryPage(books = listOf(book("$calls", libraryId = "a")), nextCursors = mapOf("a" to "same"))
        }

        assertFalse(result.complete)
        assertEquals(2, calls)
        assertEquals(listOf("1", "2"), result.books.map(Book::id))
    }

    @Test
    fun remoteSeriesIsBoundedByThePageLimit() = runBlocking {
        var calls = 0

        val result = collectRemoteSeries(request, pageLimit = 4) { _, _ ->
            calls += 1
            RemoteLibraryPage(books = listOf(book("$calls", libraryId = "a")), nextCursors = mapOf("a" to "cursor-$calls"))
        }

        assertFalse(result.complete)
        assertEquals(4, calls)
    }

    @Test
    fun remoteSeriesAllowsABoundedRestartAfterAnExpiredCursor() = runBlocking {
        var calls = 0

        val result = collectRemoteSeries(request) { _, _ ->
            calls += 1
            RemoteLibraryPage(
                books = listOf(book("1", libraryId = "a")),
                nextCursors = mapOf("a" to "first"),
                restartedLibraryIds = if (calls > 1) setOf("a") else emptySet(),
            )
        }

        assertFalse(result.complete)
        assertEquals(REMOTE_LANE_RESTART_LIMIT + 2, calls)
        assertEquals(listOf("1"), result.books.map(Book::id))
    }

    @Test
    fun remoteSeriesKeepsLoadedBooksWhenALibraryFails() = runBlocking {
        val result = collectRemoteSeries(request) { _, cursors ->
            if (cursors == null) {
                RemoteLibraryPage(books = listOf(book("1", libraryId = "a")), nextCursors = mapOf("a" to "a2"))
            } else {
                RemoteLibraryPage(nextCursors = cursors, failedLibraryIds = cursors.keys, error = "failed")
            }
        }

        assertFalse(result.complete)
        assertEquals(listOf("1"), result.books.map(Book::id))
    }

    @Test
    fun noticeNamesEveryOutcome() {
        assertEquals("Downloading 3 books from \"Saga\".", seriesDownloadNotice("Saga", 3, 0, 0, complete = true))
        assertEquals(
            "Everything in \"Saga\" is already downloaded or queued.",
            seriesDownloadNotice("Saga", 0, 0, 0, complete = true),
        )
        assertEquals(
            "Downloading 1 book from \"Saga\". Couldn't prepare 2 downloads. Check the server connection and try again. " +
                "1 can't be downloaded. Couldn't load the whole series. Try again to add the rest.",
            seriesDownloadNotice("Saga", 1, 2, 1, complete = false),
        )
    }
}
