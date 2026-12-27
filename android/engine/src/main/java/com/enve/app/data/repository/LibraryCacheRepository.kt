package com.enve.app.data.repository

import androidx.room.withTransaction
import com.enve.app.data.offline.ComicOfflineService
import com.enve.app.data.offline.OfflineDownloadManager
import com.enve.app.data.offline.isManagedLocalDownload
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.local.ReaderDatabase
import com.enve.core.di.ApplicationScope
import kotlinx.coroutines.Job
import android.util.Log
import com.enve.app.data.links.BookLinkRepository
import com.enve.app.data.metadata.MatchedBookMetadataStore
import com.enve.app.data.sync.preservingPendingEdits
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.BookMetadataOverride
import com.enve.core.data.local.BookMetadataOverrideDao
import com.enve.core.data.local.BrowseGroupRow
import com.enve.core.data.local.CachedBook
import com.enve.core.data.local.CachedBookListItem
import com.enve.core.data.local.CachedLibrary
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.LibraryCacheDao
import com.enve.core.data.local.decodeChapters
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.local.toBook
import com.enve.core.data.local.toBooks
import com.enve.core.data.local.toCached
import com.enve.core.data.local.toLibrary
import com.enve.core.data.local.withMetadataOverride
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.provider.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Library
import com.enve.core.data.provider.LibraryAccessRevocations
import com.enve.core.data.sync.ProviderSyncStrategy
import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import com.enve.core.data.util.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class LibraryCacheRepository @Inject constructor(
    private val dao: BookCacheDao,
    private val database: ReaderDatabase,
    private val checkpointOrder: com.enve.core.data.sync.AudiobookCheckpointOrder,
    private val libraryDao: LibraryCacheDao,
    private val metadataOverrideDao: BookMetadataOverrideDao,
    private val connectionRegistry: ConnectionRegistry,
    private val aggregator: AggregatorRepository,
    private val matchedMetadataStore: MatchedBookMetadataStore,
    private val bookLinkRepository: BookLinkRepository,
    private val libraryRevocations: LibraryAccessRevocations,
    private val torBoxCatalog: TorBoxCatalogStore,
    private val catalogImports: CatalogImportStore,
    private val syncStrategies: Provider<Set<@JvmSuppressWildcards ProviderSyncStrategy>>,
    private val refreshLifecycle: CatalogRefreshLifecycle,
    private val offlineDownloads: OfflineDownloadManager,
    private val comicDownloads: ComicOfflineService,
    @ApplicationScope parentScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val serverSync: com.enve.core.data.local.ProfileServerSyncStore,
    private val pendingBookMutations: com.enve.core.data.local.PendingBookMutationStore,
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob(parentScope.coroutineContext[Job]))
    private val refreshMutex = Mutex()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _refreshError = MutableStateFlow<String?>(null)
    val refreshError: StateFlow<String?> = _refreshError.asStateFlow()
    val importIssues: StateFlow<List<CatalogImportIssue>> = combine(
        catalogImports.visibleIssues, connectionRegistry.connections,
    ) { issues, connections ->
        val enabled = connections.filter { it.enabled }.mapTo(mutableSetOf()) { catalogImportConnectionKey(it.id) }
        issues.filter { it.connectionKey in enabled || (connections.isEmpty() && it.connectionKey == catalogImportConnectionKey(null)) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun dismissImportIssues(issues: List<CatalogImportIssue>) = catalogImports.dismiss(issues)

    init {
        scope.launch {
            val keys = mutableMapOf<Triple<String, String?, String>, String>()
            combine(
                dao.observeDownloadStates().spaced(),
                offlineDownloads.downloadedKeys,
                comicDownloads.downloadedKeys,
            ) { rows, audioKeys, ebookKeys ->
                keys.keys.retainAll(rows.map { Triple(it.source, it.connectionId, it.id) }.toSet())
                rows.mapNotNull { row ->
                    val source = BookSource.entries.firstOrNull { it.name == row.source } ?: return@mapNotNull null
                    if (source == BookSource.LOCAL && !isManagedLocalDownload(source, row.connectionId, row.id)) return@mapNotNull null
                    val identity = Triple(row.source, row.connectionId, row.id)
                    val key = keys.getOrPut(identity) { offlineDownloadKey(source, row.connectionId, row.id) }
                    val downloaded = key in if (usesAudioDownload(row.source, row.mediaType, row.readAlongAvailable)) audioKeys else ebookKeys
                    if (row.isDownloaded == downloaded) null else row to downloaded
                }
            }.collect { changes ->
                if (changes.isNotEmpty()) runSuspendCatching {
                    database.withTransaction {
                        changes.forEach { (row, downloaded) ->
                            dao.reconcileDownloadedStatus(row.cacheKey, row.source, downloaded)
                        }
                    }
                }.onFailure { Log.w(TAG, "Download availability could not be reconciled", it) }
            }
        }
        scope.launch {
            var previous: Map<String, com.enve.core.data.model.ProviderConnection>? = null
            connectionRegistry.connections.collect { connections ->
                val current = connections.associateBy { it.id }
                val changed = connections.filter { connection ->
                    previous?.get(connection.id)?.let { old ->
                        val addresses = connection.serverAddresses
                        old.source != connection.source ||
                            (old.serverUrl != connection.serverUrl && (addresses == null || old.serverUrl !in addresses || connection.serverUrl !in addresses))
                    } == true
                }
                previous = current
                val enabled = changed.filter { it.catalogEnabled }.mapTo(mutableSetOf()) { it.id }
                changed.filterNot { it.enabled }.forEach { catalogImports.clearConnection(it.id) }
                if (enabled.isNotEmpty()) doRefresh(enabled, awaitRefresh = true, resetImportConnections = enabled)
            }
        }
        scope.launch { pruneRemovedConnections() }
        scope.launch {
            torBoxCatalog.updates.collect { connectionId ->
                if (connectionRegistry.connections.first().any { it.id == connectionId }) {
                    doRefresh(setOf(connectionId), awaitRefresh = true, completedTorBox = true)
                    aggregator.clearHomeSnapshotCache()
                }
            }
        }
        scope.launch {
            libraryRevocations.revoked.collect { revoked ->
                val libraryId = compositeLibraryId(revoked.connectionId, revoked.libraryId)
                dao.deleteForConnectionLibrary(revoked.connectionId, libraryId)
                libraryDao.delete(libraryId)
                aggregator.clearHomeSnapshotCache()
            }
        }
    }

    private fun List<Book>.applyMetadataOverrides(overrides: List<BookMetadataOverride>): List<Book> {
        if (overrides.isEmpty()) return this
        val byKey = overrides.associateBy { it.bookKey }
        return map { book -> book.withMetadataOverride(byKey[book.uniqueKey]) }
    }

    val inProgressBooks: Flow<List<Book>> =
        combine(dao.observeInProgress(500), metadataOverrideDao.observeAll()) { list, overrides ->
            list.map(CachedBook::toBook).applyMetadataOverrides(overrides)
        }

    fun inProgressBooksExcludingLibraries(excludedLibraryIds: Set<String>): Flow<List<Book>> =
        combine(
            if (excludedLibraryIds.isEmpty()) dao.observeInProgress(500)
            else dao.observeInProgressExcludingLibraries(excludedLibraryIds.toList()),
            metadataOverrideDao.observeAll(),
        ) { list, overrides -> list.map(CachedBook::toBook).applyMetadataOverrides(overrides) }

    val recentlyAddedBooks: Flow<List<Book>> =
        combine(dao.observeRecentlyAdded(40), metadataOverrideDao.observeAll()) { list, overrides ->
            list.map(CachedBook::toBook).applyMetadataOverrides(overrides)
        }

    fun recentlyAddedBooksExcludingLibraries(excludedLibraryIds: Set<String>): Flow<List<Book>> =
        combine(
            if (excludedLibraryIds.isEmpty()) dao.observeRecentlyAdded(40)
            else dao.observeRecentlyAddedExcludingLibraries(excludedLibraryIds.toList()),
            metadataOverrideDao.observeAll(),
        ) { list, overrides -> list.map(CachedBook::toBook).applyMetadataOverrides(overrides) }

    val downloadedBooks: Flow<List<Book>> =
        combine(dao.observeDownloaded(40), metadataOverrideDao.observeAll()) { list, overrides ->
            list.map(CachedBook::toBook).applyMetadataOverrides(overrides)
        }

    fun downloadedBooksExcludingLibraries(excludedLibraryIds: Set<String>): Flow<List<Book>> =
        combine(
            if (excludedLibraryIds.isEmpty()) dao.observeDownloaded(40)
            else dao.observeDownloadedExcludingLibraries(excludedLibraryIds.toList()),
            metadataOverrideDao.observeAll(),
        ) { list, overrides -> list.map(CachedBook::toBook).applyMetadataOverrides(overrides) }

    val suppressedContinueIdentities: Flow<Set<String>> =
        dao.observeSuppressedContinueIdentities().map { it.toSet() }

    val totalCount: Flow<Int> = dao.observeCount()

    fun totalCountExcludingLibraries(excludedLibraryIds: Set<String>): Flow<Int> =
        if (excludedLibraryIds.isEmpty()) totalCount
        else dao.observeCountExcludingLibraries(excludedLibraryIds.toList())

    private fun <T> Flow<T>.spaced(): Flow<T> = flow {
        this@spaced.collect {
            emit(it)
            delay(FULL_TABLE_SPACING_MS)
        }
    }

    private fun Flow<List<CachedBookListItem>>.asBooks(): Flow<List<Book>> =
        map { it.toBooks() }.spaced()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun rawAllBooksExcludingLibraries(excludedLibraryIds: Set<String>): Flow<List<Book>> =
        combine(
            flow {
                var emitted = false
                emitAll(
                    isRefreshing.transformLatest { refreshing ->
                        if (refreshing && emitted) return@transformLatest
                        val rows = if (excludedLibraryIds.isEmpty()) dao.observeAllForList()
                        else dao.observeAllForListExcludingLibraries(excludedLibraryIds.toList())
                        (if (refreshing) rows.take(1) else rows).asBooks().collect {
                            emitted = true
                            emit(it)
                        }
                    }.buffer(Channel.RENDEZVOUS),
                )
            },
            metadataOverrideDao.observeAll(),
        ) { list, overrides -> list.applyMetadataOverrides(overrides) }

    val libraries: Flow<List<Library>> =
        libraryDao.observeAll().map { list -> list.map(CachedLibrary::toLibrary) }

    fun catalogLocalBooks(excludedLibraryIds: Set<String>): Flow<List<Book>> =
        combine(dao.observeCatalogLocalBooks(excludedLibraryIds.toList()).asBooks(), metadataOverrideDao.observeAll()) { books, overrides ->
            books.applyMetadataOverrides(overrides)
        }

    suspend fun cacheRemoteDetail(book: Book): Book = checkpointOrder.serialized {
        database.withTransaction {
            val existing = dao.getByCacheKey(book.uniqueKey)
            val row = book.toCachedBook().preservingLocalProgress(existing, allowServerProgress = existing == null)
                .copy(
                    author = book.author?.takeIf { it.isNotBlank() } ?: existing?.author,
                    description = book.description?.takeIf { it.isNotBlank() } ?: existing?.description,
                    language = book.language ?: existing?.language,
                    categoriesJson = if (book.categories.isNotEmpty()) tagJson.encodeToString(book.categories) else existing?.categoriesJson ?: "[]",
                    isDownloaded = book.offlineDownloadKey in offlineDownloads.downloadedKeys.value ||
                        book.offlineDownloadKey in comicDownloads.downloadedKeys.value,
                    personalRating = existing?.personalRating ?: book.personalRating,
                )
            dao.upsert(listOf(row))
            val stored = row.toBook()
            stored.copy(chapters = book.chapters, audioTracks = book.audioTracks, bitrate = book.bitrate)
        }
    }

    suspend fun saveLocalMetadata(book: Book) {
        val nowMs = System.currentTimeMillis()
        metadataOverrideDao.upsert(
            BookMetadataOverride(
                bookKey = book.uniqueKey,
                title = book.title,
                subtitle = book.subtitle,
                author = book.author,
                narrator = book.narrator,
                description = book.description,
                seriesName = book.seriesName,
                seriesNumber = book.seriesNumber,
                publisher = book.publisher,
                publishedDate = book.publishedDate,
                isbn13 = book.isbn13,
                language = book.language,
                pageCount = book.pageCount,
                updatedAt = nowMs,
            ),
        )
        dao.updateLocalMetadata(
            bookKey = book.uniqueKey,
            title = book.title,
            subtitle = book.subtitle,
            author = book.author,
            narrator = book.narrator,
            coverUrl = book.coverUrl,
            duration = book.duration,
            description = book.description,
            seriesName = book.seriesName,
            seriesNumber = book.seriesNumber,
            publisher = book.publisher,
            publishedDate = book.publishedDate,
            isbn13 = book.isbn13,
            language = book.language,
            pageCount = book.pageCount,
            categoriesJson = runCatching { tagJson.encodeToString(book.categories) }.getOrDefault("[]"),
            nowMs = nowMs,
        )
    }

    suspend fun shouldRefresh(enabledConnectionIds: List<String>, maxAgeMs: Long): Boolean {
        val active = connectionRegistry.connections.first().filter { it.enabled }.mapTo(mutableSetOf()) { catalogImportConnectionKey(it.id) }
        if (catalogImports.issues.value.any { it.connectionKey in active }) return true
        if (dao.count() == 0) return true
        if (enabledConnectionIds.any { dao.countForConnection(it) == 0 }) return true
        if (dao.countInProgressMissingTouchTime() > 0) return true
        val newest = dao.newestCacheWrite() ?: return true
        return System.currentTimeMillis() - newest > maxAgeMs
    }

    fun refreshInBackground() {
        scope.launch { doRefresh() }
    }

    suspend fun refreshNow() {
        aggregator.invalidateCaches()
        doRefresh(awaitRefresh = true)
    }

    private val defaultStalenessMs: Long = 6 * 60 * 60 * 1000L

    suspend fun refreshIfStale(maxAgeMs: Long = defaultStalenessMs) {
        if (shouldRefresh(emptyList(), maxAgeMs)) {
            refreshInBackground()
        }
    }

    fun ingestConnectionsInBackground(connectionIds: List<String>) {
        if (connectionIds.isEmpty()) return
        scope.launch { ingestConnections(connectionIds.toSet()) }
    }

    private suspend fun ingestConnections(connectionIds: Set<String>) {
        refreshMutex.lock()
        _isRefreshing.value = true
        _refreshError.value = null
        try {
            val enabledIds = connectionRegistry.connections.first()
                .filter { it.catalogEnabled && it.id in connectionIds }.mapTo(mutableSetOf()) { it.id }
            if (enabledIds.isEmpty()) return
            val targetLibs = aggregator.getLibraries(enabledIds).getOrThrow()
            if (targetLibs.isNotEmpty()) {
                val nowMs = System.currentTimeMillis()
                libraryDao.upsert(targetLibs.map { it.toCached(nowMs) })
                for (lib in targetLibs) fetchAndUpsert(libraryId = lib.id, connectionId = lib.connectionId)
            } else {
                for (connectionId in enabledIds) fetchAndUpsert(libraryId = null, connectionId = connectionId)
            }
            restoreImportedProgress(enabledIds)
            rebuildAutomaticLinks()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _refreshError.value = e.message
            Log.e(TAG, "ingestConnections failed", e)
        } finally {
            _isRefreshing.value = false
            refreshMutex.unlock()
        }
    }

    private suspend fun restoreImportedProgress(connectionIds: Set<String>) {
        if (!serverSync.isEnabled || connectionIds.isEmpty()) return
        val imported = connectionRegistry.connections.first().filter { it.catalogEnabled && it.id in connectionIds }
        for (strategy in syncStrategies.get()) {
            runSuspendCatching { strategy.afterCatalogImport(imported) }
                .onFailure { Log.w(TAG, "Initial ${strategy.displayName} sync failed (${it.javaClass.simpleName})") }
        }
    }

    suspend fun invalidateAndRefresh(connectionIds: List<String>? = null) {
        aggregator.invalidateCaches()
        doRefresh(connectionIds?.toSet()?.takeIf { it.isNotEmpty() }, awaitRefresh = true, resetImportConnections = connectionIds.orEmpty().toSet())
    }

    suspend fun clearForConnection(connectionId: String) {
        dao.deleteByConnection(connectionId)
        libraryDao.deleteByConnection(connectionId)
        catalogImports.clearConnection(connectionId)
    }

    private suspend fun pruneUnlistedLibraries(listed: List<Library>) {
        val listedIds = listed.mapTo(mutableSetOf()) { it.id }
        val reportingConnections = listed.mapNotNullTo(mutableSetOf()) { it.connectionId }
        val unlisted = libraryDao.getAll().filter { it.connectionId in reportingConnections && it.id !in listedIds }
        if (unlisted.isEmpty()) return
        unlisted.forEach { library ->
            dao.deleteForConnectionLibrary(requireNotNull(library.connectionId), library.id)
            libraryDao.delete(library.id)
            catalogImports.record(library.connectionId, library.id, null)
        }
        aggregator.clearHomeSnapshotCache()
    }

    private suspend fun pruneRemovedConnections() {
        val activeIds = connectionRegistry.connections.first().mapTo(mutableSetOf()) { it.id }
        val removedIds = dao.getConnectionIds().filterNot(activeIds::contains)
        if (removedIds.isEmpty()) return
        Log.i(TAG, "pruneRemovedConnections: clearing ${removedIds.size} removed connection(s)")
        removedIds.forEach { clearForConnection(it) }
        aggregator.invalidateCaches()
        aggregator.clearHomeSnapshotCache()
    }

    suspend fun seriesGroups(): List<BrowseGroupRow> = dao.groupBySeries()
    suspend fun authorGroups(): List<BrowseGroupRow> = dao.groupByAuthor()
    suspend fun narratorGroups(): List<BrowseGroupRow> = dao.groupByNarrator()

    suspend fun tagGroups(): List<BrowseGroupRow> {
        val counts = HashMap<String, Int>()
        for (json in dao.allCategoriesJson()) {
            val list = runCatching {
                tagJson.decodeFromString<List<String>>(json)
            }.getOrDefault(emptyList())
            for (raw in list) {
                val tag = raw.trim()
                if (tag.isEmpty()) continue
                counts[tag] = (counts[tag] ?: 0) + 1
            }
        }
        return counts.entries
            .map { BrowseGroupRow(it.key, it.value) }
            .sortedBy { it.name.lowercase() }
    }

    suspend fun firstCoverForSeries(name: String): String? = dao.firstCoverForSeries(name)
    suspend fun firstCoverForAuthor(name: String): String? = dao.firstCoverForAuthor(name)

    suspend fun booksInSeries(name: String): List<Book> =
        dao.booksWhereSeries(name).map(CachedBook::toBook)

    suspend fun booksByAuthor(name: String): List<Book> =
        dao.booksWhereAuthorLike("%$name%")
            .map(CachedBook::toBook)

            .filter { book -> book.author?.split(",")?.any { it.trim().equals(name, ignoreCase = true) } == true }

    suspend fun booksByNarrator(name: String): List<Book> =
        dao.booksWhereNarratorLike("%$name%")
            .map(CachedBook::toBook)
            .filter { book -> book.narrator?.split(",")?.any { it.trim().equals(name, ignoreCase = true) } == true }

    suspend fun booksByTag(tag: String): List<Book> {

        val needle = "%\"" + tag.replace("\"", "\\\"") + "\"%"
        return dao.booksWhereTagLike(needle).map(CachedBook::toBook)
    }

    private suspend fun doRefresh(
        connectionIds: Set<String>? = null,
        awaitRefresh: Boolean = false,
        completedTorBox: Boolean = false,
        resetImportConnections: Set<String> = emptySet(),
    ) = withContext<Unit>(Dispatchers.IO) {
        if (awaitRefresh) refreshMutex.lock()
        else if (!refreshMutex.tryLock()) {
            Log.i(TAG, "doRefresh: another refresh is already running, skipping")
            return@withContext
        }
        _isRefreshing.value = true
        _refreshError.value = null
        try {
            if (resetImportConnections.isNotEmpty()) {
                resetImportConnections.forEach(catalogImports::clearConnection)
                aggregator.invalidateCaches()
                aggregator.clearHomeSnapshotCache()
            }
            val libraries: List<Library> = refreshLifecycle.load { aggregator.getLibraries(connectionIds) }.getOrThrow()
            Log.i(TAG, "Discovered ${libraries.size} libraries")
            val initialConnections = libraries.mapNotNull { it.connectionId }.distinct()
                .filter { dao.countForConnection(it) == 0 }.toSet()

            if (libraries.isNotEmpty()) {
                val nowMs = System.currentTimeMillis()
                libraryDao.upsert(libraries.map { it.toCached(nowMs) })
                pruneUnlistedLibraries(libraries)
            }

            if (libraries.isEmpty() && connectionIds == null) {
                Log.i(TAG, "doRefresh: no libraries returned; falling back to fetchAndUpsert(libraryId=null)")
                fetchAndUpsert(libraryId = null, connectionId = null)
            } else {
                for (library in libraries) {
                    fetchAndUpsert(libraryId = library.id, connectionId = library.connectionId, pruneTorBox = completedTorBox)
                }
            }
            restoreImportedProgress(initialConnections)
            rebuildAutomaticLinks()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _refreshError.value = e.message
            Log.e(TAG, "doRefresh: failed", e)
        } finally {
            _isRefreshing.value = false
            refreshMutex.unlock()
        }

        scope.launch { enrichAudiobookNarrators() }
    }

    suspend fun enrichAudiobookNarratorsNow(): Int = enrichAudiobookNarrators()

    private suspend fun enrichAudiobookNarrators(): Int {
        val candidates = try {
            dao.audiobooksNeedingNarratorEnrichment(limit = 5000)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "enrichAudiobookNarrators: lookup failed: ${e.message}")
            return 0
        }
        if (candidates.isEmpty()) {
            Log.d(TAG, "enrichAudiobookNarrators: nothing to do")
            return 0
        }
        Log.i(TAG, "enrichAudiobookNarrators: starting backfill for ${candidates.size} audiobooks")
        val semaphore = Semaphore(NARRATOR_ENRICH_CONCURRENCY)
        val started = System.currentTimeMillis()
        candidates.chunked(BATCH_SIZE).forEach { chunk ->
            val enriched = coroutineScope {
                chunk.map { ident ->
                    async {
                        semaphore.withPermit {
                            try {
                                val source = BookSource.entries.firstOrNull { it.name == ident.source } ?: return@withPermit null
                                val placeholder = Book(
                                    id = ident.id,
                                    title = "",
                                    source = source,
                                    mediaType = AppMediaType.AUDIOBOOK,
                                    connectionId = ident.connectionId,
                                )
                                aggregator.fetchAudiobookNarrator(placeholder).map { ident to it }.getOrNull()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.d(TAG, "enrichAudiobookNarrators: ${ident.source}:${ident.id} failed: ${e.message}")
                                null
                            }
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            try {
                val nowMs = System.currentTimeMillis()
                database.withTransaction {
                    enriched.forEach { (ident, narrator) -> dao.setNarrator(ident.cacheKey, narrator, nowMs) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "enrichAudiobookNarrators: write failed: ${e.message}")
            }
        }
        Log.i(TAG, "enrichAudiobookNarrators: backfill complete in ${System.currentTimeMillis() - started}ms")
        return candidates.size
    }

    private suspend fun rebuildAutomaticLinks() {
        val inserted = try {
            bookLinkRepository.rebuildAutomaticLinks()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "rebuildAutomaticLinks: failed: ${e.message}")
            return
        }
        if (inserted > 0) {
            Log.i(TAG, "rebuildAutomaticLinks: created $inserted ebook/audiobook link(s)")
        }
    }

    private suspend fun fetchAndUpsert(libraryId: String?, connectionId: String?, pruneTorBox: Boolean = false) {
        val connections = connectionRegistry.connections.first()
        val source = connections.firstOrNull { it.id == connectionId }?.source
        val silo = source == BookSource.SILO
        val torBox = source == BookSource.TORBOX
        var completeCatalog = !silo && (!torBox || pruneTorBox || (connectionId != null && torBoxCatalog.isComplete(connectionId)))
        var incompleteReport: CatalogImportReport? = null
        var page = 0
        val nowMs = System.currentTimeMillis()
        val seenKeys = mutableSetOf<String>()
        val importedByConnection = mutableMapOf<String, Int>()
        val overrides = metadataOverrideDao.getAll().associateBy { it.bookKey }
        while (true) {
            val fetchSequence = checkpointOrder.newSequence()
            val books: List<Book> = refreshLifecycle.load {
                aggregator.getBooks(
                    libraryId = libraryId,
                    page = page,
                    size = if (silo) 12 else PAGE_SIZE,
                    sort = "addedOn",
                    dir = "desc",
                )
            }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (error is CatalogImportException) {
                    completeCatalog = false
                    val issues = error.issues.map { issue ->
                        issue.copy(report = issue.report.afterPages(importedByConnection[issue.connectionKey] ?: 0, page))
                    }
                    incompleteReport = if (issues.isNotEmpty()) {
                        issues.map { it.report }.reduce { accumulated, report -> accumulated.merge(report) }
                    } else {
                        error.reports.reduceOrNull { accumulated, report -> accumulated.merge(report) }
                            ?.afterPages(seenKeys.size, page)
                    }
                    if (issues.isNotEmpty()) catalogImports.record(issues)
                    else incompleteReport?.let { catalogImports.record(connectionId, libraryId, it) }
                    error.books
                } else {
                    _refreshError.value = "Library import failed"
                    return
                }
            }

            Log.i(TAG, "Book import page=$page received ${books.size} books")
            if (books.isEmpty()) break

            val newBooks = books.filter { book ->
                seenKeys.add("${book.connectionId ?: book.source.name}:${book.id}")
            }
            if (newBooks.isEmpty()) {
                Log.w(TAG, "Book import page=$page returned only already-seen books")
                break
            }

            if (silo || newBooks.all { it.source == BookSource.SILO }) {
                dao.insertIfAbsent(newBooks.map { it.toCachedBook(nowMs) })
                completeCatalog = false
                break
            }

            newBooks.chunked(BATCH_SIZE).forEach { chunk ->
                val mapped = matchedMetadataStore.applyStoredMetadata(chunk)
                    .map { it.withMetadataOverride(overrides[it.uniqueKey]).toCachedBook(nowMs) }

                checkpointOrder.serialized { state ->
                    val applied = mutableListOf<String>()
                    database.withTransaction {
                        val extrasDao = database.bookExtrasDao()
                        for (book in chunk) {
                            if (incompleteReport != null) continue
                            if (book.source != BookSource.TORBOX || book.audioTracks.size <= 1) continue
                            val extras = extrasDao.get(book.uniqueKey) ?: continue
                            val chapters = extras.decodeChapters()
                            if (chapters.isNotEmpty() && chapters.size != book.audioTracks.size) {
                                extrasDao.upsert(extras.copy(chaptersJson = "[]", updatedAt = nowMs))
                            }
                        }
                        val batchKeys = mapped.mapTo(mutableSetOf()) { it.cacheKey }
                        val existingByKey = dao.getByCacheKeys(batchKeys.toList()).associateBy { it.cacheKey }
                        val supersededKeys = mapped.mapNotNull { it.supersededCacheKey() }.filterNot(batchKeys::contains)
                        val supersededByKey = if (supersededKeys.isEmpty()) emptyMap() else dao.getByCacheKeys(supersededKeys).associateBy { it.cacheKey }
                        val pending = database.pendingProgressPushDao()
                        val writable = if (incompleteReport == null) mapped else mapped.filter { book ->
                            book.cacheKey !in existingByKey && book.supersededCacheKey()?.let { it in supersededByKey } != true
                        }
                        dao.upsert(writable.map { book ->
                            val existing = existingByKey[book.cacheKey]
                                ?: book.supersededCacheKey()?.let(supersededByKey::get)
                            val key = existing?.cacheKey ?: book.cacheKey
                            val protected = state.hasPendingCapture(key) || state.changedSince(key, fetchSequence)
                            val dirty = if (book.source == BookSource.ENVE_LIBRARY.name) {
                                dao.hasPendingEnveProgress(book.id, book.connectionId.orEmpty())
                            } else pending.get(book.id, book.source, book.connectionId.orEmpty(), "AUDIOBOOK") != null
                            val merged = book.preservingLocalProgress(existing,
                                allowServerProgress = serverSync.isEnabled,
                                hasPendingAudioPush = dirty,
                                preserveAudioCheckpoint = protected,
                            ).let { row ->
                                if (existing == null || existing.narratorEnrichedAt == 0L) row
                                else row.copy(narrator = row.narrator ?: existing.narrator, narratorEnrichedAt = existing.narratorEnrichedAt)
                            }.preservingPendingEdits(existing, pendingBookMutations.mutations.value, connections)
                            if (!protected && !dirty && (merged.mediaType == AppMediaType.AUDIOBOOK.name || merged.hasAudio || merged.currentTime > 0L) &&
                                (existing == null || merged.currentTime != existing.currentTime || merged.readProgress != existing.readProgress ||
                                    merged.lastReadTime != existing.lastReadTime || merged.isFinished != existing.isFinished)
                            ) applied += merged.cacheKey
                            if (merged.source == BookSource.LOCAL.name && !isManagedLocalDownload(BookSource.LOCAL, merged.connectionId, merged.id)) merged
                            else {
                                val source = BookSource.entries.firstOrNull { it.name == merged.source }
                                if (source == null) merged else {
                                    val keys = if (usesAudioDownload(merged.source, merged.mediaType, merged.readAlongAvailable)) {
                                        offlineDownloads.downloadedKeys.value
                                    } else comicDownloads.downloadedKeys.value
                                    merged.copy(isDownloaded = offlineDownloadKey(source, merged.connectionId, merged.id) in keys)
                                }
                            }
                        })
                        if (incompleteReport == null && supersededByKey.isNotEmpty()) dao.deleteByCacheKeys(supersededByKey.keys.toList())
                    }
                    applied.forEach { state.recordApplied(it, fetchSequence) }
                }
            }
            newBooks.groupingBy { catalogImportConnectionKey(it.connectionId) }.eachCount().forEach { (key, count) ->
                importedByConnection[key] = importedByConnection.getOrDefault(key, 0) + count
            }
            Log.i(TAG, "Book import page=$page processed ${newBooks.size} books")

            if (incompleteReport != null || books.all { it.source == BookSource.GRIMMORY } || books.size != PAGE_SIZE) break
            page++
        }
        if (
            !connectionId.isNullOrBlank() && !libraryId.isNullOrBlank() && completeCatalog &&
            (!torBox || torBoxCatalog.isComplete(connectionId))
        ) {
            dao.deleteStaleForConnectionLibrary(connectionId, libraryId, nowMs)
        }
        if (incompleteReport == null && (completeCatalog || silo)) catalogImports.record(connectionId, libraryId, null)
    }

    companion object {
        private const val TAG = "LibraryCacheRepository"
        private const val PAGE_SIZE = 500
        private const val BATCH_SIZE = 200
        private const val FULL_TABLE_SPACING_MS = 1_000L
        private const val NARRATOR_ENRICH_CONCURRENCY = 4
        private val tagJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    }
}

internal fun CachedBook.supersededCacheKey(): String? = opdsAcquisitionUrl
    ?.takeIf { it != id }
    ?.let { "${connectionId ?: source}:$it" }

internal fun CachedBook.preservingLocalProgress(
    existing: CachedBook?,
    allowServerProgress: Boolean = true,
    hasPendingAudioPush: Boolean = false,
    preserveAudioCheckpoint: Boolean = false,
): CachedBook {
    val knownReadAlong = readAlongAvailable || existing?.readAlongAvailable == true
    val keepAudioCheckpoint = existing?.let { checkpoint ->
        (checkpoint.mediaType == AppMediaType.AUDIOBOOK.name || checkpoint.hasAudio || checkpoint.currentTime > 0L) &&
            (checkpoint.lastReadTime > lastReadTime || preserveAudioCheckpoint)
    } == true
    if (!allowServerProgress || (source == BookSource.LOCAL.name && existing != null) || hasPendingAudioPush || keepAudioCheckpoint) return copy(
        readAlongAvailable = knownReadAlong,
        hasAudio = hasAudio || knownReadAlong,
        hasEbook = hasEbook || knownReadAlong,
        currentTime = existing?.currentTime ?: 0L,
        readProgress = existing?.readProgress ?: 0f,
        epubProgress = existing?.epubProgress,
        epubLocator = existing?.epubLocator,
        lastReadTime = existing?.lastReadTime ?: 0L,
        isFinished = existing?.isFinished ?: false,
        hideFromContinue = existing?.hideFromContinue ?: false,
        serverReadStatus = existing?.serverReadStatus,
        inProgress = existing?.inProgress ?: false,
    )
    if (existing == null) return this
    if (source == BookSource.KOMGA.name && mediaType == AppMediaType.EBOOK.name) {
        return copy(readAlongAvailable = knownReadAlong, hasAudio = hasAudio || knownReadAlong, hasEbook = hasEbook || knownReadAlong)
    }
    val trustedRemote = lastReadTime > existing.lastReadTime
    val mergedCurrentTime = if (trustedRemote || currentTime > 0L) currentTime else existing.currentTime
    val remoteNotOlder = lastReadTime >= existing.lastReadTime
    val mergedReadProgress = if (trustedRemote || (readProgress > 0.001f && remoteNotOlder)) readProgress else existing.readProgress
    val mergedEpubProgress = epubProgress?.takeIf { it > 0.001f && remoteNotOlder } ?: existing.epubProgress
    val mergedServerReadStatus = serverReadStatus ?: existing.serverReadStatus
    val statusFinished = mergedServerReadStatus in setOf("READ", "COMPLETED", "FINISHED")
    val statusAllowsContinue = source != BookSource.GRIMMORY.name || mergedServerReadStatus == null ||
        mergedServerReadStatus in setOf("READING", "RE_READING", "IN_PROGRESS")
    val audioProgress =
        if (duration > 0 && mergedCurrentTime > 0) mergedCurrentTime.toFloat() / duration else mergedReadProgress
    return copy(
        readAlongAvailable = knownReadAlong,
        hasAudio = hasAudio || knownReadAlong,
        hasEbook = hasEbook || knownReadAlong,
        currentTime = mergedCurrentTime,
        readProgress = mergedReadProgress,
        epubProgress = mergedEpubProgress,
        epubLocator = epubLocator ?: existing.epubLocator,
        serverReadStatus = mergedServerReadStatus,
        isFinished = isFinished || statusFinished,
        lastReadTime = maxOf(lastReadTime, existing.lastReadTime),
        inProgress = !isFinished && !statusFinished && !hideFromContinue && statusAllowsContinue && (
            audioProgress in 0.01f..FINISHED_PROGRESS_THRESHOLD ||
            (mergedEpubProgress ?: 0f) in 0.01f..FINISHED_PROGRESS_THRESHOLD ||
            mergedCurrentTime > 0L
        ),
    )
}

private fun usesAudioDownload(source: String, mediaType: String, readAlongAvailable: Boolean): Boolean =
    mediaType == AppMediaType.AUDIOBOOK.name && !(source == BookSource.STORYTELLER.name && readAlongAvailable)
