package com.enve.app.data.repository

import com.enve.app.data.reader.EnveReadingProgressStore
import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations

import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.pendingBookMutationAccountKey
import com.enve.core.data.local.pendingBookMutationConnection
import com.enve.core.data.provider.ProviderPlaybackSession
import com.enve.core.data.local.toBook
import com.enve.core.data.model.Book
import com.enve.core.data.provider.CatalogImportException
import com.enve.core.data.provider.CatalogImportReport
import com.enve.core.data.provider.CatalogImportIssue
import com.enve.core.data.provider.catalogImportConnectionKey
import com.enve.core.data.provider.catalogImportScopeKey
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Library
import com.enve.core.data.model.ProviderConnection
import com.enve.app.data.offline.OfflineDownloadManager
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.provider.ActiveSourceProviderAdapter
import com.enve.app.playback.EmbeddedChapterExtractor
import com.enve.core.data.provider.ProviderAdapter
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class AggregatedHomeSnapshot(
    val continueListening: List<Book> = emptyList(),
    val continueReading: List<Book> = emptyList(),
    val recentlyAdded: List<Book> = emptyList(),
)

internal fun providerEbookLocator(locator: String?): String? {
    if (locator == null) return null
    val objectValue = runCatching { Json.parseToJsonElement(locator) as? JsonObject }.getOrNull() ?: return locator
    if ("enveSharedPosition" !in objectValue) return locator
    return JsonObject(objectValue - "enveSharedPosition").toString()
}

internal fun selectConnectionForBook(
    book: Book,
    connections: List<ProviderConnection>,
): ProviderConnection? = selectConnectionForSource(book.source, book.connectionId, connections)

internal fun selectConnectionForSource(
    source: BookSource,
    connectionId: String?,
    connections: List<ProviderConnection>,
): ProviderConnection? = connectionId
    ?.let { id -> connections.firstOrNull { it.id == id && it.source == source && it.enabled } }
    .let { selected -> if (connectionId != null) selected else connections.firstOrNull { it.source == source && it.enabled } }

internal fun selectConnectionForBookEdit(
    source: BookSource,
    connectionId: String?,
    accountKey: String,
    connections: List<ProviderConnection>,
): Result<ProviderConnection?> {
    val connection = connections.pendingBookMutationConnection(source.name, connectionId)
    val bound = if (connection == null) {
        connectionId == null && accountKey.isEmpty() && connections.none { it.source == source }
    } else {
        connection.enabled && connection.pendingBookMutationAccountKey() == accountKey
    }
    return if (bound) Result.success(connection)
    else Result.failure(IllegalStateException("Requested provider connection is unavailable"))
}

internal fun compositeLibraryId(connectionId: String, rawId: String): String = "$connectionId::$rawId"

internal fun catalogIdentity(book: Book): String =
    "${book.connectionId ?: book.source.name}:${book.id.ifBlank { book.title }}"

@Singleton
class AggregatorRepository @Inject constructor(
    private val activeSourceAdapter: ActiveSourceProviderAdapter,
    private val bookCacheDao: com.enve.core.data.local.BookCacheDao,
    private val uploadLinks: com.enve.app.data.sync.GrimmoryUploadLinks,
    private val pendingEbook: com.enve.core.data.local.PendingProgressPushDao,
    private val enveReadingProgress: EnveReadingProgressStore,
    private val audiobookProgressPush: com.enve.app.data.sync.AudiobookProgressPushService,
    private val progressReset: com.enve.app.data.sync.ProgressResetService,
    private val pendingBookMutations: com.enve.core.data.local.PendingBookMutationStore,

    private val providerAdapters: Set<@JvmSuppressWildcards ProviderAdapter>,
    private val komgaRepository: com.enve.komga.KomgaRepository,
    private val storytellerRepository: com.enve.storyteller.StorytellerRepository,
    private val connectionRegistry: ConnectionRegistry,
    private val legacyRepository: GrimmoryRepository,
    private val offlineDownloadManager: OfflineDownloadManager,
    private val comicOfflineService: dagger.Lazy<com.enve.app.data.offline.ComicOfflineService>,
    private val embeddedChapterExtractor: EmbeddedChapterExtractor,
    private val prefs: com.enve.core.data.local.PreferencesManager,
    private val vault: com.enve.core.auth.CredentialVault,
    @ApplicationContext private val context: android.content.Context,
    private val locations: ProfileStorageLocations = ProfileStorageLocations.forProfile(context, DEFAULT_ADULT_PROFILE_ID),
    private val serverSync: com.enve.core.data.local.ProfileServerSyncStore = com.enve.core.data.local.ProfileServerSyncStore(context, locations),
) {
    val serverSyncEnabled: Boolean get() = serverSync.isEnabled

    private val jsonSerializer = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class HomeSnapshotCachePayload(
        val connectionIds: List<String> = emptyList(),
        val savedAt: Long,
        val snapshot: AggregatedHomeSnapshot = AggregatedHomeSnapshot(),
    )

    private fun cacheFileForHome(): java.io.File {
        val cacheDir = java.io.File(locations.cacheDirectory, "book-index-cache").also { it.mkdirs() }
        return java.io.File(cacheDir, "aggregated_home_snapshot.json")
    }

    suspend fun clearHomeSnapshotCache() = withContext(Dispatchers.IO) {
        runCatching { cacheFileForHome().delete() }
    }

    private suspend fun saveHomeToDisk(connectionIds: List<String>, snapshot: AggregatedHomeSnapshot) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = HomeSnapshotCachePayload(
                connectionIds = connectionIds.sorted(),
                savedAt = System.currentTimeMillis(),
                snapshot = snapshot,
            )
            cacheFileForHome().writeText(jsonSerializer.encodeToString(payload))
            android.util.Log.d("AggregatorRepository", "Saved home snapshot to cache for ${connectionIds.size} connections")
        }
    }

    private fun getAdapterForSource(source: BookSource): ProviderAdapter {
        return providerAdapters.find { it.source == source } ?: object : ProviderAdapter {
            override val source: BookSource = source
            override suspend fun getLibraries(): Result<List<Library>> = legacyRepository.getLibrariesForSource(source)
            override suspend fun getBooks(libraryId: String?, page: Int, size: Int, sort: String, dir: String): Result<List<Book>> =
                legacyRepository.getBooksForSource(source, libraryId, page, size, sort, dir)
            override suspend fun getContinueListening(): Result<List<Book>> = legacyRepository.getContinueListeningForSource(source)
            override suspend fun getContinueReading(): Result<List<Book>> = legacyRepository.getContinueReadingForSource(source)
            override suspend fun getRecentlyAdded(): Result<List<Book>> = legacyRepository.getRecentlyAddedForSource(source)
            override suspend fun getEbookDownloadUrl(bookId: String): String? = legacyRepository.getEbookDownloadUrl(bookId)
            override fun invalidateCaches() {
                legacyRepository.invalidateListCaches()
            }
        }
    }

    suspend fun enabledSources(): Set<BookSource> {
        return connectionRegistry.connections.first()
            .filter { it.enabled }
            .map { it.source }
            .toSet()
    }

    private data class ParsedLibraryId(
        val connectionId: String?,
        val source: BookSource?,
        val rawId: String?,
    )

    private fun parseCompositeLibraryId(composite: String?): ParsedLibraryId {
        if (composite.isNullOrBlank()) return ParsedLibraryId(null, null, null)
        val parts = composite.split("::", limit = 2)
        if (parts.size != 2) return ParsedLibraryId(null, null, composite)
        val legacySource = runCatching { BookSource.valueOf(parts[0]) }.getOrNull()
        return if (legacySource != null) {
            ParsedLibraryId(connectionId = null, source = legacySource, rawId = parts[1])
        } else {
            ParsedLibraryId(connectionId = parts[0], source = null, rawId = parts[1])
        }
    }

    private fun Book.withConnection(connection: ProviderConnection): Book {
        val rawLibraryId = libraryId
        return serverSync.catalogBook(copy(
            source = connection.source,
            connectionId = connection.id,
            libraryId = rawLibraryId?.takeIf { it.isNotBlank() }?.let { compositeLibraryId(connection.id, it) },
        ))
    }

    private suspend fun connectionForBook(book: Book): ProviderConnection? {
        val connections = connectionRegistry.connections.first().filter { it.enabled }
        return selectConnectionForBook(book, connections)
    }

    private suspend fun <T> withBookConnection(book: Book, block: suspend (ProviderAdapter) -> Result<T>): Result<T> {
        val connection = connectionForBook(book) ?: return if (book.connectionId == null) {
            block(getAdapterForSource(book.source))
        } else {
            Result.failure(IllegalStateException("Requested provider connection is unavailable"))
        }
        return withConnectionContext(connection) { block(getAdapterForSource(connection.source)) }
    }

    private val connectionMutex = Mutex()

    private suspend fun <T> withConnectionContext(connection: com.enve.core.data.model.ProviderConnection, block: suspend () -> Result<T>): Result<T> {
        connectionMutex.withLock {
            applyConnection(connection)
        }
        return kotlinx.coroutines.withContext(ConnectionScope.asContextElement(connection.id)) {
            if (connectionRegistry.connections.first().none { it.id == connection.id && it.source == connection.source && it.enabled }) {
                Result.failure(IllegalStateException("Requested provider connection is unavailable"))
            } else block()
        }
    }

    private fun applyConnection(connection: com.enve.core.data.model.ProviderConnection) {
        prefs.setCachedConnectionContext(
            source = connection.source,
            serverUrl = connection.serverUrl,
            username = connection.username,
            connectionId = connection.id,
            accessToken = null,
            refreshToken = null,
            password = null,
        )
    }

    suspend fun getLibraries(connectionIds: Set<String>? = null, forSelection: Boolean = false): Result<List<Library>> {
        val registered = connectionRegistry.connections.first()
        val connections = registered.filter {
            (it.catalogEnabled || forSelection && it.enabled) && (connectionIds == null || it.id in connectionIds)
        }
        if (connections.isEmpty()) {
            return if (registered.isEmpty() && connectionIds == null) activeSourceAdapter.getLibraries() else Result.success(emptyList())
        }

        val results = coroutineScope {
            connections.map { connection ->
                async(Dispatchers.IO) {
                    withConnectionContext(connection) {
                        val adapter = getAdapterForSource(connection.source)
                        adapter.getLibraries()
                    }.let { result ->
                        connection to result
                    }
                }
            }.awaitAll()
        }

        val merged = mutableListOf<Library>()
        var lastError: Throwable? = null
        for ((connection, result) in results) {
            result.onSuccess { libs ->
                merged += libs.filter { forSelection || connection.includesLibrary(it.id) }.map {
                    it.copy(
                        id = compositeLibraryId(connection.id, it.id),
                        source = connection.source,
                        connectionId = connection.id,
                    )
                }
            }.onFailure { err ->
                lastError = err
                android.util.Log.w(
                    "AggregatorRepository",
                    "getLibraries failed for connection=${connection.id} source=${connection.source.name}: ${err.javaClass.simpleName}: ${err.message}",
                )
            }
        }

        if (merged.isEmpty() && lastError != null) {
            return Result.failure(lastError)
        }

        return Result.success(merged.distinctBy { it.id })
    }

    suspend fun getBookDetail(book: Book): Result<Book?> {
        val connection = connectionRegistry.connections.first().find { it.id == book.connectionId }
            ?: return Result.success(null)
        return withConnectionContext(connection) {
            when (book.source) {
                BookSource.GRIMMORY -> legacyRepository.getBookDetail(book.id).map { serverSync.catalogBook(it) as Book? }
                else -> Result.success<Book?>(null)
            }
        }
    }

    suspend fun getBooks(
        libraryId: String? = null,
        page: Int = 0,
        size: Int = 50,
        sort: String = "addedOn",
        dir: String = "desc",
    ): Result<List<Book>> {
        val registered = connectionRegistry.connections.first()
        val connections = registered.filter { it.catalogEnabled }
        if (connections.isEmpty()) {
            if (registered.isNotEmpty()) return Result.success(emptyList())
            return activeSourceAdapter.getBooks(
                libraryId = libraryId,
                page = page,
                size = size,
                sort = sort,
                dir = dir,
            ).map { books -> books.map(serverSync::catalogBook) }
        }

        val parsedLibraryId = parseCompositeLibraryId(libraryId)
        val targetConnections = when {
            parsedLibraryId.connectionId != null -> connections.filter { it.id == parsedLibraryId.connectionId }
            parsedLibraryId.source != null -> connections.filter { it.source == parsedLibraryId.source }
            else -> connections
        }

        if (targetConnections.isEmpty()) return Result.failure(IllegalStateException("Requested provider connection is unavailable"))
        val allBooks = mutableListOf<Book>()
        val reports = mutableListOf<CatalogImportReport>()
        val importIssues = mutableListOf<CatalogImportIssue>()
        var lastError: Throwable? = null

        for (connection in targetConnections) {
            if (parsedLibraryId.rawId != null && !connection.includesLibrary(parsedLibraryId.rawId)) continue
            withConnectionContext(connection) {
                val adapter = getAdapterForSource(connection.source)
                val adapterLibraryId = when {
                    parsedLibraryId.connectionId == connection.id -> parsedLibraryId.rawId
                    parsedLibraryId.source == adapter.source -> parsedLibraryId.rawId
                    else -> null
                }
                adapter.getBooks(
                    libraryId = adapterLibraryId,
                    page = page,
                    size = size,
                    sort = sort,
                    dir = dir,
                ).onSuccess { books ->
                    allBooks += books.filter { connection.includesLibrary(it.libraryId ?: adapterLibraryId) }.map { it.withConnection(connection) }
                }.onFailure { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    lastError = err
                    if (err is CatalogImportException) {
                        allBooks += err.books.filter { connection.includesLibrary(it.libraryId ?: adapterLibraryId) }.map { it.withConnection(connection) }
                        reports += err.reports
                        importIssues += err.reports.map { report -> CatalogImportIssue(
                            catalogImportConnectionKey(connection.id), catalogImportScopeKey(connection.id, adapterLibraryId), report,
                        ) }
                    } else {
                        val report = CatalogImportReport(source = connection.source, failures = listOf(
                            com.enve.core.data.provider.catalogFailureFor(err),
                        ))
                        reports += report
                        importIssues += CatalogImportIssue(
                            catalogImportConnectionKey(connection.id), catalogImportScopeKey(connection.id, adapterLibraryId), report,
                        )
                    }
                    android.util.Log.w("AggregatorRepository", "Book import incomplete for ${connection.source.name}")
                }
                Result.success(Unit)
            }
        }

        val unique = allBooks.asSequence()
            .distinctBy(::catalogIdentity)
            .sortedByDescending { it.addedOn }
            .map { withOfflineDownloadState(it) }
            .toList()

        return if (lastError != null) Result.failure(CatalogImportException(unique, reports, importIssues)) else Result.success(unique)
    }

    suspend fun getHomeSnapshot(): Result<AggregatedHomeSnapshot> {
        val registered = connectionRegistry.connections.first()
        val connections = registered.filter { it.catalogEnabled }
        if (connections.isEmpty() && registered.isNotEmpty()) return Result.success(AggregatedHomeSnapshot())
        val connectionIds = connections.map { it.id }.sorted()
        if (!serverSync.isEnabled) {
            val recent = getBooks(size = 20).getOrElse { return Result.failure(it) }
            return Result.success(AggregatedHomeSnapshot(recentlyAdded = recent))
        }

        if (connections.isEmpty()) {
            val listening = activeSourceAdapter.getContinueListening().getOrElse { return Result.failure(it) }
            val reading = activeSourceAdapter.getContinueReading().getOrElse { return Result.failure(it) }
            val recent = activeSourceAdapter.getRecentlyAdded().getOrElse { return Result.failure(it) }
            val snapshot = AggregatedHomeSnapshot(
                continueListening = listening,
                continueReading = reading,
                recentlyAdded = recent,
            )
            saveHomeToDisk(emptyList(), snapshot)
            return Result.success(snapshot)
        }

        val allListening = mutableListOf<Book>()
        val allReading = mutableListOf<Book>()
        val allRecent = mutableListOf<Book>()

        for (conn in connections) {
            withConnectionContext(conn) {
                val adapter = getAdapterForSource(conn.source)
                val listeningRaw = adapter.getContinueListening().getOrNull().orEmpty()
                    .filter { conn.includesLibrary(it.libraryId) }.map { it.withConnection(conn) }
                val readingRaw = adapter.getContinueReading().getOrNull().orEmpty()
                    .filter { conn.includesLibrary(it.libraryId) }.map { it.withConnection(conn) }
                val recentRaw = adapter.getRecentlyAdded().getOrNull().orEmpty()
                    .filter { conn.includesLibrary(it.libraryId) }.map { it.withConnection(conn) }

                val listening = if (conn.source == BookSource.GRIMMORY) {
                    legacyRepository.hydrateHomeShelfBooks(listeningRaw)
                } else {
                    listeningRaw
                }
                val reading = if (conn.source == BookSource.GRIMMORY) {
                    legacyRepository.hydrateHomeShelfBooks(readingRaw)
                } else {
                    readingRaw
                }
                val recent = if (conn.source == BookSource.GRIMMORY) {
                    legacyRepository.hydrateHomeShelfBooks(recentRaw)
                } else {
                    recentRaw
                }
                allListening += listening
                allReading += reading
                allRecent += recent
                Result.success(Unit)
            }
        }

        val finalSnapshot = AggregatedHomeSnapshot(
            continueListening = allListening.asSequence()
                .distinctBy(::catalogIdentity)
                .sortedByDescending { it.lastReadTime }
                .take(20)
                .toList(),
            continueReading = allReading.asSequence()
                .distinctBy(::catalogIdentity)
                .sortedByDescending { it.lastReadTime }
                .take(20)
                .toList(),
            recentlyAdded = allRecent.asSequence()
                .distinctBy(::catalogIdentity)
                .sortedByDescending { it.addedOn }
                .take(20)
                .toList(),
        ).let { snapshot ->
            snapshot.copy(
                continueListening = snapshot.continueListening.map { withOfflineDownloadState(it) },
                continueReading = snapshot.continueReading.map { withOfflineDownloadState(it) },
                recentlyAdded = snapshot.recentlyAdded.map { withOfflineDownloadState(it) },
            )
        }

        saveHomeToDisk(connectionIds, finalSnapshot)
        return Result.success(finalSnapshot)
    }

    fun invalidateCaches() {
        legacyRepository.invalidateListCaches()
        providerAdapters.forEach { it.invalidateCaches() }

        runCatching { cacheFileForHome().delete() }
    }

    suspend fun checkAllConnectionsHealth(): Map<String, Boolean> = coroutineScope {
        val connections = connectionRegistry.connections.first().filter { it.enabled }
        if (connections.isEmpty()) return@coroutineScope emptyMap()

        connections.map { conn ->
            async(Dispatchers.IO) {
                val ok = runCatching {
                    withConnectionContext(conn) {
                        getAdapterForSource(conn.source).validateConnection()
                    }.getOrNull() ?: false
                }.getOrDefault(false)
                conn.id to ok
            }
        }.awaitAll().toMap()
    }

    suspend fun getEbookDownloadUrl(bookId: String, source: BookSource, connectionId: String? = null): String? {
        val connections = connectionRegistry.connections.first().filter { it.enabled }
        val connection = selectConnectionForSource(source, connectionId, connections)
        if (connection == null && connectionId != null) return null

        if (connection != null) {
            return withConnectionContext(connection) {
                Result.success(getAdapterForSource(connection.source).getEbookDownloadUrl(bookId))
            }.getOrNull()
        }

        val adapter = getAdapterForSource(source)
        return adapter.getEbookDownloadUrl(bookId)
    }

    suspend fun getEbookResource(
        bookId: String,
        source: BookSource,
        connectionId: String? = null,
    ): com.enve.core.data.provider.ProviderEbookResource? {
        val connections = connectionRegistry.connections.first().filter { it.enabled }
        val connection = selectConnectionForSource(source, connectionId, connections)
        if (connection == null && connectionId != null) return null
        if (connection != null) {
            return withConnectionContext(connection) {
                Result.success(getAdapterForSource(connection.source).getEbookResource(bookId))
            }.getOrNull()
        }
        return getAdapterForSource(source).getEbookResource(bookId)
    }

    suspend fun getComicPageCount(book: Book): Result<Int> {
        if (book.source != BookSource.KOMGA) return Result.failure(UnsupportedOperationException("Page streaming is not supported by ${book.source}"))
        return withBookConnection(book) { komgaRepository.getComicPageCount(book.id) }
    }

    suspend fun downloadComicPage(book: Book, pageIndex: Int, destination: java.io.File): Result<Unit> {
        if (book.source != BookSource.KOMGA) return Result.failure(UnsupportedOperationException("Page streaming is not supported by ${book.source}"))
        return withBookConnection(book) { komgaRepository.downloadComicPage(book.id, pageIndex, destination) }
    }

    suspend fun getReadaloudDownloadUrl(bookId: String, source: BookSource, connectionId: String? = null): String? {
        val connections = connectionRegistry.connections.first().filter { it.enabled }
        val connection = selectConnectionForSource(source, connectionId, connections)

        if (connection != null) {
            return withConnectionContext(connection) {
                Result.success(getAdapterForSource(connection.source).getReadaloudDownloadUrl(bookId))
            }.getOrNull()
        }

        val adapter = getAdapterForSource(source)
        return adapter.getReadaloudDownloadUrl(bookId)
    }

    suspend fun updateBookStatus(book: Book, status: String): Result<Unit> {
        if (book.mediaType == AppMediaType.AUDIOBOOK || book.mediaType == AppMediaType.PODCAST) {
            val normalized = status.uppercase()
            val finished = normalized in setOf("READ", "COMPLETED", "FINISHED")
            return audiobookProgressPush.command(book, canWrite = { serverSync.isEnabled }, transform = { cached ->
                com.enve.app.data.sync.AudiobookProgressPushService.Command(
                    progress = if (finished) 1f else cached.readProgress,
                    positionSec = if (finished && cached.duration > 0L) cached.duration else cached.currentTime,
                    finished = finished, hidden = normalized == "ABANDONED", status = normalized,
                )
            }) { withBookConnection(book) { it.updateBookStatus(book.id, status) } }
        }
        val result = if (serverSync.isEnabled) withBookConnection(book) { it.updateBookStatus(book.id, status) }
            else Result.success(Unit)
        if (result.isSuccess) {
            val normalizedStatus = status.uppercase()

            runCatching {
                bookCacheDao.updateReadState(
                    bookId = book.id,
                    connectionId = book.connectionId,
                    finished = normalizedStatus == "READ" || normalizedStatus == "COMPLETED",
                    hideFromContinue = normalizedStatus == "ABANDONED",
                    serverReadStatus = normalizedStatus,
                    nowMs = System.currentTimeMillis(),
                )
            }
        }
        return result
    }

    fun supportsPersonalRating(book: Book): Boolean =
        getAdapterForSource(book.source).supportsPersonalRating

    fun readStatusOptions(book: Book): List<String> =
        getAdapterForSource(book.source).readStatusOptions

    suspend fun pushBookEdit(
        source: BookSource,
        connectionId: String?,
        accountKey: String,
        edit: suspend (ProviderAdapter) -> Result<Unit>,
    ): Result<Unit> {
        val connection = selectConnectionForBookEdit(source, connectionId, accountKey, connectionRegistry.connections.first())
            .getOrElse { return Result.failure(it) }
            ?: return edit(getAdapterForSource(source))
        return withConnectionContext(connection) {
            selectConnectionForBookEdit(source, connection.id, accountKey, connectionRegistry.connections.first())
                .fold(onSuccess = { edit(getAdapterForSource(source)) }, onFailure = { Result.failure(it) })
        }
    }

    suspend fun deleteBook(book: Book): Result<Unit> {
        val result = withBookConnection(book) { it.deleteBook(book) }
        if (result.isSuccess) {
            bookCacheDao.deleteByCacheKeys(listOf(book.uniqueKey))
        }
        return result
    }

    suspend fun resetBookProgress(book: Book): Result<Unit> =
        progressReset.reset(book, syncEnabled = serverSync.isEnabled) { withBookConnection(book) { it.resetBookProgress(book) } }

    suspend fun markSeriesRead(book: Book, seriesId: String): Result<Unit> {
        if (!serverSync.isEnabled) return Result.success(Unit)
        return withBookConnection(book) { it.markSeriesRead(seriesId) }
    }

    suspend fun markSeriesUnread(book: Book, seriesId: String): Result<Unit> {
        if (!serverSync.isEnabled) return Result.success(Unit)
        return withBookConnection(book) { it.markSeriesUnread(seriesId) }
    }

    data class KomgaListEntry(
        val connectionId: String,
        val id: String,
        val name: String,
        val itemCount: Int,
        val kind: Kind,
    ) {
        enum class Kind { READ_LIST, COLLECTION }
    }

    suspend fun getKomgaReadLists(): List<KomgaListEntry> {
        val connections = connectionRegistry.connections.first()
            .filter { it.enabled && it.source == BookSource.KOMGA }
        val out = mutableListOf<KomgaListEntry>()
        for (connection in connections) {
            withConnectionContext(connection) {
                val lists = komgaRepository.getReadLists().getOrDefault(emptyList())
                for (rl in lists) {
                    out += KomgaListEntry(
                        connectionId = connection.id,
                        id = rl.id,
                        name = rl.name,
                        itemCount = rl.bookIds?.size ?: 0,
                        kind = KomgaListEntry.Kind.READ_LIST,
                    )
                }
                Result.success(Unit)
            }
        }
        return out
    }

    suspend fun getKomgaCollections(): List<KomgaListEntry> {
        val connections = connectionRegistry.connections.first()
            .filter { it.enabled && it.source == BookSource.KOMGA }
        val out = mutableListOf<KomgaListEntry>()
        for (connection in connections) {
            withConnectionContext(connection) {
                val cs = komgaRepository.getCollections().getOrDefault(emptyList())
                for (c in cs) {
                    out += KomgaListEntry(
                        connectionId = connection.id,
                        id = c.id,
                        name = c.name,
                        itemCount = c.seriesIds?.size ?: 0,
                        kind = KomgaListEntry.Kind.COLLECTION,
                    )
                }
                Result.success(Unit)
            }
        }
        return out
    }

    suspend fun getKomgaReadListBooks(connectionId: String, readListId: String): List<Book> {
        val connection = connectionRegistry.connections.first().find { it.id == connectionId } ?: return emptyList()
        return withConnectionContext(connection) {
            Result.success(komgaRepository.getReadListBooks(readListId).getOrDefault(emptyList()))
        }.getOrDefault(emptyList())
    }

    suspend fun getKomgaCollectionBooks(connectionId: String, collectionId: String): List<Book> {
        val connection = connectionRegistry.connections.first().find { it.id == connectionId } ?: return emptyList()
        return withConnectionContext(connection) {
            val seriesList = komgaRepository.getCollectionSeries(collectionId).getOrDefault(emptyList())
            val books = coroutineScope {
                seriesList
                    .map { series -> async { komgaRepository.getSeriesBooks(series.id).getOrDefault(emptyList()) } }
                    .awaitAll()
                    .flatten()
            }
            Result.success(books)
        }.getOrDefault(emptyList())
    }

    data class StorytellerCollectionEntry(
        val connectionId: String,
        val id: String,
        val name: String,
        val bookCount: Int,
    )

    suspend fun getStorytellerCollections(): List<StorytellerCollectionEntry> {
        val connections = connectionRegistry.connections.first()
            .filter { it.enabled && it.source == BookSource.STORYTELLER }
        val out = mutableListOf<StorytellerCollectionEntry>()
        for (connection in connections) {
            withConnectionContext(connection) {
                val cs = storytellerRepository.getCollections().getOrDefault(emptyList())
                for (c in cs) {
                    out += StorytellerCollectionEntry(
                        connectionId = connection.id,
                        id = c.id,
                        name = c.name,
                        bookCount = c.bookCount,
                    )
                }
                Result.success(Unit)
            }
        }
        return out
    }

    suspend fun getStorytellerCollectionBooks(connectionId: String, collectionId: String): List<Book> {
        val connection = connectionRegistry.connections.first().find { it.id == connectionId } ?: return emptyList()
        return withConnectionContext(connection) {
            Result.success(storytellerRepository.getCollectionBooks(collectionId).getOrDefault(emptyList()))
        }.getOrDefault(emptyList())
    }

    suspend fun getAudioTracks(book: Book): Result<List<com.enve.core.data.model.AudioTrack>> {
        return withBookConnection(book) { it.getAudioTracks(book) }
    }

    suspend fun startPlaybackSession(book: Book): Result<com.enve.core.data.provider.ProviderPlaybackSession> {
        return withBookConnection(book) { it.startPlaybackSession(book, persistProgress = serverSync.isEnabled) }
    }

    suspend fun fetchChapters(book: Book): Result<List<com.enve.core.data.model.Chapter>> {
        return withBookConnection(book) { it.fetchChapters(book) }
    }

    suspend fun getPodcastShow(show: Book): Result<com.enve.core.data.model.PodcastShow> =
        withBookConnection(show) { it.getPodcastShow(show) }.map { podcast ->
            podcast.copy(
                episodes = podcast.episodes.map { serverSync.catalogBook(it.copy(connectionId = show.connectionId, libraryId = show.libraryId ?: it.libraryId)) },
            )
        }

    suspend fun fetchEmbeddedChapters(book: Book): Result<List<com.enve.core.data.model.Chapter>> {
        return withBookConnection(book) { fetchEmbeddedChapters(it, book) }
    }

    private suspend fun fetchEmbeddedChapters(
        adapter: ProviderAdapter,
        book: Book,
    ): Result<List<com.enve.core.data.model.Chapter>> = try {
        val tracks = adapter.getAudioTracks(book).getOrThrow()
        Result.success(embeddedChapterExtractor.fetchEmbeddedChapters(tracks, book.duration))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun syncAudiobookProgress(
        book: Book,
        currentTimeSec: Long,
        progressFraction: Float,
        acknowledgePending: Boolean = true,
    ): Result<Unit> {
        if (!serverSync.isEnabled) return Result.success(Unit)
        val requestedAt = System.currentTimeMillis()
        return audiobookProgressPush.push(book, currentTimeSec, progressFraction, canWrite = { serverSync.accepts(requestedAt) }, acknowledgePending = acknowledgePending) { checkpoint, position, progress ->
            withBookConnection(checkpoint) { it.syncAudiobookProgress(checkpoint, position, progress) }
        }
    }

    suspend fun fetchAudiobookProgress(book: Book): Result<com.enve.core.data.sync.SyncSnapshot?> {
        if (!serverSync.isEnabled) return Result.success(null)
        return withBookConnection(book) { it.fetchAudiobookProgress(book) }
    }

    suspend fun fetchEbookProgress(book: com.enve.core.data.model.Book): Result<com.enve.core.data.sync.SyncSnapshot?> {
        if (!serverSync.isEnabled) return Result.success(null)
        val requestedAt = System.currentTimeMillis()
        val result = withBookConnection(book) { it.fetchEbookProgress(book) }
        if (book.source == BookSource.GRIMMORY) {
            val snapshot = result.getOrNull() ?: return result
            val remote = snapshot.updatedAt ?: return result
            val observed = pendingBookMutations.grimmoryObservationTime(grimmoryReadStatusKey(book), remote, requestedAt)
            return Result.success(snapshot.copy(updatedAt = observed))
        }
        val reset = result.getOrNull()?.takeIf { it.isReset && enveReadingProgress.supports(book) } ?: return result
        return if (serverSync.accepts(requestedAt) && enveReadingProgress.applyReset(book, reset)) result
            else Result.success(null)
    }

    private fun grimmoryReadStatusKey(book: Book) = com.enve.core.data.local.PendingBookMutationIdentity(
        book.source.name, book.connectionId.orEmpty(),
        connectionRegistry.getConnectionsSync().pendingBookMutationAccountKey(book.source.name, book.connectionId),
        book.id, com.enve.core.data.local.PendingBookMutationKind.READ_STATUS,
    )

    internal suspend fun grimmoryLocalResetCutoff(book: Book): Long? {
        if (book.source != BookSource.GRIMMORY || book.mediaType != AppMediaType.EBOOK) return null
        val reset = pendingBookMutations.find(grimmoryReadStatusKey(book))?.takeIf { it.isGrimmoryUnread } ?: return null
        return maxOf(reset.createdAt, bookCacheDao.getByCacheKey(book.uniqueKey)?.lastReadTime ?: 0L)
    }

    suspend fun fetchAnnotations(book: Book): Result<List<com.enve.core.data.model.ReaderAnnotation>> =
        withBookConnection(book) { it.fetchAnnotations(book) }

    suspend fun pushAnnotations(
        book: Book,
        annotations: List<com.enve.core.data.model.ReaderAnnotation>,
    ): Result<com.enve.core.data.sync.AnnotationsPushResult> =
        withBookConnection(book) { it.pushAnnotations(book, annotations) }

    suspend fun getComicReadingDirection(book: Book): Result<String?> {
        return withBookConnection(book) { it.getComicReadingDirection(book) }
    }

    suspend fun stageGrimmoryReaderCheckpoint(book: Book, percentage: Float, locator: String?, observedAt: Long) {
        if (!serverSync.accepts(observedAt)) return
        if (book.source != BookSource.GRIMMORY && book.source != BookSource.STORYTELLER) {
            if (enveReadingProgress.handlesPush(book)) {
                enveReadingProgress.stage(book, percentage, locator, observedAt, queue = true)
            }
            uploadLinks.stage(book, percentage, providerEbookLocator(locator), observedAt)
            return
        }
        val connectionId = book.connectionId ?: return
        if (bookCacheDao.updateUnifiedProgress(book.id, connectionId, percentage, -1L, locator, observedAt) == 0 &&
            (bookCacheDao.getByCacheKey(book.uniqueKey)?.lastReadTime ?: 0L) > observedAt
        ) return
        pendingEbook.upsertUnlessNewer(com.enve.core.data.local.PendingProgressPush(
            bookId = book.id, source = book.source.name, connectionKey = connectionId,
            mediaType = AppMediaType.EBOOK.name, percentage = percentage, isFinished = percentage >= 1f, createdAt = observedAt,
        ))
    }

    suspend fun syncEbookProgress(
        bookId: String,
        source: BookSource,
        percentage: Float,
        locator: String?,
        page: Int? = null,
        pageCount: Int? = null,
        connectionId: String? = null,
        observedAt: Long = System.currentTimeMillis(),
        persistLocalProgress: Boolean = true,
    ): Result<Unit> {
        val connections = connectionRegistry.connections.first().filter { it.enabled }
        val connection = selectConnectionForSource(source, connectionId, connections)

        val book = Book(bookId, "", source = source, connectionId = connectionId, mediaType = AppMediaType.EBOOK)
        val nativeBook = book.copy(connectionId = connection?.id ?: connectionId).takeIf(enveReadingProgress::handlesPush)
        if (persistLocalProgress) runSuspendCatching<Unit> {
            if (nativeBook != null) {
                return@runSuspendCatching enveReadingProgress.stage(
                    nativeBook, percentage, locator, observedAt, queue = serverSync.accepts(observedAt),
                )
            }
            bookCacheDao.updateUnifiedProgress(
                bookId = bookId,
                connectionId = connectionId ?: connection?.id,
                progress = percentage.coerceIn(0f, 1f),
                currentTimeSec = -1L,
                locatorJson = locator,
                nowMs = observedAt,
            )
        }

        if (!serverSync.isEnabled) return Result.success(Unit)
        val providerLocator = providerEbookLocator(locator)
        val mirrored = uploadLinks.record(book, percentage, providerLocator, observedAt)
        val checkpoint = if (persistLocalProgress && (source == BookSource.GRIMMORY || source == BookSource.STORYTELLER) && connection != null && serverSync.accepts(observedAt)) {
            com.enve.core.data.local.PendingProgressPush(bookId = bookId, source = source.name, connectionKey = connection.id,
                mediaType = AppMediaType.EBOOK.name, percentage = percentage, isFinished = percentage >= 1f, createdAt = observedAt)
        } else null
        if (checkpoint != null) pendingEbook.upsertUnlessNewer(checkpoint)

        val push: suspend () -> Result<Unit> = {
            getAdapterForSource(connection?.source ?: source).syncEbookProgressAt(
                bookId = bookId,
                percentage = percentage,
                locator = providerLocator,
                page = page,
                pageCount = pageCount,
                observedAt = observedAt,
            )
        }
        val write: suspend () -> Result<Unit> = {
            when {
                connection != null -> withConnectionContext(connection, push)
                connectionId != null -> Result.failure(IllegalStateException("Requested provider connection is unavailable"))
                else -> push()
            }
        }
        val result = if (source == BookSource.GRIMMORY || source == BookSource.STORYTELLER) {
            val routedBook = book.copy(connectionId = connection?.id ?: connectionId)
            audiobookProgressPush.ordered(routedBook) {
                val lastReadAt = bookCacheDao.getByCacheKey(routedBook.uniqueKey)?.lastReadTime
                val hasNewerProgress = lastReadAt != null && lastReadAt > observedAt &&
                    lastReadAt <= System.currentTimeMillis()
                if (!serverSync.accepts(observedAt) || hasNewerProgress) Result.success(Unit)
                else write()
            }
        } else write()
        val superseded = result.exceptionOrNull() as? SupersededReadingProgress
        if (nativeBook != null && serverSync.accepts(observedAt)) {
            if (superseded != null) enveReadingProgress.resolve(nativeBook, percentage, locator, observedAt, superseded)
            else if (result.isSuccess) enveReadingProgress.acknowledge(nativeBook, percentage, locator, observedAt)
        }
        if (checkpoint != null && (result.isSuccess || (source == BookSource.STORYTELLER && superseded != null))) {
            pendingEbook.deleteIfUnchanged(bookId, source.name, checkpoint.connectionKey, observedAt, percentage, checkpoint.mediaType, checkpoint.isFinished)
        }
        return if (result.isSuccess && mirrored != null) mirrored else result
    }

    suspend fun getSeries(): Result<List<com.enve.core.data.remote.dto.SeriesSummaryDto>> {
        val connections = connectionRegistry.connections.first().filter { it.enabled }
        if (connections.isEmpty()) return activeSourceAdapter.getSeries()

        val results = coroutineScope {
            connections.map { connection ->
                async(Dispatchers.IO) {
                    withConnectionContext(connection) {
                        getAdapterForSource(connection.source).getSeries()
                    }.let { connection to it }
                }
            }.awaitAll()
        }
        val merged = mutableListOf<com.enve.core.data.remote.dto.SeriesSummaryDto>()
        for ((connection, result) in results) {
            result.onSuccess { merged += it }
                .onFailure { err ->
                    android.util.Log.w(
                        "AggregatorRepository",
                        "getSeries failed for connection=${connection.id} source=${connection.source.name}: ${err.message}",
                    )
                }
        }
        return Result.success(merged.distinctBy { it.name })
    }

    suspend fun getAuthors(): Result<List<com.enve.core.data.remote.dto.AuthorSummaryDto>> {
        val connections = connectionRegistry.connections.first().filter { it.enabled }
        if (connections.isEmpty()) return activeSourceAdapter.getAuthors()

        val results = coroutineScope {
            connections.map { connection ->
                async(Dispatchers.IO) {
                    withConnectionContext(connection) {
                        getAdapterForSource(connection.source).getAuthors()
                    }.let { connection to it }
                }
            }.awaitAll()
        }
        val merged = mutableListOf<com.enve.core.data.remote.dto.AuthorSummaryDto>()
        for ((connection, result) in results) {
            result.onSuccess { merged += it }
                .onFailure { err ->
                    android.util.Log.w(
                        "AggregatorRepository",
                        "getAuthors failed for connection=${connection.id} source=${connection.source.name}: ${err.message}",
                    )
                }
        }
        return Result.success(merged.distinctBy { it.name })
    }

    suspend fun getBrowseSeries(): List<com.enve.core.data.model.BrowseGroup> {
        val rows = bookCacheDao.groupBySeries()
        return rows.map { row ->
            val cover = bookCacheDao.firstCoverForSeries(row.name)
            com.enve.core.data.model.BrowseGroup(
                key = row.name,
                name = row.name,
                count = row.count,
                coverUrl = cover,
            )
        }
    }

    suspend fun getBrowseAuthors(): List<com.enve.core.data.model.BrowseGroup> {
        val rows = bookCacheDao.groupByAuthor()

        val expanded = HashMap<String, Int>()
        val covers = HashMap<String, String?>()
        for (row in rows) {
            val parts = row.name.split(",").map { it.trim() }.filter { it.isNotBlank() }
            for (part in parts) {
                expanded[part] = (expanded[part] ?: 0) + row.count
            }
        }
        return expanded.entries
            .sortedBy { it.key.lowercase() }
            .map { (name, count) ->
                val cover = covers.getOrPut(name) { bookCacheDao.firstCoverForAuthor(name) }
                com.enve.core.data.model.BrowseGroup(
                    key = name,
                    name = name,
                    count = count,
                    coverUrl = cover,
                )
            }
    }

    suspend fun getBrowseNarrators(): List<com.enve.core.data.model.BrowseGroup> {
        val rows = bookCacheDao.groupByNarrator()

        val expanded = HashMap<String, Int>()
        for (row in rows) {
            val parts = row.name.split(",").map { it.trim() }.filter { it.isNotBlank() }
            for (part in parts) {
                expanded[part] = (expanded[part] ?: 0) + row.count
            }
        }
        return expanded.entries
            .sortedBy { it.key.lowercase() }
            .map { (name, count) ->
                com.enve.core.data.model.BrowseGroup(key = name, name = name, count = count)
            }
    }

    suspend fun fetchAudiobookNarrator(book: Book): Result<String?> =
        withBookConnection(book) { it.fetchAudiobookNarrator(book) }

    suspend fun getBooksInSeries(seriesName: String): List<Book> {
        return bookCacheDao.booksWhereSeries(seriesName)
            .map { it.toBook() }
            .map { withOfflineDownloadState(it) }
    }

    suspend fun getBooksByAuthor(authorName: String): List<Book> {

        return bookCacheDao.booksWhereAuthorLike("%$authorName%")
            .map { it.toBook() }
            .filter { book ->
                book.author?.split(",")?.any { it.trim().equals(authorName, ignoreCase = true) } == true
            }
            .map { withOfflineDownloadState(it) }
    }

    suspend fun getBooksByNarrator(narratorName: String): List<Book> {
        return bookCacheDao.booksWhereNarratorLike("%$narratorName%")
            .map { it.toBook() }
            .filter { book ->
                book.narrator?.split(",")?.any { it.trim().equals(narratorName, ignoreCase = true) } == true
            }
            .map { withOfflineDownloadState(it) }
    }

    private fun withOfflineDownloadState(book: Book): Book {

        val key = book.offlineDownloadKey
        val downloaded = offlineDownloadManager.isDownloaded(key) ||
            comicOfflineService.get().isDownloaded(key)
        return if (downloaded && !book.isDownloaded) book.copy(isDownloaded = true) else book
    }
}
