package com.enve.silo

import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Chapter
import com.enve.core.data.model.Library
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.provider.PlaybackReportEvent
import com.enve.core.data.provider.RemoteCatalogBrowsingProvider
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.core.data.provider.RemoteCatalogPage
import com.enve.core.data.provider.RemoteCatalogFacet
import com.enve.core.data.provider.RemoteCatalogFacetValues
import com.enve.core.data.provider.RemoteCatalogFilterOptions
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.provider.ProviderAdapter
import com.enve.core.data.provider.ProviderEbookResource
import com.enve.core.data.provider.ProviderPlaybackSession
import com.enve.core.data.sync.AnnotationsPushResult
import com.enve.core.data.sync.SyncCapability
import com.enve.core.data.sync.SyncSnapshot
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SiloProviderAdapter @Inject constructor(
    private val repository: SiloRepository,
) : ProviderAdapter, RemoteCatalogBrowsingProvider {
    override val source: BookSource = BookSource.SILO
    override val syncCapability: SyncCapability = SyncCapability.FULL

    override suspend fun fetchRemoteCatalogBookCount(): Int = repository.fetchRemoteCatalogBookCount()

    override suspend fun fetchRemoteCatalogPage(libraryId: String, request: RemoteCatalogRequest, cursor: String?, limit: Int): RemoteCatalogPage =
        repository.fetchRemoteCatalogPage(libraryId, request, cursor, limit)

    override suspend fun fetchRemoteCatalogFacetValues(
        libraryId: String,
        mediaType: AppMediaType?,
        facet: RemoteCatalogFacet,
        search: String,
        cursor: String?,
    ): RemoteCatalogFacetValues = repository.fetchRemoteCatalogFacetValues(libraryId, mediaType, facet, search, cursor)

    override suspend fun fetchRemoteCatalogFilterOptions(libraryId: String, mediaType: AppMediaType?, search: String): RemoteCatalogFilterOptions =
        repository.fetchRemoteCatalogFilterOptions(libraryId, mediaType, search)

    override suspend fun fetchRemoteCatalogDetail(book: Book): Book {
        val detail = repository.getBook(book.id, book.libraryId?.substringAfter("::")).getOrThrow()
        return detail.copy(
            language = detail.language ?: book.language,
            categories = detail.categories.ifEmpty { book.categories },
            libraryId = book.libraryId,
            connectionId = book.connectionId,
        )
    }

    override suspend fun getLibraries(): Result<List<Library>> = repository.getLibraries()

    override suspend fun getBooks(
        libraryId: String?,
        page: Int,
        size: Int,
        sort: String,
        dir: String,
    ): Result<List<Book>> = repository.getBooks(libraryId, page, size, sort, dir)

    override suspend fun getContinueListening(): Result<List<Book>> = repository.getContinueListening()

    override suspend fun getContinueReading(): Result<List<Book>> = repository.getContinueReading()

    override suspend fun getRecentlyAdded(): Result<List<Book>> = repository.getRecentlyAdded()

    override suspend fun getEbookDownloadUrl(bookId: String): String? = repository.getEbookDownloadUrl(bookId)

    override suspend fun getEbookResource(bookId: String): ProviderEbookResource? =
        repository.getEbookResource(bookId)

    override suspend fun getAudioTracks(book: Book): Result<List<AudioTrack>> = repository.getAudioTracks(book)

    override suspend fun startPlaybackSession(book: Book): Result<ProviderPlaybackSession> =
        repository.startPlaybackSession(book)

    override suspend fun startPlaybackSession(book: Book, persistProgress: Boolean): Result<ProviderPlaybackSession> =
        repository.startPlaybackSession(book, persistProgress)

    override suspend fun fetchChapters(book: Book): Result<List<Chapter>> = repository.fetchChapters(book)

    override suspend fun syncAudiobookProgress(
        book: Book,
        currentTimeSec: Long,
        progressFraction: Float,
    ): Result<Unit> = repository.syncAudiobookProgress(book, currentTimeSec, progressFraction)

    override suspend fun reportPlayback(
        book: Book,
        event: PlaybackReportEvent,
        sessionId: String,
        positionSec: Long,
    ): Result<Unit> = when (event) {
        PlaybackReportEvent.PAUSED -> repository.setPlaybackPaused(book, positionSec, paused = true)
        PlaybackReportEvent.RESUMED, PlaybackReportEvent.STARTED -> repository.setPlaybackPaused(book, positionSec, paused = false)
        else -> Result.success(Unit)
    }

    override suspend fun syncEbookProgress(
        bookId: String,
        percentage: Float,
        locator: String?,
        page: Int?,
        pageCount: Int?,
    ): Result<Unit> = repository.syncEbookProgress(bookId, percentage, locator)

    override suspend fun syncEbookProgressAt(
        bookId: String,
        percentage: Float,
        locator: String?,
        page: Int?,
        pageCount: Int?,
        observedAt: Long,
    ): Result<Unit> = repository.syncEbookProgress(bookId, percentage, locator, observedAt)

    override suspend fun fetchAudiobookProgress(book: Book): Result<SyncSnapshot?> =
        repository.fetchAudiobookProgress(book)

    override suspend fun fetchEbookProgress(book: Book): Result<SyncSnapshot?> =
        repository.fetchEbookProgress(book)

    override suspend fun pushAnnotations(
        book: Book,
        annotations: List<ReaderAnnotation>,
    ): Result<AnnotationsPushResult> = repository.pushAnnotations(book, annotations)

    override suspend fun fetchAnnotations(
        book: Book,
        sinceUpdatedAt: Long?,
    ): Result<List<ReaderAnnotation>> = repository.fetchAnnotations(book)

    override suspend fun deleteRemoteAnnotation(book: Book, serverId: String): Result<Unit> =
        repository.deleteRemoteAnnotation(book, serverId)

    override suspend fun validateConnection(): Result<Boolean> = repository.validateConnection()

    override fun invalidateCaches() = repository.invalidateCaches()
}
