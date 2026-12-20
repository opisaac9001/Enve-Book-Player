package com.enve.core.data.provider

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource

enum class RemoteCatalogSort { TITLE, RECENTLY_ADDED }
enum class RemoteCatalogStatus { ALL, IN_PROGRESS, UNREAD, LISTENING, READING, FINISHED }
enum class RemoteCatalogFacet(val wireName: String) { AUTHOR("author"), NARRATOR("narrator"), SERIES("series") }

data class RemoteCatalogFacetValues(
    val values: List<String> = emptyList(),
    val hasMore: Boolean = false,
    val nextCursor: String? = null,
)

data class RemoteCatalogRequest(
    val search: String = "",
    val mediaType: AppMediaType? = null,
    val sort: RemoteCatalogSort = RemoteCatalogSort.TITLE,
    val genres: Set<String> = emptySet(),
    val languages: Set<String> = emptySet(),
    val authors: Set<String> = emptySet(),
    val narrators: Set<String> = emptySet(),
    val seriesNames: Set<String> = emptySet(),
    val status: RemoteCatalogStatus = RemoteCatalogStatus.ALL,
    val groupBySeries: Boolean = false,
)

data class RemoteCatalogPage(val books: List<Book>, val nextCursor: String?, val startsOver: Boolean = false)

data class RemoteCatalogFilterOptions(
    val genres: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val hasMore: Boolean = false,
)

interface RemoteCatalogBrowsingProvider {
    val source: BookSource
    suspend fun fetchRemoteCatalogBookCount(): Int = throw UnsupportedOperationException("Server book totals are unavailable")
    suspend fun fetchRemoteCatalogFacetValues(
        libraryId: String,
        mediaType: AppMediaType?,
        facet: RemoteCatalogFacet,
        search: String,
        cursor: String? = null,
    ): RemoteCatalogFacetValues = throw UnsupportedOperationException("Server name filters are unavailable")
    suspend fun fetchRemoteCatalogDetail(book: Book): Book
    suspend fun fetchRemoteCatalogPage(libraryId: String, request: RemoteCatalogRequest, cursor: String?, limit: Int = 50): RemoteCatalogPage
    suspend fun fetchRemoteCatalogFilterOptions(libraryId: String, mediaType: AppMediaType?, search: String): RemoteCatalogFilterOptions
}
