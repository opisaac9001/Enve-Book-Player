package com.enve.app.data.reader

import com.enve.app.ui.readerFormat
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.isComic
import com.enve.hearth.detail.SeriesSlot
import com.enve.hearth.detail.seriesNumberLabel
import com.enve.hearth.detail.seriesRun

data class SeriesContinuation(
    val current: Book,
    val next: Book?,
    val gaps: List<String> = emptyList(),
    val unavailable: List<String> = emptyList(),
    val needsDownload: Boolean = false,
) {
    val crossesSource: Boolean get() = next != null && !next.sameShelfAs(current)
    val needsConfirmation: Boolean get() = crossesSource || needsDownload
    val hasIssues: Boolean get() = gaps.isNotEmpty() || unavailable.isNotEmpty()

    val continueLabel: String
        get() = when {
            needsDownload && crossesSource -> "Download from ${next?.source?.displayName} and read"
            needsDownload -> "Download and read"
            crossesSource -> "Read from ${next?.source?.displayName}"
            else -> "Read next"
        }

    val notes: List<String>
        get() = buildList {
            val unit = if (current.isComic) "Issue" else "Book"
            when (gaps.size) {
                0 -> Unit
                1 -> add("$unit ${gaps.single()} is not in your library")
                else -> add("${unit}s ${gaps.joinToString(", ")} are not in your library")
            }
            unavailable.forEach { add("$it has no readable edition") }
            if (next != null && crossesSource) add("Continues from ${next.source.displayName}")
            if (needsDownload) add("Downloads before opening")
        }
}

internal fun planSeriesContinuation(
    current: Book,
    series: List<Book>,
    canOpen: (Book) -> Boolean = { true },
): SeriesContinuation? {
    val run = seriesRun(current, series.filter { it.uniqueKey != current.uniqueKey })
    if (run.currentIndex < 0 || run.slots[run.currentIndex].number == null) return null
    val gaps = mutableListOf<String>()
    val unavailable = mutableListOf<String>()
    for (slot in run.slots.drop(run.currentIndex + 1)) {
        val number = slot.number ?: break
        when (slot) {
            is SeriesSlot.Missing -> gaps += seriesNumberLabel(number)
            is SeriesSlot.Installment -> {
                if (slot.books.any { it.isReadForNextInSeries() }) {
                    gaps.clear()
                    unavailable.clear()
                    continue
                }
                val pick = slot.books.filter { it.isReadableEdition() && canOpen(it) }.minWithOrNull(editionPreference(current))
                if (pick == null) {
                    unavailable += "#${seriesNumberLabel(number)} ${slot.books.first().title}"
                } else {
                    return SeriesContinuation(current, pick, gaps, unavailable, pick.needsDownloadToRead())
                }
            }
        }
    }
    return SeriesContinuation(current, null, gaps, unavailable).takeIf { it.hasIssues }
}

internal fun planComicContinuation(current: Book, ordered: List<Book>): SeriesContinuation? {
    val index = ordered.indexOfFirst { it.uniqueKey == current.uniqueKey }.takeIf { it >= 0 } ?: return null
    val next = ordered.drop(index + 1).firstOrNull { !it.isReadForNextInSeries() } ?: return null
    val from = current.comic
    val to = next.comic
    val low = from?.issueOrder
    val high = to?.issueOrder
    val gaps = if (from != null && to != null && from.section == to.section && from.volumeId == to.volumeId &&
        low != null && high != null && low % 1.0 == 0.0 && high % 1.0 == 0.0 && high - low in 2.0..13.0
    ) {
        val present = ordered.mapNotNull { it.comic }
            .filter { it.section == from.section && it.volumeId == from.volumeId }
            .mapTo(mutableSetOf()) { it.issueOrder }
        (1 until (high - low).toInt()).map { low + it }.filterNot { it in present }.map(::seriesNumberLabel)
    } else emptyList()
    return SeriesContinuation(current, next, gaps, needsDownload = next.needsDownloadToRead())
}

private fun editionPreference(current: Book): Comparator<Book> {
    val family = current.formatFamily()
    return compareByDescending<Book> { it.sameShelfAs(current) && !it.needsDownloadToRead() }
        .thenByDescending { !it.needsDownloadToRead() && it.formatFamily() == family }
        .thenByDescending { it.sameShelfAs(current) }
        .thenByDescending { !it.needsDownloadToRead() }
        .thenByDescending { it.formatFamily() == family }
}

private val ComicFormats = setOf("CBZ", "CBX", "CBR")
private val AudiobookReadableFormats = setOf("EPUB", "READALOUD")

private fun Book.format(): String? = readerFormat()?.uppercase()

private fun Book.formatFamily(): String = when (format()) {
    in ComicFormats -> "COMIC"
    "PDF" -> "PDF"
    else -> "TEXT"
}

private fun Book.sameShelfAs(other: Book): Boolean = source == other.source && connectionId == other.connectionId

internal fun Book.isReadableEdition(): Boolean = when (mediaType) {
    AppMediaType.EBOOK -> true
    AppMediaType.AUDIOBOOK -> format() in AudiobookReadableFormats
    AppMediaType.PODCAST -> false
}

internal fun Book.needsDownloadToRead(): Boolean =
    !isDownloaded && source != BookSource.LOCAL && !(source == BookSource.KOMGA && format() in ComicFormats)
