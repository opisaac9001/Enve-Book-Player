package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitFileDto
import com.enve.bookorbit.dto.BookOrbitFileProgressDto
import com.enve.bookorbit.dto.EnveReadingNarration
import com.enve.bookorbit.dto.EnveReadingProgress
import com.enve.bookorbit.dto.EnveReadingProgressWrite
import com.enve.bookorbit.dto.EnveReadingText
import com.enve.core.data.local.readerLocatorTime
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.enveLocalReadiumLocator
import com.enve.core.reader.enveReadiumLocator
import com.enve.core.reader.sanitizeReadiumLocator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant

internal fun enveReadingFile(files: List<BookOrbitFileDto>, locator: String?): BookOrbitFileDto? {
    val active = bookOrbitActiveEpubFileId(locator)
    if (active != null) return files.singleOrNull { it.id == active && it.isContent && it.isReadable }
    if (EpubBridgeCheckpointCodec.decode(locator) != null) return null
    return preferredBookOrbitEbook(files)
}

internal fun BookOrbitFileDto.readingWrite(
    percentage: Float,
    locator: String?,
    page: Int?,
    observedAt: Long,
): EnveReadingProgressWrite {
    val editedAt = readerLocatorTime(locator)?.takeIf { it <= observedAt } ?: observedAt
    val pageNumber = if (format?.lowercase() in setOf("pdf", "cbz", "cbr", "cb7", "djvu")) {
        val stored = locator?.let { raw ->
            if (raw.startsWith("cb")) raw.substringAfter("-page:").toIntOrNull()
            else runCatching { Json.parseToJsonElement(raw).jsonObject["page"]?.jsonPrimitive?.intOrNull }.getOrNull()
        }
        (stored ?: page)?.takeIf { it > 0 }
    } else null
    val readiumLocator = if (pageNumber == null && bookOrbitActiveEpubFileId(locator) == id) enveReadiumLocator(locator) else null
    val text = if (pageNumber != null || readiumLocator != null) {
        EnveReadingText(page = pageNumber, locator = readiumLocator)
    } else null
    val narration = EpubBridgeCheckpointCodec.narration(locator)?.let {
        val href = EpubBridgeCheckpointCodec.href(locator) ?: return@let null
        EnveReadingNarration(it.audioTimeMs?.div(1000.0), "$href#${it.fragment}", it.spineIndex)
    }
    return EnveReadingProgressWrite(
        fileId = id,
        kind = if (narration != null) "narration" else "text",
        percentage = (percentage * 100.0).coerceIn(0.0, 100.0),
        editedAt = Instant.ofEpochMilli(editedAt).toString(),
        text = text,
        narration = narration,
    )
}

internal fun EnveReadingProgress.authoritativeSnapshot(): SyncSnapshot? {
    if (resetAt == null && percentage == 0.0 && updatedAt == null && text == EnveReadingText() && narration == EnveReadingNarration()) {
        return null
    }
    check(percentage in 0.0..100.0 && (narration.percentage ?: 0.0) in 0.0..100.0)
    val position = checkNotNull(snapshot())
    check(position.updatedAt != null) { "Missing reading progress timestamp" }
    return position
}

internal fun EnveReadingProgress.snapshot(): SyncSnapshot? {
    if (resetAt != null && percentage == 0.0 && updatedAt == null && text == EnveReadingText() && narration == EnveReadingNarration()) {
        val reset = runCatching { Instant.parse(resetAt).toEpochMilli() }.getOrNull() ?: return null
        return SyncSnapshot(
            percentage = 0f,
            locatorJson = bookOrbitEpubLocator(null, 0f, fileId, reset),
            source = BookSource.ENVE_LIBRARY.displayName,
            updatedAt = reset,
            isReset = true,
        )
    }
    return BookOrbitFileProgressDto(
        fileId = fileId,
        locator = text.locator,
        pageNumber = text.page,
        percentage = percentage,
        updatedAt = updatedAt,
        textUpdatedAt = text.updatedAt,
        narrationUpdatedAt = narration.updatedAt,
        narrationPercentage = narration.percentage,
        positionSeconds = narration.seconds,
        mediaOverlayFragment = narration.fragment,
        mediaOverlaySectionIndex = narration.sectionIndex,
    ).toEnveSnapshot(fileId)
}

internal fun BookOrbitFileProgressDto.toEnveSnapshot(fileId: Int): SyncSnapshot? {
    val snapshot = copy(cfi = null).toEbookSnapshot(fileId) ?: return null
    val serverLocator = locator?.takeIf { pageNumber == null }?.let(::sanitizeReadiumLocator)
    val local = if (serverLocator != null) {
        enveLocalReadiumLocator(
            serverLocator,
            snapshot.percentage,
            fileId,
            snapshot.updatedAt,
            EpubBridgeCheckpointCodec.narration(snapshot.locatorJson),
        )
    } else {
        snapshot.locatorJson ?: bookOrbitEpubLocator(null, snapshot.percentage, fileId, snapshot.updatedAt)
    }
    return snapshot.copy(source = BookSource.ENVE_LIBRARY.displayName, locatorJson = local)
}
