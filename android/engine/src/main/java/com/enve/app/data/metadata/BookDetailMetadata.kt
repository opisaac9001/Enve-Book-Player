package com.enve.app.data.metadata

import android.content.Context
import com.enve.app.data.remote.GrimmoryApi
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

class BookDetailMetadata @Inject constructor(
    @ApplicationContext context: Context,
    locations: ProfileStorageLocations,
    private val api: GrimmoryApi,
    private val archive: RemoteBookMetadata,
    private val search: MetadataSearchRepository,
) {
    private val directory = File(locations.cacheDirectory, "resolved-details")
    private val prefs = context.getSharedPreferences("book-details-" + locations.profileId, Context.MODE_PRIVATE)
    val canEnable = locations.profileId == DEFAULT_ADULT_PROFILE_ID
    var enabled: Boolean
        get() = canEnable && prefs.getBoolean("automatic", false)
        set(value) { if (canEnable) prefs.edit().putBoolean("automatic", value).apply() }

    private fun file(book: Book) = File(directory, detailCacheKey(book))

    internal suspend fun cached(book: Book): ResolvedDetails? = withContext(Dispatchers.IO) {
        if (!book.supportsBookDetails()) return@withContext null
        val file = file(book)
        if (!file.isFile || System.currentTimeMillis() - file.lastModified() !in 0L until 86_400_000L) return@withContext null
        runCatching { Json.decodeFromString<ResolvedDetails>(file.readText()) }.getOrNull()
    }

    internal suspend fun resolve(seed: Book, detail: Book): Book = withContext(Dispatchers.IO) {
        if (!detail.supportsBookDetails()) return@withContext archive.enrich(detail)
        val cached = cached(seed)
        val base = cached?.source?.applyTo(detail) ?: detail
        val connection = seed.connectionId
        val embedded = if (base.source == BookSource.GRIMMORY && connection != null &&
            base.mediaType == AppMediaType.EBOOK && (base.author.isUnknown() || !base.description.hasDescription()) &&
            base.primaryFileType?.lowercase() in setOf(null, "epub", "kepub")
        ) {
            withTimeoutOrNull(6_000) {
                withContext(ConnectionScope.asContextElement(connection)) { api.embeddedDetails(base) }
            } ?: base
        } else base
        val result = archive.enrich(embedded)
        val external = if (enabled && result.hasGaps()) {
            cached?.external ?: withTimeoutOrNull(10_000) { runSuspendCatching { lookup(result) }.getOrNull() }
        } else null
        ensureActive()
        val resolved = ResolvedDetails(DetailFields.from(result), external.takeIf { enabled })
        if (resolved != cached && (result != seed || resolved.external != null)) {
            runCatching { file(seed).writeAtomically(Json.encodeToString(resolved).toByteArray()) }
        }
        resolved.applyTo(result, enabled)
    }

    private suspend fun lookup(book: Book): DetailFields? {
        val isbn = book.isbn13.normalizedIsbn()
        if (isbn == null && (book.author.isUnknown() || book.title.isBlank())) return null
        val query = isbn ?: search.defaultQuery(book)
        val matches = search.search(book.copy(mediaType = AppMediaType.EBOOK), query)
        coroutineContext.ensureActive()
        val match = matches.firstOrNull { it.matches(book) } ?: return null
        val full = search.enrichSelectedCandidate(match)
        val cover = full.coverUrl?.toHttpUrlOrNull()?.takeIf {
            it.host in setOf("books.google.com", "books.googleusercontent.com", "covers.openlibrary.org")
        }?.newBuilder()?.scheme("https")?.build()?.toString()
        return DetailFields(
            full.author ?: full.authors.firstOrNull(), full.description, full.publisher,
            full.publishedDate ?: full.publishedYear?.toString(), full.categories, cover = cover,
        )
    }
}

private fun Book.supportsBookDetails() = mediaType != AppMediaType.PODCAST && comic == null &&
    primaryFileType?.lowercase() !in setOf("cbz", "cbr", "cb7")

private fun Book.hasGaps() = author.isUnknown() || !description.hasDescription() ||
    publishedDate.isNullOrBlank() || categories.isEmpty() || coverUrl.isNullOrBlank()

internal fun detailCacheKey(book: Book) = listOf(
    book.uniqueKey, book.source.name, book.libraryId, book.mediaType.name, book.title, book.author, book.isbn13,
).joinToString("\u0000") { it.orEmpty() }.encodeUtf8().sha256().hex()

private fun String?.normalizedIsbn() = this?.uppercase()?.filterNot { it == '-' || it.isWhitespace() }
    ?.takeIf { it.matches(Regex("[0-9]{9}[0-9X]|[0-9]{13}")) }

internal fun MetadataMatchCandidate.matches(book: Book): Boolean {
    book.isbn13.normalizedIsbn()?.let { return it == isbn.normalizedIsbn() }
    fun key(text: String?) = text.orEmpty().lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    return !book.author.isUnknown() && key(book.title).isNotEmpty() && key(title) == key(book.title) &&
        key(book.author).isNotEmpty() && (authors + listOfNotNull(author)).any { key(it) == key(book.author) }
}

@Serializable
internal data class ResolvedDetails(val source: DetailFields, val external: DetailFields?) {
    fun applyTo(book: Book, enabled: Boolean): Book {
        val local = source.applyTo(book)
        return if (enabled) external?.applyTo(local) ?: local else local
    }
}

@Serializable
internal data class DetailFields(
    val author: String?,
    val description: String?,
    val publisher: String?,
    val date: String?,
    val genres: List<String>,
    val series: String? = null,
    val number: String? = null,
    val cover: String? = null,
) {
    fun applyTo(book: Book): Book = book.copy(
        author = book.author?.takeUnless { it.isUnknown() } ?: author ?: book.author,
        description = book.description?.takeIf { it.hasDescription() } ?: description ?: book.description,
        publisher = book.publisher ?: publisher,
        publishedDate = book.publishedDate?.takeIf { it.isNotBlank() } ?: date,
        categories = book.categories.ifEmpty { genres },
        seriesName = book.seriesName ?: series,
        seriesNumber = book.seriesNumber ?: number.takeIf { book.seriesName == null || book.seriesName == series },
        coverUrl = book.coverUrl?.takeIf { it.isNotBlank() } ?: cover,
    )

    companion object {
        fun from(book: Book) = DetailFields(
            book.author, book.description, book.publisher, book.publishedDate, book.categories, book.seriesName, book.seriesNumber,
        )
    }
}
