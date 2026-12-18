package com.enve.bookorbit

import com.enve.bookorbit.api.BookOrbitApi
import com.enve.bookorbit.dto.BookOrbitAudiobookPlaybackStateDto
import com.enve.bookorbit.dto.EnveReadingProgressRequest
import com.enve.bookorbit.dto.BookOrbitAudiobookManifestDto
import com.enve.bookorbit.dto.BookOrbitAudiobookPlaybackStateRequest
import com.enve.bookorbit.dto.BookOrbitBookCardDto
import com.enve.bookorbit.dto.BookOrbitBookDetailDto
import com.enve.bookorbit.dto.BookOrbitBookmarkRequest
import com.enve.bookorbit.dto.BookOrbitBooksPageDto
import com.enve.bookorbit.dto.BookOrbitBooksPageRequest
import com.enve.bookorbit.dto.BookOrbitChapterDto
import com.enve.bookorbit.dto.BookOrbitCollectionBooksRequest
import com.enve.bookorbit.dto.BookOrbitCollectionDto
import com.enve.bookorbit.dto.BookOrbitCollectionOrderItem
import com.enve.bookorbit.dto.BookOrbitCollectionOrderRequest
import com.enve.bookorbit.dto.BookOrbitCollectionRequest
import com.enve.bookorbit.dto.BookOrbitCreateAnnotationRequest
import com.enve.bookorbit.dto.BookOrbitCurrentlyReadingWidgetDto
import com.enve.bookorbit.dto.BookOrbitFileDto
import com.enve.bookorbit.dto.BookOrbitPaginationRequest
import com.enve.bookorbit.dto.BookOrbitReadingSessionRequest
import com.enve.bookorbit.dto.BookOrbitReadingSessionDto
import com.enve.bookorbit.dto.BookOrbitRatingRequest
import com.enve.bookorbit.dto.BookOrbitSort
import com.enve.bookorbit.dto.BookOrbitStatusRequest
import com.enve.bookorbit.dto.BookOrbitUpdateAnnotationRequest
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.BookExtrasDao
import com.enve.core.data.local.decodeAudioTracks
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Chapter
import com.enve.core.data.model.Library
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.ReadStatus
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.provider.ProviderMutationException
import com.enve.core.data.provider.ProviderPlaybackSession
import com.enve.core.data.provider.ProviderEbookResource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.enveReadiumLocator
import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.sync.AcceptedAnnotation
import com.enve.core.data.sync.AnnotationsPushResult
import com.enve.core.data.sync.RejectedAnnotation
import com.enve.core.data.util.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong
import retrofit2.Response

data class BookOrbitCollectionPage(
    val items: List<Book>,
    val total: Int,
    val page: Int,
    val size: Int,
)

data class BookOrbitReadingSessionRecord(
    val id: Int,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val durationSeconds: Long,
    val progressDelta: Float?,
    val endProgress: Float?,
    val mediaType: AppMediaType,
    val source: String?,
)

@Singleton
class BookOrbitRepository @Inject constructor(
    private val api: BookOrbitApi,
    private val endpoints: BookOrbitEndpoints,
    private val serverSync: com.enve.core.data.local.ProfileServerSyncStore,
    private val bookExtras: BookExtrasDao,
    private val bookCache: BookCacheDao,
    private val enveAudio: EnveAudioProgressWriter = EnveAudioProgressWriter(api),
) {
    suspend fun isCurrentUserAdmin(): Result<Boolean> = runSuspendCatching {
        val response = api.me()
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} account lookup failed", response))
        response.body()?.isSuperuser == true
    }

    suspend fun getCollections(bookIds: List<Int> = emptyList()): Result<List<BookOrbitCollectionDto>> = runSuspendCatching {
        val response = api.collections(bookIds.takeIf { it.isNotEmpty() }?.distinct()?.joinToString(","))
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} collections failed", response))
        response.body().orEmpty().sortedWith(compareBy<BookOrbitCollectionDto> { it.displayOrder }.thenBy { it.name.lowercase() })
    }

    suspend fun getCollectionBooks(
        collectionId: Int,
        page: Int,
        size: Int,
        query: String? = null,
    ): Result<BookOrbitCollectionPage> = runSuspendCatching {
        val response = api.collectionBooks(collectionId, page.coerceAtLeast(0), size.coerceIn(1, 100), query?.takeIf { it.isNotBlank() })
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} collection books failed", response))
        val body = response.body() ?: BookOrbitBooksPageDto()
        BookOrbitCollectionPage(
            items = body.items.map { it.toBook(libraryId = null) },
            total = body.total,
            page = body.page,
            size = body.size,
        )
    }

    suspend fun createCollection(request: BookOrbitCollectionRequest): Result<BookOrbitCollectionDto> = collectionMutation {
        api.createCollection(request)
    }

    suspend fun updateCollection(id: Int, request: BookOrbitCollectionRequest): Result<BookOrbitCollectionDto> = collectionMutation {
        api.updateCollection(id, request)
    }

    suspend fun deleteCollection(id: Int): Result<Unit> = collectionUnitMutation {
        api.deleteCollection(id)
    }

    suspend fun addCollectionBooks(id: Int, bookIds: List<Int>): Result<Unit> = collectionMembershipMutation {
        api.addCollectionBooks(id, BookOrbitCollectionBooksRequest(bookIds.distinct()))
    }

    suspend fun removeCollectionBooks(id: Int, bookIds: List<Int>): Result<Unit> = collectionMembershipMutation {
        api.removeCollectionBooks(id, BookOrbitCollectionBooksRequest(bookIds.distinct()))
    }

    suspend fun reorderCollections(ids: List<Int>): Result<Unit> = collectionUnitMutation {
        api.reorderCollections(
            BookOrbitCollectionOrderRequest(ids.distinct().mapIndexed { index, id -> BookOrbitCollectionOrderItem(id, index) }),
        )
    }

    private suspend fun collectionMutation(
        request: suspend () -> Response<BookOrbitCollectionDto>,
    ): Result<BookOrbitCollectionDto> = runSuspendCatching {
        val response = request()
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} collection update failed", response))
        response.body() ?: error("${currentSource().displayName} returned an empty collection response")
    }

    private suspend fun collectionUnitMutation(request: suspend () -> Response<Unit>): Result<Unit> = runSuspendCatching {
        val response = request()
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} collection update failed", response))
    }

    private suspend fun collectionMembershipMutation(
        request: suspend () -> Response<BookOrbitCollectionDto>,
    ): Result<Unit> = runSuspendCatching {
        val response = request()
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} collection update failed", response))
    }

    suspend fun getLibraries(): Result<List<Library>> = runSuspendCatching {
        val response = api.libraries()
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} libraries failed", response))
        val connection = currentConnection()
        response.body().orEmpty().map {
            Library(
                id = it.id.toString(),
                name = it.name,
                source = connection.source,
                connectionId = connection.id,
            )
        }
    }

    suspend fun getBooks(
        libraryId: String?,
        page: Int,
        size: Int,
    ): Result<List<Book>> = runSuspendCatching {
        val libId = libraryId?.toIntOrNull()
            ?: getLibraries().getOrThrow().firstOrNull()?.id?.toIntOrNull()
            ?: return@runSuspendCatching emptyList()
        api.libraryBookCards(currentSource(), libId, page, size)
            .map { it.toBook(libraryId = libId.toString()) }
    }

    suspend fun getRecentlyAdded(limit: Int = 20): Result<List<Book>> = runSuspendCatching {
        val finalLimit = limit.coerceIn(1, SERVER_PAGE_SIZE)
        getLibraries().getOrThrow().flatMap { library ->
            val id = library.id.toIntOrNull() ?: return@flatMap emptyList()
            val response = api.books(id, BookOrbitBooksPageRequest(
                pagination = BookOrbitPaginationRequest(page = 0, size = finalLimit),
                sort = listOf(BookOrbitSort("addedAt", "desc")),
            ))
            if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} recent books failed", response))
            response.body()?.items.orEmpty().map { it.toBook(library.id) }
        }.sortedByDescending { it.addedOn }.take(finalLimit)
    }

    suspend fun getContinueListening(): Result<List<Book>> =
        getCurrentlyReadingBooks(ContinueKind.LISTENING).map { it.books }

    suspend fun getContinueReading(): Result<List<Book>> =
        getCurrentlyReadingBooks(ContinueKind.READING).map { it.books }

    internal suspend fun getContinueFeed(): Result<LibraryContinueFeed> = getCurrentlyReadingBooks(null)

    private suspend fun currentlyReading(): BookOrbitCurrentlyReadingWidgetDto {
        if (currentSource() == BookSource.ENVE_LIBRARY) {
            val hearth = api.hearth()
            if (hearth.isSuccessful) {
                hearth.body()?.currentlyReading?.let { return it }
            } else if (hearth.code() != 404) {
                error(bookOrbitHttpMessage("Enve Library dashboard failed", hearth))
            }
        }
        val response = api.currentlyReading()
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} currently-reading failed", response))
        return BookOrbitCurrentlyReadingWidgetDto(books = response.body()?.books.orEmpty())
    }

    private suspend fun getCurrentlyReadingBooks(
        kind: ContinueKind?,
    ): Result<LibraryContinueFeed> = runSuspendCatching {
        val connection = currentConnection()
        val widget = currentlyReading()
        val native = connection.source == BookSource.ENVE_LIBRARY
        val resets = if (native && kind == null) widget.progressResets() else emptyList()
        val keys = widget.books.filter { native && (it.positions.isNotEmpty() || it.audioPosition != null) }
            .map { "${connection.id}:${it.bookId}" }.distinct()
        val known = keys.chunked(500).flatMap { bookCache.getByCacheKeys(it) }
            .filter { it.connectionId == connection.id && it.source == connection.source.name }
            .associateBy { it.cacheKey }
        val resetKeys = resets.filter { it.resetTracks.isNotEmpty() }.map { "${connection.id}:${it.bookId}" }
        val tracks = (keys + resetKeys).distinct().chunked(500).flatMap { bookExtras.getByCacheKeys(it) }
            .associate { it.cacheKey to it.decodeAudioTracks() }
        val rows = coroutineScope {
            widget.books.map { item ->
                async {
                    val exact = item.positions.isNotEmpty() || item.audioPosition != null
                    val audio = item.fileFormat?.let(::isAudio)
                    if (!exact && kind != null && audio != null && (kind == ContinueKind.LISTENING) != audio) {
                        return@async LibraryContinueFeed()
                    }
                    val key = "${connection.id}:${item.bookId}"
                    val cached = tracks[key].orEmpty()
                    val stored = known[key]?.toBook()
                    if (stored != null) {
                        val selected = bookOrbitActiveEpubFileId(stored.epubLocator)
                        val sameText = item.positions.isEmpty() || (selected != null && item.positions.any { it.fileId == selected })
                        val track = item.audioPosition?.currentFileId ?: item.audioFile?.id
                        val sameAudio = item.audioPosition == null || (stored.mediaType == AppMediaType.AUDIOBOOK &&
                            track != null && cached.any { it.fileId == track.toString() })
                        if (sameText && sameAudio) {
                            return@async item.continueFeed(stored.copy(audioTracks = cached), selected)
                        }
                    }
                    val detail = runSuspendCatching { bookDetail(item.bookId) }.getOrNull() ?: return@async LibraryContinueFeed()
                    val book = detail.toBook(null)
                    val ebookFileId = preferredBookOrbitEbook(detail.files)?.id
                    if (exact) return@async item.continueFeed(book, ebookFileId, cached)
                    val listening = audio ?: (book.mediaType == AppMediaType.AUDIOBOOK)
                    if (listening && !item.matchesAudioTrack(book, cached)) return@async LibraryContinueFeed()
                    if (kind != null && (kind == ContinueKind.LISTENING) != listening) return@async LibraryContinueFeed()
                    if (!listening && item.fileId != null && item.fileId != ebookFileId) return@async LibraryContinueFeed()
                    val snapshot = runSuspendCatching {
                        if (listening) fetchDirectAudiobookProgress(book) else ebookFileId?.let { fetchDirectEbookProgress(it) }
                    }.getOrNull()
                    val fallback = item.progress?.takeUnless { book.source == BookSource.ENVE_LIBRARY && book.hasAudio && book.hasEbook }
                    LibraryContinueFeed(listOfNotNull(book.resumeAt(listening, snapshot, fallback)))
                }
            }.awaitAll()
        }
        val books = rows.flatMap { it.books }.filter {
            kind == null || (kind == ContinueKind.LISTENING) == (it.mediaType == AppMediaType.AUDIOBOOK)
        }.sortedByDescending { it.lastReadTime }
        val updates = if (native && kind == null) {
            resets.filter { it.matchesTracks(tracks["${connection.id}:${it.bookId}"].orEmpty()) } + rows.flatMap { it.updates }
        } else emptyList()
        LibraryContinueFeed(books, updates)
    }

    suspend fun getBook(bookId: String, fallbackLibraryId: String?): Result<Book> = runSuspendCatching {
        val id = bookId.toIntOrNull() ?: error("Invalid book id")
        bookDetail(id).toBook(fallbackLibraryId)
    }

    private suspend fun bookDetail(id: Int): BookOrbitBookDetailDto {
        val response = api.book(id)
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} book detail failed", response))
        return response.body() ?: error("${currentSource().displayName} returned an empty book detail")
    }

    suspend fun getAudioTracks(book: Book): Result<List<AudioTrack>> = runSuspendCatching {
        audiobookTracks(book).first
    }

    suspend fun startPlaybackSession(book: Book): Result<ProviderPlaybackSession> = runSuspendCatching {
        val detailed = getBook(book.id, book.libraryId).getOrElse { book }
        val (tracks, manifest) = audiobookTracks(detailed)
        if (tracks.isEmpty()) error("${currentSource().displayName} returned no playable audio tracks")
        ProviderPlaybackSession(
            sessionId = "${book.source.name.lowercase()}:${book.id}",
            audioTracks = tracks,
            chapters = makeChapters(manifest.chapters, manifest.totalDurationMs / 1000L)
                .ifEmpty { synthesizeChapters(tracks, manifest.totalDurationMs / 1000L) },
        )
    }

    suspend fun syncAudiobookProgress(
        book: Book,
        currentTimeSec: Long,
        progressFraction: Float,
    ): Result<Unit> = runSuspendCatching {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return@runSuspendCatching
        if (book.source == BookSource.ENVE_LIBRARY) {
            val scope = ConnectionScope.getConnectionId()
            val id = book.connectionId ?: scope ?: error("Missing library connection")
            check(scope == null || scope == id) { "Library connection changed" }
            return@runSuspendCatching withContext(ConnectionScope.asContextElement(id)) {
                val connection = currentConnection()
                enveAudio.write(connection, book, currentTimeSec * 1000L, syncStartedAt) {
                    serverSync.accepts(syncStartedAt) && endpoints.currentConnection() == connection
                }
            }
        }
        val bookId = book.id.toIntOrNull() ?: error("Invalid book id")
        val manifest = fetchAudiobookManifest(bookId)
        val selected = manifest.assetAt(currentTimeSec * 1000L)
        val capturedAt = book.lastReadTime.takeIf { it > 0L } ?: syncStartedAt
        val operationId = UUID.randomUUID().toString()
        repeat(2) { attempt ->
            val current = playbackState(api.audiobookPlaybackState(bookId))
            val remoteAt = bookOrbitDateMillis(current?.capturedAt)
            if (current != null && remoteAt != null && remoteAt >= capturedAt) {
                if (current.assetId == selected.assetId && current.positionMs == selected.positionMs) return@runSuspendCatching
                error("A newer listening position is available on the server")
            }
            if (!serverSync.accepts(syncStartedAt)) return@runSuspendCatching
            val response = api.updateLegacyAudiobookPlaybackState(
                bookId = bookId,
                request = BookOrbitAudiobookPlaybackStateRequest(
                    assetId = selected.assetId,
                    positionMs = selected.positionMs,
                    capturedAt = Instant.ofEpochMilli(capturedAt).toString(),
                    operationId = operationId,
                    baseRevision = current?.revision ?: 0,
                    manifestRevision = manifest.revision,
                ),
            )
            if (response.isSuccessful) return@runSuspendCatching
            if (response.code() != 409 || attempt > 0) {
                error(bookOrbitHttpMessage("${currentSource().displayName} audio progress sync failed", response))
            }
        }
    }

    suspend fun fetchAudiobookProgress(book: Book): Result<SyncSnapshot?> = runSuspendCatching {
        if (!serverSync.isEnabled) return@runSuspendCatching null
        fetchDirectAudiobookProgress(book) ?: fetchCurrentlyReadingAudiobookProgress(book)
    }

    private fun playbackState(response: Response<BookOrbitAudiobookPlaybackStateDto>): BookOrbitAudiobookPlaybackStateDto? {
        if (response.code() == 404 || response.code() == 204) return null
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} audio progress pull failed", response))
        return response.body()
    }

    private suspend fun fetchDirectAudiobookProgress(book: Book): SyncSnapshot? {
        val bookId = book.id.toIntOrNull() ?: return null
        val response = api.audiobookPlaybackState(bookId)
        if (book.source == BookSource.ENVE_LIBRARY && response.code() == 204) {
            val connection = currentConnection()
            check(connection.source == book.source && (book.connectionId == null || book.connectionId == connection.id)) {
                "Library connection changed"
            }
            val header = response.headers().values("X-Enve-Playback-Reset-At").singleOrNull() ?: return null
            val resetAt = runCatching { Instant.parse(header).toEpochMilli() }.getOrNull()?.takeIf { it > 0L } ?: return null
            return SyncSnapshot(
                percentage = 0f, positionMs = 0L, updatedAt = resetAt, source = book.source.displayName, isReset = true,
            )
        }
        val state = playbackState(response) ?: return null
        val manifest = fetchAudiobookManifest(bookId)
        val resolved = if (book.source == BookSource.ENVE_LIBRARY) manifest.withKnownDurations(book.audioTracks) else manifest
        return resolved.snapshot(state, book.source)
    }

    private suspend fun fetchAudiobookManifest(bookId: Int): BookOrbitAudiobookManifestDto {
        val response = api.audiobookManifest(bookId)
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} audiobook manifest failed", response))
        return response.body() ?: error("${currentSource().displayName} returned an empty audiobook manifest")
    }

    private suspend fun audiobookTracks(book: Book): Pair<List<AudioTrack>, BookOrbitAudiobookManifestDto> {
        val bookId = book.id.toIntOrNull() ?: error("Invalid book id")
        val sourceTracks = book.audioTracks
        val remote = fetchAudiobookManifest(bookId)
        val manifest = if (book.source == BookSource.ENVE_LIBRARY) remote.withKnownDurations(sourceTracks) else remote
        var offsetMs = 0L
        val tracks = manifest.assets.sortedBy { it.sequence }.mapIndexed { index, asset ->
            val durationMs = (asset.durationMs ?: 0L).coerceAtLeast(0L)
            AudioTrack(
                index = index,
                fileName = sourceTracks.getOrNull(index)?.fileName ?: "Track ${index + 1}",
                title = sourceTracks.getOrNull(index)?.title,
                durationMs = durationMs,
                fileSizeBytes = asset.sizeBytes ?: 0L,
                cumulativeStartMs = offsetMs,
                fileId = asset.assetId,
                contentUrl = audiobookAssetUrl(book.id, asset.assetId),
                format = asset.format,
            ).also { offsetMs += durationMs }
        }
        return tracks to manifest
    }

    private suspend fun fetchCurrentlyReadingAudiobookProgress(book: Book): SyncSnapshot? {
        val bookId = book.id.toIntOrNull() ?: return null
        val entry = currentlyReading().books.firstOrNull { it.bookId == bookId } ?: return null
        if (book.source == BookSource.ENVE_LIBRARY &&
            !entry.matchesAudioTrack(book, bookExtras.get(book.uniqueKey)?.decodeAudioTracks().orEmpty())
        ) return null
        entry.audioPosition?.snapshot()?.let { return it }
        if (entry.positions.isNotEmpty() || entry.audioPosition != null || (book.source == BookSource.ENVE_LIBRARY && book.hasEbook)) return null
        val isListening = entry.fileFormat?.let(::isAudio) ?: (book.mediaType == AppMediaType.AUDIOBOOK)
        if (!isListening) return null
        return progressSnapshotFromPercentage(
            book = book,
            percentagePercent = entry.progress,
            updatedAt = null,
        )
    }

    private suspend fun progressSnapshotFromPercentage(
        book: Book,
        percentagePercent: Double?,
        updatedAt: Long?,
    ): SyncSnapshot? {
        val percentage = ((percentagePercent ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
        if (percentage <= 0.001f) return null
        val durationSec = durationForProgress(book)
        return SyncSnapshot(
            percentage = percentage,
            positionMs = if (durationSec > 0L) {
                (durationSec.toDouble() * percentage.toDouble() * 1000.0).roundToLong()
            } else {
                null
            },
            locatorJson = null,
            updatedAt = updatedAt,
            source = currentSource().displayName,
        )
    }

    suspend fun syncEbookProgress(
        bookId: String,
        percentage: Float,
        locator: String?,
        page: Int? = null,
        observedAt: Long = System.currentTimeMillis(),
    ): Result<Unit> = runSuspendCatching {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return@runSuspendCatching
        if (currentSource() == BookSource.ENVE_LIBRARY) {
            val file = enveReadingFile(bookDetail(bookId.toInt()).files, locator)
                ?: error("Open this edition online before syncing its position")
            val write = file.readingWrite(percentage, locator, page, observedAt)
            if (!serverSync.accepts(syncStartedAt)) return@runSuspendCatching
            val response = api.saveReadingProgress(EnveReadingProgressRequest(listOf(write)))
            val result = bookOrbitBody("Enve Library reading progress sync failed", response).results.single()
            check(result.fileId == file.id && result.progress.fileId == file.id) { "Unexpected reading edition" }
            if (result.status == "superseded") {
                throw SupersededReadingProgress(file.id.toString(), result.progress.authoritativeSnapshot())
            }
            check(result.status == "saved") { "Unexpected reading progress result" }
            return@runSuspendCatching
        }
        val fileId = ebookFileIdForWrite(bookId, locator)
        if (!serverSync.accepts(syncStartedAt)) return@runSuspendCatching
        val response = api.updateEbookProgress(
            fileId = fileId,
            request = bookOrbitEbookProgressRequest(percentage, locator),
        )
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} ebook progress sync failed", response))
    }

    suspend fun fetchEbookProgress(book: Book): Result<SyncSnapshot?> = runSuspendCatching {
        if (!serverSync.isEnabled) return@runSuspendCatching null
        if (book.source == BookSource.ENVE_LIBRARY) {
            val file = enveReadingFile(bookDetail(book.id.toInt()).files, book.epubLocator) ?: return@runSuspendCatching null
            return@runSuspendCatching fetchDirectEbookProgress(file.id)
        }
        val checkpoint = EpubBridgeCheckpointCodec.decode(book.epubLocator)
        val fileId = bookOrbitActiveEpubFileId(book.epubLocator)
            ?: (if (checkpoint == null) primaryEbookFileId(book.id) else null)
            ?: return@runSuspendCatching null
        fetchDirectEbookProgress(fileId)
    }

    private suspend fun fetchDirectEbookProgress(fileId: Int): SyncSnapshot? {
        if (currentSource() == BookSource.ENVE_LIBRARY) {
            val entries = bookOrbitBody("Enve Library reading progress pull failed", api.readingProgress(fileId))
            return entries.items.singleOrNull { it.fileId == fileId }?.snapshot()
        }
        val response = api.ebookProgress(fileId)
        if (response.code() == 404 || response.code() == 204) return null
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} ebook progress pull failed", response))
        val dto = response.body() ?: return null
        return dto.toEbookSnapshot(fileId)?.copy(source = currentSource().displayName)
    }

    suspend fun updateBookStatus(bookId: String, status: String): Result<Unit> = runSuspendCatching {
        if (!serverSync.isEnabled) return@runSuspendCatching
        val id = bookId.toIntOrNull() ?: error("Invalid book id")
        val mapped = when (status.uppercase()) {
            "READ", "COMPLETED" -> "read"
            "IN_PROGRESS", "READING" -> "reading"
            "ON_HOLD", "PAUSED" -> "on_hold"
            "REREADING" -> "rereading"
            "WANT_TO_READ" -> "want_to_read"
            "SKIMMED" -> "skimmed"
            "ABANDONED" -> "abandoned"
            else -> "unread"
        }
        val response = api.updateStatus(id, BookOrbitStatusRequest(mapped))
        if (!response.isSuccessful) {
            throw ProviderMutationException(response.code(), bookOrbitHttpMessage("${currentSource().displayName} read status update failed", response))
        }
    }

    suspend fun updatePersonalRating(bookId: String, rating: Int): Result<Unit> = runSuspendCatching {
        val id = bookId.toIntOrNull() ?: error("Invalid book id")
        api.saveRating(currentSource(), id, rating)
    }

    suspend fun pushAnnotations(
        book: Book,
        annotations: List<ReaderAnnotation>,
    ): Result<AnnotationsPushResult> = runSuspendCatching { pushArtifacts(book, annotations) }

    private suspend fun pushArtifacts(
        book: Book,
        annotations: List<ReaderAnnotation>,
    ): AnnotationsPushResult {
        val bookId = book.id.toIntOrNull() ?: error("Invalid book id")
        val accepted = mutableListOf<AcceptedAnnotation>()
        val rejected = mutableListOf<RejectedAnnotation>()

        suspend fun attempt(annotation: ReaderAnnotation, block: suspend () -> AcceptedAnnotation) {
            try {
                accepted += block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                rejected += RejectedAnnotation(annotation.id, t.message ?: "${currentSource().displayName} reader-artifact sync failed")
            }
        }

        for (annotation in annotations) {
            when (annotation.bookOrbitArtifactPush(book.source.name.lowercase())) {
                BookOrbitArtifactPush.FOREIGN ->
                    rejected += RejectedAnnotation(annotation.id, "Reader artifact belongs to another provider")
                BookOrbitArtifactPush.UNSUPPORTED ->
                    rejected += RejectedAnnotation(annotation.id, "${currentSource().displayName} cannot store this reader artifact")
                BookOrbitArtifactPush.DELETE -> attempt(annotation) {
                    annotation.serverId?.let { deleteRemoteArtifact(bookId, it) }
                    AcceptedAnnotation(annotation.id, annotation.serverId)
                }
                BookOrbitArtifactPush.BOOKMARK -> attempt(annotation) {
                    if (book.source == BookSource.ENVE_LIBRARY) api.saveEnveBookmark(book, annotation)
                    else pushBookmark(bookId, annotation)
                }
                BookOrbitArtifactPush.CREATE_HIGHLIGHT -> attempt(annotation) { createHighlight(book, annotation) }
                BookOrbitArtifactPush.UPDATE_HIGHLIGHT -> attempt(annotation) { updateHighlight(bookId, annotation) }
            }
        }
        return AnnotationsPushResult(accepted = accepted, rejected = rejected)
    }

    private suspend fun pushBookmark(bookId: Int, annotation: ReaderAnnotation): AcceptedAnnotation {
        annotation.serverId?.let { deleteRemoteArtifact(bookId, it) }
        val response = api.createBookmark(
            bookId,
            BookOrbitBookmarkRequest(
                cfi = annotation.bookOrbitCfi()
                    ?.takeIf { AnnotationMedia.parse(annotation.media) == AnnotationMedia.EPUB },
                title = annotation.bookOrbitBookmarkTitle(),
                positionSeconds = annotation.audioPositionMs?.div(1_000.0),
            ),
        )
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} bookmark sync failed", response))
        val remote = response.body() ?: error("${currentSource().displayName} returned an empty bookmark response")
        return AcceptedAnnotation(annotation.id, "bookmark:${remote.id}")
    }

    private suspend fun createHighlight(book: Book, annotation: ReaderAnnotation): AcceptedAnnotation {
        val native = book.source == BookSource.ENVE_LIBRARY
        val response = api.createAnnotation(
            book.id.toInt(),
            BookOrbitCreateAnnotationRequest(
                bookFileId = if (native) requireNotNull(bookOrbitActiveEpubFileId(book.epubLocator)) else null,
                locator = if (native) requireNotNull(enveReadiumLocator(annotation.locatorJson)) else null,
                cfi = if (native) null else requireNotNull(annotation.bookOrbitCfi()),
                text = annotation.selectedText,
                color = annotation.colorHex,
                style = annotation.bookOrbitStyle(),
                note = annotation.note.takeIf { it.isNotBlank() },
                chapterTitle = annotation.chapterId,
            ),
        )
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} annotation sync failed", response))
        val remote = response.body() ?: error("${currentSource().displayName} returned an empty annotation response")
        return AcceptedAnnotation(annotation.id, remote.id.toString())
    }

    private suspend fun updateHighlight(bookId: Int, annotation: ReaderAnnotation): AcceptedAnnotation {
        val response = api.updateAnnotation(
            bookId,
            annotation.serverId!!.toInt(),
            BookOrbitUpdateAnnotationRequest(
                note = annotation.note.takeIf { it.isNotBlank() },
                color = annotation.colorHex,
                style = annotation.bookOrbitStyle(),
            ),
        )
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} annotation sync failed", response))
        val remote = response.body() ?: error("${currentSource().displayName} returned an empty annotation response")
        return AcceptedAnnotation(annotation.id, remote.id.toString())
    }

    suspend fun fetchAnnotations(book: Book): Result<List<ReaderAnnotation>> = runSuspendCatching {
        val bookId = book.id.toIntOrNull() ?: error("Invalid book id")
        coroutineScope {
            val native = book.source == BookSource.ENVE_LIBRARY
            val readerFileId = bookOrbitActiveEpubFileId(book.epubLocator).takeIf { native }
            val annotations = async { api.annotations(bookId, readerFileId) }
            val bookmarks = async { api.bookmarks(bookId, readerFileId) }
            val audio = if (native && (book.hasAudio || book.mediaType == AppMediaType.AUDIOBOOK)) async {
                bookOrbitBody("Enve Library audio bookmarks failed", api.audioBookmarks(bookId))
                    .filter { it.bookId == bookId }
                    .map { it.toReaderAnnotation() }
            } else null
            val annotationRows = if (native) bookOrbitBody("Enve Library annotations failed", annotations.await())
                else bookOrbitOptionalRows("BookOrbit annotations failed", annotations.await())
            val bookmarkRows = if (native) bookOrbitBody("Enve Library bookmarks failed", bookmarks.await())
                else bookOrbitOptionalRows("BookOrbit bookmarks failed", bookmarks.await())
            annotationRows.mapNotNull { it.toReaderAnnotationOrNull(book.id, book.source.name.lowercase()) } +
                bookmarkRows.mapNotNull { it.toReaderAnnotationOrNull(book.id, book.source.name.lowercase()) } +
                audio?.await().orEmpty()
        }
    }

    suspend fun deleteRemoteAnnotation(book: Book, serverId: String): Result<Unit> = runSuspendCatching {
        val bookId = book.id.toIntOrNull() ?: error("Invalid book id")
        deleteRemoteArtifact(bookId, serverId)
    }

    suspend fun saveReadingSession(
        book: Book,
        sessionId: String,
        startedAt: Instant,
        endedAt: Instant,
        durationSeconds: Int,
        progressDelta: Double?,
        endProgress: Double?,
        positionSec: Long? = null,
    ): Result<Unit> = runSuspendCatching {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.accepts(startedAt.toEpochMilli())) return@runSuspendCatching
        if (durationSeconds < 10) return@runSuspendCatching
        val detailed = getBook(book.id, book.libraryId).getOrElse { book }
        val fileId = when {
            book.mediaType == AppMediaType.EBOOK ->
                ebookFileIdForWrite(book.id, book.epubLocator)
            positionSec != null -> currentFileAndOffset(detailed, positionSec).first
            else -> detailed.audioTracks.firstOrNull()?.fileId?.toIntOrNull()
        } ?: error("${currentSource().displayName} reading-session file unavailable")
        if (!serverSync.accepts(syncStartedAt)) return@runSuspendCatching
        val response = api.saveReadingSession(
            fileId,
            BookOrbitReadingSessionRequest(
                sessionId = "enve-${sessionId}".take(64),
                source = "android".takeIf { book.source == BookSource.ENVE_LIBRARY },
                sessionType = when {
                    book.source != BookSource.ENVE_LIBRARY -> null
                    book.mediaType == AppMediaType.AUDIOBOOK -> "listen"
                    else -> "read"
                },
                startedAt = startedAt.toString(),
                endedAt = endedAt.toString(),
                durationSeconds = durationSeconds,
                progressDelta = progressDelta?.times(100.0)?.coerceIn(-100.0, 100.0),
                endProgress = endProgress?.times(100.0)?.coerceIn(0.0, 100.0),
            ),
        )
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} reading-session sync failed", response))
    }

    suspend fun fetchReadingSessions(book: Book): Result<List<BookOrbitReadingSessionRecord>> = runSuspendCatching {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return@runSuspendCatching emptyList()
        val bookId = book.id.toIntOrNull() ?: error("Invalid book id")
        val records = mutableListOf<BookOrbitReadingSessionRecord>()
        var page = 1
        while (true) {
            if (!serverSync.accepts(syncStartedAt)) return@runSuspendCatching emptyList()
            val response = api.readingSessions(bookId, page = page, pageSize = 100)
            if (!response.isSuccessful) error(bookOrbitHttpMessage("${currentSource().displayName} reading sessions failed", response))
            val body = response.body() ?: break
            records += body.items.mapNotNull { it.toRecord(book.mediaType) }
            if (records.size >= body.total || body.items.isEmpty()) break
            page += 1
        }
        records
    }

    suspend fun validateConnection(): Result<Boolean> = runSuspendCatching {
        val response = api.me()
        response.isSuccessful
    }

    suspend fun getEbookDownloadUrl(bookId: String): String? {
        val fileId = primaryEbookFileId(bookId) ?: return null
        return "${apiBaseUrl()}/books/files/$fileId/download"
    }

    suspend fun getEbookResource(bookId: String): ProviderEbookResource? {
        val file = primaryEbookFile(bookId) ?: return null
        return ProviderEbookResource(
            url = "${apiBaseUrl()}/books/files/${file.id}/download",
            providerFileId = file.id.toString(),
            format = file.format ?: "EPUB",
        )
    }

    private fun audiobookAssetUrl(bookId: String, assetId: String): String =
        "${apiBaseUrl()}/audiobooks/$bookId/assets/$assetId/content"

    fun invalidateCaches() = enveAudio.invalidate()

    internal fun clearEnvePlayback(connectionId: String) = enveAudio.invalidate(connectionId)

    internal fun book(card: BookOrbitBookCardDto): Book = card.toBook(libraryId = null)

    private fun BookOrbitBookCardDto.toBook(libraryId: String?): Book {
        val connection = currentConnection()
        val audioFiles = files.filter { it.isContent && it.isAudio }
        val ebookFiles = files.filter { it.isContent && it.isReadable }
        val ebookFile = preferredBookOrbitEbook(files)
        val isAudiobook = audioFiles.isNotEmpty()
        val hasNarration = ebookFile?.mediaOverlay?.available == true
        val primaryFile = if (isAudiobook) {
            audioFiles.firstOrNull { it.role.equals("content", ignoreCase = true) } ?: audioFiles.firstOrNull()
        } else {
            ebookFile
        }
        val tracks = if (isAudiobook) buildTracks(audioFiles, includeDurations = false) else emptyList()
        val status = readStatus?.status.toReadStatus()
        return Book(
            id = id.toString(),
            title = title ?: "Untitled",
            subtitle = subtitle,
            author = authors.joinToString(", ").ifBlank { null },
            narrator = narrators.joinToString(", ").ifBlank { null },
            coverUrl = if (hasCover == true) coverUrl(id) else null,
            duration = 0L,
            source = connection.source,
            mediaType = if (isAudiobook) AppMediaType.AUDIOBOOK else AppMediaType.EBOOK,
            readStatus = status,
            isFinished = status == ReadStatus.COMPLETED,
            serverReadStatus = readStatus?.status?.uppercase(),
            seriesName = seriesName,
            seriesNumber = seriesIndex,
            publisher = publisher,
            publishedDate = publishedYear?.toString(),
            isbn13 = isbn13,
            language = language,
            pageCount = pageCount,
            personalRating = rating,
            categories = (genres + tags).distinct(),
            primaryFileType = primaryFile?.format,
            libraryId = libraryId,
            connectionId = connection.id,
            addedOn = bookOrbitDateMillis(addedAt) ?: 0L,
            audioTracks = tracks,
            hasAudio = isAudiobook || hasNarration,
            hasEbook = ebookFiles.isNotEmpty(),
            readAlongAvailable = hasNarration,
        )
    }

    private fun BookOrbitBookDetailDto.toBook(fallbackLibraryId: String?): Book {
        val connection = currentConnection()
        val audioFiles = files.filter { it.isContent && it.isAudio }
        val ebookFiles = files.filter { it.isContent && it.isReadable }
        val ebookFile = preferredBookOrbitEbook(files)
        val isAudiobook = audioFiles.isNotEmpty()
        val hasNarration = ebookFile?.mediaOverlay?.available == true
        val primaryFile = if (isAudiobook) {
            audioFiles.firstOrNull { it.role.equals("content", ignoreCase = true) } ?: audioFiles.firstOrNull()
        } else {
            ebookFile
        }
        val totalDuration = (audioMetadata?.durationSeconds ?: audioFiles.sumOf { it.durationSeconds ?: 0.0 })
            .roundToLong()
            .coerceAtLeast(0L)
        val tracks = if (isAudiobook) buildTracks(audioFiles, includeDurations = true) else emptyList()
        val status = readStatus?.status.toReadStatus()
        return Book(
            id = id.toString(),
            title = title ?: "Untitled",
            subtitle = subtitle,
            author = authors.joinToString(", ") { it.name }.ifBlank { null },
            narrator = audioMetadata?.narrators?.joinToString(", ") { it.name }?.ifBlank { null },
            description = description,
            coverUrl = if (hasCover == true || coverSource != null) coverUrl(id) else null,
            duration = if (isAudiobook) totalDuration else 0L,
            source = connection.source,
            mediaType = if (isAudiobook) AppMediaType.AUDIOBOOK else AppMediaType.EBOOK,
            readStatus = status,
            isFinished = status == ReadStatus.COMPLETED,
            serverReadStatus = readStatus?.status?.uppercase(),
            seriesName = seriesName,
            seriesNumber = seriesIndex,
            publisher = publisher,
            publishedDate = publishedYear?.toString(),
            isbn13 = isbn13,
            language = language,
            pageCount = pageCount,
            personalRating = rating,
            categories = (genres + tags).distinct(),
            primaryFileType = primaryFile?.format,
            libraryId = libraryId?.toString() ?: fallbackLibraryId,
            libraryName = libraryName,
            connectionId = connection.id,
            addedOn = bookOrbitDateMillis(addedAt) ?: 0L,
            chapters = makeChapters(audioMetadata?.chapters.orEmpty(), totalDuration),
            audioTracks = tracks,
            hasAudio = isAudiobook || hasNarration,
            hasEbook = ebookFiles.isNotEmpty(),
            readAlongAvailable = hasNarration,
        )
    }

    private fun buildTracks(files: List<BookOrbitFileDto>, includeDurations: Boolean): List<AudioTrack> {
        var offsetMs = 0L
        return files.mapIndexed { index, file ->
            val durationMs = if (includeDurations) ((file.durationSeconds ?: 0.0) * 1000.0).roundToLong().coerceAtLeast(0L) else 0L
            AudioTrack(
                index = index,
                fileName = file.filename ?: "Track ${index + 1}",
                title = file.filename,
                durationMs = durationMs,
                cumulativeStartMs = offsetMs,
                fileId = file.id.toString(),
                contentUrl = null,
                format = file.format,
            ).also {
                offsetMs += durationMs
            }
        }
    }

    private fun List<AudioTrack>.hasSeekableOffsets(): Boolean {
        if (isEmpty()) return false
        if (size == 1) return true
        return any { it.durationMs > 0L } && drop(1).any { it.cumulativeStartMs > 0L }
    }

    private suspend fun durationForProgress(book: Book): Long {
        if (book.duration > 0L && book.audioTracks.hasSeekableOffsets()) return book.duration
        val detailed = getBook(book.id, book.libraryId).getOrElse { book }
        return when {
            detailed.duration > 0L -> detailed.duration
            detailed.audioTracks.sumOf { it.durationMs } > 0L -> detailed.audioTracks.sumOf { it.durationMs } / 1000L
            book.duration > 0L -> book.duration
            else -> 0L
        }
    }

    private fun durationForProgress(book: Book, tracks: List<AudioTrack>): Long = when {
        book.duration > 0L && book.audioTracks.hasSeekableOffsets() -> book.duration
        tracks.sumOf { it.durationMs } > 0L -> tracks.sumOf { it.durationMs } / 1000L
        book.duration > 0L -> book.duration
        else -> 0L
    }

    private fun makeChapters(chapters: List<BookOrbitChapterDto>, totalDurationSec: Long): List<Chapter> {
        if (chapters.isEmpty()) return emptyList()
        val sorted = chapters.sortedBy { it.startMs }
        return sorted.mapIndexed { index, chapter ->
            val startSec = (chapter.startMs / 1000.0).roundToLong().coerceAtLeast(0L)
            val endSec = if (index < sorted.lastIndex) {
                (sorted[index + 1].startMs / 1000.0).roundToLong()
            } else {
                totalDurationSec.coerceAtLeast(startSec)
            }
            Chapter(
                index = index,
                title = chapter.title,
                startTime = startSec,
                endTime = endSec.coerceAtLeast(startSec),
            )
        }
    }

    private fun synthesizeChapters(tracks: List<AudioTrack>, durationSec: Long): List<Chapter> {
        if (tracks.size <= 1) return emptyList()
        return tracks.map { track ->
            val startSec = track.cumulativeStartMs / 1000L
            val endSec = when {
                track.durationMs > 0L -> (track.cumulativeStartMs + track.durationMs) / 1000L
                track.index == tracks.lastIndex && durationSec > 0L -> durationSec
                else -> startSec
            }
            Chapter(
                index = track.index,
                title = track.title ?: track.fileName,
                startTime = startSec,
                endTime = endSec.coerceAtLeast(startSec),
            )
        }
    }

    private suspend fun currentFileAndOffset(book: Book, globalPositionSec: Long): Pair<Int?, Long> {
        val tracks = book.audioTracks.takeIf { it.isNotEmpty() }
            ?: getAudioTracks(book).getOrNull()
        val track = tracks?.lastOrNull { it.cumulativeStartMs / 1000L <= globalPositionSec } ?: tracks?.firstOrNull()
        val trackFileId = track?.fileId?.toIntOrNull()
        if (trackFileId != null) {
            val offsetSec = globalPositionSec - (track.cumulativeStartMs / 1000L)
            return trackFileId to offsetSec
        }
        return null to globalPositionSec
    }

    private suspend fun ebookFileIdForWrite(bookId: String, locator: String?): Int {
        bookOrbitActiveEpubFileId(locator)?.let { return it }
        check(EpubBridgeCheckpointCodec.decode(locator) == null) { "Open this ebook online before syncing its position" }
        val file = primaryEbookFile(bookId) ?: error("${currentSource().displayName} ebook file unavailable")
        check(file.mediaOverlay?.available != true) { "Open this narrated ebook online before syncing its position" }
        return file.id
    }

    private suspend fun primaryEbookFileId(bookId: String): Int? {
        return primaryEbookFile(bookId)?.id
    }

    private suspend fun primaryEbookFile(bookId: String): BookOrbitFileDto? {
        val id = bookId.toIntOrNull() ?: return null
        val response = api.book(id)
        if (!response.isSuccessful) return null
        val detail = response.body() ?: return null
        return preferredBookOrbitEbook(detail.files)
    }

    private fun coverUrl(bookId: Int): String = endpoints.coverUrl(bookId)

    private suspend fun deleteRemoteArtifact(bookId: Int, serverId: String) {
        val bookmarkId = serverId.removePrefix("bookmark:").toIntOrNull()
        val response = if (serverId.startsWith(AUDIO_BOOKMARK_PREFIX)) {
            api.deleteAudioBookmark(bookId, serverId.removePrefix(AUDIO_BOOKMARK_PREFIX))
        } else if (serverId.startsWith("bookmark:") && bookmarkId != null) {
            api.deleteBookmark(bookId, bookmarkId)
        } else {
            val annotationId = serverId.toIntOrNull() ?: return
            api.deleteAnnotation(bookId, annotationId)
        }
        if (!response.isSuccessful && response.code() != 404) {
            error(bookOrbitHttpMessage("${currentSource().displayName} reader-artifact deletion failed", response))
        }
    }

    private fun BookOrbitReadingSessionDto.toRecord(fallback: AppMediaType): BookOrbitReadingSessionRecord? {
        val started = bookOrbitDateMillis(startedAt) ?: return null
        val ended = bookOrbitDateMillis(endedAt) ?: return null
        return BookOrbitReadingSessionRecord(
            id = id,
            startedAtMs = started,
            endedAtMs = ended,
            durationSeconds = durationSeconds.toLong(),
            progressDelta = progressDelta?.div(100.0)?.toFloat()?.coerceIn(-1f, 1f),
            endProgress = endProgress?.div(100.0)?.toFloat()?.coerceIn(0f, 1f),
            mediaType = when {
                format == null -> fallback
                isAudio(format) -> AppMediaType.AUDIOBOOK
                else -> AppMediaType.EBOOK
            },
            source = source,
        )
    }

    private fun apiBaseUrl(): String = endpoints.apiBaseUrl()

    private fun currentSource(): BookSource = currentConnection().source

    private fun currentConnection(): ProviderConnection = endpoints.currentConnection() ?: error("No library server configured")

    private fun String?.toReadStatus(): ReadStatus = when (this?.lowercase()) {
        "read" -> ReadStatus.COMPLETED
        "reading", "rereading" -> ReadStatus.IN_PROGRESS
        "on_hold" -> ReadStatus.ON_HOLD
        else -> ReadStatus.UNREAD
    }

    private fun isAudio(format: String?): Boolean =
        format?.lowercase() in setOf("m4b", "mp3", "m4a", "opus", "ogg", "flac", "wav", "aac", "aax")

    private enum class ContinueKind { LISTENING, READING }
}

private const val SERVER_PAGE_SIZE = 200
private const val ENVE_LIBRARY_MAX_OFFSET = 1_000_000
private const val BOOKORBIT_MAX_OFFSET = 50_000

internal suspend fun BookOrbitApi.libraryBookCards(
    source: BookSource,
    libraryId: Int,
    page: Int,
    size: Int,
): List<BookOrbitBookCardDto> {
    val requestedSize = size.coerceAtLeast(1)
    val requestedStart = page.coerceAtLeast(0).toLong() * requestedSize
    val maxOffset = if (source == BookSource.ENVE_LIBRARY) ENVE_LIBRARY_MAX_OFFSET else BOOKORBIT_MAX_OFFSET
    val pageLimit = maxOffset / SERVER_PAGE_SIZE
    if (requestedStart >= (pageLimit + 1L) * SERVER_PAGE_SIZE) return emptyList()

    val firstServerPage = (requestedStart / SERVER_PAGE_SIZE).toInt()
    val lastServerPage = ((requestedStart + requestedSize - 1L) / SERVER_PAGE_SIZE).toInt().coerceAtMost(pageLimit)
    val cards = mutableListOf<BookOrbitBookCardDto>()
    for (serverPage in firstServerPage..lastServerPage) {
        val response = books(
            libraryId,
            BookOrbitBooksPageRequest(
                pagination = BookOrbitPaginationRequest(page = serverPage, size = SERVER_PAGE_SIZE),
                sort = listOf(BookOrbitSort("addedAt", "asc")),
            ),
        )
        if (!response.isSuccessful) error(bookOrbitHttpMessage("${source.displayName} books failed", response))
        val dto = response.body() ?: break
        cards += dto.items
        if (dto.items.size < SERVER_PAGE_SIZE || (serverPage + 1) * SERVER_PAGE_SIZE >= dto.total) break
    }
    return cards.drop((requestedStart % SERVER_PAGE_SIZE).toInt()).take(requestedSize)
}

internal suspend fun BookOrbitApi.saveRating(source: BookSource, bookId: Int, rating: Int) {
    val request = BookOrbitRatingRequest(rating.coerceIn(1, 5))
    val response = if (source == BookSource.ENVE_LIBRARY) updatePersonalRating(bookId, request) else updateRating(bookId, request)
    if (!response.isSuccessful) {
        throw ProviderMutationException(response.code(), bookOrbitHttpMessage("${source.displayName} rating update failed", response))
    }
}
