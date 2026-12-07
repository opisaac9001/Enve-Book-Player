package com.enve.engine.library

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.core.data.provider.RemoteCatalogFilterOptions
import com.enve.core.data.provider.RemoteCatalogFacetValues

data class RemoteLibraryRequest(
    val catalog: RemoteCatalogRequest = RemoteCatalogRequest(),
    val source: BookSource? = null,
    val libraryId: String? = null,
    val connectionId: String? = null,
    val excludedLibraryIds: Set<String> = emptySet(),
)

data class RemoteLibraryPage(
    val books: List<Book> = emptyList(),
    val nextCursors: Map<String, String> = emptyMap(),
    val replacedLibraryIds: Set<String> = emptySet(),
    val failedLibraryIds: Set<String> = emptySet(),
    val restartedLibraryIds: Set<String> = emptySet(),
    val offline: Boolean = false,
    val error: String? = null,
)

data class RemoteLibraryFilterOptions(
    val options: RemoteCatalogFilterOptions = RemoteCatalogFilterOptions(),
    val error: String? = null,
)

data class RemoteLibraryFacetValues(
    val options: RemoteCatalogFacetValues = RemoteCatalogFacetValues(),
    val error: String? = null,
    val nextCursors: Map<String, String> = emptyMap(),
    val failedLibraryIds: Set<String> = emptySet(),
)
