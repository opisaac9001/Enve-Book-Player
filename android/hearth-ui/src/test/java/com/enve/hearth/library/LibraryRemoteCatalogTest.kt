package com.enve.hearth.library

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.provider.RemoteCatalogFacet
import com.enve.core.data.provider.RemoteCatalogFacetValues
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.core.data.provider.RemoteCatalogSort
import com.enve.core.data.provider.RemoteCatalogStatus
import com.enve.engine.library.RemoteLibraryFacetValues
import com.enve.engine.library.RemoteLibraryPage
import com.enve.engine.library.RemoteLibraryRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRemoteCatalogTest {
    private val selection = LibrarySelection(BookSource.SILO, "silo::fiction", "silo")

    private fun plan(
        facet: LibraryFacet = LibraryFacet.BOOKS,
        status: StatusFilter = StatusFilter.ALL,
        media: MediaFilter = MediaFilter.ALL,
        selection: LibrarySelection = this.selection,
        scopeSource: BookSource? = BookSource.SILO,
        advanced: LibraryAdvancedFilters = LibraryAdvancedFilters(),
        sort: List<SortDescriptor> = DEFAULT_SORT,
        query: String = "",
        siloEnabled: Boolean = true,
        readingEnabled: Boolean = true,
    ) = libraryCatalogPlan(facet, status, media, selection, scopeSource, advanced, sort, query, siloEnabled, setOf("silo::hidden"), readingEnabled)

    @Test
    fun browsingSiloBooksSendsSearchFiltersAndScopeToTheServer() {
        val result = plan(
            media = MediaFilter.AUDIOBOOKS,
            advanced = LibraryAdvancedFilters(genres = setOf("Fantasy"), languages = setOf("English")),
            query = "  dune ",
        )

        assertEquals(
            RemoteLibraryRequest(
                catalog = RemoteCatalogRequest(
                    search = "dune",
                    mediaType = AppMediaType.AUDIOBOOK,
                    sort = RemoteCatalogSort.RECENTLY_ADDED,
                    genres = setOf("Fantasy"),
                    languages = setOf("English"),
                ),
                source = BookSource.SILO,
                libraryId = "silo::fiction",
                connectionId = "silo",
                excludedLibraryIds = setOf("silo::hidden"),
            ),
            result.request,
        )
        assertNull(result.cachedNotice)
        assertNull(result.sortNotice)
    }

    @Test
    fun allSourcesBrowsingStaysLiveWhileOtherProvidersOrDisabledSiloStayLocal() {
        assertTrue(plan(selection = LibrarySelection(), scopeSource = null).live)
        assertEquals(LibraryCatalogPlan(), plan(scopeSource = BookSource.KOMGA))
        assertEquals(LibraryCatalogPlan(), plan(siloEnabled = false))
        assertEquals(LibraryCatalogPlan(), plan(facet = LibraryFacet.SHELVES))
    }

    @Test
    fun unsupportedSiloFiltersFallBackToCachedBooksWithAVisibleReason() {
        listOf(
            plan(advanced = LibraryAdvancedFilters(minimumRating = 4f)),
            plan(advanced = LibraryAdvancedFilters(series = SeriesFilter.STANDALONE)),
            plan(advanced = LibraryAdvancedFilters(series = SeriesFilter.IN_SERIES)),
            plan(advanced = LibraryAdvancedFilters(series = SeriesFilter.STANDALONE, seriesNames = setOf("Dune"))),
            plan(media = MediaFilter.COMICS),
            plan(media = MediaFilter.COMICS, facet = LibraryFacet.AUTHORS),
        ).forEach { result ->
            assertFalse(result.live)
            assertNull(result.directory)
            assertTrue(result.siloInScope)
            assertTrue(result.cachedNotice.orEmpty().contains("cached books only"))
        }
    }

    @Test
    fun statusFiltersGoToTheServerWhileDownloadedStaysLocal() {
        mapOf(
            StatusFilter.ALL to RemoteCatalogStatus.ALL,
            StatusFilter.CURRENTLY_READING to RemoteCatalogStatus.IN_PROGRESS,
            StatusFilter.UNREAD to RemoteCatalogStatus.UNREAD,
            StatusFilter.FINISHED to RemoteCatalogStatus.FINISHED,
            StatusFilter.LISTENING to RemoteCatalogStatus.LISTENING,
            StatusFilter.READING to RemoteCatalogStatus.READING,
        ).forEach { (status, remote) ->
            assertEquals(remote, plan(status = status).request?.catalog?.status)
        }

        val downloaded = plan(status = StatusFilter.DOWNLOADED)
        assertFalse(downloaded.live)
        assertTrue(downloaded.siloInScope)
        assertNull(downloaded.cachedNotice)
    }

    @Test
    fun pickedNamesAreSentToTheServerAndANamedSeriesStaysLive() {
        val result = plan(
            advanced = LibraryAdvancedFilters(
                series = SeriesFilter.IN_SERIES,
                authors = setOf("Frank Herbert"),
                narrators = setOf("Scott Brick"),
                seriesNames = setOf("Dune"),
            ),
        )

        val catalog = result.request!!.catalog
        assertEquals(setOf("Frank Herbert"), catalog.authors)
        assertEquals(setOf("Scott Brick"), catalog.narrators)
        assertEquals(setOf("Dune"), catalog.seriesNames)
        assertNull(result.cachedNotice)
    }

    @Test
    fun browsingNamesAsksTheServerDirectoryInsteadOfLoadingBooks() {
        val scope = RemoteLibraryRequest(
            catalog = RemoteCatalogRequest(mediaType = AppMediaType.AUDIOBOOK),
            source = BookSource.SILO,
            libraryId = "silo::fiction",
            connectionId = "silo",
            excludedLibraryIds = setOf("silo::hidden"),
        )
        mapOf(
            LibraryFacet.AUTHORS to RemoteCatalogFacet.AUTHOR,
            LibraryFacet.NARRATORS to RemoteCatalogFacet.NARRATOR,
            LibraryFacet.SERIES to RemoteCatalogFacet.SERIES,
        ).forEach { (facet, remote) ->
            val result = plan(facet = facet, media = MediaFilter.AUDIOBOOKS, query = " her ")
            assertNull(result.request)
            assertEquals(RemoteNameDirectoryRequest(scope, remote, "her"), result.directory)
            assertEquals(scope, result.optionsRequest)
            assertFalse(result.directoryIncludesLocal)
            assertNull(result.cachedNotice)
            assertNull(result.directoryNotice)
        }

        val allSources = plan(facet = LibraryFacet.AUTHORS, selection = LibrarySelection(), scopeSource = null, status = StatusFilter.UNREAD)
        assertTrue(allSources.directoryIncludesLocal)
        assertTrue(allSources.directoryNotice.orEmpty().contains("whole library"))
        assertNull(plan(facet = LibraryFacet.AUTHORS, advanced = LibraryAdvancedFilters(authors = setOf("Frank Herbert"))).directoryNotice)

        assertEquals(LibraryCatalogPlan(), plan(facet = LibraryFacet.AUTHORS, scopeSource = BookSource.KOMGA))
        assertEquals(LibraryCatalogPlan(), plan(facet = LibraryFacet.AUTHORS, siloEnabled = false))
    }

    @Test
    fun theNameDirectoryKeepsNamesFromOtherProviders() {
        val books = listOf(
            book("one", BookSource.KOMGA, author = "Ursula K. Le Guin, Frank Herbert", narrator = "Rob Inglis", series = "Earthsea"),
            book("two", BookSource.LOCAL, author = "ursula k. le guin", series = " Hainish "),
            book("three", BookSource.SILO, author = "Cached Silo Author", narrator = "Cached Narrator", series = "Cached Series"),
        )

        assertEquals(
            listOf("Brandon Sanderson", "Frank Herbert", "Ursula K. Le Guin"),
            mergeDirectoryNames(localDirectoryNames(books, RemoteCatalogFacet.AUTHOR), listOf("Brandon Sanderson", "Frank Herbert"), ""),
        )
        assertEquals(
            listOf("Brandon Sanderson", "Frank Herbert"),
            mergeDirectoryNames(localDirectoryNames(books, RemoteCatalogFacet.AUTHOR), listOf("Brandon Sanderson"), "AN"),
        )
        assertEquals(listOf("Rob Inglis"), mergeDirectoryNames(localDirectoryNames(books, RemoteCatalogFacet.NARRATOR), emptyList(), ""))
        assertEquals(
            listOf("Earthsea", "Hainish"),
            mergeDirectoryNames(localDirectoryNames(books, RemoteCatalogFacet.SERIES), emptyList(), ""),
        )
    }

    @Test
    fun pickedNamesFilterLocalBooksByEachListedContributor() {
        val shared = book("shared", BookSource.KOMGA, author = "Terry Pratchett, Neil Gaiman", narrator = "Martin Jarvis", series = "Good Omens")
        val solo = book("solo", BookSource.KOMGA, author = "Neil Gaiman", narrator = "Neil Gaiman")
        val other = book("other", BookSource.LOCAL, author = "Terry Pratchettson", series = "Other")

        fun matching(filters: LibraryAdvancedFilters) =
            listOf(shared, solo, other).filter { LibraryAdvancedFilterPolicy.matches(it, filters) }.map(Book::title)

        assertEquals(listOf("shared"), matching(LibraryAdvancedFilters(authors = setOf("terry pratchett"))))
        assertEquals(listOf("shared", "solo"), matching(LibraryAdvancedFilters(authors = setOf("Neil Gaiman"))))
        assertEquals(listOf("solo"), matching(LibraryAdvancedFilters(authors = setOf("Neil Gaiman"), narrators = setOf("Neil Gaiman"))))
        assertEquals(listOf("shared"), matching(LibraryAdvancedFilters(seriesNames = setOf("Good Omens"))))
    }

    @Test
    fun savedFiltersKeepPickedNamesAndOlderValuesDecodeWithoutThem() {
        val older = decodeAdvancedFilters("g=RmFudGFzeQ;l=RW5nbGlzaA;r=4.0;s=IN_SERIES")
        assertEquals(LibraryAdvancedFilters(setOf("Fantasy"), setOf("English"), 4f, SeriesFilter.IN_SERIES), older)

        val named = LibraryAdvancedFilters(
            genres = setOf("Fantasy"),
            authors = setOf("Le Guin, Ursula K.", "Frank; Herbert=1"),
            narrators = setOf("Rob Inglis"),
            seriesNames = setOf("Earthsea"),
        )
        assertEquals(named, decodeAdvancedFilters(encodeAdvancedFilters(named)))
        assertEquals(LibraryAdvancedFilters(authors = setOf("Solo")), decodeAdvancedFilters(encodeAdvancedFilters(LibraryAdvancedFilters(authors = setOf("Solo")))))
        assertEquals("", encodeAdvancedFilters(LibraryAdvancedFilters()))
        assertEquals(3, libraryActiveFilterCount(StatusFilter.ALL, MediaFilter.ALL, named.copy(genres = emptySet(), authors = setOf("One"))))
    }

    @Test
    fun onlyTitleAscendingAndRecentDescendingSortOnTheServer() {
        assertEquals(RemoteCatalogSort.TITLE, remoteCatalogSort(listOf(SortDescriptor(LibrarySort.TITLE, SortDirection.ASCENDING))))
        assertEquals(RemoteCatalogSort.RECENTLY_ADDED, remoteCatalogSort(emptyList()))
        assertNull(remoteCatalogSort(listOf(SortDescriptor(LibrarySort.TITLE, SortDirection.DESCENDING))))
        assertNull(remoteCatalogSort(DEFAULT_SORT + SortDescriptor(LibrarySort.AUTHOR, SortDirection.ASCENDING)))

        val fallback = plan(sort = listOf(SortDescriptor(LibrarySort.AUTHOR, SortDirection.ASCENDING)))
        assertEquals(RemoteCatalogSort.TITLE, fallback.request?.catalog?.sort)
        assertTrue(fallback.sortNotice.orEmpty().contains("by title"))
    }

    @Test
    fun listeningOnlyModeAsksTheServerForAudiobooks() {
        assertEquals(AppMediaType.AUDIOBOOK, plan(readingEnabled = false).request?.catalog?.mediaType)
        assertNull(plan().request?.catalog?.mediaType)
    }

    @Test
    fun mergedPagesHoldBackLocalBooksPastTheLastLoadedServerBook() {
        val comparator = remoteCatalogComparator(RemoteCatalogSort.TITLE)
        val local = listOf(book("zeta", BookSource.KOMGA), book("alpha", BookSource.KOMGA), book("kappa", BookSource.KOMGA))
        val remote = listOf(book("beta"), book("lambda"))

        assertEquals(listOf("alpha", "beta", "kappa", "lambda"), mergeCatalogPages(local, remote, comparator, remoteHasMore = true).map(Book::title))
        assertEquals(
            listOf("alpha", "beta", "kappa", "lambda", "zeta"),
            mergeCatalogPages(local, remote, comparator, remoteHasMore = false).map(Book::title),
        )
    }

    @Test
    fun filterOptionsAreCappedWhileSelectionsStayVisible() {
        val available = (1..30).map { "Genre %02d".format(it) }
        val (shown, hasMore) = visibleFilterOptions(available, selected = setOf("Picked"), typeahead = "")

        assertEquals(REMOTE_FILTER_OPTION_CAP + 1, shown.size)
        assertTrue("Picked" in shown)
        assertTrue(hasMore)

        val (matching, more) = visibleFilterOptions(available, selected = setOf("Picked"), typeahead = "genre 0")
        assertEquals(listOf("Genre 01", "Genre 02", "Genre 03", "Genre 04", "Genre 05", "Genre 06", "Genre 07", "Genre 08", "Genre 09", "Picked"), matching)
        assertFalse(more)
    }

    @Test
    fun aNewQueryDiscardsTheOldResultsAndOnlyTheLatestResponseLands() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        val first = RemoteLibraryRequest(source = BookSource.SILO)
        val second = first.copy(libraryId = "silo::fiction")

        pager.submit(first)
        yield()
        calls[0].page.complete(RemoteLibraryPage(listOf(book("old")), mapOf("lib" to "c1")))
        yield()
        assertEquals(listOf("old"), pager.state.value.books.map(Book::title))

        pager.submit(second)
        assertTrue(pager.state.value.books.isEmpty())
        assertTrue(pager.state.value.loading)
        yield()
        pager.submit(first)
        yield()
        calls[1].page.complete(RemoteLibraryPage(listOf(book("stale"))))
        calls[2].page.complete(RemoteLibraryPage(listOf(book("fresh"))))
        yield()

        assertEquals(first, pager.state.value.request)
        assertEquals(listOf("fresh"), pager.state.value.books.map(Book::title))
        assertFalse(pager.state.value.hasMore)
    }

    @Test
    fun loadMoreAppendsAndAFailedPageCanBeRetriedWithTheSameCursors() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        pager.submit(RemoteLibraryRequest(source = BookSource.SILO))
        yield()
        calls[0].page.complete(RemoteLibraryPage(listOf(book("a")), mapOf("lib" to "c1")))
        yield()

        pager.loadMore()
        yield()
        assertEquals(mapOf("lib" to "c1"), calls[1].cursors)
        calls[1].page.complete(RemoteLibraryPage(error = "Couldn't reach Silo."))
        yield()
        assertEquals("Couldn't reach Silo.", pager.state.value.error)
        assertEquals(listOf("a"), pager.state.value.books.map(Book::title))

        pager.retry()
        yield()
        assertEquals(mapOf("lib" to "c1"), calls[2].cursors)
        calls[2].page.complete(RemoteLibraryPage(listOf(book("b"))))
        yield()
        assertEquals(listOf("a", "b"), pager.state.value.books.map(Book::title))
        assertNull(pager.state.value.error)
        assertFalse(pager.state.value.hasMore)
    }

    @Test
    fun typingDebouncesWhileOtherChangesFetchImmediately() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        val base = RemoteLibraryRequest(catalog = RemoteCatalogRequest(search = "d"), source = BookSource.SILO)

        pager.submit(base)
        yield()
        assertEquals(1, calls.size)

        pager.submit(base.copy(catalog = base.catalog.copy(search = "du")))
        yield()
        assertEquals(1, calls.size)
        pager.submit(base.copy(catalog = base.catalog.copy(search = "dun")))
        delay(REMOTE_SEARCH_DEBOUNCE_MS + 100)
        assertEquals(2, calls.size)
        assertEquals("dun", calls[1].request.catalog.search)

        pager.submit(calls[1].request.copy(libraryId = "silo::fiction"))
        yield()
        assertEquals(3, calls.size)
        calls.forEach { it.page.cancel() }
    }

    @Test
    fun aConnectionChangeRestartsTheSameQuery() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        val request = RemoteLibraryRequest(source = BookSource.SILO)

        pager.submit(request, listOf("silo" to "https://a"))
        yield()
        pager.submit(request, listOf("silo" to "https://a"))
        yield()
        assertEquals(1, calls.size)
        pager.submit(request, listOf("silo" to "https://b"))
        yield()
        assertEquals(2, calls.size)
        calls.forEach { it.page.cancel() }
    }

    @Test
    fun aFailedRefreshKeepsTheBooksAndCursorsAlreadyLoaded() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        pager.submit(RemoteLibraryRequest(source = BookSource.SILO))
        yield()
        calls[0].page.complete(RemoteLibraryPage(listOf(book("a", library = "one")), mapOf("one" to "o1"), replacedLibraryIds = setOf("one")))
        yield()

        pager.reload()
        assertEquals(listOf("a"), pager.state.value.books.map(Book::title))
        assertTrue(pager.state.value.loading)
        yield()
        assertNull(calls[1].cursors)
        calls[1].page.complete(RemoteLibraryPage(error = "Couldn't load the server library."))
        yield()
        assertEquals(listOf("a"), pager.state.value.books.map(Book::title))
        assertEquals(mapOf("one" to "o1"), pager.state.value.nextCursors)
        assertEquals("Couldn't load the server library.", pager.state.value.error)

        pager.retry()
        yield()
        assertNull(calls[2].cursors)
        calls[2].page.complete(RemoteLibraryPage(listOf(book("downloaded", library = "one")), offline = true))
        yield()
        assertEquals(listOf("a"), pager.state.value.books.map(Book::title))
        assertFalse(pager.state.value.offline)
        assertTrue(pager.state.value.error.orEmpty().startsWith("Couldn't load"))

        pager.retry()
        yield()
        assertNull(calls[3].cursors)
        calls[3].page.complete(RemoteLibraryPage(listOf(book("b", library = "one")), replacedLibraryIds = setOf("one")))
        yield()
        assertEquals(listOf("b"), pager.state.value.books.map(Book::title))
        assertNull(pager.state.value.error)
        assertFalse(pager.state.value.hasMore)
    }

    @Test
    fun aPartlyFailedRefreshReplacesOnlyTheLibrariesThatLoaded() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        pager.submit(RemoteLibraryRequest(source = BookSource.SILO))
        yield()
        calls[0].page.complete(twoLibraryFirstPage())
        yield()

        pager.reload()
        yield()
        calls[1].page.complete(
            RemoteLibraryPage(
                books = listOf(book("b9", library = "two")),
                nextCursors = mapOf("two" to "t9"),
                replacedLibraryIds = setOf("two"),
                failedLibraryIds = setOf("one"),
                error = "Couldn't load some server results.",
            ),
        )
        yield()

        assertEquals(listOf("a1", "b9"), pager.state.value.books.map(Book::title))
        assertEquals(mapOf("one" to "o1", "two" to "t9"), pager.state.value.nextCursors)
        assertEquals(setOf("one"), pager.state.value.failedLibraryIds)
        assertEquals("Couldn't load some server results.", pager.state.value.error)
    }

    @Test
    fun aFailedLibraryKeepsItsPlaceWhileTheHealthyOneKeepsPaging() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        pager.submit(RemoteLibraryRequest(source = BookSource.SILO))
        yield()
        calls[0].page.complete(twoLibraryFirstPage())
        yield()

        pager.loadMore()
        yield()
        assertEquals(mapOf("one" to "o1", "two" to "t1"), calls[1].cursors)
        calls[1].page.complete(
            RemoteLibraryPage(
                books = listOf(book("b2", library = "two")),
                nextCursors = mapOf("one" to "o1", "two" to "t2"),
                failedLibraryIds = setOf("one"),
                error = "Couldn't load more books.",
            ),
        )
        yield()
        assertEquals(listOf("a1", "b1", "b2"), pager.state.value.books.map(Book::title))
        assertEquals(mapOf("one" to "o1", "two" to "t2"), pager.state.value.nextCursors)
        assertEquals("Couldn't load more books.", pager.state.value.error)

        pager.loadMore()
        yield()
        assertEquals(mapOf("one" to "o1", "two" to "t2"), calls[2].cursors)
        calls[2].page.complete(
            RemoteLibraryPage(
                books = listOf(book("b3", library = "two")),
                nextCursors = mapOf("one" to "o1"),
                failedLibraryIds = setOf("one"),
                error = "Couldn't load more books.",
            ),
        )
        yield()
        assertEquals(listOf("a1", "b1", "b2", "b3"), pager.state.value.books.map(Book::title))
        assertEquals(mapOf("one" to "o1"), pager.state.value.nextCursors)
        assertEquals(setOf("one"), pager.state.value.failedLibraryIds)

        pager.retry()
        yield()
        assertEquals(mapOf("one" to "o1"), calls[3].cursors)
        calls[3].page.complete(RemoteLibraryPage(listOf(book("a2", library = "one"))))
        yield()
        assertEquals(listOf("a1", "a2", "b1", "b2", "b3"), pager.state.value.books.map(Book::title))
        assertTrue(pager.state.value.failedLibraryIds.isEmpty())
        assertNull(pager.state.value.error)
        assertFalse(pager.state.value.hasMore)
    }

    @Test
    fun aRepeatedCursorRestartsOnlyThatLibraryWithoutDuplicates() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        val request = RemoteLibraryRequest(source = BookSource.SILO)
        pager.submit(request)
        yield()
        calls[0].page.complete(twoLibraryFirstPage())
        yield()
        pager.loadMore()
        yield()
        calls[1].page.complete(
            RemoteLibraryPage(listOf(book("a2", library = "one"), book("b2", library = "two")), mapOf("one" to "o2", "two" to "t2")),
        )
        yield()
        pager.loadMore()
        yield()
        calls[2].page.complete(
            RemoteLibraryPage(listOf(book("a3", library = "one"), book("b3", library = "two")), mapOf("one" to "o1", "two" to "t3")),
        )
        yield()

        assertEquals(4, calls.size)
        assertEquals(request.copy(libraryId = "one"), calls[3].request)
        assertNull(calls[3].cursors)
        assertTrue(pager.state.value.loading)
        calls[3].page.complete(
            RemoteLibraryPage(
                books = listOf(book("a0", library = "one"), book("a1", library = "one")),
                nextCursors = mapOf("one" to "o9"),
                replacedLibraryIds = setOf("one"),
            ),
        )
        yield()

        assertEquals(listOf("a0", "a1", "b1", "b2", "b3"), pager.state.value.books.map(Book::title))
        assertEquals(mapOf("one" to "o9", "two" to "t3"), pager.state.value.nextCursors)
        assertNull(pager.state.value.error)
        assertFalse(pager.state.value.loading)
    }

    @Test
    fun aServerRestartReplacesThatLibraryAndRepeatedRestartsStopWithARefreshOffer() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        pager.submit(RemoteLibraryRequest(source = BookSource.SILO))
        yield()
        calls[0].page.complete(twoLibraryFirstPage())
        yield()

        repeat(REMOTE_LANE_RESTART_LIMIT) { round ->
            pager.loadMore()
            yield()
            calls.last().page.complete(
                RemoteLibraryPage(
                    books = listOf(book("a-restart-$round", library = "one")),
                    nextCursors = mapOf("one" to "r$round", "two" to "t1"),
                    replacedLibraryIds = setOf("one"),
                    failedLibraryIds = setOf("two"),
                    restartedLibraryIds = setOf("one"),
                    error = "Couldn't load more books.",
                ),
            )
            yield()
            assertEquals(listOf("a-restart-$round", "b1"), pager.state.value.books.map(Book::title))
            assertEquals(mapOf("one" to "r$round", "two" to "t1"), pager.state.value.nextCursors)
        }

        pager.loadMore()
        yield()
        calls.last().page.complete(
            RemoteLibraryPage(
                books = listOf(book("a-again", library = "one"), book("b2", library = "two")),
                nextCursors = mapOf("one" to "r-again"),
                replacedLibraryIds = setOf("one"),
                restartedLibraryIds = setOf("one"),
            ),
        )
        yield()

        val last = REMOTE_LANE_RESTART_LIMIT - 1
        assertEquals(REMOTE_LANE_RESTART_LIMIT + 2, calls.size)
        assertEquals(listOf("a-restart-$last", "b1", "b2"), pager.state.value.books.map(Book::title))
        assertFalse(pager.state.value.hasMore)
        assertTrue(pager.state.value.error.orEmpty().contains("Refresh"))

        pager.loadMore()
        yield()
        assertEquals(REMOTE_LANE_RESTART_LIMIT + 2, calls.size)
        pager.retry()
        yield()
        assertNull(calls.last().cursors)
        calls.forEach { it.page.cancel() }
    }

    @Test
    fun refreshFailureKeepsOnlineBooksFromAnInitiallyPartialOfflineResult() = runBlocking {
        val calls = mutableListOf<Call>()
        val pager = RemoteCatalogPager(this) { request, cursors -> Call(request, cursors).also(calls::add).page.await() }
        pager.submit(RemoteLibraryRequest(source = BookSource.SILO))
        yield()
        calls[0].page.complete(RemoteLibraryPage(
            books = listOf(book("online", library = "one")),
            nextCursors = mapOf("one" to "o1"),
            replacedLibraryIds = setOf("one"),
            failedLibraryIds = setOf("two"),
            offline = true,
        ))
        yield()
        pager.reload()
        yield()
        calls[1].page.complete(RemoteLibraryPage(failedLibraryIds = setOf("one", "two"), offline = true))
        yield()
        assertEquals(listOf("online"), pager.state.value.books.map(Book::title))
        assertEquals(mapOf("one" to "o1"), pager.state.value.nextCursors)
        assertTrue(pager.state.value.refreshOnRetry)
    }

    @Test
    fun allSourcesDirectoryDoesNotCapNonSiloNames() {
        val local = (1..1300).map { book("Local $it", BookSource.LOCAL, author = "Local Author $it") }
        val result = mergeDirectoryNames(localDirectoryNames(local, RemoteCatalogFacet.AUTHOR), listOf("Silo Author"), "")
        assertEquals(1301, result.size)
        assertTrue("Local Author 1300" in result)
    }

    @Test
    fun directoryTypeaheadCancelsOldLookupsAndCanRetry() = runBlocking {
        val calls = mutableListOf<Pair<String, CompletableDeferred<List<String>>>>()
        val loader = RemoteLookupLoader<String, List<String>>(
            scope = this,
            failure = emptyList(),
            isTypeahead = { _, _ -> true },
        ) { query ->
            val result = CompletableDeferred<List<String>>()
            calls += query to result
            result.await()
        }
        loader.submit("a")
        yield()
        loader.submit("ab")
        loader.submit("abc")
        delay(REMOTE_SEARCH_DEBOUNCE_MS + 100)
        assertEquals(listOf("a", "abc"), calls.map { it.first })
        calls[0].second.complete(listOf("stale"))
        calls[1].second.complete(listOf("fresh"))
        yield()
        assertEquals(listOf("fresh"), loader.state.value.result)
        loader.retry()
        delay(REMOTE_SEARCH_DEBOUNCE_MS + 100)
        calls.last().second.complete(listOf("retried"))
        yield()
        assertEquals(listOf("retried"), loader.state.value.result)
        loader.submit(null)
        assertNull(loader.state.value.result)
    }

    @Test
    fun namesLoadPastThePreviewSizeOnePageAtATimeForEachLibrary() = runBlocking {
        val calls = mutableListOf<NameCall>()
        val pager = RemoteNameDirectoryPager(this) { key, cursors -> NameCall(key, cursors).also(calls::add).page.await() }
        pager.submit(nameKey())
        yield()
        assertTrue(pager.state.value.loading)
        calls[0].page.complete(namePage((1..30).map { "Author %02d".format(it) }, mapOf("audio-one" to "a1", "audio-two" to "b1")))
        yield()
        assertEquals(1, calls.size)
        assertNull(calls[0].cursors)
        assertEquals(30, pager.state.value.names.size)
        assertFalse(pager.state.value.loading)
        assertFalse(pager.state.value.truncated)

        pager.loadMore()
        pager.loadMore()
        yield()
        assertEquals(2, calls.size)
        assertEquals(mapOf("audio-one" to "a1", "audio-two" to "b1"), calls[1].cursors)
        assertTrue(pager.state.value.loadingMore)
        assertEquals(30, pager.state.value.names.size)
        calls[1].page.complete(namePage(listOf("author 30", "Author 31", "Author 00"), mapOf("audio-two" to "b2")))
        yield()
        assertEquals(listOf("Author 00", "Author 01"), pager.state.value.names.take(2))
        assertEquals(listOf("Author 30", "Author 31"), pager.state.value.names.takeLast(2))
        assertEquals(32, pager.state.value.names.size)
        assertEquals(mapOf("audio-two" to "b2"), pager.state.value.nextCursors)
        assertFalse(pager.state.value.loadingMore)

        pager.loadMore()
        yield()
        assertEquals(mapOf("audio-two" to "b2"), calls[2].cursors)
        calls[2].page.complete(namePage(listOf("Author 32")))
        yield()
        assertEquals(33, pager.state.value.names.size)
        assertTrue(pager.state.value.nextCursors.isEmpty())
        pager.loadMore()
        yield()
        assertEquals(3, calls.size)
    }

    @Test
    fun aFailedNamePageKeepsTheNamesAndRetriesOnlyThatLibraryWithItsCursor() = runBlocking {
        val calls = mutableListOf<NameCall>()
        val pager = RemoteNameDirectoryPager(this) { key, cursors -> NameCall(key, cursors).also(calls::add).page.await() }
        pager.submit(nameKey())
        yield()
        calls[0].page.complete(namePage(listOf("A"), mapOf("one" to "o1", "two" to "t1")))
        yield()

        pager.loadMore()
        yield()
        calls[1].page.complete(
            RemoteLibraryFacetValues(
                options = RemoteCatalogFacetValues(listOf("B")),
                error = "Couldn't load more names.",
                nextCursors = mapOf("one" to "o1", "two" to "t2"),
                failedLibraryIds = setOf("one"),
            ),
        )
        yield()
        assertEquals(listOf("A", "B"), pager.state.value.names)
        assertEquals(mapOf("one" to "o1", "two" to "t2"), pager.state.value.nextCursors)
        assertEquals("Couldn't load more names.", pager.state.value.error)
        assertFalse(pager.state.value.loadingMore)

        pager.retry()
        yield()
        assertEquals(mapOf("one" to "o1"), calls[2].cursors)
        calls[2].page.completeExceptionally(IllegalStateException("HTTP 503"))
        yield()
        assertEquals(listOf("A", "B"), pager.state.value.names)
        assertEquals(mapOf("one" to "o1", "two" to "t2"), pager.state.value.nextCursors)
        assertEquals(setOf("one"), pager.state.value.failedLibraryIds)
        assertTrue(pager.state.value.error.orEmpty().startsWith("Couldn't load server names"))

        pager.retry()
        yield()
        assertEquals(mapOf("one" to "o1"), calls[3].cursors)
        calls[3].page.complete(namePage(listOf("C"), mapOf("one" to "o2")))
        yield()
        assertEquals(listOf("A", "B", "C"), pager.state.value.names)
        assertEquals(mapOf("one" to "o2", "two" to "t2"), pager.state.value.nextCursors)
        assertTrue(pager.state.value.failedLibraryIds.isEmpty())
        assertNull(pager.state.value.error)
    }

    @Test
    fun aFailedFirstNamePageReloadsEveryLibraryOnRetry() = runBlocking {
        val calls = mutableListOf<NameCall>()
        val pager = RemoteNameDirectoryPager(this) { key, cursors -> NameCall(key, cursors).also(calls::add).page.await() }
        pager.submit(nameKey())
        yield()
        calls[0].page.complete(
            RemoteLibraryFacetValues(
                options = RemoteCatalogFacetValues(listOf("Downloaded Author")),
                error = "Couldn't load server names. Please retry.",
                nextCursors = mapOf("good" to "g1"),
                failedLibraryIds = setOf("bad"),
            ),
        )
        yield()
        assertEquals(listOf("Downloaded Author"), pager.state.value.names)
        assertEquals("Couldn't load server names. Please retry.", pager.state.value.error)

        pager.retry()
        yield()
        assertNull(calls[1].cursors)
        assertTrue(pager.state.value.loading)
        calls[1].page.complete(namePage(listOf("A", "B"), mapOf("good" to "g1", "bad" to "b1")))
        yield()
        assertEquals(listOf("A", "B"), pager.state.value.names)
        assertNull(pager.state.value.error)
        assertTrue(pager.state.value.failedLibraryIds.isEmpty())
    }

    @Test
    fun aRepeatedNameCursorStopsThatLibraryAsTruncatedInsteadOfLooping() = runBlocking {
        val calls = mutableListOf<NameCall>()
        val pager = RemoteNameDirectoryPager(this) { key, cursors -> NameCall(key, cursors).also(calls::add).page.await() }
        pager.submit(nameKey())
        yield()
        calls[0].page.complete(namePage(listOf("A"), mapOf("lib" to "c1", "other" to "x1")))
        yield()
        pager.loadMore()
        yield()
        calls[1].page.complete(namePage(listOf("B"), mapOf("lib" to "c2", "other" to "x2")))
        yield()
        assertFalse(pager.state.value.truncated)
        pager.loadMore()
        yield()
        calls[2].page.complete(namePage(listOf("C"), mapOf("lib" to "c1", "other" to "x3")))
        yield()
        assertEquals(listOf("A", "B", "C"), pager.state.value.names)
        assertEquals(mapOf("other" to "x3"), pager.state.value.nextCursors)
        assertTrue(pager.state.value.truncated)
        pager.loadMore()
        yield()
        assertEquals(mapOf("other" to "x3"), calls[3].cursors)
        pager.submit(null)
    }

    @Test
    fun nameSearchAndScopeChangesClearPagingAndIgnoreStalePages() = runBlocking {
        val calls = mutableListOf<NameCall>()
        val pager = RemoteNameDirectoryPager(this) { key, cursors -> NameCall(key, cursors).also(calls::add).page.await() }
        pager.submit(nameKey())
        yield()
        calls[0].page.complete(namePage(listOf("Old"), mapOf("lib" to "c1"), truncated = true))
        yield()
        pager.loadMore()
        yield()
        assertEquals(mapOf("lib" to "c1"), calls[1].cursors)

        val search = nameKey(search = "st")
        pager.submit(search)
        assertEquals(RemoteNameDirectoryState(key = search, loading = true), pager.state.value)
        delay(REMOTE_SEARCH_DEBOUNCE_MS + 100)
        assertEquals(3, calls.size)
        assertEquals(search, calls[2].key)
        assertNull(calls[2].cursors)
        calls[1].page.complete(namePage(listOf("Stale"), mapOf("lib" to "c2")))
        calls[2].page.complete(namePage(listOf("Stephen"), mapOf("lib" to "s1")))
        yield()
        assertEquals(listOf("Stephen"), pager.state.value.names)
        assertEquals(mapOf("lib" to "s1"), pager.state.value.nextCursors)
        assertFalse(pager.state.value.truncated)

        val ebooks = search.copy(request = RemoteLibraryRequest(RemoteCatalogRequest(mediaType = AppMediaType.EBOOK), BookSource.SILO))
        pager.submit(ebooks)
        yield()
        assertEquals(4, calls.size)
        assertEquals(RemoteNameDirectoryState(key = ebooks, loading = true), pager.state.value)
        calls[3].page.complete(namePage(listOf("Ebook Author"), mapOf("lib" to "e1")))
        yield()
        pager.loadMore()
        yield()
        pager.reload()
        yield()
        assertEquals(listOf(mapOf("lib" to "e1"), null), calls.takeLast(2).map { it.cursors })
        assertEquals(RemoteNameDirectoryState(key = ebooks, loading = true), pager.state.value)
        calls[4].page.complete(namePage(listOf("Stale"), mapOf("lib" to "e2")))
        calls[5].page.complete(namePage(listOf("Fresh")))
        yield()
        assertEquals(listOf("Fresh"), pager.state.value.names)
        assertTrue(pager.state.value.nextCursors.isEmpty())
        pager.submit(null)
        assertEquals(RemoteNameDirectoryState(), pager.state.value)
    }

    private class NameCall(val key: RemoteNameDirectoryRequest, val cursors: Map<String, String>?) {
        val page = CompletableDeferred<RemoteLibraryFacetValues>()
    }

    private fun nameKey(search: String = "") =
        RemoteNameDirectoryRequest(RemoteLibraryRequest(source = BookSource.SILO), RemoteCatalogFacet.AUTHOR, search)

    private fun namePage(names: List<String>, cursors: Map<String, String> = emptyMap(), truncated: Boolean = false) =
        RemoteLibraryFacetValues(RemoteCatalogFacetValues(names, truncated), nextCursors = cursors)

    private fun twoLibraryFirstPage() = RemoteLibraryPage(
        books = listOf(book("a1", library = "one"), book("b1", library = "two")),
        nextCursors = mapOf("one" to "o1", "two" to "t1"),
        replacedLibraryIds = setOf("one", "two"),
    )

    private class Call(val request: RemoteLibraryRequest, val cursors: Map<String, String>?) {
        val page = CompletableDeferred<RemoteLibraryPage>()
    }

    private fun book(
        title: String,
        source: BookSource = BookSource.SILO,
        library: String? = null,
        author: String? = null,
        narrator: String? = null,
        series: String? = null,
    ) = Book(
        id = title,
        title = title,
        source = source,
        connectionId = source.name.lowercase(),
        libraryId = library,
        author = author,
        narrator = narrator,
        seriesName = series,
    )
}
