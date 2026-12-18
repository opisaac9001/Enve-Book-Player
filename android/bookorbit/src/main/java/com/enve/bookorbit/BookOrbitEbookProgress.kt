package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitEbookProgressRequest
import com.enve.bookorbit.dto.BookOrbitFileDto
import com.enve.bookorbit.dto.BookOrbitFileProgressDto
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.EpubNarrationPosition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToLong

internal fun preferredBookOrbitEbook(files: List<BookOrbitFileDto>): BookOrbitFileDto? {
    val readable = files.filter { it.isContent && it.isReadable }
    val narrated = if (files.any { it.isContent && it.isAudio }) {
        readable.firstOrNull { it.format?.lowercase() in setOf("epub", "kepub") && it.mediaOverlay?.available == true }
    } else null
    return narrated ?: readable.firstOrNull { it.role == "primary" }
        ?: readable.firstOrNull()
}

internal fun bookOrbitActiveEpubFileId(locator: String?): Int? =
    EpubBridgeCheckpointCodec.decode(locator)?.providerFileId?.toIntOrNull()
        ?: runCatching { Json.parseToJsonElement(locator.orEmpty()).jsonObject["providerFileId"]?.jsonPrimitive?.intOrNull }.getOrNull()

internal fun bookOrbitFoliateCfi(locator: String?): String? =
    EpubBridgeCheckpointCodec.foliateCfi(locator)

internal fun bookOrbitEpubLocator(
    cfi: String?, percentage: Float, fileId: Int? = null, updatedAt: Long? = null,
    narration: EpubNarrationPosition? = null,
): String = buildJsonObject {
    fileId?.let { put("providerFileId", it.toString()) }
    updatedAt?.let { put("observedAt", it) }
    put("href", "")
    put("type", "application/xhtml+xml")
    put("locations", buildJsonObject {
        put("totalProgression", percentage.coerceIn(0f, 1f))
        cfi?.takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi)?.let {
            put("cfi", it)
            put("enveSourceEngine", "foliate")
        }
    })
}.let { locator -> narration?.let { EpubBridgeCheckpointCodec.withNarration(locator, it) } ?: locator }.toString()

internal fun bookOrbitEbookSnapshot(
    rawCfi: String?,
    percentagePercent: Double?,
    updatedAt: Long?,
    fileId: Int? = null,
): SyncSnapshot? {
    if (rawCfi.isNullOrBlank() && (percentagePercent ?: 0.0) == 0.0 && updatedAt == null) return null
    val cfi = rawCfi?.takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi)
    val percentage = ((percentagePercent ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
    return SyncSnapshot(
        percentage = percentage,
        locatorJson = cfi?.let { bookOrbitEpubLocator(it, percentage, fileId, updatedAt) },
        epubCfi = cfi,
        updatedAt = updatedAt,
        source = BookSource.BOOKORBIT.displayName,
    )
}


internal fun BookOrbitFileProgressDto.toEbookSnapshot(fileId: Int): SyncSnapshot? {
    val textAt = bookOrbitDateMillis(textPositionUpdatedAt)
    val text = bookOrbitEbookSnapshot(cfi, percentage, textAt, fileId)
    if (pageNumber != null && pageNumber > 0) {
        return SyncSnapshot(
            percentage = ((percentage ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f),
            locatorJson = buildJsonObject {
                put("providerFileId", fileId.toString())
                put("page", pageNumber)
                textAt?.let { put("observedAt", it) }
            }.toString(),
            updatedAt = textAt,
            source = BookSource.BOOKORBIT.displayName,
        )
    }
    val narrationAt = bookOrbitDateMillis(narrationUpdatedAt)
        ?.takeIf { textAt == null || it >= textAt } ?: return text
    val section = mediaOverlaySectionIndex?.takeIf { it >= 0 } ?: return text
    val fragment = mediaOverlayFragment?.substringAfterLast('#')?.takeIf { it.isNotBlank() } ?: return text
    val time = positionSeconds?.takeIf { it.isFinite() && it >= 0.0 }?.let { (it * 1000).roundToLong() }
    val snapshot = bookOrbitEbookSnapshot(cfi, narrationPercentage ?: percentage, narrationAt, fileId) ?: return text
    return snapshot.copy(
        locatorJson = bookOrbitEpubLocator(
            snapshot.epubCfi, snapshot.percentage, fileId, narrationAt,
            EpubNarrationPosition(
                section, fragment, time,
                prefersTextAnchor = narrationAt == textAt && time == null && snapshot.epubCfi != null,
            ),
        ),
    )
}

internal fun bookOrbitEbookProgressRequest(percentage: Float, locator: String?): BookOrbitEbookProgressRequest {
    val href = EpubBridgeCheckpointCodec.href(locator)
    val narration = EpubBridgeCheckpointCodec.narration(locator)?.takeIf { href != null }
    return BookOrbitEbookProgressRequest(
        percentage = (percentage * 100.0).coerceIn(0.0, 100.0),
        cfi = bookOrbitFoliateCfi(locator),
        source = narration?.let { "narration" },
        positionSeconds = narration?.audioTimeMs?.div(1000.0),
        mediaOverlayFragment = narration?.let { "$href#${it.fragment}" },
        mediaOverlaySectionIndex = narration?.spineIndex,
    )
}
