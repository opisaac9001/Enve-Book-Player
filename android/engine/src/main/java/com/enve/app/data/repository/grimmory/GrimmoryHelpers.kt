package com.enve.app.data.repository.grimmory

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Chapter
import com.enve.core.data.model.Library
import com.enve.core.data.model.ReadStatus
import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.remote.dto.AudiobookInfoDto
import com.enve.app.data.remote.dto.AudiobookProgressDto
import com.enve.app.data.remote.dto.BookDetailDto
import com.enve.app.data.remote.dto.BookFileDto
import com.enve.app.data.remote.dto.BookSummaryDto
import com.enve.app.data.remote.dto.EbookProgressObjectDto
import com.enve.app.data.remote.dto.GrimmoryAppBookProgressDto
import com.enve.app.data.remote.dto.GrimmoryKoreaderProgressDto
import com.enve.app.data.remote.dto.LibraryDto
import com.enve.app.data.remote.dto.LegacyBookloreBookDto
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import com.enve.core.data.util.parseServerDate
import com.enve.core.data.util.runSuspendCatching
import com.enve.core.data.util.titleFromPrimaryFileName
import com.enve.core.reader.EpubBridgeCheckpointCodec
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal const val GRIMMORY_COMPANION_AUDIOBOOK_ID_PREFIX = "grimmory-ab-"

internal fun String.grimmoryServerBookId(): String =
    if (startsWith(GRIMMORY_COMPANION_AUDIOBOOK_ID_PREFIX)) {
        drop(GRIMMORY_COMPANION_AUDIOBOOK_ID_PREFIX.length)
    } else {
        this
    }

internal fun grimmoryCompanionAudiobookId(bookId: String): String =
    if (bookId.startsWith(GRIMMORY_COMPANION_AUDIOBOOK_ID_PREFIX)) bookId
    else "$GRIMMORY_COMPANION_AUDIOBOOK_ID_PREFIX$bookId"

internal fun grimmoryBookContentUrl(
    serverUrl: String,
    bookId: String,
    bookType: String? = null,
): String {
    val contentUrl = "${serverUrl.trimEnd('/')}/api/v1/books/$bookId/content"
    return bookType?.takeIf { it.isNotBlank() }
        ?.let { "$contentUrl?bookType=$it" }
        ?: contentUrl
}

internal fun BookDetailDto.copyWithResolvedMediaType(): BookDetailDto = copy(primaryFileType = selectedFile()?.bookType ?: primaryFileType)

internal fun BookDetailDto.resolvedMediaType(): AppMediaType = (selectedFile()?.bookType ?: primaryFileType).toMediaType()

internal fun BookDetailDto.selectedFile(): BookFileDto? = primaryFile
    ?: files?.firstOrNull { it.isPrimaryFile() }
    ?: files?.firstOrNull()

internal fun BookFileDto.isPrimaryFile(): Boolean = isPrimary == true || primary == true

internal fun LegacyBookloreBookDto.catalogReadProgress(): Float? = readProgress ?: when (primaryFile?.bookType?.uppercase()) {
    "AUDIOBOOK" -> audiobookProgress?.percentage
    "PDF" -> pdfProgress?.percentage
    "CBX" -> cbxProgress?.percentage
    else -> epubProgress?.percentage
} ?: koreaderProgress?.percentage ?: koboProgress?.percentage

internal fun LegacyBookloreBookDto.toCatalogSummary(fallbackLibraryId: String?): BookSummaryDto =
    toBookSummaryDto(fallbackLibraryId).withFormatInventory(this)

internal fun LegacyBookloreBookDto.toBookDetailDto(): BookDetailDto {
    val files = listOfNotNull(primaryFile?.copy(isPrimary = true)) + alternativeFormats.orEmpty()
    val koreaderFraction = koreaderProgress?.percentage?.div(100f)
    return BookDetailDto(
        id = id,
        title = listOfNotNull(title, metadata?.title, name).firstOrNull { it.isNotBlank() }.orEmpty(),
        subtitle = metadata?.subtitle,
        authors = metadata?.authors,
        description = metadata?.description,
        categories = metadata?.categories,
        publisher = metadata?.publisher,
        publishedDate = metadata?.publishedDate,
        pageCount = metadata?.pageCount,
        isbn13 = metadata?.isbn13,
        language = metadata?.language,
        goodreadsRating = metadata?.goodreadsRating,
        goodreadsReviewCount = metadata?.goodreadsReviewCount,
        hardcoverId = metadata?.hardcoverId,
        hardcoverBookId = metadata?.hardcoverBookId,
        libraryId = libraryId,
        libraryName = libraryName,
        thumbnailUrl = metadata?.thumbnailUrl,
        readStatus = readStatus,
        personalRating = personalRating,
        seriesName = metadata?.seriesName,
        seriesNumber = metadata?.seriesNumber,
        addedOn = addedOn,
        lastReadTime = lastReadTime,
        dateFinished = dateFinished,
        readProgress = koreaderFraction
            ?: koboProgress?.percentage
            ?: epubProgress?.percentage
            ?: pdfProgress?.percentage
            ?: cbxProgress?.percentage,
        primaryFileType = primaryFile?.bookType,
        shelves = shelves,
        fileTypes = files.mapNotNull { it.bookType },
        files = files,
        primaryFile = primaryFile,
        audiobookProgress = audiobookProgress,
        epubProgress = epubProgress,
        pdfProgress = pdfProgress,
        cbxProgress = cbxProgress,
        koreaderProgress = koreaderFraction?.let { GrimmoryKoreaderProgressDto(percentage = it) },
        coverUpdatedOn = metadata?.coverUpdatedOn,
        audiobookCoverUpdatedOn = metadata?.audiobookCoverUpdatedOn,
    )
}

internal fun BookDetailDto.toProgressDto() = GrimmoryAppBookProgressDto(
    readProgress = readProgress,
    readStatus = readStatus,
    lastReadTime = lastReadTime,
    epubProgress = epubProgress,
    pdfProgress = pdfProgress,
    cbxProgress = cbxProgress,
    audiobookProgress = audiobookProgress,
    koreaderProgress = koreaderProgress,
)

internal fun BookFileDto.resolvedType(): String? = bookType ?: fileExtension

internal fun BookSummaryDto.withFormatInventory(inventory: LegacyBookloreBookDto): BookSummaryDto {
    val identified = copy(
        title = title.ifBlank {
            listOfNotNull(inventory.title, inventory.metadata?.title, inventory.name)
                .firstOrNull { it.isNotBlank() } ?: title
        },
        libraryId = libraryId?.takeIf { it.isNotBlank() } ?: inventory.libraryId?.takeIf { it.isNotBlank() },
        fileSizeKb = fileSizeKb ?: inventory.primaryFile?.fileSizeKb,
        authors = authors ?: inventory.metadata?.authors,
        thumbnailUrl = thumbnailUrl ?: inventory.metadata?.thumbnailUrl,
        libraryName = libraryName ?: inventory.libraryName,
        addedOn = addedOn ?: inventory.addedOn,
        lastReadTime = lastReadTime ?: inventory.lastReadTime,
        readProgress = readProgress ?: inventory.catalogReadProgress(),
        readStatus = readStatus ?: inventory.readStatus,
        personalRating = personalRating ?: inventory.personalRating,
        dateFinished = dateFinished ?: inventory.dateFinished,
        isPhysical = isPhysical ?: inventory.isPhysical,
        metadataMatchScore = metadataMatchScore ?: inventory.metadataMatchScore,
        seriesName = seriesName ?: inventory.metadata?.seriesName,
        seriesNumber = seriesNumber ?: inventory.metadata?.seriesNumber,
        coverUpdatedOn = coverUpdatedOn ?: inventory.metadata?.coverUpdatedOn,
        audiobookCoverUpdatedOn = audiobookCoverUpdatedOn ?: inventory.metadata?.audiobookCoverUpdatedOn,
        publishedDate = publishedDate ?: inventory.metadata?.publishedDate,
        pageCount = pageCount ?: inventory.metadata?.pageCount,
        publisher = publisher ?: inventory.metadata?.publisher,
        categories = categories ?: inventory.metadata?.categories,
        language = language ?: inventory.metadata?.language,
        narrator = narrator ?: inventory.metadata?.narrator,
        isbn13 = isbn13 ?: inventory.metadata?.isbn13,
        isbn10 = isbn10 ?: inventory.metadata?.isbn10,
        ageRating = ageRating ?: inventory.metadata?.ageRating,
        contentRating = contentRating ?: inventory.metadata?.contentRating,
        goodreadsRating = goodreadsRating ?: inventory.metadata?.goodreadsRating,
        hardcoverId = hardcoverId ?: inventory.metadata?.hardcoverId,
        hardcoverBookId = hardcoverBookId ?: inventory.metadata?.hardcoverBookId,
    )
    val files = listOfNotNull(inventory.primaryFile) + inventory.alternativeFormats.orEmpty()
    val ebook = files.firstOrNull { isGrimmoryEbookType(it.resolvedType()) }
    val hasAudio = files.any { isGrimmoryAudioType(it.resolvedType()) }
    return if (ebook != null && hasAudio) {
        identified.copy(
            primaryFile = ebook,
            primaryFileType = ebook.resolvedType(),
            primaryFileName = ebook.fileName,
            alternativeFormats = files.filterNot { it == ebook },
        )
    } else {
        identified.copy(
            primaryFile = inventory.primaryFile ?: primaryFile,
            primaryFileType = primaryFileType ?: inventory.primaryFile?.resolvedType(),
            primaryFileName = primaryFileName ?: inventory.primaryFile?.fileName,
            alternativeFormats = inventory.alternativeFormats ?: alternativeFormats,
        )
    }
}

private val audioTypes = setOf("AUDIOBOOK", "MP3", "M4A", "M4B", "FLAC", "OGG", "OPUS", "WAV", "AAC")
private val ebookTypes = setOf("EPUB", "PDF", "CBX", "CBR", "CBZ", "FB2", "MOBI", "AZW", "AZW3")

internal fun isGrimmoryAudioType(value: String?): Boolean =
    value?.uppercase()?.let { it in audioTypes || it.startsWith("AUDIO") } == true

internal fun isGrimmoryEbookType(value: String?): Boolean =
    value?.uppercase()?.let { it in ebookTypes } == true

internal fun BookSummaryDto.hasAudioFormat(): Boolean {
    val types = buildList {
        add(primaryFileType)
        add(primaryFile?.resolvedType())
        fileTypes?.let { addAll(it) }
        files?.mapNotNull { it.resolvedType() }?.let { addAll(it) }
        alternativeFormats?.mapNotNull { it.resolvedType() }?.let { addAll(it) }
    }
    return types.any(::isGrimmoryAudioType) ||
        audiobookCoverUpdatedOn != null ||
        thumbnailUrl?.contains("/audiobook-", ignoreCase = true) == true
}

internal fun BookSummaryDto.hasEbookFormat(): Boolean {
    val types = buildList {
        add(primaryFileType)
        add(primaryFile?.resolvedType())
        fileTypes?.let { addAll(it) }
        files?.mapNotNull { it.resolvedType() }?.let { addAll(it) }
        alternativeFormats?.mapNotNull { it.resolvedType() }?.let { addAll(it) }
    }
    return types.any(::isGrimmoryEbookType)
}

internal fun BookDetailDto.hasAudioFormat(): Boolean {
    val types = buildList {
        add(primaryFileType)
        add(primaryFile?.resolvedType())
        fileTypes?.let { addAll(it) }
        files?.mapNotNull { it.resolvedType() }?.let { addAll(it) }
    }
    return types.any(::isGrimmoryAudioType) ||
        audiobookProgress != null ||
        audiobookCoverUpdatedOn != null ||
        thumbnailUrl?.contains("/audiobook-", ignoreCase = true) == true
}

internal fun BookDetailDto.hasEbookFormat(): Boolean {
    val types = buildList {
        add(primaryFileType)
        add(primaryFile?.resolvedType())
        fileTypes?.let { addAll(it) }
        files?.mapNotNull { it.resolvedType() }?.let { addAll(it) }
    }
    return types.any(::isGrimmoryEbookType) || epubProgress != null || pdfProgress != null || cbxProgress != null
}

internal fun ambiguousAudioTitle(title: String): Boolean {
    val value = title.trim().lowercase()
    return value.isEmpty() ||
        value == "unknown" || value == "unknown title" || value == "untitled"
}

internal fun audioTitleKey(title: String, author: String?) = title.trim().lowercase() to author.orEmpty().trim().lowercase()

internal fun <T> Iterable<T>.duplicateAudioTitles(key: (T) -> Pair<String, String>?): Set<Pair<String, String>> =
    mapNotNull(key).groupingBy { it }.eachCount().filterValues { it > 1 }.keys

@Singleton
class GrimmoryAudioTitleIndex @Inject constructor() {
    private class Titles {
        val byBook = HashMap<String, Pair<String, String>>()
        val books = HashMap<Pair<String, String>, MutableSet<String>>()
    }

    private val libraries = ConcurrentHashMap<Pair<String, String?>, Titles>()

    internal fun isDuplicate(connectionId: String, libraryId: String?, bookId: String, title: Pair<String, String>): Boolean {
        val titles = libraries.getOrPut(connectionId to libraryId) { Titles() }
        return synchronized(titles) {
            val previous = titles.byBook.put(bookId, title)
            if (previous != null && previous != title) titles.books[previous]?.remove(bookId)
            titles.books.getOrPut(title) { mutableSetOf() }.apply { add(bookId) }.size > 1
        }
    }

    internal fun isKnownDuplicate(connectionId: String, book: Book): Boolean {
        val key = book.audioTitleKey() ?: return false
        val titles = libraries[connectionId to book.libraryId] ?: return false
        return synchronized(titles) {
            titles.byBook[book.id] == key && (titles.books[key]?.size ?: 0) > 1
        }
    }

    fun clear() = libraries.clear()
}

private fun Book.audioTitleKey() =
    if (mediaType == AppMediaType.AUDIOBOOK && !hasEbook && !id.startsWith(GRIMMORY_COMPANION_AUDIOBOOK_ID_PREFIX)) {
        audioTitleKey(title, author)
    } else null

internal fun unresolvedAudioTitleIds(books: List<Book>, preferServerTitles: Boolean = false): Set<String> {
    val audiobooks = books.filter { it.mediaType == AppMediaType.AUDIOBOOK }
    val duplicates = if (preferServerTitles) emptySet() else audiobooks.distinctBy { it.id }.duplicateAudioTitles { it.audioTitleKey() }
    return audiobooks
        .filter { ambiguousAudioTitle(it.title) || it.audioTitleKey() in duplicates }
        .mapTo(mutableSetOf()) { it.id }
}

internal fun resolveGrimmoryTitle(
    title: String,
    mediaType: AppMediaType,
    file: BookFileDto?,
    primaryFileName: String? = null,
    duplicate: Boolean = false,
): String {
    if (mediaType == AppMediaType.AUDIOBOOK) {
        if (!duplicate && !ambiguousAudioTitle(title)) return title.trim()
        titleFromPrimaryFileName(primaryFileName)?.let { return it }
    } else if (title.isNotBlank()) return title
    return titleFromPrimaryFileName(file?.fileName ?: file?.filePath ?: file?.fileSubPath)
        ?: title.ifBlank { "Untitled" }
}

internal fun BookDetailDto.hasEpubMediaOverlay(): Boolean {
    val fields = buildList {
        add(primaryFileType)
        fileTypes?.let { addAll(it) }
        files?.mapNotNull { it.bookType }?.let { addAll(it) }
    }.filterNotNull().joinToString("|") { it.lowercase() }

    val hasEpub = fields.contains("epub")
    val hasOverlaySignal =
        fields.contains("media-overlay") ||
        fields.contains("media_overlay") ||
        fields.contains("smil") ||
        fields.contains("epub3-mo") ||
        fields.contains("epub3mo") ||
        fields.contains("overlay")

    return hasEpub && hasOverlaySignal
}

internal fun String?.toMediaType(): AppMediaType {
    return when (this?.uppercase()) {
        "AUDIOBOOK", "MP3", "M4A", "M4B", "FLAC", "OGG", "OPUS", "WAV" -> AppMediaType.AUDIOBOOK
        else -> AppMediaType.EBOOK
    }
}

internal fun toReadStatus(readStatus: String?): ReadStatus {
    return when (readStatus?.uppercase()) {
        "IN_PROGRESS", "READING", "RE_READING" -> ReadStatus.IN_PROGRESS
        "ON_HOLD", "PAUSED", "PARTIALLY_READ" -> ReadStatus.ON_HOLD
        "COMPLETED", "READ" -> ReadStatus.COMPLETED
        else -> ReadStatus.UNREAD
    }
}

internal fun ReadStatus.toGrimmoryWireStatus(): String = when (this) {
    ReadStatus.UNREAD -> "UNREAD"
    ReadStatus.IN_PROGRESS -> "READING"
    ReadStatus.ON_HOLD -> "PAUSED"
    ReadStatus.COMPLETED -> "READ"
}

internal fun grimmoryHardcoverBookId(raw: String?): Int? = raw?.trim()?.toIntOrNull()?.takeIf { it > 0 }

internal fun grimmoryHardcoverSlug(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

internal fun grimmoryPercentFraction(percent: Float?): Float? =
    percent?.let { (it / 100f).coerceIn(0f, 1f) }

internal fun grimmoryReadProgressFraction(readProgress: Float?, koreaderProgressPresent: Boolean): Float? =
    if (koreaderProgressPresent) readProgress?.coerceIn(0f, 1f) else grimmoryPercentFraction(readProgress)

private fun BookDetailDto.progressFraction(includeAudiobook: Boolean = false): Float =
    grimmoryReadProgressFraction(readProgress, koreaderProgress != null)
        ?: grimmoryPercentFraction(audiobookProgress?.percentage)?.takeIf { includeAudiobook }
        ?: grimmoryPercentFraction(epubProgress?.percentage)
        ?: grimmoryPercentFraction(pdfProgress?.percentage)
        ?: grimmoryPercentFraction(cbxProgress?.percentage)
        ?: 0f

internal suspend fun GrimmoryApi.withLibraryBookCounts(libraries: List<LibraryDto>): List<LibraryDto> = coroutineScope {
    if (libraries.all { it.bookCount != null }) return@coroutineScope libraries
    val permits = Semaphore(4)
    libraries.map { library ->
        async {
            if (library.bookCount != null) return@async library
            val count = withTimeoutOrNull(4_000) {
                permits.withPermit {
                    runSuspendCatching {
                        val response = getCatalogBooks(
                            facets = listOf(grimmoryFacet("library", library.id)),
                            sort = "-addedOn", page = 0, size = 1,
                        ).catalogResponse()
                        val page = (response.body() as? JsonObject)?.get("page") as? JsonObject
                        (page?.get("totalElements") as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
                    }.getOrNull()
                }
            }
            library.copy(bookCount = count)
        }
    }.awaitAll()
}

internal fun LibraryDto.toLibrary() = Library(
    id = id,
    name = name,
    bookCount = bookCount ?: 0,
)

internal fun BookSummaryDto.audioTitleKey() =
    if ((primaryFile?.bookType ?: primaryFileType).toMediaType() == AppMediaType.AUDIOBOOK && !hasEbookFormat()) {
        audioTitleKey(title, authors?.joinToString(", "))
    } else null

internal fun BookDetailDto.audioTitleKey() =
    if (resolvedMediaType() == AppMediaType.AUDIOBOOK && !hasEbookFormat()) {
        audioTitleKey(title, authors?.joinToString(", "))
    } else null

internal fun BookSummaryDto.toBook(
    serverUrl: String,
    token: String?,
    progressFraction: Float,
    duplicate: Boolean = false,
): Book {
    val effectivePrimaryFileType = primaryFile?.bookType ?: primaryFileType
    val mediaType = effectivePrimaryFileType.toMediaType()
    val resolvedTitle = resolveGrimmoryTitle(title, mediaType, primaryFile, primaryFileName, duplicate)
    val normalizedReadStatus = readStatus?.uppercase()
    val hasAudio = mediaType == AppMediaType.AUDIOBOOK || hasAudioFormat()
    val hasEbook = mediaType == AppMediaType.EBOOK || hasEbookFormat()
    return Book(
        id = id,
        title = resolvedTitle,
        author = authors?.joinToString(", "),
        narrator = narrator,
        coverUrl = resolveCoverUrl(serverUrl, thumbnailUrl, id, mediaType, token),
        primaryFileType = effectivePrimaryFileType,
        seriesName = seriesName,
        seriesNumber = seriesNumber,
        libraryId = libraryId,
        libraryName = libraryName,
        addedOn = parseServerDate(addedOn),
        lastReadTime = grimmoryLocalReadTime(lastReadTime, mediaType),
        readProgress = progressFraction,
        readStatus = toReadStatus(readStatus),
        serverReadStatus = normalizedReadStatus,
        isFinished = progressFraction >= FINISHED_PROGRESS_THRESHOLD || normalizedReadStatus == "READ" || dateFinished != null,
        hideFromContinue = normalizedReadStatus == "ABANDONED",
        personalRating = personalRating?.div(2f),
        source = BookSource.GRIMMORY,
        mediaType = mediaType,
        hasAudio = hasAudio,
        hasEbook = hasEbook,
        publishedDate = publishedDate,
        goodreadsRating = goodreadsRating,
        hardcoverBookId = grimmoryHardcoverBookId(hardcoverBookId),
        hardcoverSlug = grimmoryHardcoverSlug(hardcoverId),
        pageCount = pageCount,
        publisher = publisher,
        categories = categories.orEmpty(),
        language = language,
        isbn13 = isbn13 ?: isbn10,
    )
}

internal fun BookDetailDto.toBook(serverUrl: String, token: String? = null, duplicate: Boolean = false): Book {
    val mediaType = resolvedMediaType()
    val normalizedReadStatus = readStatus?.uppercase()
    val hasAudio = mediaType == AppMediaType.AUDIOBOOK || hasAudioFormat()
    val hasEbook = mediaType == AppMediaType.EBOOK || hasEbookFormat()
    return Book(
        id = id,
        title = resolveGrimmoryTitle(title, mediaType, selectedFile(), duplicate = duplicate),
        subtitle = subtitle,
        author = authors?.joinToString(", "),
        description = description,
        coverUrl = resolveCoverUrl(serverUrl, thumbnailUrl, id, mediaType, token),
        categories = categories ?: emptyList(),
        publisher = publisher,
        publishedDate = publishedDate,
        pageCount = pageCount,
        isbn13 = isbn13,
        language = language,
        goodreadsRating = goodreadsRating,
        hardcoverBookId = grimmoryHardcoverBookId(hardcoverBookId),
        hardcoverSlug = grimmoryHardcoverSlug(hardcoverId),
        libraryId = libraryId,
        libraryName = libraryName,
        seriesName = seriesName,
        seriesNumber = seriesNumber,
        addedOn = parseServerDate(addedOn),
        lastReadTime = grimmoryLocalReadTime(lastReadTime, mediaType),
        readProgress = progressFraction(),
        readStatus = toReadStatus(readStatus),
        serverReadStatus = normalizedReadStatus,
        personalRating = personalRating?.div(2f),
        primaryFileType = selectedFile()?.bookType ?: primaryFileType,
        shelves = shelves.orEmpty().map { it.name },
        epubProgress = progressFraction(),
        epubLocator = epubProgress?.cfi ?: pdfProgress?.page?.let { "{\"page\":$it}" } ?: cbxProgress?.page?.let { "cbz-page:$it" },
        readAlongAvailable = hasEpubMediaOverlay(),
        currentTime = grimmoryAudiobookPositionSeconds(audiobookProgress, null),
        isFinished = progressFraction(includeAudiobook = true) >= FINISHED_PROGRESS_THRESHOLD || normalizedReadStatus == "READ" || dateFinished != null,
        hideFromContinue = normalizedReadStatus == "ABANDONED",
        source = BookSource.GRIMMORY,
        mediaType = mediaType,
        hasAudio = hasAudio,
        hasEbook = hasEbook,
    )
}

internal fun Book.companionAudiobook(serverUrl: String, token: String? = null): Book? {
    if (source != BookSource.GRIMMORY || mediaType != AppMediaType.EBOOK || !hasAudio) return null
    if (id.startsWith(GRIMMORY_COMPANION_AUDIOBOOK_ID_PREFIX)) return null
    val rawId = id.grimmoryServerBookId()
    return copy(
        id = grimmoryCompanionAudiobookId(rawId),
        mediaType = AppMediaType.AUDIOBOOK,
        primaryFileType = "AUDIOBOOK",
        coverUrl = resolveCoverUrl(serverUrl, null, rawId, AppMediaType.AUDIOBOOK, token),
        epubProgress = null,
        epubLocator = null,
        readAlongAvailable = false,
        hasAudio = true,
        hasEbook = true,
    )
}

data class GrimmoryWirePosition(val positionData: String, val positionHref: String?)

internal fun AudiobookInfoDto.trackStartsByIndex(): Map<Int, Long> {
    var running = 0L
    val out = HashMap<Int, Long>()
    tracks.orEmpty().forEachIndexed { position, track ->
        val start = track.cumulativeStartMs ?: running
        out[track.index.takeIf { it >= 0 } ?: position] = start
        running = start + (track.durationMs ?: 0L)
    }
    return out
}

internal fun grimmoryEncodeAudiobookPosition(
    globalMs: Long,
    multiFile: Boolean,
    trackStartsByIndex: Map<Int, Long>?,
): GrimmoryWirePosition {
    val g = globalMs.coerceAtLeast(0L)
    if (multiFile && !trackStartsByIndex.isNullOrEmpty()) {
        val (trackIndex, trackStart) = trackStartsByIndex.entries
            .filter { it.value <= g }
            .maxByOrNull { it.value }
            ?.toPair()
            ?: (0 to 0L)
        return GrimmoryWirePosition((g - trackStart).coerceAtLeast(0L).toString(), trackIndex.toString())
    }
    return GrimmoryWirePosition(g.toString(), null)
}

internal fun grimmoryGlobalAudiobookPositionMs(
    progress: AudiobookProgressDto?,
    trackStartsByIndex: Map<Int, Long>?,
): Long? {
    val ab = progress ?: return null
    val local = ab.positionMs ?: return null
    val trackIndex = ab.trackIndex
    if (trackIndex != null && trackIndex > 0) {
        val start = trackStartsByIndex?.get(trackIndex) ?: return null
        return start + local
    }
    return local
}

private fun grimmoryAudiobookPositionSeconds(
    progress: AudiobookProgressDto?,
    trackStartsByIndex: Map<Int, Long>?,
): Long = (grimmoryGlobalAudiobookPositionMs(progress, trackStartsByIndex) ?: 0L).coerceAtLeast(0L) / 1000L

internal fun grimmoryAudiobookProgressSnapshot(
    body: GrimmoryAppBookProgressDto,
    updatedAtMs: Long?,
): SyncSnapshot? {
    val ebookProgressPresent = body.epubProgress != null || body.pdfProgress != null || body.cbxProgress != null
    val globalRead = body.readStatus.equals("READ", ignoreCase = true)
    val audiobookPct = grimmoryPercentFraction(body.audiobookProgress?.percentage)
    val rawPct = audiobookPct
        ?: grimmoryReadProgressFraction(body.readProgress, body.koreaderProgress != null)?.takeUnless { ebookProgressPresent }
    val finished = globalRead && (!ebookProgressPresent || (audiobookPct ?: 0f) >= FINISHED_PROGRESS_THRESHOLD)
    val pct = rawPct ?: if (finished) 1f else return null
    if (pct <= 0f && !finished) return null
    return SyncSnapshot(
        percentage = if (finished) maxOf(pct, 1f) else pct,
        source = "Grimmory",
        updatedAt = updatedAtMs,
        finished = finished,
    )
}

internal fun grimmoryEbookProgressSnapshot(
    body: GrimmoryAppBookProgressDto,
    updatedAtMs: Long?,
    audioProgressPresent: Boolean = body.audiobookProgress != null,
): SyncSnapshot? {
    val globalRead = body.readStatus.equals("READ", ignoreCase = true)
    val epubProgress = body.epubProgress
    val formatPct = grimmoryPercentFraction(epubProgress?.percentage)
        ?: grimmoryPercentFraction(body.pdfProgress?.percentage)
        ?: grimmoryPercentFraction(body.cbxProgress?.percentage)
        ?: body.koreaderProgress?.percentage?.takeUnless { audioProgressPresent }?.coerceIn(0f, 1f)
    val rawPct = formatPct
        ?: grimmoryReadProgressFraction(body.readProgress, body.koreaderProgress != null)?.takeUnless { audioProgressPresent }
    val finished = globalRead && (!audioProgressPresent || (formatPct ?: 0f) >= FINISHED_PROGRESS_THRESHOLD)
    val pct = rawPct ?: if (finished) 1f else return null
    if (pct <= 0f && !finished) return null
    val exactCfi = epubProgress?.cfi
        ?.trim()
        ?.takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi)
    return SyncSnapshot(
        percentage = if (finished) maxOf(pct, 1f) else pct,
        epubCfi = exactCfi,
        href = exactCfi?.let { epubProgress.href?.trim()?.takeIf(String::isNotBlank) },
        locatorJson = body.pdfProgress?.page?.let { "{\"page\":$it}" }
            ?: body.cbxProgress?.page?.let { "cbz-page:$it" },
        source = "Grimmory",
        updatedAt = updatedAtMs,
        finished = finished,
    )
}

internal fun grimmoryPositionedEbookSnapshot(
    snapshot: SyncSnapshot,
    appHref: String?,
    detail: EbookProgressObjectDto,
): SyncSnapshot {
    if (snapshot.epubCfi != null || snapshot.locatorJson != null) return snapshot
    val href = detail.href?.trim()?.takeIf(String::isNotBlank) ?: return snapshot
    val expectedHref = appHref?.trim()?.takeIf(String::isNotBlank)
    if (expectedHref != null && expectedHref != href) return snapshot
    detail.cfi?.trim()?.takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi)?.let { cfi ->
        return snapshot.copy(epubCfi = cfi, href = href)
    }
    val chapterProgress = grimmoryPercentFraction(detail.contentSourceProgressPercent) ?: return snapshot
    val locator = buildJsonObject {
        put("href", href)
        put("type", "application/xhtml+xml")
        put("locations", buildJsonObject {
            put("progression", chapterProgress.toDouble())
            put("totalProgression", snapshot.percentage.toDouble().coerceIn(0.0, 1.0))
        })
    }
    return snapshot.copy(href = href, locatorJson = locator.toString())
}

internal fun mergeListedAudiobook(
    book: Book,
    detail: BookDetailDto?,
    info: AudiobookInfoDto?,
    serverUrl: String? = null,
    token: String? = null,
): Book {
    var enriched = book

    if (detail != null) {
        val detailProgress = grimmoryPercentFraction(detail.audiobookProgress?.percentage) ?: 0f
        val detailCurrentTime = grimmoryAudiobookPositionSeconds(detail.audiobookProgress, info?.trackStartsByIndex())

        enriched = enriched.copy(
            title = if (ambiguousAudioTitle(book.title)) {
                resolveGrimmoryTitle(detail.title.ifBlank { book.title }, AppMediaType.AUDIOBOOK, detail.selectedFile())
            } else book.title,
            author = detail.authors?.joinToString(", ")?.takeIf { it.isNotBlank() } ?: enriched.author,
            description = detail.description ?: enriched.description,
            publisher = detail.publisher ?: enriched.publisher,
            libraryName = detail.libraryName ?: enriched.libraryName,
            coverUrl = serverUrl?.let { resolveCoverUrl(it, detail.thumbnailUrl, detail.id, AppMediaType.AUDIOBOOK, token) } ?: enriched.coverUrl,
            readProgress = detailProgress.takeIf { it > 0f } ?: enriched.readProgress,
            currentTime = detailCurrentTime.takeIf { it > 0L } ?: enriched.currentTime,
            isFinished = detailProgress >= FINISHED_PROGRESS_THRESHOLD || detail.readStatus == "READ" || detail.dateFinished != null || enriched.isFinished,
            hideFromContinue = detail.readStatus == "ABANDONED" || enriched.hideFromContinue,
            addedOn = parseServerDate(detail.addedOn).takeIf { it > 0 } ?: enriched.addedOn,
            lastReadTime = grimmoryLocalReadTime(detail.lastReadTime, AppMediaType.AUDIOBOOK).takeIf { it > 0 } ?: enriched.lastReadTime,
            hasAudio = enriched.hasAudio || detail.hasAudioFormat(),
            hasEbook = enriched.hasEbook || detail.hasEbookFormat(),
        )
    }

    if (info != null) {
        enriched = enriched.copy(
            author = info.author?.takeIf { it.isNotBlank() } ?: enriched.author,
            narrator = info.narrator?.takeIf { it.isNotBlank() } ?: enriched.narrator,
            duration = info.durationMs?.div(1000L)?.takeIf { it > 0L } ?: enriched.duration,
            codec = info.codec ?: enriched.codec,
            bitrate = info.bitrate ?: enriched.bitrate,
            sampleRate = info.sampleRate ?: enriched.sampleRate,
            channels = info.channels ?: enriched.channels,
            chapters = info.chapters.orEmpty().mapIndexed { index, chapter ->
                val startMs = chapter.startTimeMs.coerceAtLeast(0L)
                val endMsFromApi = chapter.endTimeMs.coerceAtLeast(0L)
                val durationMs = chapter.durationMs?.coerceAtLeast(0L)
                val resolvedEndMs = when {
                    endMsFromApi > startMs -> endMsFromApi
                    durationMs != null && durationMs > 0L -> startMs + durationMs
                    else -> startMs
                }
                Chapter(
                    index = chapter.index.takeIf { it >= 0 } ?: index,
                    title = chapter.title ?: "Chapter ${index + 1}",
                    startTime = startMs / 1000,
                    endTime = resolvedEndMs / 1000,
                )
            },
            audioTracks = info.tracks.orEmpty().mapIndexed { index, track ->
                AudioTrack(
                    index = track.index.takeIf { it >= 0 } ?: index,
                    fileName = track.fileName ?: "Track ${index + 1}",
                    title = track.title,
                    durationMs = track.durationMs ?: 0L,
                    fileSizeBytes = track.fileSizeBytes ?: 0L,
                    cumulativeStartMs = track.cumulativeStartMs ?: 0L,
                )
            },
        )
    }

    return enriched
}

internal fun mergeListedEbook(book: Book, detail: BookDetailDto, serverUrl: String, token: String? = null): Book {
    val rawProgress = detail.progressFraction()
    val selectedFile = detail.selectedFile()
    val resolvedTitle = resolveGrimmoryTitle(detail.title.ifBlank { book.title }, AppMediaType.EBOOK, selectedFile)
    return book.copy(
        title = resolvedTitle,
        subtitle = detail.subtitle ?: book.subtitle,
        author = detail.authors?.joinToString(", ")?.takeIf { it.isNotBlank() } ?: book.author,
        description = detail.description ?: book.description,
        publisher = detail.publisher ?: book.publisher,
        language = detail.language ?: book.language,
        pageCount = detail.pageCount ?: book.pageCount,
        categories = detail.categories ?: book.categories,
        primaryFileType = selectedFile?.bookType ?: detail.primaryFileType ?: book.primaryFileType,
        coverUrl = resolveCoverUrl(serverUrl, detail.thumbnailUrl, detail.id, AppMediaType.EBOOK, token),
        readProgress = rawProgress.takeIf { it > 0f } ?: book.readProgress,
        epubProgress = rawProgress.takeIf { it > 0f } ?: book.epubProgress,
        epubLocator = detail.epubProgress?.cfi ?: detail.pdfProgress?.page?.let { "{\"page\":$it}" } ?: detail.cbxProgress?.page?.let { "cbz-page:$it" } ?: book.epubLocator,
        isFinished = rawProgress >= FINISHED_PROGRESS_THRESHOLD || detail.readStatus == "READ" || detail.dateFinished != null || book.isFinished,
        hideFromContinue = detail.readStatus == "ABANDONED" || book.hideFromContinue,
        addedOn = parseServerDate(detail.addedOn).takeIf { it > 0 } ?: book.addedOn,
        lastReadTime = grimmoryLocalReadTime(detail.lastReadTime, AppMediaType.EBOOK).takeIf { it > 0 } ?: book.lastReadTime,
        libraryName = detail.libraryName ?: book.libraryName,
        hasAudio = book.hasAudio || detail.hasAudioFormat(),
        hasEbook = book.hasEbook || detail.hasEbookFormat(),
    )
}

private fun grimmoryLocalReadTime(value: String?, mediaType: AppMediaType): Long {
    val timestamp = parseServerDate(value)
    val now = System.currentTimeMillis()
    if (timestamp <= now) return timestamp
    return if (mediaType == AppMediaType.EBOOK) 0L else now
}

internal suspend fun resolveAmbiguousAudiobookTitles(
    books: List<Book>,
    api: GrimmoryApi,
    audiobookTitleOverrideCache: MutableMap<String, String>,
    audiobookDurationOverrideCache: MutableMap<String, Long> = mutableMapOf(),
    preferServerTitles: Boolean = false,
): List<Book> = coroutineScope {
    if (books.isEmpty()) return@coroutineScope books

    val audiobookBooks = books.filter { it.mediaType == AppMediaType.AUDIOBOOK }
    if (audiobookBooks.isEmpty()) return@coroutineScope books

    val unresolved = unresolvedAudioTitleIds(books, preferServerTitles)
    val candidates = audiobookBooks
        .filter { it.id in unresolved || it.duration <= 0L }
        .distinctBy { it.id }
        .take(40)

    if (candidates.isEmpty()) return@coroutineScope books

    data class ResolvedFields(val title: String?, val durationSeconds: Long?)

    val semaphore = Semaphore(6)
    val resolved = candidates.map { book ->
        async {
            val needsFallback = book.id in unresolved
            val cachedTitle = audiobookTitleOverrideCache[book.id].takeIf { needsFallback }
            val cachedDuration = audiobookDurationOverrideCache[book.id]
            if (!cachedTitle.isNullOrBlank() && cachedDuration != null && cachedDuration > 0L) {
                return@async book.id to ResolvedFields(cachedTitle, cachedDuration)
            }

            semaphore.withPermit {
                val needsTitle = needsFallback && cachedTitle.isNullOrBlank()
                val needsDuration = book.duration <= 0L && (cachedDuration == null || cachedDuration <= 0L)
                val rawBookId = book.id.grimmoryServerBookId()

                val detail = if (needsTitle) {
                    runSuspendCatching { api.getBook(rawBookId, withDescription = false) }.getOrNull()?.body()?.toBookDetailDto()
                } else null

                val resolvedTitle = cachedTitle?.takeIf { it.isNotBlank() }
                    ?: detail
                        ?.let {
                            resolveGrimmoryTitle(
                                it.title, AppMediaType.AUDIOBOOK, it.selectedFile(),
                                duplicate = !it.hasEbookFormat() && !ambiguousAudioTitle(book.title),
                            )
                        }
                        ?.takeIf { it.isNotBlank() }

                val resolvedDurationSeconds = if (needsDuration) {
                    runSuspendCatching { api.getAudiobookInfo(rawBookId) }.getOrNull()?.body()
                        ?.durationMs
                        ?.div(1000L)
                        ?.takeIf { it > 0L }
                } else {
                    cachedDuration
                }

                if (!resolvedTitle.isNullOrBlank()) {
                    audiobookTitleOverrideCache[book.id] = resolvedTitle
                }
                if (resolvedDurationSeconds != null && resolvedDurationSeconds > 0L) {
                    audiobookDurationOverrideCache[book.id] = resolvedDurationSeconds
                }
                if (!resolvedTitle.isNullOrBlank() || (resolvedDurationSeconds != null && resolvedDurationSeconds > 0L)) {
                    book.id to ResolvedFields(resolvedTitle, resolvedDurationSeconds)
                } else {
                    null
                }
            }
        }
    }.awaitAll().filterNotNull().toMap()

    if (resolved.isEmpty()) return@coroutineScope books
    books.map { book ->
        val fields = resolved[book.id] ?: return@map book
        val newTitle = fields.title?.takeIf { it.isNotBlank() }
        val newDuration = fields.durationSeconds?.takeIf { it > 0L }
        when {
            newTitle != null && newDuration != null -> book.copy(title = newTitle, duration = newDuration)
            newTitle != null -> book.copy(title = newTitle)
            newDuration != null -> book.copy(duration = newDuration)
            else -> book
        }
    }
}

internal fun rewriteLegacyCoverPath(path: String, mediaType: AppMediaType): String {
    if (!path.startsWith("/api/books/")) return path
    val withoutPrefix = path.removePrefix("/api/books/")
    val slashIdx = withoutPrefix.indexOf('/')
    if (slashIdx < 0) return path
    val bookId = withoutPrefix.substring(0, slashIdx)
    val suffix = withoutPrefix.substring(slashIdx)
    return when (suffix) {
        "/cover" -> when (mediaType) {
            AppMediaType.AUDIOBOOK -> "/api/v1/media/book/$bookId/audiobook-thumbnail"
            else -> "/api/v1/media/book/$bookId/cover"
        }
        "/thumbnail" -> when (mediaType) {
            AppMediaType.AUDIOBOOK -> "/api/v1/media/book/$bookId/audiobook-thumbnail"
            else -> "/api/v1/media/book/$bookId/thumbnail"
        }
        "/audiobook-cover" -> "/api/v1/media/book/$bookId/audiobook-cover"
        "/audiobook-thumbnail" -> "/api/v1/media/book/$bookId/audiobook-thumbnail"
        else -> "/api/v1/media/book/$bookId$suffix"
    }
}

@Suppress("UNUSED_PARAMETER")
internal fun resolveCoverUrl(serverUrl: String, path: String?, bookId: String, mediaType: AppMediaType, token: String? = null): String {
    val resolvedPath = when {
        path.isNullOrBlank() -> fallbackCoverPath(bookId, mediaType)
        path.startsWith("http://") || path.startsWith("https://") -> return rewriteLegacyCoverUrl(path, mediaType)
        path.startsWith("/api/books/") -> rewriteLegacyCoverPath(path, mediaType)
        else -> path
    }

    return "${serverUrl.trimEnd('/')}${if (resolvedPath.startsWith('/')) resolvedPath else "/$resolvedPath"}"
}

internal fun rewriteLegacyCoverUrl(url: String, mediaType: AppMediaType): String {
    val schemeEnd = url.indexOf("//").takeIf { it >= 0 } ?: return url
    val slashAfterHost = url.indexOf('/', schemeEnd + 2).takeIf { it >= 0 } ?: return url
    val path = url.substring(slashAfterHost)
    val rewritten = rewriteLegacyCoverPath(path, mediaType)
    return if (rewritten != path) url.substring(0, slashAfterHost) + rewritten else url
}

internal fun fallbackCoverPath(bookId: String, mediaType: AppMediaType): String {
    return when (mediaType) {
        AppMediaType.AUDIOBOOK -> "/api/v1/media/book/$bookId/audiobook-thumbnail"
        else -> "/api/v1/media/book/$bookId/cover"
    }
}
