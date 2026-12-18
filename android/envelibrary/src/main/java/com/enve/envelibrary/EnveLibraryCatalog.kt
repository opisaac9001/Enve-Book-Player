package com.enve.envelibrary

import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveBookCardDto
import com.enve.envelibrary.dto.EnveBookDetailDto
import com.enve.envelibrary.dto.EnveBookFileDto
import com.enve.envelibrary.dto.EnveBooksPageRequest
import com.enve.envelibrary.dto.EnveChapterDto
import com.enve.envelibrary.dto.EnvePaginationRequest
import com.enve.envelibrary.dto.EnveRatingRequest
import com.enve.envelibrary.dto.EnveSort
import com.enve.envelibrary.dto.EnveStatusRequest
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.Chapter
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.ReadStatus
import com.enve.core.data.provider.ProviderEbookResource
import com.enve.core.data.provider.ProviderMutationException
import retrofit2.Response
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.roundToLong

internal const val ENVE_SERVER_PAGE_SIZE = 200
private const val ENVE_LIBRARY_MAX_OFFSET = 1_000_000

internal fun enveHttpMessage(prefix: String, response: Response<*>): String =
    "$prefix: HTTP ${response.code()} ${response.message()}".trim()

internal fun enveDateMillis(raw: String?): Long? {
    if (raw.isNullOrBlank()) return null
    return runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(raw, DateTimeFormatter.ISO_DATE_TIME).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDate.parse(raw, DateTimeFormatter.ISO_DATE).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
        ?: raw.toLongOrNull()?.let { if (it > 1_000_000_000_000L) it else it * 1000L }
}

internal suspend fun EnveLibraryApi.libraryBookCards(
    libraryId: Int,
    page: Int,
    size: Int,
): List<EnveBookCardDto> {
    val requestedSize = size.coerceAtLeast(1)
    val requestedStart = page.coerceAtLeast(0).toLong() * requestedSize
    val pageLimit = ENVE_LIBRARY_MAX_OFFSET / ENVE_SERVER_PAGE_SIZE
    if (requestedStart >= (pageLimit + 1L) * ENVE_SERVER_PAGE_SIZE) return emptyList()

    val firstServerPage = (requestedStart / ENVE_SERVER_PAGE_SIZE).toInt()
    val lastServerPage = ((requestedStart + requestedSize - 1L) / ENVE_SERVER_PAGE_SIZE).toInt().coerceAtMost(pageLimit)
    val cards = mutableListOf<EnveBookCardDto>()
    for (serverPage in firstServerPage..lastServerPage) {
        val response = books(
            libraryId,
            EnveBooksPageRequest(
                pagination = EnvePaginationRequest(page = serverPage, size = ENVE_SERVER_PAGE_SIZE),
                sort = listOf(EnveSort("addedAt", "asc")),
            ),
        )
        if (!response.isSuccessful) error(enveHttpMessage("Enve Library books failed", response))
        val dto = response.body() ?: break
        cards += dto.items
        if (dto.items.size < ENVE_SERVER_PAGE_SIZE || (serverPage + 1) * ENVE_SERVER_PAGE_SIZE >= dto.total) break
    }
    return cards.drop((requestedStart % ENVE_SERVER_PAGE_SIZE).toInt()).take(requestedSize)
}

internal suspend fun EnveLibraryApi.savePersonalRating(bookId: Int, rating: Int) {
    val response = updatePersonalRating(bookId, EnveRatingRequest(rating.coerceIn(1, 5)))
    if (!response.isSuccessful) {
        throw ProviderMutationException(response.code(), enveHttpMessage("Enve Library rating update failed", response))
    }
}

internal suspend fun EnveLibraryApi.saveReadStatus(bookId: Int, status: String) {
    val response = updateStatus(bookId, EnveStatusRequest(status))
    if (!response.isSuccessful) {
        throw ProviderMutationException(response.code(), enveHttpMessage("Enve Library read status update failed", response))
    }
}

internal fun enveServerStatus(status: String): String = when (status.uppercase()) {
    "READ", "COMPLETED" -> "read"
    "IN_PROGRESS", "READING" -> "reading"
    "ON_HOLD", "PAUSED" -> "on_hold"
    "REREADING" -> "rereading"
    "WANT_TO_READ" -> "want_to_read"
    "SKIMMED" -> "skimmed"
    "ABANDONED" -> "abandoned"
    else -> "unread"
}

internal fun preferredEnveEbook(files: List<EnveBookFileDto>): EnveBookFileDto? {
    val readable = files.filter { it.isContent && it.isReadable }
    val narrated = if (files.any { it.isContent && it.isAudio }) {
        readable.firstOrNull { it.format?.lowercase() in setOf("epub", "kepub") && it.mediaOverlay?.available == true }
    } else null
    return narrated ?: readable.firstOrNull { it.role == "primary" }
        ?: readable.firstOrNull()
}

internal fun enveCoverUrl(apiBaseUrl: String, bookId: Int): String = "$apiBaseUrl/books/$bookId/cover"

internal fun enveEbookResource(apiBaseUrl: String, file: EnveBookFileDto): ProviderEbookResource =
    ProviderEbookResource(
        url = "$apiBaseUrl/books/files/${file.id}/download",
        providerFileId = file.id.toString(),
        format = file.format ?: "EPUB",
    )

internal fun EnveBookCardDto.toBook(
    connection: ProviderConnection,
    libraryId: String?,
    apiBaseUrl: String,
): Book {
    val audioFiles = files.filter { it.isContent && it.isAudio }
    val ebookFiles = files.filter { it.isContent && it.isReadable }
    val ebookFile = preferredEnveEbook(files)
    val isAudiobook = audioFiles.isNotEmpty()
    val hasNarration = ebookFile?.mediaOverlay?.available == true
    val primaryFile = if (isAudiobook) {
        audioFiles.firstOrNull { it.role.equals("content", ignoreCase = true) } ?: audioFiles.firstOrNull()
    } else {
        ebookFile
    }
    val tracks = if (isAudiobook) enveTracks(audioFiles, includeDurations = false) else emptyList()
    val status = readStatus?.status.toEnveReadStatus()
    return Book(
        id = id.toString(),
        title = title ?: "Untitled",
        subtitle = subtitle,
        author = authors.joinToString(", ").ifBlank { null },
        narrator = narrators.joinToString(", ").ifBlank { null },
        coverUrl = if (hasCover != false) enveCoverUrl(apiBaseUrl, id) else null,
        duration = 0L,
        source = connection.source,
        mediaType = if (isAudiobook) AppMediaType.AUDIOBOOK else AppMediaType.EBOOK,
        readStatus = status,
        isFinished = status == ReadStatus.COMPLETED,
        serverReadStatus = readStatus?.status?.uppercase(),
        seriesName = seriesName,
        seriesNumber = seriesIndex,
        publisher = publisher,
        publishedDate = publishedYear?.toString(),
        isbn13 = isbn13,
        language = language,
        pageCount = pageCount,
        personalRating = rating,
        categories = (genres + tags).distinct(),
        primaryFileType = primaryFile?.format,
        libraryId = libraryId,
        connectionId = connection.id,
        addedOn = enveDateMillis(addedAt) ?: 0L,
        audioTracks = tracks,
        hasAudio = isAudiobook || hasNarration,
        hasEbook = ebookFiles.isNotEmpty(),
        readAlongAvailable = hasNarration,
    )
}

internal fun EnveBookDetailDto.toBook(
    connection: ProviderConnection,
    fallbackLibraryId: String?,
    apiBaseUrl: String,
): Book {
    val audioFiles = files.filter { it.isContent && it.isAudio }
    val ebookFiles = files.filter { it.isContent && it.isReadable }
    val ebookFile = preferredEnveEbook(files)
    val isAudiobook = audioFiles.isNotEmpty()
    val hasNarration = ebookFile?.mediaOverlay?.available == true
    val primaryFile = if (isAudiobook) {
        audioFiles.firstOrNull { it.role.equals("content", ignoreCase = true) } ?: audioFiles.firstOrNull()
    } else {
        ebookFile
    }
    val totalDuration = (audioMetadata?.durationSeconds ?: audioFiles.sumOf { it.durationSeconds ?: 0.0 })
        .roundToLong()
        .coerceAtLeast(0L)
    val tracks = if (isAudiobook) enveTracks(audioFiles, includeDurations = true) else emptyList()
    val status = readStatus?.status.toEnveReadStatus()
    return Book(
        id = id.toString(),
        title = title ?: "Untitled",
        subtitle = subtitle,
        author = authors.joinToString(", ") { it.name }.ifBlank { null },
        narrator = audioMetadata?.narrators?.joinToString(", ") { it.name }?.ifBlank { null },
        description = description,
        coverUrl = if (hasCover != false || coverSource != null) enveCoverUrl(apiBaseUrl, id) else null,
        duration = if (isAudiobook) totalDuration else 0L,
        source = connection.source,
        mediaType = if (isAudiobook) AppMediaType.AUDIOBOOK else AppMediaType.EBOOK,
        readStatus = status,
        isFinished = status == ReadStatus.COMPLETED,
        serverReadStatus = readStatus?.status?.uppercase(),
        seriesName = seriesName,
        seriesNumber = seriesIndex,
        publisher = publisher,
        publishedDate = publishedYear?.toString(),
        isbn13 = isbn13,
        language = language,
        pageCount = pageCount,
        personalRating = rating,
        categories = (genres + tags).distinct(),
        primaryFileType = primaryFile?.format,
        libraryId = libraryId?.toString() ?: fallbackLibraryId,
        libraryName = libraryName,
        connectionId = connection.id,
        addedOn = enveDateMillis(addedAt) ?: 0L,
        chapters = enveChapters(audioMetadata?.chapters.orEmpty(), totalDuration),
        audioTracks = tracks,
        hasAudio = isAudiobook || hasNarration,
        hasEbook = ebookFiles.isNotEmpty(),
        readAlongAvailable = hasNarration,
    )
}

internal fun enveTracks(files: List<EnveBookFileDto>, includeDurations: Boolean): List<AudioTrack> {
    var offsetMs = 0L
    return files.mapIndexed { index, file ->
        val durationMs = if (includeDurations) ((file.durationSeconds ?: 0.0) * 1000.0).roundToLong().coerceAtLeast(0L) else 0L
        AudioTrack(
            index = index,
            fileName = file.filename ?: "Track ${index + 1}",
            title = file.filename,
            durationMs = durationMs,
            cumulativeStartMs = offsetMs,
            fileId = file.id.toString(),
            contentUrl = null,
            format = file.format,
        ).also {
            offsetMs += durationMs
        }
    }
}

internal fun enveChapters(chapters: List<EnveChapterDto>, totalDurationSec: Long): List<Chapter> {
    if (chapters.isEmpty()) return emptyList()
    val sorted = chapters.sortedBy { it.startMs }
    return sorted.mapIndexed { index, chapter ->
        val startSec = (chapter.startMs / 1000.0).roundToLong().coerceAtLeast(0L)
        val endSec = if (index < sorted.lastIndex) {
            (sorted[index + 1].startMs / 1000.0).roundToLong()
        } else {
            totalDurationSec.coerceAtLeast(startSec)
        }
        Chapter(
            index = index,
            title = chapter.title,
            startTime = startSec,
            endTime = endSec.coerceAtLeast(startSec),
        )
    }
}

internal fun String?.toEnveReadStatus(): ReadStatus = when (this?.lowercase()) {
    "read" -> ReadStatus.COMPLETED
    "reading", "rereading" -> ReadStatus.IN_PROGRESS
    "on_hold" -> ReadStatus.ON_HOLD
    else -> ReadStatus.UNREAD
}
