package com.enve.bookorbit.sync

import android.util.Log
import com.enve.bookorbit.BookOrbitProviderAdapter
import com.enve.bookorbit.BookOrbitRepository
import com.enve.bookorbit.EnveHearthUpdate
import com.enve.bookorbit.LibraryContinueFeed
import com.enve.bookorbit.EnveHearthProgressHandler
import com.enve.bookorbit.bookOrbitActiveEpubFileId
import com.enve.bookorbit.bookOrbitFoliateCfi
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PendingBookMutationKind
import com.enve.core.data.local.PendingBookMutationStore
import com.enve.core.data.local.hasSeparateListeningPosition
import com.enve.core.data.local.pendingBookMutationAccountKey
import com.enve.core.data.local.readerLocatorTime
import com.enve.core.data.local.readerUpdatedAt
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.history.EnveHistorySync
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.ProviderAdapter
import com.enve.core.data.sync.EnveContinueSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.sync.AudiobookCheckpointOrder
import com.enve.core.data.sync.ProviderSyncResult
import com.enve.core.data.sync.ProviderSyncStrategy
import com.enve.core.data.sync.SyncSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BookOrbitSyncStrategy @Inject constructor(
    adapter: BookOrbitProviderAdapter,
    sync: LibraryApiSync,
) : LibraryApiSyncStrategy(adapter, sync)

@Singleton
class EnveLibrarySyncStrategy @Inject constructor(
    adapters: Set<@JvmSuppressWildcards ProviderAdapter>,
    sync: LibraryApiSync,
) : LibraryApiSyncStrategy(adapters.single { it.source == BookSource.ENVE_LIBRARY }, sync) {
    override suspend fun afterCatalogImport(connections: List<ProviderConnection>) {
        for (connection in connections) {
            if (connection.source == BookSource.ENVE_LIBRARY) sync.restoreImportedProgress(connection)
        }
    }
}

sealed class LibraryApiSyncStrategy(
    private val adapter: ProviderAdapter,
    protected val sync: LibraryApiSync,
) : ProviderSyncStrategy {
    override val id: String = adapter.source.name.lowercase()
    override val displayName: String = adapter.source.displayName

    @Volatile private var lastSyncAtMs: Long? = null

    override suspend fun sync(force: Boolean, launchOptimized: Boolean): ProviderSyncResult {
        val now = System.currentTimeMillis()
        val last = lastSyncAtMs
        if (!force && last != null && now - last < 60_000L) return ProviderSyncResult.ZERO
        lastSyncAtMs = now
        return sync.syncConnections(adapter, launchOptimized, now)
    }
}

@Singleton
class LibraryApiSync @Inject constructor(
    private val repository: BookOrbitRepository,
    private val bookCacheDao: BookCacheDao,
    private val connectionRegistry: ConnectionRegistry,
    private val historySync: BookOrbitHistorySessionSync,
    private val enveHistorySync: EnveHistorySync,
    private val readerArtifactSync: BookOrbitReaderArtifactSync,
    private val pendingMutations: PendingBookMutationStore,
    private val checkpointOrder: AudiobookCheckpointOrder,
    private val hearthProgress: EnveHearthProgressHandler,
    private val enveContinue: EnveContinueSource,
    private val serverSync: com.enve.core.data.local.ProfileServerSyncStore,
) {
    private val lastFullPassAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    suspend fun restoreImportedProgress(connection: ProviderConnection) {
        val startedAt = System.currentTimeMillis()
        val sequence = checkpointOrder.newSequence()
        val feed = withContext(ConnectionScope.asContextElement(connection.id)) {
            continueFeed(connection.source)
        }
        if (!serverSync.accepts(startedAt) || !isCurrentLibrary(connection)) return
        for ((key, positions) in feed.books.groupBy(Book::uniqueKey)) {
            val cached = bookCacheDao.getByCacheKey(key) ?: continue
            if (cached.source != connection.source.name || cached.connectionId != connection.id ||
                cached.isFinished || cached.hideFromContinue || cached.lastReadTime > 0L ||
                cached.currentTime > 0L || cached.readProgress > 0f || (cached.epubProgress ?: 0f) > 0f ||
                cached.epubLocator != null
            ) continue
            val reading = positions.firstOrNull { it.mediaType == AppMediaType.EBOOK }
            val listening = positions.firstOrNull { it.mediaType == AppMediaType.AUDIOBOOK }
            val primary = if (cached.mediaType == AppMediaType.AUDIOBOOK.name) listening else reading
            bookCacheDao.seedImportedProgress(
                cacheKey = key,
                progress = primary?.readProgress ?: 0f,
                epubProgress = reading?.epubProgress,
                locatorJson = reading?.epubLocator,
                currentTimeSec = listening?.currentTime ?: 0L,
                observedAt = primary?.lastReadTime ?: 0L,
            )
        }
        applyHearthUpdates(connection, feed.updates, sequence, startedAt)
    }

    suspend fun syncConnections(adapter: ProviderAdapter, launchOptimized: Boolean, now: Long): ProviderSyncResult {
        val connections = connectionRegistry.connections.first()
            .filter { it.enabled && it.source == adapter.source }
        if (connections.isEmpty()) return ProviderSyncResult.ZERO

        var pulled = 0
        var pushed = 0
        for (connection in connections) {
            try {
                val library = connection.source == BookSource.ENVE_LIBRARY
                val sequence = if (library) checkpointOrder.newSequence() else 0L
                val cachedBooks = bookCacheDao.getBySourceAndConnection(connection.source.name, connection.id).map { it.toBook() }
                val booksByKey = cachedBooks.associateBy(Book::uniqueKey)
                val feed = withContext(ConnectionScope.asContextElement(connection.id)) {
                    continueFeed(connection.source)
                }
                if (library && (!serverSync.accepts(now) || !isCurrentLibrary(connection))) continue
                val continueBooks = feed.books
                val updates = if (library) feed.updates else emptyList()
                val (resets, boundaries) = updates.partition { it.snapshot.isReset }
                pulled += applyHearthUpdates(connection, resets, sequence, now)

                val fullPassDue = !launchOptimized &&
                    now - (lastFullPassAtMs[connection.id] ?: 0L) >= FULL_PASS_INTERVAL_MS
                if (fullPassDue) {
                    lastFullPassAtMs[connection.id] = now
                    val activity = withContext(ConnectionScope.asContextElement(connection.id)) {
                        fetchAllBooks(adapter)
                    }
                    val nowMs = System.currentTimeMillis()
                    val updateIds = updates.mapTo(hashSetOf()) { it.bookId }
                    val paired = continueBooks.filter { library && it.hasEbook && it.hasAudio }.mapTo(hashSetOf()) { it.id }
                    for (remote in activity) {
                        val existing = bookCacheDao.getByCacheKey(
                            remote.copy(connectionId = connection.id).uniqueKey,
                        ) ?: continue
                        if (connection.source == BookSource.ENVE_LIBRARY &&
                            bookCacheDao.hasPendingEnveProgress(remote.id, connection.id)
                        ) continue
                        val rating = if (hasPendingEdit(connection, remote.id, PendingBookMutationKind.RATING)) {
                            existing.personalRating
                        } else {
                            remote.personalRating
                        }
                        val status = if (hasPendingEdit(connection, remote.id, PendingBookMutationKind.READ_STATUS)) {
                            existing.serverReadStatus
                        } else {
                            remote.serverReadStatus
                        }
                        val preserveProgress = when (status) {
                            "READ", "SKIMMED" -> remote.id in paired || remote.id in updateIds
                            "UNREAD" -> remote.id in paired || (remote.id in updateIds &&
                                (existing.inProgress || existing.isFinished || existing.currentTime > 0L ||
                                    existing.readProgress > 0f || (existing.epubProgress ?: 0f) > 0f))
                            "READING", "REREADING", "ON_HOLD" -> remote.id in updateIds && !existing.inProgress
                            else -> false
                        }
                        if (existing.personalRating != rating || (!preserveProgress && existing.serverReadStatus != status)) {
                            bookCacheDao.updateBookOrbitUserData(
                                bookId = remote.id,
                                connectionId = connection.id,
                                rating = rating,
                                serverReadStatus = status.takeUnless { preserveProgress },
                                nowMs = nowMs,
                            )
                            pulled += 1
                        }
                    }
                }

                val nowMs = System.currentTimeMillis()
                for (book in continueBooks.distinctBy { it.uniqueKey to it.mediaType }) {
                    try {
                        val remote = book.copy(
                            source = connection.source,
                            connectionId = connection.id,
                        )
                        if (library && (hasPendingEdit(connection, remote.id, PendingBookMutationKind.READ_STATUS) ||
                            bookCacheDao.hasPendingEnveProgress(remote.id, connection.id, remote.mediaType.name))
                        ) continue
                        val existing = bookCacheDao.getByCacheKey(remote.uniqueKey)
                        if (existing == null) {
                            val canonical = withContext(ConnectionScope.asContextElement(connection.id)) {
                                if (library) enveContinue.detail(remote.id, remote.libraryId).getOrThrow()
                                else repository.getBook(remote.id, remote.libraryId).getOrThrow()
                            }
                            val initial = if (remote.mediaType == AppMediaType.EBOOK && canonical.mediaType == AppMediaType.AUDIOBOOK) {
                                canonical.copy(
                                    epubProgress = remote.epubProgress,
                                    epubLocator = remote.epubLocator,
                                    lastReadTime = if (connection.source == BookSource.ENVE_LIBRARY) 0L else remote.lastReadTime,
                                )
                            } else remote
                            val cached = initial.toCachedBook(nowMs).let { row ->
                                if (initial.lastReadTime > 0L) row else row.copy(lastReadTime = 0L)
                            }
                            bookCacheDao.upsert(listOf(cached))
                            pulled += 1
                            continue
                        }

                        val local = existing.toBook()
                        val reading = remote.mediaType == AppMediaType.EBOOK
                        val localFileId = bookOrbitActiveEpubFileId(local.epubLocator)
                        val remoteFileId = bookOrbitActiveEpubFileId(remote.epubLocator)
                        if (reading && localFileId != null && remoteFileId != null && localFileId != remoteFileId) continue
                        val sameEbookFile = !reading || when {
                            localFileId == null -> local.mediaType == AppMediaType.EBOOK ||
                                existing.hasSeparateListeningPosition && existing.readerUpdatedAt > 0L
                            remoteFileId != null -> localFileId == remoteFileId
                            else -> withContext(ConnectionScope.asContextElement(connection.id)) {
                                adapter.getEbookResource(local.id)?.providerFileId == localFileId.toString()
                            }
                        }
                        if (reading && localFileId != null && !sameEbookFile) continue
                        val localProgress = if (reading) {
                            if (sameEbookFile) local.epubProgress ?: 0f else 0f
                        } else local.syncProgress()
                        val remoteProgress = remote.syncProgress()
                        val readingUpdatedAt = readerLocatorTime(local.epubLocator)
                            ?: local.lastReadTime.takeIf { local.mediaType == AppMediaType.EBOOK }
                        val localUpdatedAt = if (reading) readingUpdatedAt else local.lastReadTime
                        when (
                            BookOrbitProgressResolver.resolve(
                                localPercentage = localProgress,
                                localUpdatedAt = localUpdatedAt?.takeIf { it > 0L && sameEbookFile },
                                remotePercentage = remoteProgress,
                                remoteUpdatedAt = remote.lastReadTime.takeIf { it > 0L },
                                localLocator = local.epubLocator.takeIf { reading && sameEbookFile },
                                remoteLocator = remote.epubLocator.takeIf { reading },
                                nativeLibrary = library,
                            )
                        ) {
                            BookOrbitProgressDecision.PULL -> {
                                if (library) {
                                    if (!serverSync.accepts(now) || !isCurrentLibrary(connection)) break
                                    if (reading && remoteFileId == null) continue
                                    val snapshot = SyncSnapshot(
                                        percentage = remoteProgress,
                                        positionMs = if (reading) null else remote.currentTime * 1000L,
                                        locatorJson = remote.epubLocator.takeIf { reading },
                                        epubCfi = if (reading) bookOrbitFoliateCfi(remote.epubLocator) else null,
                                        source = connection.source.displayName,
                                        updatedAt = remote.lastReadTime,
                                    )
                                    if (hearthProgress.apply(existing, snapshot, sequence)) pulled++
                                    continue
                                }
                                bookCacheDao.updateUnifiedProgress(
                                    bookId = remote.id,
                                    connectionId = connection.id,
                                    progress = remoteProgress,
                                    currentTimeSec = remote.currentTime
                                        .takeIf { remote.mediaType != AppMediaType.EBOOK }
                                        ?: -1L,
                                    locatorJson = remote.epubLocator.takeIf { reading },
                                    nowMs = remote.lastReadTime.takeIf { it > 0L } ?: existing.lastReadTime,
                                )
                                pulled += 1
                            }
                            BookOrbitProgressDecision.PUSH -> {
                                val observedAt = localUpdatedAt?.takeIf { it > 0L } ?: continue
                                val result = withContext(ConnectionScope.asContextElement(connection.id)) {
                                    if (reading) {
                                        adapter.syncEbookProgressAt(
                                            bookId = local.id,
                                            percentage = localProgress,
                                            locator = local.epubLocator,
                                            page = null,
                                            pageCount = null,
                                            observedAt = observedAt,
                                        )
                                    } else {
                                        adapter.syncAudiobookProgress(
                                            book = local,
                                            currentTimeSec = local.currentTime,
                                            progressFraction = localProgress,
                                        )
                                    }
                                }
                                if (result.isSuccess) pushed += 1
                            }
                            BookOrbitProgressDecision.NONE,
                            BookOrbitProgressDecision.CONFLICT -> Unit
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (error: Exception) {
                        Log.w(TAG, "Failed to reconcile ${connection.source.displayName} progress (${error.javaClass.simpleName})")
                    }
                }

                pulled += applyHearthUpdates(connection, boundaries, sequence, now)
                withContext(ConnectionScope.asContextElement(connection.id)) {
                    pushed += if (library) enveHistorySync.retry(connection.id, booksByKey)
                    else historySync.retry(connection.id, booksByKey)
                    val userDataBooks = when {
                        launchOptimized ->
                            continueBooks.mapNotNull { remote -> booksByKey[remote.copy(connectionId = connection.id).uniqueKey] }
                        fullPassDue -> cachedBooks
                        else -> cachedBooks.filter { it.hasReadingActivity() }
                    }.distinctBy(Book::uniqueKey)
                    for (book in userDataBooks) {
                        try {
                            if (!launchOptimized) {
                                pulled += if (library) enveHistorySync.pull(connection.id, book)
                                else historySync.pull(connection.id, book)
                            }
                            val result = readerArtifactSync.sync(book, adapter)
                            pulled += result.pulled
                            pushed += result.pushed
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to sync ${connection.source.displayName} user data (${e.javaClass.simpleName})")
                        }
                    }
                }
                connectionRegistry.setLastSynced(connection.id, System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "${connection.source.displayName} sync failed (${e.javaClass.simpleName})")
            }
        }
        return ProviderSyncResult(pulled = pulled, pushed = pushed)
    }

    private suspend fun continueFeed(source: BookSource): LibraryContinueFeed {
        if (source != BookSource.ENVE_LIBRARY) return repository.getContinueFeed().getOrThrow()
        val feed = enveContinue.current().getOrThrow()
        return LibraryContinueFeed(feed.books, feed.updates.map { EnveHearthUpdate(it.bookId, it.snapshot) })
    }

    private suspend fun fetchAllBooks(adapter: ProviderAdapter): List<Book> {
        val books = mutableListOf<Book>()
        for (library in adapter.getLibraries().getOrThrow()) {
            var page = 0
            while (true) {
                val batch = adapter.getBooks(
                    libraryId = library.id,
                    page = page,
                    size = USER_DATA_PAGE_SIZE,
                ).getOrThrow()
                books += batch
                if (batch.size < USER_DATA_PAGE_SIZE) break
                page += 1
            }
        }
        return books.distinctBy(Book::uniqueKey)
    }

    private suspend fun isCurrentLibrary(connection: ProviderConnection): Boolean =
        connectionRegistry.connections.first().any {
            it.source == BookSource.ENVE_LIBRARY && it.enabled && it.id == connection.id &&
                it.createdAt == connection.createdAt && it.pendingBookMutationAccountKey() == connection.pendingBookMutationAccountKey()
        }

    private suspend fun applyHearthUpdates(
        connection: ProviderConnection,
        updates: List<EnveHearthUpdate>,
        sequence: Long,
        startedAt: Long,
    ): Int {
        if (updates.isEmpty() || connection.source != BookSource.ENVE_LIBRARY || !isCurrentLibrary(connection)) return 0
        val byId = updates.map { "${connection.id}:${it.bookId}" }.distinct().chunked(500)
            .flatMap { bookCacheDao.getByCacheKeys(it) }.associateBy { it.id }
        var count = 0
        for (update in updates) {
            val row = byId[update.bookId] ?: continue
            if (!serverSync.accepts(startedAt)) break
            if (row.source != connection.source.name || row.connectionId != connection.id ||
                hasPendingEdit(connection, row.id, PendingBookMutationKind.READ_STATUS)
            ) continue
            if (hearthProgress.apply(row, update.snapshot, sequence)) count++
        }
        return count
    }

    private fun hasPendingEdit(connection: ProviderConnection, bookId: String, kind: PendingBookMutationKind): Boolean =
        pendingMutations.hasPending(
            connection.source.name,
            connection.id,
            connection.pendingBookMutationAccountKey(),
            bookId,
            kind,
        )

    private fun Book.hasReadingActivity(): Boolean =
        lastReadTime > 0L || progress > 0f || (epubProgress ?: 0f) > 0f || serverReadStatus != null

    private fun Book.syncProgress(): Float = when {
        mediaType == AppMediaType.EBOOK -> (epubProgress ?: readProgress).coerceIn(0f, 1f)
        source == BookSource.ENVE_LIBRARY && readProgress > 0f -> readProgress.coerceIn(0f, 1f)
        else -> progress.coerceIn(0f, 1f)
    }

    private companion object {
        const val TAG = "BookOrbitSyncStrategy"
        const val USER_DATA_PAGE_SIZE = 200
        const val FULL_PASS_INTERVAL_MS = 24L * 60 * 60 * 1000
    }
}
