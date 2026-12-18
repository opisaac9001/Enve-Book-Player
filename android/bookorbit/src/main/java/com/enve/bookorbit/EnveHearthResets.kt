package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitCurrentlyReadingWidgetDto
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.SyncSnapshot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.Instant

private fun JsonElement?.positiveId(): Int? =
    (this as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }

internal fun BookOrbitCurrentlyReadingWidgetDto.progressResets(): List<EnveHearthUpdate> {
    val entries = resets as? JsonArray ?: return emptyList()
    val active = books.groupBy { it.bookId }
    return entries.mapNotNull { entry ->
        val row = entry as? JsonObject ?: return@mapNotNull null
        val bookId = row["bookId"].positiveId() ?: return@mapNotNull null
        val files = row["fileIds"] as? JsonArray ?: return@mapNotNull null
        val ids = files.mapNotNull { it.positiveId() }.toSet()
        if (ids.isEmpty() || ids.size != files.size) return@mapNotNull null
        val textFile = when ((row["kind"] as? JsonPrimitive)?.content) {
            "text" -> ids.singleOrNull() ?: return@mapNotNull null
            "audio" -> null
            else -> return@mapNotNull null
        }
        val date = (row["resetAt"] as? JsonPrimitive)?.content ?: return@mapNotNull null
        val timestamp = runCatching { Instant.parse(date).toEpochMilli() }.getOrNull()
            ?.takeIf { it > 0 } ?: return@mapNotNull null
        if (active[bookId].orEmpty().any { book ->
                when {
                    book.positions.isEmpty() && book.audioPosition == null -> true
                    textFile != null -> book.positions.any { it.fileId == textFile }
                    else -> book.audioPosition != null
                }
            }
        ) return@mapNotNull null
        EnveHearthUpdate(bookId.toString(), SyncSnapshot(
            percentage = 0f,
            positionMs = if (textFile == null) 0L else null,
            locatorJson = textFile?.let { bookOrbitEpubLocator(null, 0f, it, timestamp) },
            updatedAt = timestamp,
            source = BookSource.ENVE_LIBRARY.displayName,
            isReset = true,
        ), resetTracks = if (textFile == null) ids else emptySet())
    }.sortedByDescending { it.snapshot.updatedAt }
        .distinctBy { it.bookId to bookOrbitActiveEpubFileId(it.snapshot.locatorJson) }
}
