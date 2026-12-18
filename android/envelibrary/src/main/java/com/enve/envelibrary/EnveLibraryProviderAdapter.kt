package com.enve.envelibrary

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.provider.ProviderAdapter
import com.enve.core.data.sync.SyncCapability
import com.enve.envelibrary.playback.EnveLibraryPlayback
import com.enve.envelibrary.reading.EnveLibraryMarks
import com.enve.envelibrary.reading.EnveLibraryReading
import com.enve.envelibrary.sync.EnveLibraryHearth
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EnveLibraryProviderAdapter @Inject constructor(
    private val catalog: EnveLibraryRepository,
    private val playback: EnveLibraryPlayback,
    private val reading: EnveLibraryReading,
    private val marks: EnveLibraryMarks,
    private val hearth: EnveLibraryHearth,
    private val session: EnveLibrarySession,
) : ProviderAdapter {
    override val source = BookSource.ENVE_LIBRARY
    override val syncCapability = SyncCapability.FULL
    override val supportsPersonalRating = true
    override val annotationsAreAuthoritative = true
    override val readStatusOptions = listOf(
        "UNREAD", "WANT_TO_READ", "READING", "ON_HOLD", "REREADING", "READ", "SKIMMED", "ABANDONED",
    )

    override suspend fun getLibraries() = catalog.getLibraries()

    override suspend fun getBooks(libraryId: String?, page: Int, size: Int, sort: String, dir: String) =
        catalog.getBooks(libraryId, page, size)

    override suspend fun getRecentlyAdded() = catalog.getRecentlyAdded()

    override suspend fun getContinueListening() = hearth.getContinueListening()

    override suspend fun getContinueReading() = hearth.getContinueReading()

    override suspend fun getEbookDownloadUrl(bookId: String) = catalog.getEbookDownloadUrl(bookId)

    override suspend fun getEbookResource(bookId: String) = catalog.getEbookResource(bookId)

    override suspend fun updateBookStatus(bookId: String, status: String) = catalog.updateBookStatus(bookId, status)

    override suspend fun updatePersonalRating(bookId: String, rating: Int) = catalog.updatePersonalRating(bookId, rating)

    override suspend fun startPlaybackSession(book: Book) =
        playback.session(catalog.getBook(book.id, book.libraryId).getOrElse { book })

    override suspend fun getAudioTracks(book: Book) = startPlaybackSession(book).map { it.audioTracks }

    override suspend fun fetchChapters(book: Book) = startPlaybackSession(book).map { it.chapters }

    override suspend fun syncAudiobookProgress(book: Book, currentTimeSec: Long, progressFraction: Float) =
        playback.save(book, currentTimeSec)

    override suspend fun fetchAudiobookProgress(book: Book) = playback.load(book)

    override suspend fun syncEbookProgress(bookId: String, percentage: Float, locator: String?, page: Int?, pageCount: Int?) =
        reading.save(bookId, percentage, locator, page, System.currentTimeMillis())

    override suspend fun syncEbookProgressAt(
        bookId: String,
        percentage: Float,
        locator: String?,
        page: Int?,
        pageCount: Int?,
        observedAt: Long,
    ) = reading.save(bookId, percentage, locator, page, observedAt)

    override suspend fun fetchEbookProgress(book: Book) = reading.load(book)

    override suspend fun pushAnnotations(book: Book, annotations: List<ReaderAnnotation>) = marks.push(book, annotations)

    override suspend fun fetchAnnotations(book: Book, sinceUpdatedAt: Long?) = marks.load(book)

    override suspend fun deleteRemoteAnnotation(book: Book, serverId: String) = marks.delete(book, serverId)

    override suspend fun validateConnection() = catalog.validateConnection()

    override fun invalidateCaches() = playback.invalidate()

    override suspend fun revokeSession(connection: ProviderConnection) {
        playback.invalidate(connection.id)
        session.logout(connection)
    }
}
