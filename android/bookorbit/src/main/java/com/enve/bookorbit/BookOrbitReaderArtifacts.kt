package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitAnnotationDto
import com.enve.bookorbit.dto.BookOrbitBookmarkDto
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AnnotationStyle
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.enveReadiumLocator
import com.enve.core.reader.sanitizeReadiumLocator
import kotlin.math.roundToLong

internal const val BOOKORBIT_PROVIDER_SOURCE = "bookorbit"

private val librarySource = BookSource.ENVE_LIBRARY.name.lowercase()
private const val BOOKORBIT_ARTIFACT_COLOR = "#F5921A"

internal enum class BookOrbitArtifactPush {
    FOREIGN,
    UNSUPPORTED,
    DELETE,
    BOOKMARK,
    CREATE_HIGHLIGHT,
    UPDATE_HIGHLIGHT,
}

internal fun ReaderAnnotation.bookOrbitArtifactPush(provider: String = BOOKORBIT_PROVIDER_SOURCE): BookOrbitArtifactPush {
    if (providerSource != provider) return BookOrbitArtifactPush.FOREIGN
    if (deletedAt != null) return BookOrbitArtifactPush.DELETE

    val hasAnchor = if (provider == librarySource) enveReadiumLocator(locatorJson) != null else !cfi.isNullOrBlank()
    val artifactMedia = AnnotationMedia.parse(media)
    if (AnnotationKind.parse(kind) == AnnotationKind.BOOKMARK) {
        return when {
            artifactMedia == AnnotationMedia.AUDIOBOOK && audioPositionMs != null -> BookOrbitArtifactPush.BOOKMARK
            artifactMedia == AnnotationMedia.EPUB && hasAnchor -> BookOrbitArtifactPush.BOOKMARK
            else -> BookOrbitArtifactPush.UNSUPPORTED
        }
    }
    if (artifactMedia != AnnotationMedia.EPUB) return BookOrbitArtifactPush.UNSUPPORTED
    if (serverId?.toIntOrNull() != null) return BookOrbitArtifactPush.UPDATE_HIGHLIGHT
    return if (hasAnchor && selectedText.isNotBlank()) {
        BookOrbitArtifactPush.CREATE_HIGHLIGHT
    } else {
        BookOrbitArtifactPush.UNSUPPORTED
    }
}

internal fun ReaderAnnotation.bookOrbitCfi(): String? = cfi?.takeIf { it.isNotBlank() }?.let {
    if (it.startsWith("epubcfi(")) it else "epubcfi($it)"
}?.takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi)

internal fun ReaderAnnotation.bookOrbitBookmarkTitle(): String =
    note.takeIf { it.isNotBlank() }
        ?: selectedText.takeIf { it.isNotBlank() }
        ?: chapterId?.takeIf { it.isNotBlank() }
        ?: "Bookmark"

internal fun ReaderAnnotation.bookOrbitStyle(): String = when (AnnotationStyle.parse(style)) {
    AnnotationStyle.UNDERLINE -> "underline"
    AnnotationStyle.STRIKETHROUGH -> "strikethrough"
    AnnotationStyle.SQUIGGLY -> "squiggly"
    AnnotationStyle.HIGHLIGHT, AnnotationStyle.NONE -> "highlight"
}

internal fun BookOrbitAnnotationDto.toReaderAnnotationOrNull(
    localBookId: String,
    provider: String = BOOKORBIT_PROVIDER_SOURCE,
): ReaderAnnotation? {
    val anchor = cfi?.takeIf { provider != librarySource && it.isNotBlank() }
    val location = locator?.takeIf { provider == librarySource }?.let(::sanitizeReadiumLocator)?.toString()
    if (location == null && anchor == null && pageno == null && text.isBlank() && note.isNullOrBlank()) return null
    val created = bookOrbitDateMillis(createdAt) ?: System.currentTimeMillis()
    val pdfPage = pageno?.let { (it - 1).coerceAtLeast(0) }
    return ReaderAnnotation(
        id = "$provider:$id",
        bookId = localBookId,
        kind = AnnotationKind.HIGHLIGHT.name,
        media = if (pdfPage != null) AnnotationMedia.PDF.name else AnnotationMedia.EPUB.name,
        style = when (style.lowercase()) {
            "underline" -> AnnotationStyle.UNDERLINE.name
            "strikethrough" -> AnnotationStyle.STRIKETHROUGH.name
            "squiggly" -> AnnotationStyle.SQUIGGLY.name
            else -> AnnotationStyle.HIGHLIGHT.name
        },
        colorHex = color.takeIf { it.isNotBlank() } ?: BOOKORBIT_ARTIFACT_COLOR,
        cfi = anchor,
        locatorJson = location,
        pdfPage = pdfPage,
        selectedText = text,
        note = note.orEmpty(),
        chapterId = chapterTitle,
        createdAt = created,
        updatedAt = bookOrbitDateMillis(updatedAt) ?: created,
        serverId = id.toString(),
        providerSource = provider,
        syncDirty = false,
    )
}

internal fun BookOrbitBookmarkDto.toReaderAnnotationOrNull(
    localBookId: String,
    provider: String = BOOKORBIT_PROVIDER_SOURCE,
): ReaderAnnotation? {
    val anchor = cfi?.takeIf { provider != librarySource && it.isNotBlank() }
    val location = locator?.takeIf { provider == librarySource }?.let(::sanitizeReadiumLocator)?.toString()
    val positionMs = positionSeconds?.times(1_000.0)?.roundToLong()
    if (location == null && anchor == null && positionMs == null) return null
    val created = bookOrbitDateMillis(createdAt) ?: System.currentTimeMillis()
    return ReaderAnnotation(
        id = "$provider:bookmark:$id",
        bookId = localBookId,
        kind = AnnotationKind.BOOKMARK.name,
        media = if (positionMs != null) AnnotationMedia.AUDIOBOOK.name else AnnotationMedia.EPUB.name,
        style = AnnotationStyle.NONE.name,
        colorHex = BOOKORBIT_ARTIFACT_COLOR,
        audioPositionMs = positionMs,
        cfi = anchor,
        locatorJson = location,
        selectedText = title,
        note = note.orEmpty(),
        createdAt = created,
        updatedAt = bookOrbitDateMillis(updatedAt) ?: created,
        serverId = "bookmark:$id",
        providerSource = provider,
        syncDirty = false,
    )
}
