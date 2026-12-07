package com.enve.app.data.kavita

import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.remote.dto.KavitaPaginationDto
import com.enve.app.data.remote.dto.KavitaReadingListItemDto
import com.enve.app.data.remote.dto.KavitaSeriesDto
import com.enve.app.data.remote.dto.KavitaSeriesFilterDto
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.toBook
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ComicSection
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.isVisibleLibraryBook
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.library.KavitaReadingList
import com.enve.engine.library.KavitaReadingListEntry
import com.enve.engine.library.KavitaShelfPage
import com.enve.engine.library.KavitaShelfUnsupportedException
import com.enve.engine.library.KavitaWantToReadSeries
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import retrofit2.Response
import javax.inject.Inject

private const val WANT_TO_READ_PAGE_SIZE = 20
private const val READING_LIST_PAGE_SIZE = 30
private const val HIDDEN_PAGE_LIMIT = 5
private const val PAGINATION_HEADER = "Pagination"
private val paginationJson = Json { ignoreUnknownKeys = true }

class KavitaReadingShelves @Inject constructor(
    private val api: GrimmoryApi,
    private val bookCache: BookCacheDao,
    private val aliases: KavitaLegacyAliasStore,
) {
    suspend fun wantToRead(
        connection: ProviderConnection,
        page: Int,
        excludedLibraryIds: Set<String>,
    ): KavitaShelfPage<KavitaWantToReadSeries> = withContext(ConnectionScope.asContextElement(connection.id)) {
        val connectionId = connection.id
        val cached = cachedBooks(connectionId, excludedLibraryIds)
        val cachedSeries = cached.mapNotNull { kavitaBookRef(it.id)?.seriesId }.toSet()
        var pageNumber = page
        repeat(HIDDEN_PAGE_LIMIT) {
            val response = api.kavitaWantToRead(pageNumber, WANT_TO_READ_PAGE_SIZE, KavitaSeriesFilterDto.forLibrary(null))
            val series = response.bodyOrThrow("Want to Read")
            val next = kavitaNextPage(response.headers()[PAGINATION_HEADER], pageNumber, series.size, WANT_TO_READ_PAGE_SIZE)
            val visibleSeries = series.filter { item ->
                item.libraryId?.let { !kavitaLibraryExcluded(connectionId, it, excludedLibraryIds) } ?: true
            }
            val missing = visibleSeries.filterNot { it.id in cachedSeries }.associate { it.id to it }
            val resolved = resolveIssues(connection, missing, excludedLibraryIds)
            val items = kavitaWantToReadSeries(connectionId, visibleSeries, cached + resolved)
            if (items.isNotEmpty() || next == null) return@withContext KavitaShelfPage(items, next)
            pageNumber = next
        }
        KavitaShelfPage(nextPage = pageNumber)
    }

    suspend fun readingLists(connectionId: String, page: Int): KavitaShelfPage<KavitaReadingList> =
        withContext(ConnectionScope.asContextElement(connectionId)) {
            val response = api.kavitaReadingLists(
                includePromoted = true,
                sortByLastModified = false,
                pageNumber = page,
                pageSize = READING_LIST_PAGE_SIZE,
            )
            val lists = response.bodyOrThrow("reading lists")
            KavitaShelfPage(
                items = lists.filter { it.id > 0 }.map { list ->
                    KavitaReadingList(
                        connectionId = connectionId,
                        id = list.id,
                        title = list.title?.trim().orEmpty().ifEmpty { "Reading list" },
                        itemCount = list.itemCount,
                        summary = list.summary?.trim()?.takeIf(String::isNotEmpty),
                    )
                },
                nextPage = kavitaNextPage(response.headers()[PAGINATION_HEADER], page, lists.size, READING_LIST_PAGE_SIZE),
            )
        }

    suspend fun readingListEntries(
        connection: ProviderConnection,
        list: KavitaReadingList,
        excludedLibraryIds: Set<String>,
    ): List<KavitaReadingListEntry> =
        withContext(ConnectionScope.asContextElement(list.connectionId)) {
            val items = api.kavitaReadingListItems(list.id).bodyOrThrow("reading list")
                .filterNot { kavitaLibraryExcluded(connection.id, it.libraryId, excludedLibraryIds) }
            val seriesIds = items.map { it.seriesId }.distinct()
            val cached = cachedBooks(connection.id, excludedLibraryIds).associateBy(Book::id)
            val initialAliases = aliases.pin(connection.id, seriesIds.associateWith { null })
            val missing = items.filter { it.bookId(initialAliases) !in cached }.map { it.seriesId }.distinct()
            val resolved = resolveIssues(connection, missing.associateWith { null }, excludedLibraryIds)
            val legacyChapters = aliases.pin(connection.id, seriesIds.associateWith { null })
            kavitaReadingListEntries(items, cached + resolved.associateBy(Book::id), legacyChapters)
        }

    private suspend fun resolveIssues(
        connection: ProviderConnection,
        series: Map<Int, KavitaSeriesDto?>,
        excludedLibraryIds: Set<String>,
    ): List<Book> {
        if (series.isEmpty()) return emptyList()
        val libraryTypes = api.kavitaLibraries().takeIf { it.isSuccessful }?.body().orEmpty().associate { it.id to it.type }
        return series.entries.chunked(4).flatMap { group ->
            coroutineScope {
                group.map { (id, known) ->
                    async {
                        val item = known ?: api.kavitaSeriesDetail(id).also {
                            if (it.code() == 404) return@async emptyList()
                        }.bodyOrThrow("series")
                        val libraryId = item.libraryId
                        if (libraryId != null && kavitaLibraryExcluded(connection.id, libraryId, excludedLibraryIds)) {
                            return@async emptyList()
                        }
                        val volumes = api.kavitaVolumes(id).also {
                            if (it.code() == 404) return@async emptyList()
                        }.bodyOrThrow("volumes")
                        val pin = aliases.pin(connection.id, mapOf(id to kavitaLegacyChapterCandidate(volumes)))[id]
                        expandKavitaSeries(item, volumes, pin, connection.serverUrl, null, libraryTypes[libraryId]).map { book ->
                            book.copy(connectionId = connection.id, libraryId = book.libraryId?.let { "${connection.id}::$it" })
                        }
                    }
                }.awaitAll().flatten()
            }
        }
    }

    private suspend fun cachedBooks(connectionId: String, excludedLibraryIds: Set<String>): List<Book> =
        bookCache.getBySourceAndConnection(BookSource.KAVITA.name, connectionId)
            .map { it.toBook() }
            .filter { it.isVisibleLibraryBook(excludedLibraryIds) }

    private fun <T> Response<T>.bodyOrThrow(shelf: String): T {
        if (code() == 404 || code() == 405) throw KavitaShelfUnsupportedException()
        if (!isSuccessful) error("Kavita $shelf failed (HTTP ${code()})")
        return body() ?: error("Kavita $shelf returned no data")
    }
}

internal fun kavitaNextPage(paginationHeader: String?, page: Int, received: Int, pageSize: Int): Int? {
    if (received == 0) return null
    val totalPages = paginationHeader
        ?.let { runCatching { paginationJson.decodeFromString(KavitaPaginationDto.serializer(), it) }.getOrNull() }
        ?.totalPages
        ?.takeIf { it > 0 }
    val more = if (totalPages != null) page < totalPages else received >= pageSize
    return if (more) page + 1 else null
}

internal fun kavitaLibraryExcluded(connectionId: String, libraryId: Int, excludedLibraryIds: Set<String>): Boolean =
    excludedLibraryIds.any { excluded ->
        excluded.substringAfter("::") == libraryId.toString() &&
            ("::" !in excluded || excluded.substringBefore("::") == connectionId)
    }

internal fun kavitaWantToReadSeries(
    connectionId: String,
    series: List<KavitaSeriesDto>,
    cached: List<Book>,
): List<KavitaWantToReadSeries> {
    val issuesBySeries = cached.groupBy { kavitaBookRef(it.id)?.seriesId }
    return series.distinctBy(KavitaSeriesDto::id).mapNotNull { item ->
        val books = issuesBySeries[item.id].orEmpty().sortedWith(
            compareBy<Book> { it.comic?.section ?: ComicSection.ISSUES }
                .thenBy { it.comic?.volumeOrder ?: 0.0 }
                .thenBy { it.comic?.issueOrder ?: it.seriesNumber?.toDoubleOrNull() ?: Double.MAX_VALUE }
                .thenBy { it.title.lowercase() },
        )
        if (books.isEmpty()) return@mapNotNull null
        KavitaWantToReadSeries(
            connectionId = connectionId,
            seriesId = item.id,
            name = item.name?.trim().orEmpty().ifEmpty { books.first().seriesName ?: books.first().title },
            coverUrl = books.firstNotNullOfOrNull(Book::coverUrl),
            books = books,
        )
    }
}

internal fun kavitaReadingListEntries(
    items: List<KavitaReadingListItemDto>,
    cached: Map<String, Book>,
    legacyChapters: Map<Int, Int>,
): List<KavitaReadingListEntry> =
    items.sortedWith(compareBy(KavitaReadingListItemDto::order, KavitaReadingListItemDto::id)).map { item ->
        val book = cached[item.bookId(legacyChapters)]
        KavitaReadingListEntry(
            id = item.id,
            title = book?.title ?: listOfNotNull(
                item.seriesName?.trim()?.takeIf(String::isNotEmpty),
                listOf(item.title, item.chapterTitleName, item.chapterNumber?.let { "#$it" })
                    .firstOrNull { !it.isNullOrBlank() }?.trim(),
            ).joinToString(" · ").ifEmpty { "Untitled" },
            book = book,
        )
    }

private fun KavitaReadingListItemDto.bookId(legacyChapters: Map<Int, Int>): String =
    if (legacyChapters[seriesId] == chapterId) seriesId.toString() else kavitaIssueBookId(seriesId, volumeId, chapterId)
