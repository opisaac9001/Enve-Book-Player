package com.enve.envelibrary

import com.enve.core.data.model.Book
import com.enve.core.data.util.runSuspendCatching
import com.enve.envelibrary.dto.EnveBooksPageDto
import com.enve.envelibrary.dto.EnvePaginationRequest
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

internal interface EnveShelfApi {
    @GET("api/v1/collections")
    suspend fun collections(): Response<List<EnveLibraryShelf>>

    @GET("api/v1/collections/{id}/books")
    suspend fun collection(
        @Path("id") id: Int, @Query("page") page: Int, @Query("size") size: Int, @Query("q") query: String?,
    ): Response<EnveBooksPageDto>

    @GET("api/v1/smart-scopes")
    suspend fun smartShelves(): Response<List<EnveLibraryShelf>>

    @POST("api/v1/smart-scopes/{id}/books/query")
    suspend fun smartShelf(@Path("id") id: Int, @Body request: ShelfQuery): Response<EnveBooksPageDto>
}

@Serializable
data class EnveLibraryShelf(
    val id: Int,
    val name: String,
    val icon: String? = null,
    val bookCount: Int? = null,
    val displayOrder: Int = 0,
    val isOwner: Boolean = false,
)

data class EnveShelfPage(val items: List<Book>, val total: Int, val page: Int, val size: Int)

@Serializable
internal data class ShelfQuery(val pagination: EnvePaginationRequest, val q: String? = null)

@Singleton
class EnveLibraryShelves @Inject constructor(retrofit: Retrofit, private val endpoints: EnveLibraryEndpoints) {
    private val api = retrofit.create(EnveShelfApi::class.java)

    suspend fun collections(): Result<List<EnveLibraryShelf>> = runSuspendCatching { api.collections().shelfBody() }

    suspend fun smartShelves(): Result<List<EnveLibraryShelf>> = runSuspendCatching { api.smartShelves().shelfBody() }

    suspend fun collection(id: Int, page: Int, size: Int, query: String?): Result<EnveShelfPage> =
        page { api.collection(id, page, size, query) }

    suspend fun smartShelf(id: Int, page: Int, query: String): Result<EnveShelfPage> =
        page { api.smartShelf(id, ShelfQuery(EnvePaginationRequest(page, 60), query.trim().ifBlank { null })) }

    private suspend fun page(load: suspend () -> Response<EnveBooksPageDto>): Result<EnveShelfPage> = runSuspendCatching {
        val connection = requireNotNull(endpoints.currentConnection())
        val base = endpoints.apiBaseUrl()
        val page = load().shelfBody()
        check(endpoints.currentConnection() == connection) { "Library connection changed" }
        EnveShelfPage(page.items.map { it.toBook(connection, null, base) }, page.total, page.page, page.size)
    }
}

private fun <T : Any> Response<T>.shelfBody(): T {
    if (!isSuccessful) throw IOException(enveHttpMessage("Could not load the shelf", this))
    return requireNotNull(body()) { "Enve Library returned an empty shelf response" }
}
