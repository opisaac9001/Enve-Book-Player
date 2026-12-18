package com.enve.app.data.hardcover

import com.enve.core.data.util.optArray
import com.enve.core.data.util.optDouble
import com.enve.core.data.util.optInt
import com.enve.core.data.util.optNonBlankString
import com.enve.core.data.util.optObject
import com.enve.core.data.util.optString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.roundToInt

@Serializable
data class HardcoverTransferRead(
    val id: Int,
    val started: String? = null,
    val finished: String? = null,
)

@Serializable
data class HardcoverTransferBook(
    val id: Int,
    val title: String,
    val userBookId: Int? = null,
    val slug: String? = null,
    val author: String? = null,
    val series: String? = null,
    val seriesNumber: Double? = null,
    val narrator: String? = null,
    val editionId: Int? = null,
    val isbn: String? = null,
    val asin: String? = null,
    val pages: Int? = null,
    val seconds: Int? = null,
    val status: Int? = null,
    val rating: Double? = null,
    val progress: Double? = null,
    val review: String? = null,
    val updatedAt: String? = null,
    val reads: List<HardcoverTransferRead> = emptyList(),
    val lists: List<String> = emptyList(),
    val cover: String? = null,
)

internal const val HARDCOVER_TRANSFER_PAGE = 50
internal const val HARDCOVER_PRIVATE_PRIVACY_SETTING = 3
internal val HARDCOVER_TRANSFER_STATUSES = 1..6
internal const val HARDCOVER_TRANSFER_USER_BOOK_RESULT = "id user_id book_id status_id rating review_markdown privacy_setting_id"
internal const val HARDCOVER_TRANSFER_READ_RESULT = "id user_book_id edition_id progress_pages progress_seconds finished_at"

private const val TRANSFER_EDITION = "id book_id pages audio_seconds isbn_10 isbn_13 asin cached_contributors image { url }"
private const val TRANSFER_BOOK = "id title slug cached_contributors image { url } featured_book_series { position series { name } }"

internal class HardcoverTransferCollection(
    val root: String,
    private val fields: String,
    val child: String,
    private val childFields: String,
    private val bookFilter: String,
    private val childBookFilter: String?,
) {
    fun pageQuery(bookId: Int?): String {
        val where = if (bookId != null) "where: $bookFilter, " else ""
        val childWhere = if (bookId != null && childBookFilter != null) "where: $childBookFilter, " else ""
        val bookVariable = if (bookId != null) ", ${'$'}bookId: Int!" else ""
        return """
            query HardcoverTransferPage(${'$'}limit: Int!, ${'$'}offset: Int!$bookVariable) {
                me {
                    id
                    $root(${where}order_by: {id: asc}, limit: ${'$'}limit, offset: ${'$'}offset) {
                        $fields
                        $child(${childWhere}order_by: {id: asc}, limit: ${'$'}limit) { $childFields }
                    }
                }
            }
        """.trimIndent()
    }

    fun pageVariables(offset: Int, bookId: Int?): JsonObject = buildJsonObject {
        put("limit", HARDCOVER_TRANSFER_PAGE)
        put("offset", offset)
        bookId?.let { put("bookId", it) }
    }

    fun overflowQuery(bookId: Int?): String {
        val filtered = bookId != null && childBookFilter != null
        val childWhere = if (filtered) "where: $childBookFilter, " else ""
        val bookVariable = if (filtered) ", ${'$'}bookId: Int!" else ""
        return """
            query HardcoverTransferOverflow(${'$'}ids: [Int!]!, ${'$'}limit: Int!, ${'$'}offset: Int!$bookVariable) {
                me {
                    id
                    $root(where: {id: {_in: ${'$'}ids}}, order_by: {id: asc}) {
                        id
                        $child(${childWhere}order_by: {id: asc}, limit: ${'$'}limit, offset: ${'$'}offset) { $childFields }
                    }
                }
            }
        """.trimIndent()
    }

    fun overflowVariables(ids: List<Int>, offset: Int, bookId: Int?): JsonObject = buildJsonObject {
        put("ids", JsonArray(ids.map { JsonPrimitive(it) }))
        put("limit", HARDCOVER_TRANSFER_PAGE)
        put("offset", offset)
        if (childBookFilter != null) bookId?.let { put("bookId", it) }
    }
}

internal val hardcoverTransferUserBooks = HardcoverTransferCollection(
    root = "user_books",
    fields = "id book_id status_id rating review_markdown review_raw updated_at edition { $TRANSFER_EDITION } book { $TRANSFER_BOOK }",
    child = "user_book_reads",
    childFields = "id started_at finished_at progress_pages progress_seconds edition { $TRANSFER_EDITION }",
    bookFilter = "{book_id: {_eq: \$bookId}}",
    childBookFilter = null,
)

internal val hardcoverTransferLists = HardcoverTransferCollection(
    root = "lists",
    fields = "id name",
    child = "list_books",
    childFields = "id book_id edition { $TRANSFER_EDITION } book { $TRANSFER_BOOK }",
    bookFilter = "{list_books: {book_id: {_eq: \$bookId}}}",
    childBookFilter = "{book_id: {_eq: \$bookId}}",
)

internal fun JsonObject.hardcoverTransferId(): Int = optInt("id") ?: throw HardcoverException("Hardcover row id missing.")

internal fun hardcoverTransferContributors(element: JsonElement?, narrators: Boolean): String? =
    (element as? JsonArray).orEmpty()
        .mapNotNull { it as? JsonObject }
        .filter { contributor ->
            val role = contributor.optNonBlankString("contribution")
            if (narrators) role.equals("Narrator", ignoreCase = true) else role == null || role.equals("Author", ignoreCase = true)
        }
        .mapNotNull { it.optObject("author")?.optNonBlankString("name") ?: it.optNonBlankString("name") }
        .distinct()
        .joinToString(", ")
        .takeIf { it.isNotEmpty() }

internal fun hardcoverTransferProgress(read: JsonObject?, selectedEdition: JsonObject?): Double? {
    read ?: return null
    if (read.optString("finished_at") != null) return 1.0
    val edition = read.optObject("edition") ?: selectedEdition
    val seconds = read.optInt("progress_seconds")
    val audioSeconds = edition?.optInt("audio_seconds")?.takeIf { it > 0 }
    if (seconds != null && audioSeconds != null) return (seconds.toDouble() / audioSeconds).coerceIn(0.0, 1.0)
    val pages = read.optInt("progress_pages")
    val totalPages = edition?.optInt("pages")?.takeIf { it > 0 }
    if (pages != null && totalPages != null) return (pages.toDouble() / totalPages).coerceIn(0.0, 1.0)
    return null
}

private fun hardcoverTransferCatalogBook(book: JsonObject, edition: JsonObject?, lists: List<String>): HardcoverTransferBook? {
    val series = book.optObject("featured_book_series")
    return HardcoverTransferBook(
        id = book.optInt("id") ?: return null,
        title = book.optNonBlankString("title") ?: return null,
        slug = book.optNonBlankString("slug"),
        author = hardcoverTransferContributors(book["cached_contributors"], narrators = false)
            ?: hardcoverTransferContributors(edition?.get("cached_contributors"), narrators = false),
        series = series?.optObject("series")?.optNonBlankString("name"),
        seriesNumber = series?.optDouble("position"),
        narrator = hardcoverTransferContributors(edition?.get("cached_contributors"), narrators = true)
            ?: hardcoverTransferContributors(book["cached_contributors"], narrators = true),
        editionId = edition?.optInt("id"),
        isbn = edition?.optNonBlankString("isbn_13") ?: edition?.optNonBlankString("isbn_10"),
        asin = edition?.optNonBlankString("asin"),
        pages = edition?.optInt("pages"),
        seconds = edition?.optInt("audio_seconds"),
        lists = lists,
        cover = edition?.optObject("image")?.optNonBlankString("url") ?: book.optObject("image")?.optNonBlankString("url"),
    )
}

private fun hardcoverTransferShelvedBook(row: JsonObject, lists: List<String>): HardcoverTransferBook? {
    val reads = row.optArray("user_book_reads").orEmpty().mapNotNull { it as? JsonObject }.sortedBy { it.optInt("id") }
    val newest = reads.lastOrNull()
    val edition = row.optObject("edition") ?: newest?.optObject("edition")
    val book = hardcoverTransferCatalogBook(row.optObject("book") ?: return null, edition, lists) ?: return null
    return book.copy(
        userBookId = row.optInt("id") ?: return null,
        status = row.optInt("status_id"),
        rating = row.optDouble("rating"),
        progress = hardcoverTransferProgress(newest, edition),
        review = row.optNonBlankString("review_markdown") ?: row.optNonBlankString("review_raw"),
        updatedAt = row.optNonBlankString("updated_at"),
        reads = reads.mapNotNull { read ->
            HardcoverTransferRead(
                id = read.optInt("id") ?: return@mapNotNull null,
                started = read.optNonBlankString("started_at"),
                finished = read.optNonBlankString("finished_at"),
            )
        },
    )
}

internal fun hardcoverTransferBooks(userBooks: List<JsonObject>, lists: List<JsonObject>): List<HardcoverTransferBook> {
    val listNames = LinkedHashMap<Int, MutableList<String>>()
    val listEntries = LinkedHashMap<Int, JsonObject>()
    lists.sortedBy { it.optInt("id") }.forEach { list ->
        val name = list.optNonBlankString("name") ?: return@forEach
        list.optArray("list_books").orEmpty().mapNotNull { it as? JsonObject }.sortedBy { it.optInt("id") }.forEach { entry ->
            val bookId = entry.optInt("book_id") ?: entry.optObject("book")?.optInt("id") ?: return@forEach
            val names = listNames.getOrPut(bookId) { mutableListOf() }
            if (name !in names) names += name
            listEntries.putIfAbsent(bookId, entry)
        }
    }
    val shelved = userBooks.sortedBy { it.optInt("id") }.mapNotNull { row ->
        val bookId = row.optInt("book_id") ?: row.optObject("book")?.optInt("id")
        hardcoverTransferShelvedBook(row, bookId?.let { listNames[it] }.orEmpty())
    }.distinctBy { it.id }
    val shelvedIds = shelved.mapTo(HashSet()) { it.id }
    val listOnly = listEntries.filterKeys { it !in shelvedIds }.mapNotNull { (bookId, entry) ->
        hardcoverTransferCatalogBook(entry.optObject("book") ?: return@mapNotNull null, entry.optObject("edition"), listNames[bookId].orEmpty())
    }
    return shelved + listOnly
}

internal fun hardcoverTransferUserBookResult(data: JsonObject, field: String, userId: Int, userBookId: Int?): JsonObject {
    val result = hardcoverMutationResult(data, field)
    val row = result.optObject("user_book") ?: throw HardcoverException("Hardcover did not confirm the library change.")
    val confirmed = row.optInt("id") == result.optInt("id") &&
        (userBookId == null || row.optInt("id") == userBookId) &&
        row.optInt("user_id") == userId
    if (!confirmed) throw HardcoverException("Hardcover did not confirm the library change.")
    return row
}

internal fun hardcoverTransferRatingConfirmed(row: JsonObject, rating: Double): Boolean =
    row.optDouble("rating")?.let { abs(it - rating) < 0.001 } == true

internal data class HardcoverTransferProgressWrite(
    val userBookId: Int,
    val readId: Int?,
    val editionId: Int,
    val pages: Int?,
    val seconds: Int?,
)

internal fun hardcoverTransferProgressWrite(
    bookId: Int,
    editionId: Int,
    progress: Double,
    userBook: JsonObject?,
    edition: JsonObject?,
): HardcoverTransferProgressWrite {
    if (!progress.isFinite() || progress !in 0.0..1.0) throw HardcoverException("Progress must be between 0 and 1.")
    if (edition == null || edition.optInt("id") != editionId || edition.optInt("book_id") != bookId) {
        throw HardcoverMatchRequiredException("That Hardcover edition doesn't belong to this book.")
    }
    userBook ?: throw HardcoverException("Add this book to a Hardcover shelf before transferring progress.")
    val userBookId = userBook.hardcoverTransferId()
    if (userBook.optInt("edition_id")?.let { it != editionId } == true) {
        throw HardcoverMatchRequiredException("Hardcover has a different edition selected for this book.")
    }
    val read = userBook.optArray("user_book_reads")?.firstOrNull()?.jsonObject
    if (userBook.optInt("status_id") == 3 || read?.optString("finished_at") != null) {
        throw HardcoverException("Hardcover already has this read completed. Progress was not changed.")
    }
    if (read?.optInt("edition_id")?.let { it != editionId } == true) {
        throw HardcoverMatchRequiredException("The current Hardcover read uses a different edition.")
    }
    val audioSeconds = edition.optInt("audio_seconds")?.takeIf { it > 0 }
    val pages = edition.optInt("pages")?.takeIf { it > 0 }
    if (audioSeconds == null && pages == null) throw HardcoverMatchRequiredException("That Hardcover edition has no length.")
    return HardcoverTransferProgressWrite(
        userBookId = userBookId,
        readId = read?.hardcoverTransferId(),
        editionId = editionId,
        pages = if (audioSeconds == null) pages?.let { (it * progress).roundToInt() } else null,
        seconds = audioSeconds?.let { (it * progress).roundToInt() },
    )
}

internal fun hardcoverTransferReadConfirmed(data: JsonObject, field: String, write: HardcoverTransferProgressWrite) {
    val result = hardcoverMutationResult(data, field)
    val read = result.optObject("user_book_read") ?: throw HardcoverException("Hardcover did not confirm the progress.")
    val confirmed = read.optInt("id") == result.optInt("id") &&
        (write.readId == null || read.optInt("id") == write.readId) &&
        read.optInt("user_book_id") == write.userBookId &&
        read.optInt("edition_id") == write.editionId &&
        (write.pages == null || read.optInt("progress_pages") == write.pages) &&
        (write.seconds == null || read.optInt("progress_seconds") == write.seconds) &&
        read.optString("finished_at") == null
    if (!confirmed) throw HardcoverException("Hardcover did not confirm the progress.")
}
