package com.enve.app.data.hardcover

import com.enve.app.data.repository.AggregatorRepository
import com.enve.app.data.sync.AudiobookProgressPushService
import com.enve.app.data.sync.hasGrimmoryEbookReadStatus
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PendingProgressPushDao
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.pendingBookMutationAccountKey
import com.enve.core.data.local.pendingBookMutationConnection
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.ReadStatus
import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import com.enve.engine.library.PendingBookMutationsFacade
import com.enve.engine.playback.PlaybackFacade
import dagger.Lazy
import kotlinx.coroutines.flow.first
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class HardcoverLibrarySnapshot(
    val status: Int?,
    val rating: Double?,
    val progress: Double?,
    val hardcoverBookId: Int?,
    val hardcoverSlug: String?,
    val updatedAt: String?,
    val protectedStatus: Boolean,
    val canStatus: Boolean,
    val canRate: Boolean,
    val canProgress: Boolean,
    val writableStatuses: Set<Int>? = null,
)

internal const val HARDCOVER_WANT_TO_READ = 1
internal const val HARDCOVER_READING = 2
internal const val HARDCOVER_READ = 3
internal const val HARDCOVER_PAUSED = 4
internal const val HARDCOVER_DID_NOT_FINISH = 5

private const val FINISHED_WIRE_STATUS = "READ"

private val wireStatusesById = mapOf(
    HARDCOVER_WANT_TO_READ to listOf("WANT_TO_READ"),
    HARDCOVER_READING to listOf("READING", "IN_PROGRESS"),
    HARDCOVER_READ to listOf("READ", "COMPLETED", "FINISHED"),
    HARDCOVER_PAUSED to listOf("ON_HOLD", "PAUSED"),
    HARDCOVER_DID_NOT_FINISH to listOf("ABANDONED", "DNF", "DID_NOT_FINISH"),
)

private val statusIdsByWire = wireStatusesById.flatMap { (id, names) -> names.map { it to id } }.toMap()

internal val Book.hasMixedFormats: Boolean get() = hasAudio && hasEbook

internal sealed interface HardcoverLocalStatus {
    data class Known(val id: Int?) : HardcoverLocalStatus
    data object Protected : HardcoverLocalStatus
}

internal fun hardcoverLocalStatus(book: Book): HardcoverLocalStatus {
    val explicit = book.serverReadStatus?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
    if (explicit != null && explicit != "UNSET") {
        return statusIdsByWire[explicit]?.let { HardcoverLocalStatus.Known(it) } ?: HardcoverLocalStatus.Protected
    }
    return HardcoverLocalStatus.Known(
        when {
            book.isFinished || book.readStatus == ReadStatus.COMPLETED -> HARDCOVER_READ
            book.readStatus == ReadStatus.ON_HOLD -> HARDCOVER_PAUSED
            book.readStatus == ReadStatus.IN_PROGRESS || book.progress > 0f -> HARDCOVER_READING
            else -> null
        },
    )
}

internal fun hardcoverWritableStatuses(book: Book, readStatusOptions: List<String>): Set<Int> {
    if (book.mediaType == AppMediaType.PODCAST) return emptySet()
    val options = readStatusOptions.map { it.uppercase() }.toSet()
    return buildSet {
        wireStatusesById.forEach { (id, names) ->
            if (id != HARDCOVER_READ && names.any { it in options }) add(id)
        }
        if (!book.hasMixedFormats) add(HARDCOVER_READ)
    }
}

internal fun hardcoverStatusAdvances(current: Int?, target: Int): Boolean = when (current) {
    null -> target in HARDCOVER_WANT_TO_READ..HARDCOVER_DID_NOT_FINISH
    HARDCOVER_WANT_TO_READ -> target in HARDCOVER_READING..HARDCOVER_DID_NOT_FINISH
    HARDCOVER_READING -> target == HARDCOVER_READ
    HARDCOVER_PAUSED, HARDCOVER_DID_NOT_FINISH -> target == HARDCOVER_READING || target == HARDCOVER_READ
    else -> false
}

internal fun hardcoverCanWriteProgress(book: Book): Boolean =
    book.mediaType == AppMediaType.AUDIOBOOK && !book.hasMixedFormats && book.duration > 0L &&
        !book.isFinished && !book.hideFromContinue

internal fun hardcoverLibrarySnapshot(
    book: Book,
    readStatusOptions: List<String>,
    supportsRating: Boolean,
): HardcoverLibrarySnapshot {
    val local = hardcoverLocalStatus(book)
    val progress = book.progress.toDouble()
        .takeIf { !book.hasMixedFormats && book.mediaType != AppMediaType.PODCAST && it > 0.0 }
        ?.let { (it * 10_000).roundToLong() / 10_000.0 }
    val status = (local as? HardcoverLocalStatus.Known)?.id
    val writable = hardcoverWritableStatuses(book, readStatusOptions).filterTo(mutableSetOf()) {
        hardcoverStatusAdvances(status, it)
    }
    return HardcoverLibrarySnapshot(
        status = status,
        rating = book.personalRating?.toDouble()
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { (it.coerceAtMost(5.0) * 100).roundToLong() / 100.0 },
        progress = progress,
        hardcoverBookId = book.hardcoverBookId?.takeIf { it > 0 },
        hardcoverSlug = book.hardcoverSlug?.trim()?.takeIf { it.isNotEmpty() },
        updatedAt = book.lastReadTime.takeIf { progress != null && it > 0L }?.let { Instant.ofEpochMilli(it).toString() },
        protectedStatus = local == HardcoverLocalStatus.Protected,
        canStatus = local != HardcoverLocalStatus.Protected && writable.isNotEmpty(),
        writableStatuses = writable,
        canRate = supportsRating && book.mediaType != AppMediaType.PODCAST,
        canProgress = hardcoverCanWriteProgress(book),
    )
}

internal fun hardcoverWholeRating(value: Double): Int? =
    value.takeIf { it.isFinite() && it in 1.0..5.0 && it == Math.rint(it) }?.toInt()

@Singleton
class HardcoverLibraryBridge @Inject constructor(
    private val aggregator: AggregatorRepository,
    private val bookEdits: PendingBookMutationsFacade,
    private val bookCache: BookCacheDao,
    private val pendingProgress: PendingProgressPushDao,
    private val audiobookProgress: AudiobookProgressPushService,
    private val connections: ConnectionRegistry,
    private val serverSync: ProfileServerSyncStore,
    private val playback: Lazy<PlaybackFacade>,
) {
    suspend fun books(): List<Book> {
        val registered = connections.connections.first()
        return bookCache.observeAll(Int.MAX_VALUE).first()
            .map { it.toBook() }
            .filter { it.mediaType != AppMediaType.PODCAST && it.isActive(registered) }
    }

    fun snapshot(book: Book): HardcoverLibrarySnapshot {
        val snapshot = hardcoverLibrarySnapshot(book, aggregator.readStatusOptions(book), aggregator.supportsPersonalRating(book))
        if (book.mediaType != AppMediaType.AUDIOBOOK) return snapshot
        val player = playback.get()
        val active = player.nowPlaying.value?.bookKey == book.uniqueKey || player.starting.value?.uniqueKey == book.uniqueKey
        return if (active) snapshot.copy(protectedStatus = true, canStatus = false, canProgress = false) else snapshot
    }

    fun writableStatuses(book: Book): Set<Int> =
        if (hardcoverLocalStatus(book) == HardcoverLocalStatus.Protected) emptySet()
        else hardcoverWritableStatuses(book, aggregator.readStatusOptions(book))

    suspend fun apply(book: Book, expected: HardcoverLibrarySnapshot, field: String, value: Double) {
        if (!value.isFinite()) throw HardcoverException("The Hardcover value is invalid.")
        val current = current(book)
        if (snapshot(current) != expected) throw HardcoverException("${book.title} changed in your library. Compare it again.")
        if (bookEdits.pending.value.any { it.targets(current) }) {
            throw HardcoverException("${book.title} has library edits waiting to sync. Try again once they finish.")
        }
        if (pendingProgress.get(current.id, current.source.name, current.connectionId.orEmpty(), current.mediaType.name) != null) {
            throw HardcoverException("${book.title} has reading progress waiting to sync. Try again once it finishes.")
        }
        when (field) {
            "status" -> applyStatus(current, expected, value)
            "rating" -> applyRating(current, expected, value)
            "progress" -> applyProgress(current, expected, value)
            else -> throw IllegalArgumentException("Unsupported Hardcover field: $field")
        }
    }

    private suspend fun applyStatus(book: Book, expected: HardcoverLibrarySnapshot, value: Double) {
        val target = value.takeIf { it == Math.rint(it) }?.toInt()
            ?: throw HardcoverException("The Hardcover status is invalid.")
        if (target == expected.status) return
        if (!expected.canStatus || target !in writableStatuses(book)) {
            throw HardcoverException("${book.source.displayName} can't store this status for ${book.title}.")
        }
        if (!hardcoverStatusAdvances(expected.status, target)) {
            throw HardcoverException("${book.title} is further along in your library than on Hardcover.")
        }
        val saved = if (target == HARDCOVER_READ) {
            if (book.hasGrimmoryEbookReadStatus || FINISHED_WIRE_STATUS in aggregator.readStatusOptions(book)) {
                bookEdits.setReadStatus(book, FINISHED_WIRE_STATUS).accepted
            } else {
                aggregator.updateBookStatus(book, FINISHED_WIRE_STATUS).isSuccess
            }
        } else {
            val options = aggregator.readStatusOptions(book).map { it.uppercase() }
            val wire = wireStatusesById.getValue(target).first { it in options }
            bookEdits.setReadStatus(book, wire).accepted
        }
        if (!saved) throw HardcoverException("Couldn't update the status of ${book.title}.")
    }

    private suspend fun applyRating(book: Book, expected: HardcoverLibrarySnapshot, value: Double) {
        if (!expected.canRate) throw HardcoverException("${book.source.displayName} doesn't store ratings.")
        val rating = hardcoverWholeRating(value)
            ?: throw HardcoverException("${book.source.displayName} only stores whole-star ratings.")
        if (expected.rating == rating.toDouble()) return
        if (!bookEdits.setPersonalRating(book, rating).accepted) {
            throw HardcoverException("Couldn't update the rating of ${book.title}.")
        }
    }

    private suspend fun applyProgress(book: Book, expected: HardcoverLibrarySnapshot, value: Double) {
        if (!expected.canProgress) throw HardcoverException("${book.title}'s progress can't be updated from Hardcover.")
        if (value <= 0.0 || value >= FINISHED_PROGRESS_THRESHOLD) {
            throw HardcoverException("Mark ${book.title} as read instead of setting its progress to the end.")
        }
        if (value <= (expected.progress ?: 0.0)) {
            throw HardcoverException("${book.title} is further along in your library than on Hardcover.")
        }
        val fraction = value.toFloat()
        val positionSec = (book.duration * value).roundToLong()
        val accountKey = connections.getConnectionsSync().pendingBookMutationAccountKey(book.source.name, book.connectionId)
        val result = audiobookProgress.command(
            book = book,
            canWrite = { serverSync.isEnabled },
            transform = { cached ->
                AudiobookProgressPushService.Command(
                    progress = fraction,
                    positionSec = positionSec,
                    finished = false,
                    hidden = cached.hideFromContinue,
                    status = cached.serverReadStatus,
                )
            },
        ) {
            aggregator.pushBookEdit(book.source, book.connectionId, accountKey) { adapter ->
                adapter.syncAudiobookProgress(book, positionSec, fraction)
            }
        }
        result.exceptionOrNull()?.let { throw HardcoverException(it.message ?: "Couldn't update the progress of ${book.title}.") }
        val stored = current(book)
        if ((stored.progress * 100).roundToInt() != (fraction * 100).roundToInt()) {
            throw HardcoverException("${book.title} changed while updating its progress. Compare it again.")
        }
    }

    private suspend fun current(book: Book): Book {
        val cached = bookCache.getByIdAndConnection(book.id, book.connectionId)
            ?.takeIf { it.source == book.source.name }
            ?.toBook()
            ?: throw HardcoverException("${book.title} is no longer in your library.")
        if (!cached.isActive(connections.connections.first())) {
            throw HardcoverException("${book.source.displayName} is unavailable for ${book.title}.")
        }
        return cached
    }

    private fun Book.isActive(registered: List<ProviderConnection>): Boolean {
        val connection = registered.pendingBookMutationConnection(source.name, connectionId)
        return connection?.let { it.enabled && !it.needsReauth }
            ?: (connectionId == null && registered.none { it.source == source })
    }
}
