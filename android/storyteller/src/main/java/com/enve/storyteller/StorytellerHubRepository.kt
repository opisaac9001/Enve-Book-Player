package com.enve.storyteller

import android.util.Log
import com.enve.storyteller.api.StorytellerApi
import com.enve.storyteller.dto.StorytellerAlignmentFacetsDto
import com.enve.storyteller.dto.StorytellerAlignmentReportDto
import com.enve.storyteller.dto.StorytellerBookDto
import com.enve.storyteller.dto.StorytellerCollectionDto
import com.enve.storyteller.dto.StorytellerReadaloudDto
import com.enve.storyteller.dto.StorytellerShelfDto
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Response
import javax.inject.Inject
import javax.inject.Singleton

enum class StorytellerProcessRestart(val value: String) {
    FULL("full"),
    TRANSCRIPTION("transcription"),
    SYNC("sync"),
}

@Singleton
class StorytellerHubRepository @Inject constructor(
    private val api: StorytellerApi,
    val uploader: StorytellerUploader,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun getAccess(): Result<StorytellerAccess> = hubResult { api.access() }

    suspend fun getCollections(): Result<List<StorytellerCollectionDto>> = hubResult {
        val response = api.getCollections()
        if (!response.isSuccessful) error(hubError("Storyteller collections", response))
        decodeLenientStorytellerArray<StorytellerCollectionDto>(
            json, response.body()?.string() ?: error("Storyteller collections response was empty"),
        ).values.filter { it.uuid.isNotBlank() && it.name.isNotBlank() }
    }

    private suspend fun collectionSnapshot(collection: StorytellerCollectionDto): StorytellerCollectionDto {
        val response = api.getCollection(collection.uuid)
        if (!response.isSuccessful) error(hubError("Storyteller collection", response))
        val current = response.body()
        check(current != null && current.uuid == collection.uuid && current.name == collection.name &&
            current.description == collection.description && current.isPublic == collection.isPublic &&
            current.isPublic != null
        ) { "The collection changed. Refresh before trying again." }
        return current
    }

    suspend fun saveCollection(
        userId: String,
        collection: StorytellerCollectionDto?,
        name: String,
        description: String,
        isPublic: Boolean,
    ): Result<Unit> = hubResult {
        val current = collection?.let { collectionSnapshot(it) }
        val body = collectionDetails(name, description, isPublic, userId, current).asJsonRequestBody()
        api.access().checkWrite(userId, create = current == null)
        val response = if (current == null) api.createCollection(body) else api.updateCollection(current.uuid, body)
        if (!response.isSuccessful) error(hubError("Saving the collection", response))
    }

    suspend fun deleteCollection(userId: String, collection: StorytellerCollectionDto): Result<Unit> = hubResult {
        collectionSnapshot(collection)
        api.access().checkWrite(userId)
        val response = api.deleteCollection(collection.uuid)
        if (!response.isSuccessful) error(hubError("Deleting the collection", response))
    }

    suspend fun changeMembership(
        userId: String,
        collection: StorytellerCollectionDto,
        bookId: String,
        add: Boolean,
    ): Result<Unit> = hubResult {
        collectionSnapshot(collection)
        val body = collectionMembership(collection.uuid, bookId).asJsonRequestBody()
        api.access().checkWrite(userId)
        val response = if (add) api.addCollectionBooks(body) else api.removeCollectionBooks(body)
        if (!response.isSuccessful) error(hubError("Updating collection books", response))
    }

    suspend fun saveBook(userId: String, book: StorytellerBookDto, edit: StorytellerBookEdit): Result<Unit> = hubResult {
        val response = api.getBook(book.uuid)
        if (!response.isSuccessful) error(hubError("Reading the book", response))
        val latest = response.body()
        check(latest != null && latest.uuid == book.uuid) { "Storyteller could not verify this book." }
        val changes = edit.changes(StorytellerBookEdit(book), StorytellerBookEdit(latest))
        val access = api.access()
        access.checkWrite(userId)
        check(access.editBooks) { "Storyteller no longer allows you to read this book." }
        val saved = api.updateBook(book.uuid, changes)
        if (!saved.isSuccessful) error(hubError("Saving book details", saved))
    }

    suspend fun getShelves(): Result<List<StorytellerShelfDto>> = hubResult {
        val response = api.getShelves()
        if (!response.isSuccessful) error(hubError("Storyteller shelves", response))
        val decoded = decodeLenientStorytellerArray<StorytellerShelfDto>(
            json = json,
            payload = response.body()?.string()?.takeIf { it.isNotBlank() } ?: "[]",
        )
        if (decoded.skippedCount > 0) {
            Log.w(TAG, "Storyteller shelves skipped ${decoded.skippedCount} malformed record(s)")
        }
        decoded.values.filter { it.uuid.isNotBlank() }
    }

    suspend fun createShelf(name: String, description: String?): Result<Unit> = hubResult {
        val response = api.createShelf(storytellerShelfBody(name, description).asJsonRequestBody())
        if (!response.isSuccessful) error(hubError("Storyteller shelf create", response))
    }

    suspend fun updateShelf(shelf: StorytellerShelfDto, name: String): Result<Unit> = hubResult {
        val body = storytellerShelfBody(
            name = name,
            description = shelf.description,
            icon = shelf.icon,
            color = shelf.color,
        )
        val response = api.updateShelf(shelf.uuid, body.asJsonRequestBody())
        if (!response.isSuccessful) error(hubError("Storyteller shelf update", response))
    }

    suspend fun deleteShelf(uuid: String): Result<Unit> = hubResult {
        val response = api.deleteShelf(uuid)
        if (!response.isSuccessful) error(hubError("Storyteller shelf delete", response))
    }

    suspend fun updateShelfBooks(uuid: String, bookIds: List<String>): Result<Unit> = hubResult {
        val response = api.updateShelf(uuid, storytellerShelfBooksBody(bookIds).asJsonRequestBody())
        if (!response.isSuccessful) error(hubError("Storyteller shelf books update", response))
    }

    suspend fun getAlignmentFacets(): Result<StorytellerAlignmentFacetsDto> = hubResult {
        val response = api.getAlignmentFacets()
        if (!response.isSuccessful) error(hubError("Storyteller alignment facets", response))
        response.body() ?: error("Storyteller alignment facets response was empty")
    }

    suspend fun getAlignmentReport(bookId: String): Result<StorytellerAlignmentReportDto> = hubResult {
        val response = api.getAlignmentReport(bookId)
        if (!response.isSuccessful) error(hubError("Storyteller alignment report", response))
        response.body() ?: error("Storyteller alignment report response was empty")
    }

    suspend fun getBooks(): Result<List<StorytellerBookDto>> = hubResult {
        val response = api.getBooks()
        if (!response.isSuccessful) error(hubError("Storyteller books", response))
        val decoded = decodeLenientStorytellerArray<StorytellerBookDto>(
            json = json,
            payload = response.body()?.string()?.takeIf { it.isNotBlank() } ?: "[]",
        )
        if (decoded.skippedCount > 0) {
            Log.w(TAG, "Storyteller books skipped ${decoded.skippedCount} malformed record(s)")
        }
        decoded.values.filter { it.uuid.isNotBlank() }
    }

    suspend fun startProcessing(bookId: String, restart: StorytellerProcessRestart?): Result<Unit> = hubResult {
        val response = api.startProcessing(bookId, restart?.value, "{}".toRequestBody(JSON_MEDIA_TYPE))
        if (!response.isSuccessful) {
            error(hubError("Storyteller processing request", response))
        }
    }

    suspend fun cancelProcessing(bookId: String): Result<Unit> = hubResult {
        val response = api.cancelProcessing(bookId)
        if (!response.isSuccessful) {
            error(hubError("Storyteller processing cancel", response))
        }
    }

    private suspend fun <T> hubResult(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    private fun hubError(prefix: String, response: Response<*>): String {
        val parts = mutableListOf("$prefix failed: HTTP ${response.code()}")
        when (response.code()) {
            403 -> parts += "your account is missing the required permission"
            404 -> parts += "the server does not offer this endpoint"
            409 -> parts += "the server rejected the request in its current state"
        }
        response.errorBody()?.string()?.let { raw ->
            runCatching { json.parseToJsonElement(raw).jsonObject["message"]?.jsonPrimitive?.content }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { parts += it }
        }
        return parts.joinToString(" · ")
    }

    private fun JsonObject.asJsonRequestBody(): RequestBody = toString().toRequestBody(JSON_MEDIA_TYPE)

    companion object {
        private const val TAG = "StorytellerHub"
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

internal fun storytellerShelfBody(
    name: String,
    description: String? = null,
    icon: String? = null,
    color: String? = null,
): JsonObject {
    val fields = buildMap {
        put("name", JsonPrimitive(name))
        description?.takeIf { it.isNotBlank() }?.let { put("description", JsonPrimitive(it)) }
        icon?.takeIf { it.isNotBlank() }?.let { put("icon", JsonPrimitive(it)) }
        color?.takeIf { it.isNotBlank() }?.let { put("color", JsonPrimitive(it)) }
    }
    return JsonObject(fields)
}

internal fun storytellerShelfBooksBody(bookIds: List<String>): JsonObject = JsonObject(
    mapOf("books" to JsonArray(bookIds.map(::JsonPrimitive))),
)

fun storytellerProcessCandidates(books: List<StorytellerBookDto>): List<StorytellerBookDto> =
    books.filter { book ->
        book.uuid.isNotBlank() &&
            book.ebook != null && (book.ebook.missing ?: 0) == 0 &&
            book.audiobook != null && (book.audiobook.missing ?: 0) == 0
    }.sortedWith(
        compareByDescending<StorytellerBookDto> { storytellerProcessingActive(it.readaloud) }
            .thenBy { it.title.lowercase() },
    )

fun storytellerProcessingActive(readaloud: StorytellerReadaloudDto?): Boolean {
    val status = readaloud?.status?.uppercase() ?: return false
    return status == "PROCESSING" || status == "QUEUED"
}
