package com.enve.hearth.journal

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.sqrt

internal data class CollageBook(
    val key: String,
    val title: String,
    val cover: String?,
    val genres: List<String>,
    val sessions: List<HistorySession>,
)

internal data class CollageSelection(
    val books: List<CollageBook>,
    val listening: Long,
    val reading: Long,
    val days: Map<LocalDate, Long>,
    val genres: List<Pair<String, Int>>,
)

internal object CoverCollagePolicy {
    fun sessions(sessions: List<HistorySession>, from: LocalDate, through: LocalDate, now: Long, zone: ZoneId) =
        ReadingHistory.validSessions(sessions, now).filter { session ->
            val date = ReadingHistory.day(session.endTimeMs, zone)
            session.mediaType != AppMediaType.PODCAST && date >= from && date <= through
        }.groupBy(HistorySession::bookKey)

    fun books(grouped: Map<String, List<HistorySession>>, books: Map<String, Book>): List<CollageBook> =
        grouped.mapNotNull { (key, sessions) ->
            val book = books[key] ?: return@mapNotNull null
            CollageBook(
                key, book.title.ifBlank { "Untitled book" },
                book.coverUrl, book.categories.map(String::trim).filter(String::isNotEmpty).distinct(),
                sessions,
            )
        }.sortedWith(compareByDescending<CollageBook> { book -> book.sessions.sumOf { it.activeDurationSeconds } }
            .thenBy { it.title }.thenBy { it.key })

    fun select(books: List<CollageBook>, hidden: Set<String>, zone: ZoneId): CollageSelection {
        val visible = books.filterNot { it.key in hidden }
        val sessions = visible.flatMap(CollageBook::sessions)
        return CollageSelection(
            visible,
            sessions.filter { it.mediaType == AppMediaType.AUDIOBOOK }.sumOf { it.activeDurationSeconds },
            sessions.filter { it.mediaType == AppMediaType.EBOOK }.sumOf { it.activeDurationSeconds },
            sessions.groupBy { ReadingHistory.day(it.endTimeMs, zone) }.mapValues { (_, entries) -> entries.sumOf { it.activeDurationSeconds } },
            visible.flatMap(CollageBook::genres).groupingBy { it }.eachCount().toList()
                .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }),
        )
    }

    fun columns(manual: Int, count: Int): Int =
        if (manual > 0) manual.coerceIn(2, 6) else ceil(sqrt(count.toDouble())).toInt().coerceIn(1, 6)

    fun pageSize(columns: Int) = columns * columns

    fun activityBins(days: Map<LocalDate, Long>, from: LocalDate, through: LocalDate): Pair<Long, LongArray> {
        val length = through.toEpochDay() - from.toEpochDay() + 1
        val perBin = (length + 365L) / 366L
        val bins = LongArray(((length + perBin - 1) / perBin).toInt())
        days.forEach { (day, duration) ->
            val offset = day.toEpochDay() - from.toEpochDay()
            if (offset in 0 until length) bins[(offset / perBin).toInt()] += duration
        }
        return perBin to bins
    }
}
