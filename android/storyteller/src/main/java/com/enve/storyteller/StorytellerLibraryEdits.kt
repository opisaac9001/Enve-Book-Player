package com.enve.storyteller

import com.enve.storyteller.api.StorytellerApi
import com.enve.storyteller.dto.StorytellerBookDto
import com.enve.storyteller.dto.StorytellerCollectionDto
import com.enve.storyteller.dto.StorytellerPermissions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MultipartBody

data class StorytellerAccess(val userId: String, val permissions: StorytellerPermissions) {
    val editBooks get() = permissions.bookUpdate && permissions.bookRead

    fun checkWrite(expectedUser: String?, create: Boolean = false) {
        check(userId.isNotBlank() && (expectedUser == null || userId == expectedUser)) {
            "The Storyteller account changed. Refresh before saving."
        }
        check(if (create) permissions.collectionCreate else permissions.bookUpdate) {
            "Your Storyteller account doesn’t have permission to make this change."
        }
    }
}

internal suspend fun StorytellerApi.access(): StorytellerAccess {
    val response = getCurrentUser()
    val user = response.body()
    check(response.isSuccessful && user != null && user.id.isNotBlank()) {
        "Couldn’t verify Storyteller permissions. Refresh and try again."
    }
    return StorytellerAccess(user.id, user.permissions)
}

internal fun collectionDetails(
    name: String,
    description: String,
    isPublic: Boolean,
    userId: String,
    previous: StorytellerCollectionDto? = null,
): JsonObject = buildJsonObject {
    require(name.isNotBlank()) { "Enter a collection name." }
    put("name", name.trim())
    put("description", description.trim())
    if (previous == null) {
        put("public", isPublic)
    } else {
        check(previous.isPublic == isPublic) { "Collection access changed. Refresh before saving." }
        if (!isPublic) {
            val users = previous.users?.map { it.id }.orEmpty()
            check(userId in users && users.none(String::isBlank)) {
                "Couldn’t verify who can access this private collection. Nothing was changed."
            }
            put("users", JsonArray((users.distinct() - userId).map(::JsonPrimitive)))
        }
    }
}

internal fun collectionMembership(id: String, book: String): JsonObject = buildJsonObject {
    require(id.isNotBlank() && book.isNotBlank())
    put("collections", JsonArray(listOf(JsonPrimitive(id))))
    put("books", JsonArray(listOf(JsonPrimitive(book))))
}

fun StorytellerCollectionDto.containsBook(book: StorytellerBookDto): Boolean =
    book.collections?.any { it.uuid == uuid } ?: books.orEmpty().any { it.uuid == book.uuid }

data class StorytellerBookEdit(
    val title: String,
    val subtitle: String,
    val description: String,
    val language: String,
    val publicationDate: String,
    val releaseDate: String,
    val pageCount: String,
) {
    constructor(book: StorytellerBookDto) : this(
        book.title,
        book.subtitle.orEmpty(),
        book.description.orEmpty(),
        book.language.orEmpty(),
        book.publicationDate.orEmpty(),
        book.releaseDate.orEmpty(),
        book.pageCount?.toString().orEmpty(),
    )

    internal fun changes(original: StorytellerBookEdit, latest: StorytellerBookEdit): MultipartBody {
        require(title.isNotBlank()) { "Enter a title." }
        require(this != original) { "No changes to save." }
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
        fun field(key: String, old: String, current: String, new: String) {
            if (new == old) return
            check(old == current) { "This book changed on Storyteller. Refresh before editing again." }
            val value = new.trim().ifEmpty { null }
            val encoded: Any? = when (key) {
                "publicationDate", "releaseDate" -> value.toStorytellerPublicationDate()
                "pageCount" -> value?.let {
                    requireNotNull(it.toIntOrNull()?.takeIf { count -> count > 0 }) { "Enter a positive page count." }
                }
                else -> value
            }
            form.addJsonScalar(key, encoded)
        }
        field("title", original.title, latest.title, title)
        field("subtitle", original.subtitle, latest.subtitle, subtitle)
        field("description", original.description, latest.description, description)
        field("language", original.language, latest.language, language)
        field("publicationDate", original.publicationDate, latest.publicationDate, publicationDate)
        field("releaseDate", original.releaseDate, latest.releaseDate, releaseDate)
        field("pageCount", original.pageCount, latest.pageCount, pageCount)
        return form.build()
    }
}
