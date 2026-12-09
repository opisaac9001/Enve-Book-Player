package com.enve.app.data.sync

import com.enve.app.data.provider.GrimmoryProviderAdapter
import com.enve.app.data.reader.EpubBridgeCheckpointStore
import com.enve.app.data.repository.AggregatorRepository
import com.enve.app.data.repository.GrimmoryEbookResetAssessment
import com.enve.app.data.repository.grimmory.GrimmoryReadResetSnapshots
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PendingBookMutation
import com.enve.core.data.local.PendingBookMutationFailure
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
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderCheckpointIdentity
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
    private val checkpoints: EpubBridgeCheckpointStore,
    private val resetSnapshots: GrimmoryReadResetSnapshots,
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

    override suspend fun preflight(book: Book, kind: PendingBookMutationKind, value: String): PendingBookMutationPreflight {
        if (kind != PendingBookMutationKind.READ_STATUS || value != "UNREAD" || !book.hasGrimmoryEbookReadStatus) {
            return PendingBookMutationPreflight.Proceed()
        }
        val account = accountKey(book)
        val preferredFileId = savedGrimmoryFileId(book)
        val cached = resetSnapshots.get(book, account)
            ?.takeIf { preferredFileId == null || it.fileId == preferredFileId }
        var assessment: GrimmoryEbookResetAssessment? = null
        var failure: Throwable? = null
        aggregator.pushBookEdit(book.source, book.connectionId, account) { adapter ->
            (adapter as GrimmoryProviderAdapter)
                .describeEbookResetTarget(book, preferredFileId)
                .onSuccess { assessment = it }
                .map { }
        }.onFailure { failure = it }
        val resolved = assessment
        if (resolved != null && account.isNotEmpty()) resetSnapshots.save(book, account, resolved)
        return when (resolved) {
            is GrimmoryEbookResetAssessment.SoleFile ->
                PendingBookMutationPreflight.Proceed(resolved.fileId, resolved.revision.encode())
            is GrimmoryEbookResetAssessment.Held ->
                PendingBookMutationPreflight.Park(PendingBookMutationFailure.REJECTED, resolved.reason, applyLocally = true)
            null -> unverifiedResetPreflight(cached, failure)
        }
    }

    private fun unverifiedResetPreflight(
        cached: GrimmoryEbookResetAssessment.SoleFile?,
        failure: Throwable?,
    ): PendingBookMutationPreflight {
        val failureType = failure?.let(PendingBookMutationPolicy::classify)
        if (cached != null && failureType == PendingBookMutationFailure.TRANSIENT) {
            return PendingBookMutationPreflight.Proceed(cached.fileId, cached.revision.encode())
        }
        return PendingBookMutationPreflight.Park(
            if (failureType == PendingBookMutationFailure.AUTH) PendingBookMutationFailure.AUTH else PendingBookMutationFailure.REJECTED,
            "Reset on this device only. Reconnect to Grimmory and reset again to change its saved position.",
            applyLocally = true,
        )
    }

    private suspend fun savedGrimmoryFileId(book: Book): String? =
        EpubBridgeCheckpointCodec.decode(books.getByCacheKey(book.uniqueKey)?.epubLocator ?: book.epubLocator)
            ?.providerFileId?.takeIf(String::isNotBlank)
        ?: checkpoints.providerFileIds(
            ReaderCheckpointIdentity.bookPrefix(book.source, book.connectionId, book.id),
        ).singleOrNull()

    override suspend fun applyLocally(book: Book, kind: PendingBookMutationKind, value: String, observedAt: Long) {
        books.insertIfAbsent(book.toCachedBook(observedAt))
        val connectionId = book.connectionId
        when (kind) {
            PendingBookMutationKind.RATING -> books.updatePersonalRating(book.id, connectionId, value.toFloat(), observedAt)
            PendingBookMutationKind.READ_STATUS -> when {
                book.hasGrimmoryEbookReadStatus && value == "UNREAD" -> {
                    val fileId = savedGrimmoryFileId(book)
                    books.resetGrimmoryEbookReadState(book.uniqueKey, observedAt, maxOf(observedAt, book.lastReadTime))
                    pendingProgress.discardGrimmoryEbookProgressThrough(book.id, connectionId.orEmpty(), observedAt)
                    checkpoints.invalidateForReset(
                        ReaderCheckpointIdentity.bookPrefix(book.source, connectionId, book.id),
                        fileId = fileId,
                        notAfter = observedAt,
                    )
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
            val targetFileId = mutation.targetFileId
            val baseline = mutation.baselineRevision
            if (targetFileId == null || baseline == null) return Result.failure(
                BookMutationHeldException(
                    "This reset was saved without a verified Grimmory file target, so nothing was changed on the server. Discard it, then mark the book unread again while connected.",
                ),
            )
            val connectionId = connections.getConnectionsSync()
                .pendingBookMutationConnection(mutation.source, mutation.connectionId)?.id ?: mutation.connectionId
            return writer.ordered(source, connectionId) {
                aggregator.pushBookEdit(source, mutation.connectionId, mutation.accountKey) { adapter ->
                    val cacheKey = "${mutation.connectionId ?: mutation.source}:${mutation.bookId}"
                    val book = books.getByCacheKey(cacheKey)?.toBook()?.takeIf { it.hasGrimmoryEbookReadStatus }
                        ?: return@pushBookEdit Result.failure(IOException("The Grimmory ebook is unavailable"))
                    (adapter as GrimmoryProviderAdapter).resetEbookReadStatus(
                        book = book,
                        targetFileId = targetFileId,
                        baselineRevision = baseline,
                        newerLocalProgress = {
                            val latest = books.getByCacheKey(cacheKey)
                                ?: throw IOException("The Grimmory ebook is unavailable")
                            mutation.newerEbookProgress(
                                latest,
                                pendingProgress.get(mutation.bookId, mutation.source, mutation.connectionKey),
                            )
                        },
                        isCurrent = {
                            if (!syncEnabled || target(mutation) != PendingBookMutationTarget.READY) {
                                throw IOException("The Grimmory connection is unavailable")
                            }
                            edits.find(mutation.identity)?.revision == mutation.revision
                        },
                    )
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
