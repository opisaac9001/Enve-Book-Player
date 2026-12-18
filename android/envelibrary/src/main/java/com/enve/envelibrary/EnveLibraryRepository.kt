package com.enve.envelibrary

import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveBookDetailDto
import com.enve.envelibrary.dto.EnveBooksPageRequest
import com.enve.envelibrary.dto.EnvePaginationRequest
import com.enve.envelibrary.dto.EnveSort
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.model.Book
import com.enve.core.data.model.Library
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.ProviderEbookResource
import com.enve.core.data.util.runSuspendCatching
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EnveLibraryRepository @Inject constructor(
    private val api: EnveLibraryApi,
    private val endpoints: EnveLibraryEndpoints,
    private val serverSync: ProfileServerSyncStore,
) {
    suspend fun getLibraries(): Result<List<Library>> = runSuspendCatching {
        val response = api.libraries()
        if (!response.isSuccessful) error(enveHttpMessage("Enve Library libraries failed", response))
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
        val connection = currentConnection()
        val base = endpoints.apiBaseUrl()
        val libId = libraryId?.toIntOrNull()
            ?: getLibraries().getOrThrow().firstOrNull()?.id?.toIntOrNull()
            ?: return@runSuspendCatching emptyList()
        api.libraryBookCards(libId, page, size)
            .map { it.toBook(connection, libId.toString(), base) }
    }

    suspend fun getRecentlyAdded(limit: Int = 20): Result<List<Book>> = runSuspendCatching {
        val connection = currentConnection()
        val base = endpoints.apiBaseUrl()
        val finalLimit = limit.coerceIn(1, ENVE_SERVER_PAGE_SIZE)
        getLibraries().getOrThrow().flatMap { library ->
            val id = library.id.toIntOrNull() ?: return@flatMap emptyList()
            val response = api.books(
                id,
                EnveBooksPageRequest(
                    pagination = EnvePaginationRequest(page = 0, size = finalLimit),
                    sort = listOf(EnveSort("addedAt", "desc")),
                ),
            )
            if (!response.isSuccessful) error(enveHttpMessage("Enve Library recent books failed", response))
            response.body()?.items.orEmpty().map { it.toBook(connection, library.id, base) }
        }.sortedByDescending { it.addedOn }.take(finalLimit)
    }

    suspend fun getBook(bookId: String, fallbackLibraryId: String?): Result<Book> = runSuspendCatching {
        val id = bookId.toIntOrNull() ?: error("Invalid book id")
        bookDetail(id).toBook(currentConnection(), fallbackLibraryId, endpoints.apiBaseUrl())
    }

    suspend fun getEbookResource(bookId: String): ProviderEbookResource? {
        val id = bookId.toIntOrNull() ?: return null
        val response = api.book(id)
        if (!response.isSuccessful) return null
        val file = response.body()?.files?.let(::preferredEnveEbook) ?: return null
        return enveEbookResource(endpoints.apiBaseUrl(), file)
    }

    suspend fun getEbookDownloadUrl(bookId: String): String? = getEbookResource(bookId)?.url

    suspend fun updateBookStatus(bookId: String, status: String): Result<Unit> = runSuspendCatching {
        if (!serverSync.isEnabled) return@runSuspendCatching
        val id = bookId.toIntOrNull() ?: error("Invalid book id")
        api.saveReadStatus(id, enveServerStatus(status))
    }

    suspend fun updatePersonalRating(bookId: String, rating: Int): Result<Unit> = runSuspendCatching {
        val id = bookId.toIntOrNull() ?: error("Invalid book id")
        api.savePersonalRating(id, rating)
    }

    suspend fun validateConnection(): Result<Boolean> = runSuspendCatching {
        api.me().isSuccessful
    }

    internal suspend fun resumeBook(id: Int): Result<Pair<Book, Int?>> = runSuspendCatching {
        val connection = currentConnection()
        val detail = bookDetail(id)
        check(detail.id == id && currentConnection() == connection) { "Library connection changed" }
        detail.toBook(connection, null, endpoints.apiBaseUrl()) to preferredEnveEbook(detail.files)?.id
    }

    private suspend fun bookDetail(id: Int): EnveBookDetailDto {
        val response = api.book(id)
        if (!response.isSuccessful) error(enveHttpMessage("Enve Library book detail failed", response))
        return response.body() ?: error("Enve Library returned an empty book detail")
    }

    private fun currentConnection(): ProviderConnection =
        endpoints.currentConnection() ?: error("No Enve Library server configured")
}
