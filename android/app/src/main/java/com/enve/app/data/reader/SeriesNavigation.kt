package com.enve.app.data.reader

import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.toBook
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReadStatus
import com.enve.core.data.model.BookSource
import com.enve.hearth.library.BookFilter
import com.enve.hearth.library.BookFilterKind
import com.enve.hearth.library.ComicSeriesGrouping
import com.enve.hearth.library.relatedBooks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn

internal fun ProfileRuntimeComponent.readerSeries(
    bookId: String,
    connectionId: String?,
): Flow<SeriesContinuation?> = flow {
    val dao = bookCacheDao()
    val current = dao.cachedBook(bookId, connectionId) ?: return@flow
    if (current.comic != null) {
        emit(dao.seriesContinuation(bookId, connectionId))
        return@flow
    }
    val name = current.seriesName?.trim()?.takeIf { it.isNotEmpty() } ?: return@flow
    val filter = flowOf(BookFilter(BookFilterKind.SERIES, name))
    library().relatedBooks(filter, preferencesFacade()).combine(sources().connections) { (_, series), connections ->
        val enabled = connections.filter { it.enabled }.mapTo(mutableSetOf()) { it.id }
        planSeriesContinuation(current, series) { book ->
            book.connectionId == null || book.connectionId in enabled || book.isDownloaded || book.source == BookSource.LOCAL
        }
    }.collect { emit(it) }
}.flowOn(Dispatchers.Default)

internal suspend fun BookCacheDao.seriesContinuation(
    bookId: String,
    connectionId: String?,
): SeriesContinuation? {
    val current = cachedBook(bookId, connectionId) ?: return null
    current.comic?.let { return planComicContinuation(current, comicRun(current, it.seriesId)) }
    val seriesName = current.seriesName?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return planSeriesContinuation(current, booksWhereSeries(seriesName).map { it.toBook() })
}

internal suspend fun BookCacheDao.comicContinuationRun(bookId: String, connectionId: String?): List<Book> {
    val current = cachedBook(bookId, connectionId) ?: return emptyList()
    return current.comic?.let { comicRun(current, it.seriesId) }.orEmpty()
}

private suspend fun BookCacheDao.cachedBook(bookId: String, connectionId: String?): Book? =
    (getByIdAndConnection(bookId, connectionId) ?: if (connectionId == null) getById(bookId) else null)?.toBook()

private suspend fun BookCacheDao.comicRun(current: Book, seriesId: String): List<Book> =
    ComicSeriesGrouping.of(
        comicsInSeries(seriesId, current.source.name, current.connectionId, current.libraryId).map { it.toBook() },
    ).orderedBooks

internal fun Book.isReadForNextInSeries(): Boolean =
    isFinished || readStatus == ReadStatus.COMPLETED || readProgress >= 0.999f || (epubProgress ?: 0f) >= 0.999f
