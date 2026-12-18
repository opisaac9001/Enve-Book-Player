package com.enve.envelibrary.reading

import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AnnotationStyle
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.sync.AcceptedAnnotation
import com.enve.core.data.sync.AnnotationsPushResult
import com.enve.core.data.sync.RejectedAnnotation
import com.enve.core.data.util.runSuspendCatching
import com.enve.core.reader.enveReadiumLocator
import com.enve.core.reader.sanitizeReadiumLocator
import com.enve.envelibrary.EnveLibraryEndpoints
import com.enve.envelibrary.enveHttpMessage
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Query
import retrofit2.http.Url

internal interface EnveMarksApi {
    @GET suspend fun ebookMarks(@Url path: String, @Query("readerFileId") file: Int?): Response<List<EbookMark>>
    @GET suspend fun audioMarks(@Url path: String): Response<List<AudioMark>>
    @POST suspend fun createEbookMark(@Url path: String, @Body body: JsonObject): Response<EbookMark>
    @POST suspend fun createAudioMark(@Url path: String, @Body body: JsonObject): Response<AudioMark>
    @PATCH suspend fun update(@Url path: String, @Body body: JsonObject): Response<Unit>
    @DELETE suspend fun remove(@Url path: String): Response<Unit>
}

@Serializable
internal data class EbookMark(
    val id: Int,
    val title: String = "",
    val chapterTitle: String? = null,
    val text: String = "",
    val style: String = "",
    val color: String = "",
    val note: String? = null,
    val locator: JsonObject? = null,
    val page: Int? = null,
    val pageno: Int? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
)

@Serializable
internal data class AudioMark(
    val id: String,
    val bookId: Int,
    val positionMs: Long,
    val title: String,
    val chapterId: String? = null,
    val note: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
)

private val provider = BookSource.ENVE_LIBRARY.name.lowercase()
private const val AUDIO_PREFIX = "audio-bookmark:"
private const val BOOKMARK_PREFIX = "bookmark:"
private const val MARK_COLOR = "#F5921A"

@Singleton
class EnveLibraryMarks @Inject constructor(
    retrofit: Retrofit,
    private val endpoints: EnveLibraryEndpoints,
    private val reading: EnveLibraryReading,
) {
    private val api = retrofit.create(EnveMarksApi::class.java)

    suspend fun load(book: Book): Result<List<ReaderAnnotation>> = runSuspendCatching {
        inLibrary(book) { id ->
            val fileId = if (book.mediaType == AppMediaType.EBOOK || book.hasEbook) {
                requireNotNull(reading.edition(book.id, book.epubLocator)) { "The reading edition is unavailable." }.id
            } else null
            coroutineScope {
                val highlights = fileId?.let { file ->
                    async { api.ebookMarks("api/v1/books/$id/annotations", file).requireBody().mapNotNull { it.annotation(book, bookmark = false) } }
                }
                val bookmarks = fileId?.let { file ->
                    async { api.ebookMarks("api/v1/books/$id/bookmarks", file).requireBody().mapNotNull { it.annotation(book, bookmark = true) } }
                }
                val audio = if (book.hasAudio || book.mediaType == AppMediaType.AUDIOBOOK) {
                    async { api.audioMarks("api/v1/audiobooks/$id/bookmarks").requireBody().filter { it.bookId == id }.map { it.annotation(book) } }
                } else null
                highlights?.await().orEmpty() + bookmarks?.await().orEmpty() + audio?.await().orEmpty()
            }
        }
    }

    suspend fun push(book: Book, annotations: List<ReaderAnnotation>): Result<AnnotationsPushResult> = runSuspendCatching {
        inLibrary(book) { id ->
            val accepted = mutableListOf<AcceptedAnnotation>()
            val rejected = mutableListOf<RejectedAnnotation>()
            for (annotation in annotations) {
                try {
                    require(annotation.providerSource == provider) { "Reader mark belongs to another provider" }
                    val remote = annotation.serverId
                    val result = if (annotation.deletedAt != null) {
                        if (remote != null) deleteMark(id, remote)
                        remote
                    } else {
                        saveMark(id, book, annotation)
                    }
                    accepted += AcceptedAnnotation(annotation.id, result)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    rejected += RejectedAnnotation(annotation.id, failure.message ?: "Could not save the reader mark")
                }
            }
            AnnotationsPushResult(accepted = accepted, rejected = rejected)
        }
    }

    suspend fun delete(book: Book, mark: String): Result<Unit> = runSuspendCatching { inLibrary(book) { deleteMark(it, mark) } }

    private suspend fun saveMark(id: Int, book: Book, row: ReaderAnnotation): String {
        val kind = AnnotationKind.parse(row.kind)
        val media = AnnotationMedia.parse(row.media)
        val bookmark = kind == AnnotationKind.BOOKMARK
        val title = row.selectedText.ifBlank { row.chapterId.orEmpty() }.ifBlank { "Bookmark" }.take(300)
        val mainPath = when {
            media == AnnotationMedia.AUDIOBOOK && bookmark -> "api/v1/audiobooks/$id/bookmarks"
            media == AnnotationMedia.EPUB || media == AnnotationMedia.PDF -> "api/v1/books/$id/${if (bookmark) "bookmarks" else "annotations"}"
            else -> error("Unsupported reader mark")
        }
        val edit = buildJsonObject {
            put("note", row.note.take(4000))
            if (bookmark) put("title", title)
            else {
                put("color", row.colorHex.ifBlank { MARK_COLOR })
                put("style", row.wireStyle())
            }
        }
        val remoteId = row.serverId
        if (remoteId != null) {
            val path = markPath(id, remoteId)
            require(path.substringBeforeLast('/') == mainPath) { "Reader mark type changed" }
            api.update(path, edit).requireSuccess()
            return remoteId
        }
        if (media == AnnotationMedia.AUDIOBOOK) {
            val body = buildJsonObject {
                edit.forEach { (key, value) -> put(key, value) }
                put("clientId", UUID.nameUUIDFromBytes(row.id.toByteArray()).toString())
                put("positionMs", requireNotNull(row.audioPositionMs).coerceAtLeast(0))
            }
            val remote = api.createAudioMark(mainPath, body).requireBody()
            check(remote.bookId == id) { "Unexpected audiobook mark" }
            return "$AUDIO_PREFIX${remote.id}"
        }
        val fileId = readingFileID(row.locatorJson)
        val edition = reading.edition(book.id, if (fileId != null) row.locatorJson else book.epubLocator)
            ?: error("Open this edition online before saving the mark")
        val body = buildJsonObject {
            edit.forEach { (key, value) -> put(key, value) }
            put("bookFileId", edition.id)
            if (media == AnnotationMedia.PDF) put("page", requireNotNull(row.pdfPage) + 1)
            else put("locator", requireNotNull(enveReadiumLocator(row.locatorJson)) { "No Readium location for this mark" })
            if (!bookmark) {
                put("text", row.selectedText)
                row.chapterId?.takeIf { it.isNotBlank() }?.let { put("chapterTitle", it.take(500)) }
            }
        }
        val remote = api.createEbookMark(mainPath, body).requireBody()
        return if (bookmark) "$BOOKMARK_PREFIX${remote.id}" else remote.id.toString()
    }

    private suspend fun deleteMark(book: Int, mark: String) {
        val response = api.remove(markPath(book, mark))
        if (response.code() != 404) response.requireSuccess()
    }

    private suspend fun <T> inLibrary(book: Book, action: suspend (Int) -> T): T {
        require(book.source == BookSource.ENVE_LIBRARY)
        val scope = ConnectionScope.getConnectionId()
        val connectionId = book.connectionId ?: scope ?: error("Missing Enve Library connection")
        check(scope == null || scope == connectionId) { "Library connection changed" }
        val bookId = book.id.substringBefore("_ebook_").toIntOrNull()?.takeIf { it > 0 } ?: error("Invalid book ID")
        return withContext(ConnectionScope.asContextElement(connectionId)) {
            val connection = requireNotNull(endpoints.currentConnection()) { "Enve Library connection unavailable" }
            check(connection.enabled) { "Enve Library connection unavailable" }
            action(bookId).also { check(endpoints.currentConnection() == connection) { "Library connection changed" } }
        }
    }

    private fun markPath(book: Int, id: String): String = when {
        id.startsWith(AUDIO_PREFIX) -> {
            val key = id.removePrefix(AUDIO_PREFIX)
            require(key.matches(Regex("[A-Za-z0-9_-]{1,100}")))
            "api/v1/audiobooks/$book/bookmarks/$key"
        }
        id.startsWith(BOOKMARK_PREFIX) -> "api/v1/books/$book/bookmarks/${id.removePrefix(BOOKMARK_PREFIX).toInt()}"
        else -> "api/v1/books/$book/annotations/${id.toInt()}"
    }
}

private fun EbookMark.annotation(book: Book, bookmark: Boolean): ReaderAnnotation? {
    val location = locator?.let(::sanitizeReadiumLocator)?.toString()
    val pageIndex = (page ?: pageno)?.minus(1)?.coerceAtLeast(0)
    if (location == null && pageIndex == null) return null
    val serverId = if (bookmark) "$BOOKMARK_PREFIX$id" else id.toString()
    val created = readInstant(createdAt) ?: System.currentTimeMillis()
    return ReaderAnnotation(
        id = "$provider:$serverId",
        bookId = book.id,
        kind = if (bookmark) AnnotationKind.BOOKMARK.name else AnnotationKind.HIGHLIGHT.name,
        media = if (pageIndex != null) AnnotationMedia.PDF.name else AnnotationMedia.EPUB.name,
        style = if (bookmark) AnnotationStyle.NONE.name else AnnotationStyle.parse(style).name,
        colorHex = color.ifBlank { MARK_COLOR },
        chapterId = chapterTitle,
        locatorJson = location,
        pdfPage = pageIndex,
        selectedText = if (bookmark) title else text,
        note = note.orEmpty(),
        createdAt = created,
        updatedAt = readInstant(updatedAt) ?: created,
        serverId = serverId,
        providerSource = provider,
        syncDirty = false,
    )
}

private fun AudioMark.annotation(book: Book): ReaderAnnotation {
    val serverId = "$AUDIO_PREFIX$id"
    val created = readInstant(createdAt) ?: System.currentTimeMillis()
    return ReaderAnnotation(
        id = "$provider:$serverId",
        bookId = book.id,
        kind = AnnotationKind.BOOKMARK.name,
        media = AnnotationMedia.AUDIOBOOK.name,
        style = AnnotationStyle.NONE.name,
        colorHex = MARK_COLOR,
        chapterId = chapterId,
        audioPositionMs = positionMs,
        selectedText = title,
        note = note.orEmpty(),
        createdAt = created,
        updatedAt = readInstant(updatedAt) ?: created,
        serverId = serverId,
        providerSource = provider,
        syncDirty = false,
    )
}

private fun ReaderAnnotation.wireStyle(): String = when (AnnotationStyle.parse(style)) {
    AnnotationStyle.UNDERLINE -> "underline"
    AnnotationStyle.STRIKETHROUGH -> "strikethrough"
    AnnotationStyle.SQUIGGLY -> "squiggly"
    AnnotationStyle.HIGHLIGHT, AnnotationStyle.NONE -> "highlight"
}

private fun Response<*>.requireSuccess() {
    if (!isSuccessful) error(enveHttpMessage("Could not synchronize the reader mark", this))
}

private fun <T : Any> Response<T>.requireBody(): T {
    requireSuccess()
    return requireNotNull(body()) { "Enve Library returned an empty reader mark response" }
}
