package com.enve.envelibrary.spoken

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.util.runSuspendCatching
import com.enve.envelibrary.EnveLibraryEndpoints
import com.enve.envelibrary.enveHttpMessage
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Query
import javax.inject.Inject
import javax.inject.Singleton

internal interface EnveSpokenApi {
    @GET("api/v1/enve/spoken")
    suspend fun spoken(
        @Query("book") book: Int,
        @Query("q") phrase: String,
        @Query("until") until: Long?,
        @Query("after") after: Long?,
    ): Response<EnveSpokenPage>
}

@Serializable
data class EnveSpokenItem(
    val id: Long,
    val book: Int,
    val title: String,
    val media: String,
    val version: String,
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

@Serializable
data class EnveSpokenPage(
    val items: List<EnveSpokenItem> = emptyList(),
    val next: Long? = null,
    val version: String? = null,
)

@Singleton
class EnveSpokenSearch @Inject constructor(
    retrofit: Retrofit,
    private val endpoints: EnveLibraryEndpoints,
) {
    private val api = retrofit.create(EnveSpokenApi::class.java)

    fun supports(book: Book): Boolean =
        book.source == BookSource.ENVE_LIBRARY && book.mediaType == AppMediaType.AUDIOBOOK &&
            book.connectionId != null && enveSpokenBookId(book.id) != null

    suspend fun search(book: Book, phrase: String, untilMs: Long?, after: Long?): Result<EnveSpokenPage> = runSuspendCatching {
        require(supports(book)) { "Find in audiobook is not available for this book" }
        val bookId = requireNotNull(enveSpokenBookId(book.id))
        val query = phrase.trim().take(MAX_PHRASE)
        require(query.length >= MIN_PHRASE) { "Enter at least $MIN_PHRASE characters" }
        val connectionId = requireNotNull(book.connectionId)
        val scope = ConnectionScope.getConnectionId()
        check(scope == null || scope == connectionId) { "Library connection changed" }
        withContext(ConnectionScope.asContextElement(connectionId)) {
            check(endpoints.currentConnection()?.let { it.id == connectionId && it.enabled } == true) {
                "Enve Library connection unavailable"
            }
            val response = api.spoken(bookId, query, untilMs?.coerceAtLeast(0L), after?.takeIf { it > 0L })
            when (response.code()) {
                401, 403 -> error("This account can't search this audiobook's narration")
                404 -> error("Enve Library has no narration text for this audiobook")
            }
            if (!response.isSuccessful) error(enveHttpMessage("Enve Library narration search failed", response))
            val page = response.body() ?: error("Enve Library returned an empty narration search")
            enveSpokenMatches(page, bookId, untilMs, after)
        }
    }

    private companion object {
        const val MIN_PHRASE = 2
        const val MAX_PHRASE = 200
    }
}

internal fun enveSpokenBookId(id: String): Int? = id.toIntOrNull()?.takeIf { it > 0 }

internal fun enveSpokenMatches(page: EnveSpokenPage, bookId: Int, untilMs: Long?, after: Long?): EnveSpokenPage {
    val items = page.items
        .filter { it.book == bookId && it.startMs >= 0L && it.endMs > it.startMs && it.text.isNotBlank() }
        .filter { untilMs == null || it.endMs <= untilMs }
        .filter { page.version == null || it.version == page.version }
        .distinctBy { it.id }
        .take(MAX_SPOKEN_ITEMS)
    val next = page.next?.takeIf { it > 0L && it != after && items.isNotEmpty() }
    return page.copy(items = items, next = next)
}

private const val MAX_SPOKEN_ITEMS = 200
