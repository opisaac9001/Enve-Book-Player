package com.enve.hearth.home

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryEditionLink
import com.enve.hearth.library.SourceAttention
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal val TimeBudgetsMinutes = listOf(15, 30, 45, 60)

private const val POSITION_DIFFERENCE = 0.01f
private const val MAX_TIMED_CHOICES = 3
private const val MIN_READING_GAIN = 0.01

internal fun linkedCompanions(books: List<Book>, links: List<LibraryEditionLink>): Map<String, Book> {
    val byKey = books.associateBy { it.uniqueKey }
    return buildMap {
        links.forEach { link ->
            val ebook = byKey[link.ebookKey] ?: return@forEach
            val audiobook = byKey[link.audiobookKey] ?: return@forEach
            put(ebook.uniqueKey, audiobook)
            put(audiobook.uniqueKey, ebook)
        }
    }
}

internal fun positionsDiffer(book: Book, companion: Book): Boolean =
    abs(book.progress - companion.progress) >= POSITION_DIFFERENCE

internal enum class ResumeMode { READ, LISTEN }

internal data class ResumeAction(val mode: ResumeMode, val target: Book)

internal fun resumeActions(book: Book, companion: Book?, readingEnabled: Boolean): List<ResumeAction> {
    val editions = listOfNotNull(book, companion)
    val read = editions.firstOrNull { it.mediaType == AppMediaType.EBOOK }?.takeIf { readingEnabled }
    val listen = editions.firstOrNull { it.mediaType == AppMediaType.AUDIOBOOK }
    val actions = listOfNotNull(
        read?.let { ResumeAction(ResumeMode.READ, it) },
        listen?.let { ResumeAction(ResumeMode.LISTEN, it) },
    )
    return if (book.mediaType == AppMediaType.EBOOK) actions else actions.reversed()
}

internal data class OfflineItem(val book: Book, val missing: String?)

internal fun offlineShelf(
    downloaded: List<Book>,
    allBooks: List<Book>,
    links: List<LibraryEditionLink>,
    readingEnabled: Boolean,
): List<OfflineItem> {
    val byKey = allBooks.associateBy { it.uniqueKey }
    val counterpartKeys = buildMap {
        links.forEach {
            put(it.ebookKey, it.audiobookKey)
            put(it.audiobookKey, it.ebookKey)
        }
    }
    val seen = HashSet<String>()
    val items = downloaded.filter { it.isDownloaded }.mapNotNull { book ->
        if (!seen.add(book.uniqueKey)) return@mapNotNull null
        val counterpartKey = counterpartKeys[book.uniqueKey]
        val counterpart = counterpartKey?.let(byKey::get)
            ?.takeIf { readingEnabled || it.mediaType != AppMediaType.EBOOK }
        if (counterpart == null) return@mapNotNull OfflineItem(book, null)
        seen.add(counterpart.uniqueKey)
        OfflineItem(
            book,
            when {
                counterpart.isDownloaded -> null
                counterpart.mediaType == AppMediaType.EBOOK -> "Ebook not downloaded"
                else -> "Audiobook not downloaded"
            },
        )
    }
    return items.sortedBy { it.missing != null }
}

internal data class TimedChoice(
    val book: Book,
    val chapters: Int,
    val minutes: Int,
    val speed: Float,
    val reachProgress: Float? = null,
    val pages: Int? = null,
)

internal fun ebookProgress(book: Book): Float = maxOf(book.readProgress, book.epubProgress ?: 0f).coerceIn(0f, 1f)

internal fun timedCandidates(books: List<Book>, paces: Map<String, ObservedReadingPace> = emptyMap()): List<Book> = books.filter { book ->
    when (book.mediaType) {
        AppMediaType.AUDIOBOOK -> !book.isFinished &&
            book.chapters.isNotEmpty() &&
            book.chapters.any { it.endTime > book.currentTime }
        AppMediaType.EBOOK -> !book.isFinished && book.uniqueKey in paces && ebookProgress(book) < 1f
        AppMediaType.PODCAST -> false
    }
}

internal fun timedChoices(
    books: List<Book>,
    budgetMinutes: Int,
    defaultSpeed: Float,
    liveSpeeds: Map<String, Float> = emptyMap(),
    paces: Map<String, ObservedReadingPace> = emptyMap(),
): List<TimedChoice> {
    val budgetSeconds = budgetMinutes * 60.0
    return timedCandidates(books, paces).mapNotNull { book ->
        paces[book.uniqueKey]?.takeIf { book.mediaType == AppMediaType.EBOOK }?.let { pace ->
            return@mapNotNull timedReading(book, budgetMinutes, pace)
        }
        val speed = liveSpeeds[book.uniqueKey] ?: defaultSpeed
        if (speed <= 0f) return@mapNotNull null
        var listened = 0.0
        var chapters = 0
        for (chapter in book.chapters.sortedBy { it.startTime }) {
            if (chapter.endTime <= book.currentTime) continue
            val remaining = (chapter.endTime - maxOf(chapter.startTime, book.currentTime)) / speed.toDouble()
            if (listened + remaining > budgetSeconds) break
            listened += remaining
            chapters++
        }
        if (chapters == 0) null
        else TimedChoice(book, chapters, ceil(listened / 60.0).toInt().coerceAtLeast(1), speed)
    }.sortedByDescending { it.minutes }.take(MAX_TIMED_CHOICES)
}

private fun timedReading(book: Book, budgetMinutes: Int, pace: ObservedReadingPace): TimedChoice? {
    val progress = ebookProgress(book)
    val remaining = 1.0 - progress
    val minutesToEnd = remaining / pace.progressPerMinute
    val reach = if (minutesToEnd <= budgetMinutes) 1.0 else progress + pace.progressPerMinute * budgetMinutes
    val gained = reach - progress
    if (gained < MIN_READING_GAIN) return null
    val minutes = if (reach >= 1.0) ceil(minutesToEnd).toInt().coerceAtLeast(1) else budgetMinutes
    val pages = book.pageCount?.takeIf { it > 0 }?.let { (gained * it).roundToInt().coerceAtLeast(1) }
    return TimedChoice(book, chapters = 0, minutes = minutes, speed = 1f, reachProgress = reach.toFloat().coerceAtMost(1f), pages = pages)
}

internal sealed interface ServerActions {
    data object Available : ServerActions
    data class Unavailable(val reason: String) : ServerActions
}

internal fun serverActions(book: Book, networkAvailable: Boolean, attention: List<SourceAttention>): ServerActions {
    if (book.source == BookSource.LOCAL) return ServerActions.Available
    val sourceName = book.source.displayName
    if (!networkAvailable) {
        return ServerActions.Unavailable("You're offline. Changes cannot reach $sourceName until you reconnect.")
    }
    val issue = attention.firstOrNull { it.connectionId != null && it.connectionId == book.connectionId }
    return if (issue != null) ServerActions.Unavailable("${issue.name}: ${issue.message}")
    else ServerActions.Available
}

internal enum class DownloadAction { NONE, AVAILABLE, BLOCKED }

internal fun downloadAction(book: Book, supported: Boolean, serverActions: ServerActions): DownloadAction = when {
    book.source == BookSource.LOCAL || book.isDownloaded || !supported -> DownloadAction.NONE
    serverActions is ServerActions.Unavailable -> DownloadAction.BLOCKED
    else -> DownloadAction.AVAILABLE
}
