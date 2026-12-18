package com.enve.bookorbit

import com.enve.bookorbit.dto.EnveAudioPositionDto
import com.enve.bookorbit.dto.BookOrbitCurrentlyReadingBookDto
import com.enve.core.data.local.CachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.SyncSnapshot
import java.time.Instant
import kotlin.math.roundToLong

internal data class LibraryContinueFeed(
    val books: List<Book> = emptyList(),
    val updates: List<EnveHearthUpdate> = emptyList(),
)

internal data class EnveHearthUpdate(
    val bookId: String,
    val snapshot: SyncSnapshot,
    val resetTracks: Set<Int> = emptySet(),
) {
    fun matchesTracks(tracks: List<AudioTrack>): Boolean {
        if (resetTracks.isEmpty()) return true
        val known = tracks.mapNotNull { it.fileId?.toIntOrNull() }.toSet()
        return known.isEmpty() || known == resetTracks
    }
}

fun interface EnveHearthProgressHandler {
    suspend fun apply(book: CachedBook, snapshot: SyncSnapshot, sequence: Long): Boolean
}

private val continueRange = 0.001f..0.999f

internal fun EnveAudioPositionDto.snapshot(): SyncSnapshot? {
    val position = globalPositionMs?.takeIf { it >= 0 } ?: return null
    val progress = percentage?.takeIf { it in 0.0..100.0 } ?: return null
    return SyncSnapshot(
        percentage = (progress / 100.0).toFloat(),
        positionMs = position,
        locatorJson = null,
        updatedAt = bookOrbitDateMillis(updatedAt),
        source = BookSource.ENVE_LIBRARY.displayName,
    )
}

internal fun BookOrbitCurrentlyReadingBookDto.matchesAudioTrack(book: Book, cached: List<AudioTrack>): Boolean {
    if (book.source != BookSource.ENVE_LIBRARY) return true
    val reported = listOfNotNull(audioPosition?.currentFileId, audioFile?.id)
    if (reported.isEmpty()) return true
    if (reported.any { it <= 0 }) return false
    return listOf(book.audioTracks, cached).all { tracks ->
        val ids = tracks.mapNotNull { it.fileId?.toIntOrNull() }
        ids.isEmpty() || ids.containsAll(reported)
    }
}

internal fun BookOrbitCurrentlyReadingBookDto.continueFeed(
    book: Book,
    ebookFileId: Int?,
    cached: List<AudioTrack> = emptyList(),
): LibraryContinueFeed {
    val native = book.source == BookSource.ENVE_LIBRARY
    if (native && book.id != bookId.toString()) return LibraryContinueFeed()
    val text = ebookFileId?.let { id -> positions.firstOrNull { it.fileId == id } }
    val reading = text?.fileId?.let { id ->
        if (native) text.toEnveSnapshot(id) else text.toEbookSnapshot(id)
    }
    val listening = audioPosition?.takeIf { book.mediaType == AppMediaType.AUDIOBOOK && matchesAudioTrack(book, cached) }?.snapshot()
    val resumes = listOfNotNull(book.resumeAt(false, reading), book.resumeAt(true, listening))
    if (!native || book.mediaType != AppMediaType.AUDIOBOOK || !book.hasEbook) {
        return LibraryContinueFeed(resumes)
    }
    val updates = listOfNotNull(
        reading?.datedBoundary(book.id, text.percentage, text.textPositionUpdatedAt),
        listening?.datedBoundary(book.id, audioPosition.percentage, audioPosition.updatedAt),
    )
    return LibraryContinueFeed(resumes, updates)
}

private fun SyncSnapshot.datedBoundary(bookId: String, percent: Double?, date: String?): EnveHearthUpdate? {
    if (percentage in continueRange || percent == null || percent !in 0.0..100.0) return null
    val timestamp = updatedAt ?: return null
    if (percentage != (percent / 100.0).toFloat() || date == null || timestamp <= 0L) return null
    if (runCatching { Instant.parse(date).toEpochMilli() }.getOrNull() != timestamp) return null
    return EnveHearthUpdate(bookId, copy(finished = percentage > continueRange.endInclusive))
}

internal fun Book.resumeAt(listening: Boolean, snapshot: SyncSnapshot?, fallbackPercent: Double? = null): Book? {
    val fraction = snapshot?.percentage ?: fallbackPercent?.div(100.0)?.toFloat() ?: return null
    if (fraction !in continueRange) return null
    val timestamp = snapshot?.updatedAt ?: 0L
    return if (listening) {
        val seconds = snapshot?.positionMs?.div(1000L)
            ?: if (duration > 0L) (duration * fraction).roundToLong() else 1L
        copy(currentTime = seconds, readProgress = fraction, lastReadTime = timestamp)
    } else {
        copy(
            mediaType = AppMediaType.EBOOK,
            duration = 0L,
            currentTime = 0L,
            epubProgress = fraction,
            readProgress = fraction,
            epubLocator = snapshot?.locatorJson ?: epubLocator,
            lastReadTime = timestamp,
        )
    }
}
