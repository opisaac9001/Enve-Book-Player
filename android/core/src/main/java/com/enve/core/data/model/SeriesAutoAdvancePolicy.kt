package com.enve.core.data.model

import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import com.enve.core.data.util.NaturalSort

object SeriesAutoAdvancePolicy {
    fun isFinished(book: Book): Boolean =
        book.isFinished || book.readStatus == ReadStatus.COMPLETED || book.progress >= FINISHED_PROGRESS_THRESHOLD ||
            book.serverReadStatus?.uppercase() in setOf("READ", "COMPLETED", "FINISHED")

    fun candidates(current: Book, books: List<Book>, allowUnnumbered: Boolean = false): List<Book> {
        val series = current.seriesName?.trim()?.takeIf(String::isNotEmpty) ?: return emptyList()
        val position = current.sequence()
        if (position == null && !allowUnnumbered) return emptyList()

        val matches = books.filter { book ->
            book.source == current.source &&
                book.connectionId == current.connectionId &&
                book.libraryId == current.libraryId &&
                book.mediaType == AppMediaType.AUDIOBOOK &&
                book.seriesName?.trim()?.equals(series, ignoreCase = true) == true
        }
        if (position == null) {
            val ordered = matches.sortedWith { a, b ->
                NaturalSort.compare(a.seriesNumber, b.seriesNumber).takeIf { it != 0 }
                    ?: NaturalSort.compare(a.title, b.title)
            }.distinctBy(Book::uniqueKey)
            val index = ordered.indexOfFirst { it.uniqueKey == current.uniqueKey }
            if (index < 0) return emptyList()
            return ordered.drop(index + 1).filterNot(::isFinished)
        }

        return matches.asSequence()
            .filter { it.uniqueKey != current.uniqueKey && !isFinished(it) }
            .mapNotNull { book -> book.sequence()?.takeIf { it > position }?.let { it to book } }
            .sortedWith(compareBy<Pair<Double, Book>> { it.first }.thenBy { it.second.title.lowercase() }
                .thenBy { it.second.uniqueKey })
            .distinctBy { it.first }
            .map { it.second }
            .distinctBy(Book::uniqueKey)
            .toList()
    }

    private fun Book.sequence(): Double? = seriesNumber?.trim()?.toDoubleOrNull()?.takeIf(Double::isFinite)
}
