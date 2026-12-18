package com.enve.envelibrary.sync

import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.BookExtrasDao
import com.enve.core.data.local.decodeAudioTracks
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.EnveContinueFeed
import com.enve.core.data.sync.EnveContinueSource
import com.enve.core.data.sync.EnveProgressUpdate
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.runSuspendCatching
import com.enve.envelibrary.EnveLibraryEndpoints
import com.enve.envelibrary.EnveLibraryRepository
import com.enve.envelibrary.enveHttpMessage
import com.enve.envelibrary.reading.EnveReadingNarration
import com.enve.envelibrary.reading.EnveReadingProgress
import com.enve.envelibrary.reading.EnveReadingText
import com.enve.envelibrary.reading.readInstant
import com.enve.envelibrary.reading.readingFileID
import com.enve.envelibrary.reading.snapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET

internal interface EnveHearthApi {
    @GET("api/v1/enve/hearth")
    suspend fun hearth(): Response<HearthResponse>
}

@Serializable
internal data class HearthResponse(val currentlyReading: ContinueReading)

@Serializable
internal data class ContinueReading(val books: List<ResumeRow>, val resets: List<ResetRow> = emptyList())

@Serializable
internal data class ResumeRow(
    val bookId: Int,
    val readFileId: Int? = null,
    val positions: List<TextRow> = emptyList(),
    val audioPosition: AudioRow? = null,
    val audioFile: HearthFile? = null,
)

@Serializable
internal data class HearthFile(val id: Int)

@Serializable
internal data class TextRow(
    val fileId: Int,
    val percentage: Double,
    val updatedAt: String? = null,
    val textUpdatedAt: String? = null,
    val pageNumber: Int? = null,
    val locator: JsonObject? = null,
    val narrationUpdatedAt: String? = null,
    val positionSeconds: Double? = null,
    val mediaOverlayFragment: String? = null,
    val mediaOverlaySectionIndex: Int? = null,
    val narrationPercentage: Double? = null,
) {
    fun progress(): SyncSnapshot? = EnveReadingProgress(
        fileId, percentage, updatedAt, EnveReadingText(pageNumber, textUpdatedAt, locator),
        EnveReadingNarration(positionSeconds, mediaOverlayFragment, mediaOverlaySectionIndex, narrationPercentage, narrationUpdatedAt),
    ).snapshot()
}

@Serializable
internal data class AudioRow(
    val globalPositionMs: Long? = null,
    val percentage: Double? = null,
    val updatedAt: String? = null,
    val currentFileId: Int? = null,
) {
    fun progress(): SyncSnapshot? {
        val progress = percentage?.takeIf { it in 0.0..100.0 } ?: return null
        val position = globalPositionMs?.takeIf { it >= 0 } ?: return null
        return SyncSnapshot(
            percentage = (progress / 100).toFloat(), positionMs = position,
            source = BookSource.ENVE_LIBRARY.displayName, updatedAt = readInstant(updatedAt),
        )
    }
}

@Serializable
internal data class ResetRow(val bookId: Int, val fileIds: List<Int?>, val kind: String, val resetAt: String)

@Singleton
class EnveLibraryHearth @Inject constructor(
    retrofit: Retrofit,
    private val catalog: EnveLibraryRepository,
    private val endpoints: EnveLibraryEndpoints,
    private val books: BookCacheDao,
    private val extras: BookExtrasDao,
) : EnveContinueSource {
    private val api = retrofit.create(EnveHearthApi::class.java)

    suspend fun getContinueListening(): Result<List<Book>> = current().map { feed ->
        feed.books.filter { it.mediaType == AppMediaType.AUDIOBOOK }
    }

    suspend fun getContinueReading(): Result<List<Book>> = current().map { feed ->
        feed.books.filter { it.mediaType == AppMediaType.EBOOK }
    }

    override suspend fun detail(id: String, libraryId: String?): Result<Book> = catalog.getBook(id, libraryId)

    override suspend fun current(): Result<EnveContinueFeed> = runSuspendCatching {
        val connection = requireNotNull(endpoints.currentConnection())
        val response = api.hearth()
        if (!response.isSuccessful) error(enveHttpMessage("Could not load Enve Library progress", response))
        val widget = requireNotNull(response.body()).currentlyReading
        val keys = (widget.books.map { it.bookId } + widget.resets.map { it.bookId })
            .filter { it > 0 }.distinct().map { "${connection.id}:$it" }
        val known = keys.chunked(500).flatMap { books.getByCacheKeys(it) }.filter {
            it.connectionId == connection.id && it.source == BookSource.ENVE_LIBRARY.name
        }.associateBy { it.cacheKey }
        val tracks = keys.chunked(500).flatMap { extras.getByCacheKeys(it) }.associate { it.cacheKey to it.decodeAudioTracks() }
        val rows = coroutineScope {
            widget.books.map { row ->
                async {
                    val cacheKey = "${connection.id}:${row.bookId}"
                    val cached = known[cacheKey]?.toBook()
                    val active = readingFileID(cached?.epubLocator)
                    val cachedTracks = tracks[cacheKey].orEmpty()
                    val audioIds = cachedTracks.mapNotNull { it.fileId?.toIntOrNull() }.toSet()
                    val audioId = row.audioPosition?.currentFileId ?: row.audioFile?.id
                    val needsDetail = cached == null || (row.positions.isNotEmpty() && row.positions.none { it.fileId == active }) ||
                        (row.audioPosition != null && (audioId == null || audioId !in audioIds))
                    val hydrated = if (needsDetail) catalog.resumeBook(row.bookId).getOrNull() else null
                    val book = hydrated?.first ?: cached?.takeUnless { needsDetail }?.copy(audioTracks = cachedTracks)
                        ?: return@async EnveContinueFeed(emptyList(), emptyList())
                    val selected = if (needsDetail) hydrated?.second else active
                    val text = row.positions.firstOrNull { it.fileId == selected }
                    val reading = text?.progress()
                    val manifestIds = book.audioTracks.mapNotNull { it.fileId?.toIntOrNull() }
                    val listening = row.audioPosition?.takeIf {
                        book.mediaType == AppMediaType.AUDIOBOOK &&
                            (audioId != null && audioId > 0 && (manifestIds.isEmpty() || audioId in manifestIds))
                    }?.progress()
                    EnveContinueFeed(
                        listOfNotNull(book.resume(reading, listening = false), book.resume(listening, listening = true)),
                        if (book.mediaType == AppMediaType.AUDIOBOOK && book.hasEbook) listOfNotNull(
                            text?.let { reading?.boundary(book.id, it.percentage, it.textUpdatedAt ?: it.updatedAt.takeIf { _ -> it.narrationUpdatedAt == null }) },
                            row.audioPosition?.let { listening?.boundary(book.id, it.percentage, it.updatedAt) },
                        ) else emptyList(),
                    )
                }
            }.map { it.await() }
        }
        check(endpoints.currentConnection() == connection) { "Library connection changed" }
        val active = widget.books.groupBy { it.bookId }
        val resets = widget.resets.mapNotNull { reset ->
            val ids = reset.fileIds.filterNotNull().filter { it > 0 }.toSet()
            if (ids.isEmpty() || ids.size != reset.fileIds.size || reset.bookId <= 0) return@mapNotNull null
            val cached = known["${connection.id}:${reset.bookId}"]?.toBook()
            val expected = readingFileID(cached?.epubLocator)
            val textFile = if (reset.kind == "text") ids.singleOrNull()?.takeIf { expected == null || expected == it } ?: return@mapNotNull null else null
            if (reset.kind != "text" && reset.kind != "audio") return@mapNotNull null
            val sameBook = active[reset.bookId].orEmpty()
            if (sameBook.any { if (textFile != null) it.positions.any { pos -> pos.fileId == textFile } else it.audioPosition != null }) return@mapNotNull null
            if (textFile == null) {
                val knownTracks = tracks["${connection.id}:${reset.bookId}"].orEmpty().mapNotNull { it.fileId?.toIntOrNull() }.toSet()
                if (knownTracks.isNotEmpty() && knownTracks != ids) return@mapNotNull null
            }
            val at = readInstant(reset.resetAt)?.takeIf { it > 0 } ?: return@mapNotNull null
            val snapshot = if (textFile != null) {
                EnveReadingProgress(textFile, 0.0, null, EnveReadingText(), EnveReadingNarration(), reset.resetAt).snapshot()
                    ?: return@mapNotNull null
            } else SyncSnapshot(0f, positionMs = 0, updatedAt = at, isReset = true, source = BookSource.ENVE_LIBRARY.displayName)
            EnveProgressUpdate(reset.bookId.toString(), snapshot)
        }.sortedByDescending { it.snapshot.updatedAt }.distinctBy { it.bookId to readingFileID(it.snapshot.locatorJson) }
        EnveContinueFeed(rows.flatMap { it.books }.sortedByDescending { it.lastReadTime }, resets + rows.flatMap { it.updates })
    }
}

private fun Book.resume(snapshot: SyncSnapshot?, listening: Boolean): Book? {
    val progress = snapshot?.takeIf { it.percentage in 0.001f..0.999f } ?: return null
    return if (listening) copy(
        currentTime = (progress.positionMs ?: 0L) / 1000,
        readProgress = progress.percentage,
        lastReadTime = progress.updatedAt ?: 0,
    ) else copy(
        mediaType = AppMediaType.EBOOK, currentTime = 0, duration = 0, readProgress = progress.percentage,
        epubProgress = progress.percentage, epubLocator = progress.locatorJson, lastReadTime = progress.updatedAt ?: 0,
    )
}

private fun SyncSnapshot.boundary(bookId: String, percent: Double?, timestamp: String?): EnveProgressUpdate? {
    if (percentage in 0.001f..0.999f || percent == null || percent !in 0.0..100.0) return null
    val at = updatedAt?.takeIf { it > 0 } ?: return null
    if (readInstant(timestamp) != at || (percent / 100).toFloat() != percentage) return null
    return EnveProgressUpdate(bookId, copy(finished = percentage > 0.999f))
}
