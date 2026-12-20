package com.enve.app.data.metadata

import com.enve.app.data.remote.GrimmoryApi
import com.enve.core.data.model.Book
import com.enve.core.data.util.runSuspendCatching
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup

internal fun String?.hasDescription() = !isNullOrBlank() && Jsoup.parseBodyFragment(this).text().isNotBlank()

internal fun String.safePackagePath(): Boolean =
    endsWith(".opf", ignoreCase = true) && none { it in "\\%?#" || it.isISOControl() } &&
        split('/').all { it.isNotBlank() && it != "." && it != ".." }

internal suspend fun GrimmoryApi.embeddedDetails(book: Book): Book {
    val info = runSuspendCatching { epubDetails(book.id) }.getOrNull() ?: return book
    val metadata = info["metadata"] as? JsonObject
    fun text(key: String) = (metadata?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.ifBlank { null }
    val result = book.copy(
        author = book.author?.takeUnless { it.isUnknown() } ?: text("creator") ?: book.author,
        description = book.description?.takeIf { it.hasDescription() } ?: text("description"),
        publisher = book.publisher ?: text("publisher"),
        language = book.language ?: text("language"),
    )
    if (!result.author.isUnknown() && result.description.hasDescription()) return result
    val path = (info["containerPath"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.safePackagePath() } ?: return result
    val xml = runSuspendCatching {
        epubPackage(book.id, path).use { body ->
            val source = body.source()
            require(!source.request(2_097_153L))
            BookXml(source.readByteArray())
        }
    }.getOrNull() ?: return result
    return result.copy(
        author = result.author?.takeUnless { it.isUnknown() } ?: xml.authors.distinct().joinToString(", ").ifBlank { null },
        description = result.description?.takeIf { it.hasDescription() } ?: xml["description"],
        publisher = result.publisher ?: xml["publisher"],
        language = result.language ?: xml["language"],
        publishedDate = result.publishedDate ?: xml["date"],
    )
}
