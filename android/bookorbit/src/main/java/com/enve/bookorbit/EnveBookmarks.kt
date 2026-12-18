package com.enve.bookorbit

import com.enve.bookorbit.api.BookOrbitApi
import com.enve.bookorbit.dto.BookOrbitBookmarkRequest
import com.enve.bookorbit.dto.EnveAudioBookmark
import com.enve.bookorbit.dto.EnveAudioBookmarkRequest
import com.enve.bookorbit.dto.EnveBookmarkEdit
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AnnotationStyle
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.sync.AcceptedAnnotation
import com.enve.core.reader.enveReadiumLocator
import java.util.UUID

internal const val AUDIO_BOOKMARK_PREFIX = "audio-bookmark:"

internal fun EnveAudioBookmark.toReaderAnnotation(): ReaderAnnotation {
    val created = bookOrbitDateMillis(createdAt) ?: System.currentTimeMillis()
    val serverId = "$AUDIO_BOOKMARK_PREFIX$id"
    val provider = BookSource.ENVE_LIBRARY.name.lowercase()
    return ReaderAnnotation(
        id = "$provider:$serverId",
        bookId = bookId.toString(),
        kind = AnnotationKind.BOOKMARK.name,
        media = AnnotationMedia.AUDIOBOOK.name,
        style = AnnotationStyle.NONE.name,
        colorHex = "#F5921A",
        chapterId = chapterId,
        audioPositionMs = positionMs,
        selectedText = title,
        note = note.orEmpty(),
        createdAt = created,
        updatedAt = bookOrbitDateMillis(updatedAt) ?: created,
        serverId = serverId,
        providerSource = provider,
        syncDirty = false,
    )
}

internal suspend fun BookOrbitApi.saveEnveBookmark(book: Book, row: ReaderAnnotation): AcceptedAnnotation {
    val bookId = book.id.toInt()
    val title = row.selectedText.ifBlank { row.chapterId.orEmpty() }.ifBlank { "Bookmark" }.take(500)
    val note = row.note.takeIf { it.isNotBlank() }
    val remoteId = row.serverId
    val label = "Enve Library bookmark sync failed"
    if (AnnotationMedia.parse(row.media) == AnnotationMedia.AUDIOBOOK) {
        val audio = if (remoteId == null) {
            val clientId = UUID.nameUUIDFromBytes(row.id.toByteArray()).toString()
            val body = EnveAudioBookmarkRequest(clientId, requireNotNull(row.audioPositionMs), title, note)
            bookOrbitBody(label, createAudioBookmark(bookId, body))
        } else {
            require(remoteId.startsWith(AUDIO_BOOKMARK_PREFIX))
            val id = remoteId.removePrefix(AUDIO_BOOKMARK_PREFIX)
            bookOrbitBody(label, editAudioBookmark(bookId, id, EnveBookmarkEdit(title, note)))
        }
        check(audio.bookId == bookId)
        return AcceptedAnnotation(row.id, "$AUDIO_BOOKMARK_PREFIX${audio.id}")
    }
    if (remoteId != null) {
        require(remoteId.startsWith("bookmark:"))
        val id = remoteId.removePrefix("bookmark:").toInt()
        bookOrbitBody(label, editBookmark(bookId, id, EnveBookmarkEdit(title, note)))
        return AcceptedAnnotation(row.id, remoteId)
    }
    val body = BookOrbitBookmarkRequest(
        locator = requireNotNull(enveReadiumLocator(row.locatorJson)),
        title = title,
        bookFileId = requireNotNull(bookOrbitActiveEpubFileId(book.epubLocator)),
    )
    val bookmark = bookOrbitBody(label, createBookmark(bookId, body))
    if (bookmark.note != note || bookmark.title != title) {
        bookOrbitBody(label, editBookmark(bookId, bookmark.id, EnveBookmarkEdit(title, note)))
    }
    return AcceptedAnnotation(row.id, "bookmark:${bookmark.id}")
}
