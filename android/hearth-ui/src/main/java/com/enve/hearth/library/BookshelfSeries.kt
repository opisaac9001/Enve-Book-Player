package com.enve.hearth.library

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ComicSection
import java.util.Locale

internal data class BookshelfSeries(
    val title: String,
    val volumes: List<Book>,
    val next: Book?,
    val finished: Int,
)

private data class SeriesIdentity(
    val source: BookSource,
    val connection: String?,
    val library: String?,
    val mapped: Boolean,
    val series: String,
)

internal data class BoxedBooks(val shelf: List<Book>, val boxes: Map<String, BookshelfSeries>)

internal fun groupBookshelf(books: List<Book>): BoxedBooks {
    val members = mutableMapOf<SeriesIdentity, MutableList<Book>>()
    val shelf = mutableListOf<Book>()
    for (book in books) {
        val name = book.seriesName?.trim()
        if (name.isNullOrEmpty()) {
            shelf.add(book)
            continue
        }
        val mapped = book.comic?.seriesId?.takeIf { it.isNotBlank() }
        val id = SeriesIdentity(book.source, book.connectionId, book.libraryId, mapped != null, mapped ?: name.lowercase(Locale.ROOT))
        val run = members.getOrPut(id) { mutableListOf() }
        if (run.isEmpty()) shelf.add(book)
        run.add(book)
    }
    val boxes = mutableMapOf<String, BookshelfSeries>()
    for (run in members.values) {
        if (run.size < 2) continue
        val ordered = run.sortedWith(compareBy<Book>(
            { it.comic?.section?.ordinal ?: 0 },
            { it.comic?.issueOrder ?: seriesOrdinal(it.seriesNumber) ?: Double.MAX_VALUE },
            { it.title.lowercase(Locale.ROOT) },
            { it.uniqueKey },
        ))
        val next = ordered.filter { !it.isFinished && it.progress > 0f }.maxByOrNull { it.lastReadTime }
            ?: ordered.firstOrNull { !it.isFinished && it.comic?.section != ComicSection.SPECIALS }
        boxes[run.first().uniqueKey] = BookshelfSeries(
            run.first().seriesName.orEmpty(), ordered, next, ordered.count { it.isFinished },
        )
    }
    return BoxedBooks(shelf, boxes)
}
