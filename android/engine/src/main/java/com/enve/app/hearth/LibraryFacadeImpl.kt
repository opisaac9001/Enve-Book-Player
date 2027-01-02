package com.enve.app.hearth

import com.enve.app.data.offline.ComicOfflineService
import com.enve.app.data.offline.ComicDownloadProgress
import com.enve.app.data.offline.ComicDownloadStatus
import com.enve.app.data.offline.OfflineDownloadManager
import com.enve.app.data.offline.OfflineDownloadProgress
import com.enve.app.data.offline.OfflineDownloadStatus
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.offline.isManagedLocalDownload
import com.enve.app.data.metadata.MatchedBookMetadataStore
import com.enve.app.data.duplicates.DuplicateGroupStore
import com.enve.app.data.hardcover.HardcoverSyncService
import com.enve.app.data.links.BookLinkRepository
import com.enve.app.data.history.HistorySessionStore
import com.enve.app.data.history.AbsCrossProviderHistorySync
import com.enve.app.data.metadata.MetadataCandidateSource
import com.enve.app.data.metadata.MetadataMatchCandidate
import com.enve.app.data.metadata.MetadataSearchRepository
import com.enve.app.data.metadata.ProviderMetadataRepository
import com.enve.app.data.metadata.BookDetailMetadata
import com.enve.app.data.metadata.RemoteBookMetadata
import com.enve.app.data.repository.AggregatorRepository
import com.enve.app.data.repository.GrimmoryAppRepository
import com.enve.app.data.repository.LibraryCacheRepository
import com.enve.app.data.sync.RecentlyPlayedSyncService
import com.enve.app.data.sync.ServerStatusSyncResult
import com.enve.app.data.sync.ServerStatusSyncTrigger
import com.enve.app.data.sync.hasGrimmoryEbookReadStatus
import com.enve.app.playback.AudioPlaybackManager
import com.enve.app.playback.PlaybackChapterStore
import com.enve.bookorbit.BookOrbitRepository
import com.enve.bookorbit.dto.BookOrbitCollectionDto
import com.enve.bookorbit.dto.BookOrbitCollectionRequest
import com.enve.envelibrary.EnveLibraryShelves
import com.enve.envelibrary.EnveShelfPage
import com.enve.core.data.local.BookExtras
import com.enve.core.data.local.BookExtrasDao
import com.enve.core.data.local.AudiobookGroupingOverrideStore
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.decodeChapters
import com.enve.core.data.local.encodeChaptersJson
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.util.runSuspendCatching
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.isVisibleLibraryBook
import com.enve.core.data.model.visibleLibraryBooks
import com.enve.core.data.model.BrowseGroup
import com.enve.core.data.model.Chapter
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.toShallowBook
import com.enve.engine.library.RemoteLibraryPage
import com.enve.engine.library.RemoteLibraryRequest
import com.enve.core.data.provider.ProviderMetadataUpdate
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.di.ApplicationScope
import com.enve.engine.library.BookOrbitCollectionEdit
import com.enve.engine.library.BookOrbitCollectionMembership
import com.enve.engine.library.KavitaReadingList
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.LibraryDownloadState
import com.enve.engine.library.LibraryDownloadStatus
import com.enve.engine.library.LibraryLinkCandidate
import com.enve.engine.library.LibraryOfflineReadiness
import com.enve.engine.library.LibraryMetadataEdit
import com.enve.engine.library.LibraryMetadataMatch
import com.enve.engine.library.LibraryShelfPage
import com.enve.engine.library.LibraryConnectionOption
import com.enve.engine.library.AudiobookshelfHistoryCandidate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import javax.inject.Singleton

private const val RELATED_PAGE_INCOMPLETE = "Couldn't load some server results. Previously loaded books are still shown."

@Singleton
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LibraryFacadeImpl @Inject constructor(
    private val cache: LibraryCacheRepository,
    private val remoteCatalog: RemoteLibraryCatalog,
    private val aggregator: AggregatorRepository,
    private val grimmory: GrimmoryAppRepository,
    private val bookOrbit: BookOrbitRepository,
    private val enveShelves: EnveLibraryShelves,
    private val connectionRegistry: ConnectionRegistry,
    private val bookCache: BookCacheDao,
    private val prefs: PreferencesManager,
    private val offlineDownloads: OfflineDownloadManager,
    private val comicOffline: ComicOfflineService,
    private val providerMetadata: ProviderMetadataRepository,
    private val remoteBookMetadata: RemoteBookMetadata,
    private val detailMetadata: BookDetailMetadata,
    private val metadataSearch: MetadataSearchRepository,
    private val matchedMetadata: MatchedBookMetadataStore,
    private val duplicateGroups: DuplicateGroupStore,
    private val bookLinks: BookLinkRepository,
    private val recentlyPlayedSync: RecentlyPlayedSyncService,
    private val chapterStore: PlaybackChapterStore,
    private val audioManager: AudioPlaybackManager,
    private val bookExtras: BookExtrasDao,
    private val history: HistorySessionStore,
    private val crossProviderHistory: AbsCrossProviderHistorySync,
    private val groupingOverrides: AudiobookGroupingOverrideStore,
    private val hardcoverSync: HardcoverSyncService,
    private val bookEdits: com.enve.engine.library.PendingBookMutationsFacade,
    private val kavitaShelves: com.enve.app.data.kavita.KavitaReadingShelves,
    private val profileServerSync: ProfileServerSyncStore,
    @ApplicationScope scope: CoroutineScope,
) : LibraryFacade {
    override val locallyMatchedMetadataKeys: Flow<Set<String>> = matchedMetadata.matchedKeys
    override val historySessions = history.sessions
    override val continueBooks: Flow<List<Book>> = visibleBooks(cache::inProgressBooksExcludingLibraries)
    override val editionLinks: Flow<List<com.enve.engine.library.LibraryEditionLink>> =
        bookLinks.observeLinkedPairs().map { pairs ->
            pairs.map { com.enve.engine.library.LibraryEditionLink(it.ebookKey, it.audiobookKey) }
        }
    override val recentlyAdded: Flow<List<Book>> = visibleBooks(cache::recentlyAddedBooksExcludingLibraries)
    override val downloaded: Flow<List<Book>> = visibleBooks(cache::downloadedBooksExcludingLibraries)
    override val allBooks: Flow<List<Book>> = visibleBooks(cache::rawAllBooksExcludingLibraries)
        .shareIn(scope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), replay = 1)
    override val catalogLocalBooks: Flow<List<Book>> = visibleBooks(cache::catalogLocalBooks)
    override suspend fun remoteCatalogPage(request: com.enve.engine.library.RemoteLibraryRequest, cursors: Map<String, String>?) =
        remoteCatalog.page(request, cursors)
    override suspend fun relatedCatalogPage(request: RemoteLibraryRequest, cursors: Map<String, String>?): RemoteLibraryPage {
        val catalog = request.catalog
        val (field, name) = when {
            catalog.seriesNames.isNotEmpty() -> "series" to catalog.seriesNames.single()
            catalog.authors.isNotEmpty() -> "author" to catalog.authors.single()
            catalog.narrators.isNotEmpty() -> "narrator" to catalog.narrators.single()
            catalog.genres.isNotEmpty() -> "genre" to catalog.genres.single()
            else -> return RemoteLibraryPage()
        }
        val remote = remoteCatalog.page(request, cursors)
        val books = remote.books.filterNot { it.libraryId in remote.failedLibraryIds }.toMutableList()
        val next = remote.nextCursors.toMutableMap()
        val failed = remote.failedLibraryIds.toMutableSet()
        for (connection in connectionRegistry.connections.first()) {
            if (!connection.enabled || connection.source != BookSource.GRIMMORY) continue
            val key = "grimmory:" + connection.id
            val page = if (cursors == null) 0 else cursors[key]?.toIntOrNull() ?: continue
            val fetched = grimmory.getFacetBooks(connection.id, field, name, page, 100)
            currentCoroutineContext().ensureActive()
            val result = fetched.getOrNull()
            if (result == null) {
                failed += key
                continue
            }
            books += result.items.map { it.toShallowBook(grimmory.isDownloaded(offlineDownloadKey(it.source, it.connectionId, it.id))) }
            if (result.hasNext) next[key] = (result.page + 1).toString()
        }
        val incomplete = remote.offline || failed.size > remote.failedLibraryIds.size
        return remote.copy(
            books = visibleBooks(books),
            nextCursors = next,
            failedLibraryIds = failed,
            offline = false,
            error = remote.error ?: RELATED_PAGE_INCOMPLETE.takeIf { incomplete },
        )
    }

    override suspend fun remoteCatalogFacetValues(
        request: com.enve.engine.library.RemoteLibraryRequest,
        facet: com.enve.core.data.provider.RemoteCatalogFacet,
        search: String,
        cursors: Map<String, String>?,
    ) = remoteCatalog.facetValues(request, facet, search, cursors)
    override suspend fun remoteCatalogFilterOptions(request: com.enve.engine.library.RemoteLibraryRequest, search: String) =
        remoteCatalog.filterOptions(request, search)
    override val totalCount: Flow<Int> = prefs.excludedLibraryIds.flatMapLatest(cache::totalCountExcludingLibraries)
    override val libraries: Flow<List<com.enve.core.data.model.Library>> =
        combine(cache.libraries, connectionRegistry.connections) { libraries, connections ->
            val disabled = connections.filterNot { it.enabled }.mapTo(mutableSetOf()) { it.id }
            libraries.filterNot { it.connectionId in disabled }
        }
    override val isRefreshing: StateFlow<Boolean> = cache.isRefreshing
    override val refreshError: StateFlow<String?> = cache.refreshError
    override val importIssues: Flow<List<com.enve.core.data.provider.CatalogImportIssue>> = cache.importIssues
    override val syncOutcome: Flow<com.enve.engine.library.LibrarySyncOutcome?> =
        recentlyPlayedSync.lastResult.map { it?.toLibrarySyncOutcome() }

    private fun visibleBooks(source: (Set<String>) -> Flow<List<Book>>): Flow<List<Book>> =
        prefs.excludedLibraryIds.flatMapLatest { excluded ->
            combine(source(excluded), duplicateGroups.groups, connectionRegistry.connections) { books, groups, connections ->
                val disabled = connections.filterNot { it.enabled }.mapTo(mutableSetOf()) { it.id }
                books.visibleLibraryBooks(excluded, disabled).filterNot { it.uniqueKey in groups }
            }
        }

    private suspend fun visibleBooks(books: List<Book>): List<Book> =
        books.visibleLibraryBooks(prefs.excludedLibraryIds.first(), disabledConnectionIds()).filterNot { it.uniqueKey in duplicateGroups.groups.value }

    private suspend fun Book.takeIfVisible(): Book? =
        takeIf { it.isVisibleLibraryBook(prefs.excludedLibraryIds.first(), disabledConnectionIds()) && it.uniqueKey !in duplicateGroups.groups.value }

    private suspend fun disabledConnectionIds(): Set<String> =
        connectionRegistry.connections.first().filterNot { it.enabled }.mapTo(mutableSetOf()) { it.id }

    override suspend fun browseSeries(): List<BrowseGroup> = aggregator.getBrowseSeries()
    override suspend fun browseAuthors(): List<BrowseGroup> = aggregator.getBrowseAuthors()
    override suspend fun browseShelves(): List<BrowseGroup> = coroutineScope {
        connectionRegistry.connections.first()
            .filter { it.enabled && (it.source == BookSource.GRIMMORY || it.source.usesLibraryApi) }
            .map { connection ->
                async {
                    if (connection.source == BookSource.ENVE_LIBRARY) {
                        return@async withContext(ConnectionScope.asContextElement(connection.id)) {
                            enveShelves.collections().getOrDefault(emptyList()).map { shelf ->
                                BrowseGroup(
                                    key = bookOrbitShelfKey(connection.id, shelf.id),
                                    name = shelf.name,
                                    count = shelf.bookCount ?: 0,
                                    secondary = "Enve Library collection",
                                    sourceConnectionId = connection.id,
                                    source = BookSource.ENVE_LIBRARY,
                                    icon = shelf.icon,
                                    displayOrder = shelf.displayOrder,
                                )
                            }
                        }
                    }
                    if (connection.source == BookSource.BOOKORBIT) {
                        return@async withContext(ConnectionScope.asContextElement(connection.id)) {
                            val editable = bookOrbit.isCurrentUserAdmin().getOrDefault(false)
                            bookOrbit.getCollections().getOrDefault(emptyList()).map { collection ->
                                collection.toBrowseGroup(connection.id, connection.source, editable)
                            }
                        }
                    }
                    val regular = grimmory.getShelves(connection.id).getOrDefault(emptyList()).map { shelf ->
                        BrowseGroup(
                            key = shelfKey(connection.id, shelf.id, magic = false),
                            name = shelf.name,
                            count = shelf.bookCount,
                            secondary = "Shelf",
                            sourceConnectionId = connection.id,
                            source = BookSource.GRIMMORY,
                        )
                    }
                    val magic = grimmory.getMagicShelves(connection.id).getOrDefault(emptyList()).map { shelf ->
                        async {
                            val count = grimmory.getMagicShelfBooks(
                                connectionId = connection.id,
                                magicShelfId = shelf.id,
                                size = 1,
                            ).getOrNull()?.totalElements?.toInt() ?: 0
                            BrowseGroup(
                                key = shelfKey(connection.id, shelf.id, magic = true),
                                name = shelf.name,
                                count = count,
                                secondary = "Magic shelf",
                                sourceConnectionId = connection.id,
                                source = BookSource.GRIMMORY,
                            )
                        }
                    }.awaitAll()
                    regular + magic
                }
            }.awaitAll().flatten()
            .distinctBy { it.key }
            .sortedWith(
                compareBy<BrowseGroup> { it.source.name }
                    .thenBy { it.sourceConnectionId.orEmpty() }
                    .thenBy { if (it.source.usesLibraryApi) it.displayOrder else Int.MAX_VALUE }
                    .thenBy { it.name.lowercase() },
            )
    }
    override suspend fun booksInSeries(name: String): List<Book> =
        visibleBooks(aggregator.getBooksInSeries(name))
    override suspend fun booksByAuthor(name: String): List<Book> =
        visibleBooks(aggregator.getBooksByAuthor(name))
    override suspend fun booksInShelf(key: String): List<Book> {
        val ref = parseShelfKey(key) ?: return emptyList()
        if (ref.kind == ShelfKind.BOOKORBIT) {
            val books = mutableListOf<Book>()
            var page = 0
            while (true) {
                val result = shelfBooksPage(key, page, 100)
                books += result.items
                if (!result.hasMore) break
                page += 1
            }
            return visibleBooks(books)
        }
        val books = mutableListOf<com.enve.core.data.model.BookSummary>()
        var page = 0
        while (true) {
            val result = if (ref.kind == ShelfKind.GRIMMORY_MAGIC) {
                grimmory.getMagicShelfBooks(ref.connectionId, ref.shelfId, page = page, size = 50)
            } else {
                grimmory.getBooksPage(ref.connectionId, shelfId = ref.shelfId, page = page, size = 50)
            }.getOrNull() ?: break
            books += result.items
            if (!result.hasNext) break
            page += 1
        }
        return visibleBooks(books.distinctBy { it.uniqueKey }.map { it.toShallowBook(grimmory.isDownloaded(offlineDownloadKey(it.source, it.connectionId, it.id))) })
    }

    override suspend fun shelfBooksPage(key: String, page: Int, size: Int, query: String?): LibraryShelfPage {
        val ref = parseShelfKey(key) ?: return LibraryShelfPage(emptyList(), 0, page, false)
        if (ref.kind == ShelfKind.BOOKORBIT) {
            val result = withContext(ConnectionScope.asContextElement(ref.connectionId)) {
                when (connectionRegistry.getScopedConnectionSync()?.source) {
                    BookSource.ENVE_LIBRARY -> enveShelves.collection(ref.shelfId.toInt(), page, size, query).getOrNull()
                    BookSource.BOOKORBIT -> bookOrbit.getCollectionBooks(ref.shelfId.toInt(), page, size, query)
                        .getOrNull()?.let { EnveShelfPage(it.items, it.total, it.page, it.size) }
                    else -> null
                }
            } ?: return LibraryShelfPage(emptyList(), 0, page, false)
            val hydrated = result.items.map { shallow ->
                bookCache.getByIdAndConnection(shallow.id, ref.connectionId)?.toBook()
                    ?: shallow.copy(connectionId = ref.connectionId)
            }
            return LibraryShelfPage(
                visibleBooks(hydrated),
                result.total,
                result.page,
                (result.page + 1) * result.size < result.total,
            )
        }

        val result = if (ref.kind == ShelfKind.GRIMMORY_MAGIC) {
            grimmory.getMagicShelfBooks(ref.connectionId, ref.shelfId, page = page, size = size).getOrNull()
        } else {
            grimmory.getBooksPage(ref.connectionId, shelfId = ref.shelfId, page = page, size = size).getOrNull()
        } ?: return LibraryShelfPage(emptyList(), 0, page, false)
        return LibraryShelfPage(
            items = visibleBooks(result.items.map { it.toShallowBook(grimmory.isDownloaded(offlineDownloadKey(it.source, it.connectionId, it.id))) }),
            total = result.totalElements.toInt(),
            page = page,
            hasMore = result.hasNext,
        )
    }

    override suspend fun createBookOrbitCollection(connectionId: String, edit: BookOrbitCollectionEdit): BrowseGroup? =
        withContext(ConnectionScope.asContextElement(connectionId)) {
            val connection = connectionRegistry.connections.first().firstOrNull {
                it.id == connectionId && it.enabled && it.source == BookSource.BOOKORBIT
            } ?: return@withContext null
            bookOrbit.createCollection(edit.toRequest()).getOrNull()?.toBrowseGroup(connectionId, connection.source, editable = true)
        }

    override suspend fun updateBookOrbitCollection(collection: BrowseGroup, edit: BookOrbitCollectionEdit): BrowseGroup? {
        val ref = parseShelfKey(collection.key)?.takeIf { it.kind == ShelfKind.BOOKORBIT } ?: return null
        return withContext(ConnectionScope.asContextElement(ref.connectionId)) {
            bookOrbit.updateCollection(ref.shelfId.toInt(), edit.toRequest()).getOrNull()?.toBrowseGroup(ref.connectionId, collection.source, editable = true)
        }
    }

    override suspend fun deleteBookOrbitCollection(collection: BrowseGroup): Boolean {
        val ref = parseShelfKey(collection.key)?.takeIf { it.kind == ShelfKind.BOOKORBIT } ?: return false
        return withContext(ConnectionScope.asContextElement(ref.connectionId)) {
            bookOrbit.deleteCollection(ref.shelfId.toInt()).isSuccess
        }
    }

    override suspend fun addBookToBookOrbitCollection(collection: BrowseGroup, book: Book): Boolean =
        mutateBookOrbitCollectionMembership(collection, listOf(book), add = true)

    override suspend fun addBooksToBookOrbitCollection(collection: BrowseGroup, books: List<Book>): Boolean =
        mutateBookOrbitCollectionMembership(collection, books, add = true)

    override suspend fun removeBookFromBookOrbitCollection(collection: BrowseGroup, book: Book): Boolean =
        mutateBookOrbitCollectionMembership(collection, listOf(book), add = false)

    private suspend fun mutateBookOrbitCollectionMembership(collection: BrowseGroup, books: List<Book>, add: Boolean): Boolean {
        val ref = parseShelfKey(collection.key)?.takeIf { it.kind == ShelfKind.BOOKORBIT } ?: return false
        val bookIds = BookOrbitCollectionPolicy.bookIds(ref.connectionId, books) ?: return false
        return withContext(ConnectionScope.asContextElement(ref.connectionId)) {
            val result = if (add) bookOrbit.addCollectionBooks(ref.shelfId.toInt(), bookIds)
            else bookOrbit.removeCollectionBooks(ref.shelfId.toInt(), bookIds)
            result.isSuccess
        }
    }

    override suspend fun reorderBookOrbitCollections(connectionId: String, orderedKeys: List<String>): Boolean {
        val ids = orderedKeys.mapNotNull { key ->
            parseShelfKey(key)?.takeIf { it.kind == ShelfKind.BOOKORBIT && it.connectionId == connectionId }?.shelfId?.toInt()
        }
        if (ids.isEmpty()) return false
        return withContext(ConnectionScope.asContextElement(connectionId)) { bookOrbit.reorderCollections(ids).isSuccess }
    }

    override suspend fun bookOrbitCollectionsForBook(book: Book): List<BookOrbitCollectionMembership> {
        if (!book.source.usesLibraryApi) return emptyList()
        val connectionId = book.connectionId ?: return emptyList()
        val bookId = book.id.toIntOrNull() ?: return emptyList()
        return withContext(ConnectionScope.asContextElement(connectionId)) {
            val editable = bookOrbit.isCurrentUserAdmin().getOrDefault(false)
            bookOrbit.getCollections(listOf(bookId)).getOrDefault(emptyList()).filter { it.isOwner || editable }.map { collection ->
                BookOrbitCollectionMembership(collection.toBrowseGroup(connectionId, book.source, editable), collection.memberCount == 1)
            }
        }
    }

    override suspend fun bookOrbitCollectionConnections(): List<LibraryConnectionOption> {
        val result = mutableListOf<LibraryConnectionOption>()
        for (connection in connectionRegistry.getConnectionsSync()) {
            if (!connection.enabled || !connection.source.usesLibraryApi) continue
            val connected = withContext(ConnectionScope.asContextElement(connection.id)) {
                bookOrbit.validateConnection().getOrDefault(false)
            }
            if (connected) {
                result += LibraryConnectionOption(connection.id, connection.name.ifBlank { connection.serverUrl })
            }
        }
        return result
    }

    override val kavitaShelfConnections: Flow<List<LibraryConnectionOption>> =
        combine(connectionRegistry.connections, prefs.excludedLibraryIds) { connections, excluded ->
            connections.filter { it.enabled && it.source == BookSource.KAVITA }
                .map { listOf(it.id, it.name, it.serverUrl, it.username) } to excluded
        }.distinctUntilChanged().map { (connections, _) ->
            connections.map { (id, name, url) -> LibraryConnectionOption(id, name.ifBlank { url }) }
        }

    override suspend fun kavitaWantToRead(connectionId: String, page: Int) =
        withKavitaShelfConnection(connectionId) { connection ->
            kavitaShelves.wantToRead(connection, page, prefs.excludedLibraryIds.first())
        }

    override suspend fun kavitaReadingLists(connectionId: String, page: Int) =
        withKavitaShelfConnection(connectionId) { connection -> kavitaShelves.readingLists(connection.id, page) }

    override suspend fun kavitaReadingListEntries(list: KavitaReadingList) =
        withKavitaShelfConnection(list.connectionId) { connection ->
            kavitaShelves.readingListEntries(connection, list, prefs.excludedLibraryIds.first())
        }

    private suspend fun <T> withKavitaShelfConnection(id: String, load: suspend (ProviderConnection) -> T): T {
        val connection = connectionRegistry.connections.first().firstOrNull {
            it.id == id && it.enabled && it.source == BookSource.KAVITA
        } ?: error("Kavita connection is unavailable")
        val result = load(connection)
        check(connectionRegistry.connections.first().any {
            it.id == id && it.enabled && it.source == BookSource.KAVITA &&
                it.serverUrl == connection.serverUrl && it.username == connection.username
        }) { "Kavita connection changed while loading" }
        return result
    }

    override suspend fun book(bookId: String): Book? =
        bookCache.getById(bookId)?.toBook()?.withActualDownloadState(
            audioDownloadedIds = offlineDownloads.downloadedKeys.value,
            comicDownloadedIds = comicOffline.downloadedKeys.value,
        )?.takeIfVisible()?.let { matchedMetadata.applyStoredMetadata(it) }

    override fun displayBookDetails(book: Book): Flow<Book> = flow {
        detailMetadata.cached(book)?.let { emit(it.applyTo(book, detailMetadata.enabled)) }
        val server = fetchDetail(book)
        emit(server)
        val filled = detailMetadata.resolve(book, server)
        if (filled != server) emit(filled)
    }

    override suspend fun bookDetail(book: Book): Book = remoteBookMetadata.enrich(fetchDetail(book))

    private suspend fun fetchDetail(book: Book): Book {
        val local = comicOffline.detectReadAloud(book)
        val detail = runSuspendCatching { remoteCatalog.detail(book) }.getOrNull()
            ?: aggregator.getBookDetail(book).getOrNull() ?: local
        val merged = detail.copy(
            author = detail.author?.takeIf { it.isNotBlank() } ?: local.author,
            description = detail.description?.takeIf { it.isNotBlank() } ?: local.description,
            readAlongAvailable = detail.readAlongAvailable || local.readAlongAvailable,
            hasAudio = detail.hasAudio || local.hasAudio,
            hasEbook = detail.hasEbook || local.hasEbook,
        )
        return merged
    }

    override fun bookFlow(bookId: String): Flow<Book?> = flow {
        combine(
            bookCache.observeById(bookId),
            offlineDownloads.downloadedKeys,
            comicOffline.downloadedKeys,
            prefs.excludedLibraryIds,
            duplicateGroups.groups,
        ) { cached, audioDownloadedIds, comicDownloadedIds, excludedLibraryIds, groups ->
            cached?.toBook()
                ?.withActualDownloadState(audioDownloadedIds, comicDownloadedIds)
                ?.takeIf { it.isVisibleLibraryBook(excludedLibraryIds) && it.uniqueKey !in groups }
        }.collect { book ->
            emit(book?.let { matchedMetadata.applyStoredMetadata(it) })
        }
    }

    override fun bookByKeyFlow(bookKey: String): Flow<Book?> = flow {
        combine(
            bookCache.observeByCacheKey(bookKey),
            offlineDownloads.downloadedKeys,
            comicOffline.downloadedKeys,
            prefs.excludedLibraryIds,
            duplicateGroups.groups,
        ) { cached, audioDownloadedIds, comicDownloadedIds, excludedLibraryIds, groups ->
            cached?.toBook()
                ?.withActualDownloadState(audioDownloadedIds, comicDownloadedIds)
                ?.takeIf { it.isVisibleLibraryBook(excludedLibraryIds) && it.uniqueKey !in groups }
        }.collect { book ->
            emit(book?.let { matchedMetadata.applyStoredMetadata(it) })
        }
    }

    override suspend fun linkedAudiobook(book: Book): Book? =
        bookLinks.linkedAudiobook(book)?.withActualDownloadState(
            audioDownloadedIds = offlineDownloads.downloadedKeys.value,
            comicDownloadedIds = comicOffline.downloadedKeys.value,
        )?.takeIfVisible()?.let { matchedMetadata.applyStoredMetadata(it) }

    override suspend fun linkedEbook(book: Book): Book? =
        bookLinks.linkedEbook(book)?.withActualDownloadState(
            audioDownloadedIds = offlineDownloads.downloadedKeys.value,
            comicDownloadedIds = comicOffline.downloadedKeys.value,
        )?.takeIfVisible()?.let { matchedMetadata.applyStoredMetadata(it) }

    override suspend fun linkCandidates(book: Book, query: String): List<LibraryLinkCandidate> {
        val excludedLibraryIds = prefs.excludedLibraryIds.first()
        return bookLinks.linkCandidates(book, query)
            .filter { it.book.isVisibleLibraryBook(excludedLibraryIds) }
            .map { candidate ->
            LibraryLinkCandidate(
                book = matchedMetadata.applyStoredMetadata(
                    candidate.book.withActualDownloadState(
                        audioDownloadedIds = offlineDownloads.downloadedKeys.value,
                        comicDownloadedIds = comicOffline.downloadedKeys.value,
                    ),
                ),
                confidence = candidate.confidence,
            )
            }
    }

    override suspend fun linkEditions(book: Book, counterpart: Book): Boolean =
        bookLinks.link(book, counterpart)

    override suspend fun unlinkEditions(book: Book): Boolean =
        bookLinks.unlink(book)

    override suspend fun audiobookshelfHistoryCandidates(book: Book, query: String): List<AudiobookshelfHistoryCandidate> {
        if (book.source != BookSource.GRIMMORY || book.mediaType != AppMediaType.AUDIOBOOK) return emptyList()
        val needle = query.trim()
        val accountNames = connectionRegistry.connections.first().associate { it.id to
            (it.username.takeIf(String::isNotBlank) ?: it.name) }
        return visibleBooks(
            bookCache.getBooksForLinking(20_000).map { it.toBook() }
                .filter { it.source == BookSource.AUDIOBOOKSHELF && it.mediaType == AppMediaType.AUDIOBOOK &&
                    it.episodeId == null && it.connectionId != null &&
                    (needle.isBlank() || it.title.contains(needle, ignoreCase = true) ||
                        it.author?.contains(needle, ignoreCase = true) == true) }
                .sortedWith(compareBy<Book> { it.title.lowercase() }.thenBy { it.connectionId })
                .take(80),
        ).map { AudiobookshelfHistoryCandidate(it, accountNames[it.connectionId].orEmpty()) }
    }

    override suspend fun linkedAudiobookshelfHistoryTarget(book: Book): Book? =
        crossProviderHistory.linkedTargetKey(book)?.let { key ->
            bookCache.getByCacheKey(key)?.toBook()?.takeIfVisible()
        }

    override suspend fun linkAudiobookshelfHistory(book: Book, target: Book, includePast: Boolean): Boolean =
        crossProviderHistory.link(book, target, includePast)

    override suspend fun unlinkAudiobookshelfHistory(book: Book): Boolean =
        crossProviderHistory.unlink(book)

    override suspend fun dismissImportIssues(issues: List<com.enve.core.data.provider.CatalogImportIssue>) = cache.dismissImportIssues(issues)

    override suspend fun refresh() {
        cache.refreshNow()

        val sync = recentlyPlayedSync.sync(ServerStatusSyncTrigger.HOME_PULL_TO_REFRESH)
        if (refreshVerified(cache.refreshError.value, sync)) prefs.setLastSyncTime(System.currentTimeMillis())
    }

    override suspend fun separateAudiobookChapter(book: Book, chapter: Chapter): Boolean {
        if (book.source != BookSource.LOCAL && book.source != BookSource.SMB) return false
        val tracks = aggregator.getAudioTracks(book).getOrNull() ?: return false
        if (tracks.size <= 1) return false
        val sourceId = book.connectionId ?: return false
        val track = tracks.firstOrNull { it.index == chapter.index } ?: return false
        val fileId = track.fileId ?: track.contentUrl ?: return false

        groupingOverrides.forceStandalone(book.source, sourceId, fileId)
        cache.refreshNow()
        if (cache.refreshError.value == null) return true

        groupingOverrides.removeForcedStandalone(book.source, sourceId, fileId)
        return false
    }

    override val hiddenBookIds: Flow<Set<String>> = prefs.libraryHiddenBookIds

    override suspend fun setFinished(book: Book, finished: Boolean): Boolean {
        val status = if (finished) "READ" else "UNREAD"
        val updated = if (book.hasGrimmoryEbookReadStatus || status in bookEdits.readStatusOptions(book)) {
            bookEdits.setReadStatus(book, status).accepted
        } else {
            aggregator.updateBookStatus(book, status).isSuccess
        }
        if (updated && finished) hardcoverSync.submitFinished(book)
        return updated
    }

    override fun supportsPersonalRating(book: Book): Boolean =
        aggregator.supportsPersonalRating(book)

    override suspend fun setHidden(bookId: String, hidden: Boolean) {
        prefs.updateLibraryHiddenBookIds { if (hidden) it + bookId else it - bookId }
    }

    override fun downloadState(book: Book): Flow<LibraryDownloadState> =
        downloadStates(listOf(book)).map { it.getValue(book.uniqueKey) }

    override fun downloadStates(books: List<Book>): Flow<Map<String, LibraryDownloadState>> {
        val keys = books.associate { it.uniqueKey to it.offlineDownloadKey }
        return combine(
            offlineDownloads.progressByDownloadKey,
            comicOffline.progressByDownloadKey,
            offlineDownloads.downloadedKeys,
            comicOffline.downloadedKeys,
        ) { audioProgress, comicProgress, audioDownloadedKeys, comicDownloadedKeys ->
            keys.mapValues { (_, key) ->
                audioProgress[key]?.toLibraryDownloadState()
                    ?: comicProgress[key]?.toLibraryDownloadState()
                    ?: when {
                        key in audioDownloadedKeys || key in comicDownloadedKeys ->
                            LibraryDownloadState(status = LibraryDownloadStatus.COMPLETED, progress = 1f)
                        else -> LibraryDownloadState()
                    }
            }
        }
    }

    override suspend fun downloadDates(books: List<Book>): Map<String, Long> = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val audio = offlineDownloads.downloadedKeys.value
        val text = comicOffline.downloadedKeys.value
        buildMap {
            for (book in books) {
                if (book.source == BookSource.LOCAL) continue
                val key = book.offlineDownloadKey
                val date = when {
                    key in text && book.mediaType == AppMediaType.EBOOK -> comicOffline.getLocalFile(key)?.lastModified()
                    key in audio -> offlineDownloads.getManifest(key)?.downloadedAtEpochMs
                    key in text -> comicOffline.getLocalFile(key)?.lastModified()
                    else -> null
                }
                if (date != null && date > 0) put(book.uniqueKey, date)
            }
        }
    }

    override fun offlineReadiness(books: List<Book>): Flow<Map<String, LibraryOfflineReadiness>> =
        combine(
            offlineDownloads.downloadedKeys,
            comicOffline.downloadedKeys,
            connectionRegistry.connections,
            profileServerSync.enabled,
        ) { audioDownloadedKeys, textDownloadedKeys, connections, serverSync ->
            val enabled = connections.filter(ProviderConnection::enabled)
            books.associate {
                it.uniqueKey to it.offlineReadiness(audioDownloadedKeys, textDownloadedKeys, enabled, serverSync)
            }
        }.distinctUntilChanged()

    override fun supportsDownload(book: Book): Boolean =
        book.source != BookSource.LOCAL &&
            (!book.usesOfflineAudioDownload() || offlineDownloads.supportsAudiobookDownload(book.source))

    override suspend fun download(book: Book) {
        if (book.source == BookSource.LOCAL) return
        val resolved = remoteCatalog.detail(book) ?: book
        if (resolved.usesOfflineAudioDownload()) {
            offlineDownloads.startAudiobookDownload(resolved, allowCellular = prefs.downloadOnCellular.first())
        } else {
            if (resolved.source == BookSource.STORYTELLER && resolved.readAlongAvailable) {
                offlineDownloads.removeDownload(resolved.offlineDownloadKey)
            }
            comicOffline.startDownload(resolved)
        }
    }

    override suspend fun removeDownload(book: Book) {
        val key = book.offlineDownloadKey
        if (book.usesOfflineAudioDownload()) {
            offlineDownloads.removeDownload(key)
        } else {
            comicOffline.removeDownload(key)
            if (book.source == BookSource.STORYTELLER && book.readAlongAvailable) {
                offlineDownloads.removeDownload(key)
            }
        }
    }

    override suspend fun resetProgress(book: Book) {
        if (book.hasGrimmoryEbookReadStatus) bookEdits.setReadStatus(book, "UNREAD")
        else aggregator.resetBookProgress(book)
    }

    override suspend fun supportsMetadataEdit(book: Book): Boolean =
        providerMetadata.supportsProviderMetadataUpdate(book)

    override suspend fun updateMetadata(book: Book, metadata: LibraryMetadataEdit): Book? {
        val result = providerMetadata.updateBookMetadata(book, metadata.toProviderUpdate())
        if (result.isFailure) return null
        val updated = book.copy(
            title = metadata.title,
            subtitle = metadata.subtitle,
            author = metadata.author,
            narrator = metadata.narrator,
            description = metadata.description,
            seriesName = metadata.seriesName,
            seriesNumber = metadata.seriesNumber,
            publisher = metadata.publisher,
            publishedDate = metadata.publishedDate,
            isbn13 = metadata.isbn13,
            language = metadata.language,
            pageCount = metadata.pageCount,
            categories = metadata.categories,
        )
        cache.saveLocalMetadata(updated)
        cache.refreshInBackground()
        return book(book.id) ?: updated
    }

    override fun defaultMetadataMatchQuery(book: Book): String =
        metadataSearch.defaultQuery(book)

    override suspend fun searchMetadataMatches(book: Book, query: String): List<LibraryMetadataMatch> =
        metadataSearch.search(book, query).map { it.toLibraryMatch() }

    override suspend fun prepareMetadataMatch(book: Book, match: LibraryMetadataMatch): LibraryMetadataMatch =
        metadataSearch.enrichSelectedCandidate(match.toCandidate(book.mediaType)).toLibraryMatch()

    override suspend fun applyMetadataMatch(book: Book, match: LibraryMetadataMatch, reviewed: Boolean): Book? {
        val candidate = match.toCandidate(book.mediaType)
        val updated = matchedMetadata.saveMatch(book, if (reviewed) candidate else metadataSearch.enrichSelectedCandidate(candidate))
        cache.saveLocalMetadata(updated)
        return updated
    }

    override suspend fun deleteFromLibrary(book: Book): Boolean {
        if (book.source != BookSource.LOCAL) return false
        offlineDownloads.removeDownload(book.offlineDownloadKey)
        comicOffline.removeDownload(book.offlineDownloadKey)
        if (isManagedLocalDownload(book.source, book.connectionId, book.id)) {
            bookCache.deleteByCacheKeys(listOf(book.uniqueKey))
            return true
        }
        return aggregator.deleteBook(book).isSuccess
    }

    override suspend fun chapters(book: Book, forceEmbedded: Boolean): List<Chapter>? {
        if (!forceEmbedded) {
            val cached = book.chapters.takeIf { it.isNotEmpty() } ?: cachedChapters(book)
            if (cached != null && (book.duration <= 0 || cached.all { it.startTime < book.duration && it.endTime <= book.duration })) {
                applyFetchedChapters(book, cached)
                return cached
            }
        }
        val uncached = book.copy(chapters = emptyList())
        suspend fun embeddedChapters() = aggregator.fetchEmbeddedChapters(uncached).getOrNull()?.takeIf { it.isNotEmpty() }
        val chapters = if (forceEmbedded) {
            embeddedChapters() ?: aggregator.fetchChapters(uncached).getOrNull()
        } else {
            aggregator.fetchChapters(uncached).getOrNull()?.let { fetched -> fetched.ifEmpty { embeddedChapters().orEmpty() } }
        }
        return chapters?.also { applyFetchedChapters(book, it) }
    }

    private suspend fun cachedChapters(book: Book): List<Chapter>? {
        val keys = listOfNotNull(
            book.uniqueKey,
            bookCache.getByIdAndConnection(book.id, book.connectionId)?.cacheKey,
            bookCache.getById(book.id)?.cacheKey,
        ).distinct()
        return keys.firstNotNullOfOrNull { key ->
            bookExtras.get(key)?.decodeChapters()?.takeIf { it.isNotEmpty() }
        }
    }

    private suspend fun applyFetchedChapters(book: Book, chapters: List<Chapter>) {
        val existing = bookExtras.get(book.uniqueKey)
        bookExtras.upsert(
            BookExtras(
                cacheKey = book.uniqueKey,
                chaptersJson = encodeChaptersJson(chapters),
                audioTracksJson = existing?.audioTracksJson ?: "[]",
                updatedAt = System.currentTimeMillis(),
            ),
        )

        val active = chapterStore.snapshot.value
        if (active.isBook(book) || isCurrentPlaybackBook(book)) {
            chapterStore.set(
                cacheKey = book.uniqueKey,
                bookId = book.id,
                chapters = chapters,
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
            )
        }
    }

    private suspend fun isCurrentPlaybackBook(book: Book): Boolean {
        val currentId = audioManager.currentBookId ?: return false
        if (currentId == book.id) return true
        val current = bookCache.getById(currentId) ?: return false
        return current.cacheKey == book.uniqueKey
    }

    private fun PlaybackChapterStore.Snapshot.isBook(book: Book): Boolean =
        bookId == book.id || cacheKey == book.uniqueKey
}

internal fun refreshVerified(refreshError: String?, sync: ServerStatusSyncResult): Boolean =
    refreshError == null && !sync.hasFailures

internal fun ServerStatusSyncResult.toLibrarySyncOutcome() = com.enve.engine.library.LibrarySyncOutcome(
    attempted = attemptedStrategyCount > 0,
    pulled = pulledItemCount,
    pushed = pushedItemCount,
    failedSources = failedStrategies,
)

internal fun Book.usesOfflineAudioDownload(): Boolean =
    !(source == BookSource.STORYTELLER && readAlongAvailable) &&
        (mediaType == AppMediaType.AUDIOBOOK || (mediaType == AppMediaType.PODCAST && episodeId != null))

internal fun Book.offlineReadiness(
    audioDownloadedKeys: Set<String>,
    textDownloadedKeys: Set<String>,
    enabledConnections: List<ProviderConnection>,
    profileServerSync: Boolean,
): LibraryOfflineReadiness {
    val onDevice = source == BookSource.LOCAL
    val textFile = offlineDownloadKey in textDownloadedKeys
    val audioFile = offlineDownloadKey in audioDownloadedKeys || (readAlongAvailable && textFile)
    val hasListenMedia = mediaType != AppMediaType.EBOOK || hasAudio || readAlongAvailable
    val hasReadMedia = mediaType == AppMediaType.EBOOK || hasEbook
    val server = !onDevice && enabledConnections.any { connection ->
        connection.source == source && (connectionId == null || connection.id == connectionId)
    }
    return LibraryOfflineReadiness(
        listen = hasListenMedia && (onDevice || audioFile),
        read = hasReadMedia && (onDevice || textFile),
        server = server,
        serverWrites = server && profileServerSync,
    )
}

private fun Book.withActualDownloadState(
    audioDownloadedIds: Set<String>,
    comicDownloadedIds: Set<String>,
): Book {
    val actualDownloaded = if (usesOfflineAudioDownload()) {
        offlineDownloadKey in audioDownloadedIds
    } else {
        offlineDownloadKey in comicDownloadedIds
    }
    return if (isDownloaded == actualDownloaded) this else copy(isDownloaded = actualDownloaded)
}

internal enum class ShelfKind { GRIMMORY_REGULAR, GRIMMORY_MAGIC, BOOKORBIT }

internal data class ShelfRef(
    val connectionId: String,
    val shelfId: Long,
    val kind: ShelfKind,
)

private fun shelfKey(connectionId: String, shelfId: Long, magic: Boolean): String =
    listOf(connectionId, if (magic) "magic" else "regular", shelfId.toString()).joinToString("|")

private fun bookOrbitShelfKey(connectionId: String, collectionId: Int): String =
    listOf(connectionId, "bookorbit", collectionId.toString()).joinToString("|")

internal object BookOrbitCollectionPolicy {
    fun bookIds(connectionId: String, books: List<Book>): List<Int>? {
        if (books.isEmpty() || books.any { !it.source.usesLibraryApi || it.connectionId != connectionId }) return null
        val ids = books.map { it.id.toIntOrNull() ?: return null }.distinct()
        return ids.takeIf { it.isNotEmpty() }
    }
}

internal fun parseShelfKey(key: String): ShelfRef? {
    val shelfSeparator = key.lastIndexOf('|')
    if (shelfSeparator <= 0 || shelfSeparator == key.lastIndex) return null
    val kindSeparator = key.lastIndexOf('|', shelfSeparator - 1)
    if (kindSeparator <= 0) return null
    val shelfId = key.substring(shelfSeparator + 1).toLongOrNull() ?: return null
    val kind = when (key.substring(kindSeparator + 1, shelfSeparator)) {
        "magic" -> ShelfKind.GRIMMORY_MAGIC
        "regular" -> ShelfKind.GRIMMORY_REGULAR
        "bookorbit" -> ShelfKind.BOOKORBIT
        else -> return null
    }
    return ShelfRef(key.substring(0, kindSeparator), shelfId, kind)
}

private fun BookOrbitCollectionDto.toBrowseGroup(connectionId: String, source: BookSource, editable: Boolean): BrowseGroup = BrowseGroup(
    key = bookOrbitShelfKey(connectionId, id),
    name = name,
    count = bookCount,
    secondary = "${source.displayName} collection",
    sourceConnectionId = connectionId,
    source = source,
    description = description,
    icon = icon,
    isEditable = editable || isOwner,
    syncToKobo = syncToKobo,
    displayOrder = displayOrder,
)

private fun BookOrbitCollectionEdit.toRequest(): BookOrbitCollectionRequest = BookOrbitCollectionRequest(
    name = name.trim(),
    icon = icon,
    description = description?.trim()?.takeIf { it.isNotEmpty() },
    syncToKobo = syncToKobo,
)

private fun OfflineDownloadProgress.toLibraryDownloadState(): LibraryDownloadState =
    LibraryDownloadState(
        status = status.toLibraryDownloadStatus(),
        progress = progress.coerceIn(0f, 1f),
        completedItems = completedTracks,
        totalItems = totalTracks,
        errorMessage = errorMessage,
    )

private fun OfflineDownloadStatus.toLibraryDownloadStatus(): LibraryDownloadStatus = when (this) {
    OfflineDownloadStatus.QUEUED -> LibraryDownloadStatus.QUEUED
    OfflineDownloadStatus.DOWNLOADING -> LibraryDownloadStatus.DOWNLOADING
    OfflineDownloadStatus.COMPLETED -> LibraryDownloadStatus.COMPLETED
    OfflineDownloadStatus.FAILED -> LibraryDownloadStatus.FAILED
    OfflineDownloadStatus.CANCELLED -> LibraryDownloadStatus.CANCELLED
}

private fun ComicDownloadProgress.toLibraryDownloadState(): LibraryDownloadState =
    LibraryDownloadState(
        status = status.toLibraryDownloadStatus(),
        progress = progress.coerceIn(0f, 1f),
        completedItems = if (status == ComicDownloadStatus.COMPLETED) 1 else 0,
        totalItems = 1,
        errorMessage = errorMessage,
    )

private fun ComicDownloadStatus.toLibraryDownloadStatus(): LibraryDownloadStatus = when (this) {
    ComicDownloadStatus.QUEUED -> LibraryDownloadStatus.QUEUED
    ComicDownloadStatus.DOWNLOADING -> LibraryDownloadStatus.DOWNLOADING
    ComicDownloadStatus.COMPLETED -> LibraryDownloadStatus.COMPLETED
    ComicDownloadStatus.CANCELLED -> LibraryDownloadStatus.CANCELLED
    ComicDownloadStatus.FAILED -> LibraryDownloadStatus.FAILED
}

private fun LibraryMetadataEdit.toProviderUpdate(): ProviderMetadataUpdate =
    ProviderMetadataUpdate(
        title = title,
        subtitle = subtitle,
        author = author,
        narrator = narrator,
        description = description,
        seriesName = seriesName,
        seriesNumber = seriesNumber,
        publisher = publisher,
        publishedDate = publishedDate,
        isbn13 = isbn13,
        language = language,
        pageCount = pageCount,
        categories = categories,
    )

private fun MetadataMatchCandidate.toLibraryMatch(): LibraryMetadataMatch =
    LibraryMetadataMatch(
        id = id,
        externalId = externalId,
        sourceName = source.name,
        title = title,
        subtitle = subtitle,
        author = author,
        narrator = narrator,
        publisher = publisher,
        publishedDate = publishedDate,
        publishedYear = publishedYear,
        isbn = isbn,
        coverUrl = coverUrl,
        durationSec = durationSec,
        pageCount = pageCount,
        seriesName = seriesName,
        seriesPosition = seriesPosition,
        description = description,
        categories = categories,
        language = language,
        confidence = confidence,
        matchReason = matchReason,
    )

private fun LibraryMetadataMatch.toCandidate(mediaType: AppMediaType): MetadataMatchCandidate =
    MetadataMatchCandidate(
        id = id,
        externalId = externalId,
        source = MetadataCandidateSource.valueOf(sourceName),
        mediaType = mediaType,
        title = title,
        subtitle = subtitle,
        author = author,
        authors = author?.let(::listOf).orEmpty(),
        narrator = narrator,
        narrators = narrator?.let(::listOf).orEmpty(),
        publisher = publisher,
        publishedDate = publishedDate,
        publishedYear = publishedYear,
        isbn = isbn,
        coverUrl = coverUrl,
        durationSec = durationSec,
        pageCount = pageCount,
        seriesName = seriesName,
        seriesPosition = seriesPosition,
        description = description,
        categories = categories,
        language = language,
        confidence = confidence,
        matchReason = matchReason,
    )
