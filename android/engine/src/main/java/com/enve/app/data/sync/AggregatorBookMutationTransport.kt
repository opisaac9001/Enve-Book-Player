package com.enve.app.data.sync

import com.enve.app.data.provider.GrimmoryProviderAdapter
import com.enve.app.data.repository.AggregatorRepository
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PendingBookMutation
import com.enve.core.data.local.PendingBookMutationKind
import com.enve.core.data.local.PendingBookMutationStore
import com.enve.core.data.local.PendingProgressPushDao
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.pendingBookMutationAccountKey
import com.enve.core.data.local.pendingBookMutationConnection
import com.enve.core.data.local.toBook
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.AudiobookProgressWriteCoordinator
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AggregatorBookMutationTransport @Inject constructor(
    private val aggregator: AggregatorRepository,
    private val connections: ConnectionRegistry,
    private val books: BookCacheDao,
    private val edits: PendingBookMutationStore,
    private val pendingProgress: PendingProgressPushDao,
    private val serverSync: ProfileServerSyncStore,
    private val writer: AudiobookProgressWriteCoordinator,
) : PendingBookMutationTransport {
    override val syncEnabled: Boolean get() = serverSync.isEnabled

    override fun accountKey(book: Book): String =
        connections.getConnectionsSync().pendingBookMutationAccountKey(book.source.name, book.connectionId)

    override fun target(mutation: PendingBookMutation): PendingBookMutationTarget {
        if (BookSource.entries.none { it.name == mutation.source }) return PendingBookMutationTarget.UNAVAILABLE
        val registered = connections.getConnectionsSync()
        val connection = registered.pendingBookMutationConnection(mutation.source, mutation.connectionId)
        return when {
            connection == null ->
                if (mutation.connectionId == null && mutation.accountKey.isEmpty() &&
                    registered.none { it.source.name == mutation.source }
                ) PendingBookMutationTarget.READY else PendingBookMutationTarget.UNAVAILABLE
            !connection.enabled || connection.pendingBookMutationAccountKey() != mutation.accountKey ->
                PendingBookMutationTarget.UNAVAILABLE
            connection.needsReauth -> PendingBookMutationTarget.NEEDS_SIGN_IN
            else -> PendingBookMutationTarget.READY
        }
    }

    override suspend fun applyLocally(book: Book, kind: PendingBookMutationKind, value: String, observedAt: Long) {
        books.insertIfAbsent(book.toCachedBook(observedAt))
        val connectionId = book.connectionId
        when (kind) {
            PendingBookMutationKind.RATING -> books.updatePersonalRating(book.id, connectionId, value.toFloat(), observedAt)
            PendingBookMutationKind.READ_STATUS -> when {
                book.hasGrimmoryEbookReadStatus && value == "UNREAD" -> {
                    books.resetGrimmoryEbookReadState(book.uniqueKey, observedAt)
                    pendingProgress.discardGrimmoryEbookProgressThrough(book.id, connectionId.orEmpty(), observedAt)
                }
                book.source == BookSource.BOOKORBIT && connectionId != null -> {
                    val rating = books.getByIdAndConnection(book.id, connectionId)?.personalRating
                    books.updateBookOrbitUserData(book.id, connectionId, rating, value, observedAt)
                }
                else -> books.updateReadState(
                    bookId = book.id,
                    connectionId = connectionId,
                    finished = PendingBookMutationPolicy.isFinishedStatus(value),
                    hideFromContinue = value == "ABANDONED",
                    serverReadStatus = value,
                    nowMs = observedAt,
                )
            }
        }
    }

    override suspend fun send(mutation: PendingBookMutation): Result<Unit> {
        val source = BookSource.valueOf(mutation.source)
        if (source == BookSource.GRIMMORY && mutation.kind == PendingBookMutationKind.READ_STATUS &&
            mutation.value == "UNREAD"
        ) {
            val connectionId = connections.getConnectionsSync()
                .pendingBookMutationConnection(mutation.source, mutation.connectionId)?.id ?: mutation.connectionId
            return writer.ordered(source, connectionId) {
                aggregator.pushBookEdit(source, mutation.connectionId, mutation.accountKey) { adapter ->
                    val cacheKey = "${mutation.connectionId ?: mutation.source}:${mutation.bookId}"
                    val book = books.getByCacheKey(cacheKey)?.toBook()?.takeIf { it.hasGrimmoryEbookReadStatus }
                        ?: return@pushBookEdit Result.failure(IOException("The Grimmory ebook is unavailable"))
                    (adapter as GrimmoryProviderAdapter).resetEbookReadStatus(book) {
                        val latest = books.getByCacheKey(cacheKey)
                            ?: throw IOException("The Grimmory ebook is unavailable")
                        val checkpoint = pendingProgress.get(mutation.bookId, mutation.source, mutation.connectionKey)
                        if (!syncEnabled || target(mutation) != PendingBookMutationTarget.READY) {
                            throw IOException("The Grimmory connection is unavailable")
                        }
                        edits.find(mutation.identity)?.revision == mutation.revision &&
                            !mutation.hasNewerEbookProgress(latest, checkpoint)
                    }
                }
            }
        }
        return aggregator.pushBookEdit(source, mutation.connectionId, mutation.accountKey) { adapter ->
            when (mutation.kind) {
                PendingBookMutationKind.RATING -> adapter.updatePersonalRating(mutation.bookId, mutation.value.toInt())
                PendingBookMutationKind.READ_STATUS -> adapter.updateBookStatus(mutation.bookId, mutation.value)
            }
        }
    }
}
