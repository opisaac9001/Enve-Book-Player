package com.enve.hearth.quiet

import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.eink.QuietDisplayPreferences
import com.enve.engine.eink.QuietIdleContent
import com.enve.engine.eink.QuietPassage
import com.enve.engine.library.LibrarySyncOutcome
import com.enve.hearth.design.HearthFormat
import com.enve.hearth.includesLibraryBook
import com.enve.hearth.journal.ReadingHistory
import com.enve.hearth.library.settingsSyncStatus
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal enum class QuietShelf(val label: String, val emptyMessage: String) {
    CONTINUE("In progress", "Nothing in progress yet."),
    RECENT("Recently added", "Nothing has been added recently."),
    DOWNLOADED("On this device", "Nothing is downloaded to this device."),
}

internal data class QuietPage<T>(val items: List<T>, val index: Int, val count: Int) {
    val hasPrevious: Boolean get() = index > 0
    val hasNext: Boolean get() = index < count - 1
    val label: String get() = "Page ${index + 1} of $count"
}

internal object QuietPaging {
    const val SHELF_ROWS = 4
    const val HIGHLIGHT_ROWS = 2

    fun <T> page(items: List<T>, requested: Int, size: Int): QuietPage<T> {
        require(size > 0)
        val count = ((items.size + size - 1) / size).coerceAtLeast(1)
        val index = requested.coerceIn(0, count - 1)
        return QuietPage(items.drop(index * size).take(size), index, count)
    }
}

internal object QuietBooks {
    fun resume(lastOpened: Book?, continueBooks: List<Book>, readingEnabled: Boolean): Book? =
        (listOfNotNull(lastOpened?.takeUnless(Book::isFinished)) + continueBooks)
            .firstOrNull { includesLibraryBook(it, readingEnabled) }

    fun reads(book: Book, readingEnabled: Boolean): Boolean =
        book.mediaType == AppMediaType.EBOOK && readingEnabled

    fun resumeLabel(book: Book, readingEnabled: Boolean): String =
        if (reads(book, readingEnabled)) "Resume reading" else "Resume listening"

    fun formatLabel(book: Book, readingEnabled: Boolean): String = when {
        book.mediaType == AppMediaType.PODCAST -> "Podcast"
        reads(book, readingEnabled) -> "Ebook"
        else -> "Audiobook"
    }

    fun progressLabel(book: Book): String = when {
        book.isFinished -> "Finished"
        else -> HearthFormat.timeLeft(book) ?: "Not started"
    }

    fun statusLine(book: Book, readingEnabled: Boolean): String =
        "${formatLabel(book, readingEnabled)} · ${progressLabel(book)}"

    fun description(book: Book, readingEnabled: Boolean): String = listOfNotNull(
        book.title,
        book.author?.takeIf(String::isNotBlank)?.let { "by $it" },
        formatLabel(book, readingEnabled),
        progressLabel(book),
    ).joinToString(", ")
}

internal data class QuietCalendarDay(val date: LocalDate, val minutesRead: Int, val today: Boolean) {
    val read: Boolean get() = minutesRead > 0
}

internal data class QuietCalendarMonth(
    val month: YearMonth,
    val weekdays: List<DayOfWeek>,
    val weeks: List<List<QuietCalendarDay?>>,
) {
    private val days: List<QuietCalendarDay> get() = weeks.flatten().filterNotNull()
    val daysRead: Int get() = days.count(QuietCalendarDay::read)
    val minutesRead: Int get() = days.sumOf(QuietCalendarDay::minutesRead)
}

internal object QuietCalendar {
    fun month(
        sessions: List<HistorySession>,
        month: YearMonth,
        nowMs: Long,
        zone: ZoneId,
        firstDayOfWeek: DayOfWeek,
    ): QuietCalendarMonth {
        val today = ReadingHistory.day(nowMs, zone)
        val secondsByDay = ReadingHistory.validSessions(sessions, nowMs)
            .groupBy { ReadingHistory.day(it.endTimeMs, zone) }
            .filterKeys { YearMonth.from(it) == month }
            .mapValues { (_, day) -> day.sumOf(HistorySession::activeDurationSeconds) }
        val weekdays = (0 until 7).map { firstDayOfWeek.plus(it.toLong()) }
        val leading = weekdays.indexOf(month.atDay(1).dayOfWeek)
        val cells = List<QuietCalendarDay?>(leading) { null } + (1..month.lengthOfMonth()).map { number ->
            val date = month.atDay(number)
            val seconds = secondsByDay[date] ?: 0L
            QuietCalendarDay(date, if (seconds > 0L) ((seconds + 59L) / 60L).toInt() else 0, date == today)
        }
        val weeks = cells.chunked(7).map { week -> week + List<QuietCalendarDay?>(7 - week.size) { null } }
        return QuietCalendarMonth(month, weekdays, weeks)
    }

    fun millisUntilNextDay(nowMs: Long, zone: ZoneId): Long {
        val nextDay = ReadingHistory.day(nowMs, zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return (nextDay - nowMs).coerceAtLeast(1_000L)
    }

    fun title(month: YearMonth, locale: Locale): String =
        month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))

    fun minutesLabel(minutes: Int): String {
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours > 0 && rest > 0 -> "$hours h $rest min"
            hours > 0 -> "$hours h"
            else -> "$rest min"
        }
    }

    fun summary(month: QuietCalendarMonth): String = when (month.daysRead) {
        0 -> "No reading or listening recorded this month."
        1 -> "1 day with reading or listening, ${minutesLabel(month.minutesRead)} in total."
        else -> "${month.daysRead} days with reading or listening, ${minutesLabel(month.minutesRead)} in total."
    }

    fun dayDescription(day: QuietCalendarDay, locale: Locale): String = listOfNotNull(
        day.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)),
        "today".takeIf { day.today },
        if (day.read) "${minutesLabel(day.minutesRead)} read or listened" else "nothing recorded",
    ).joinToString(", ")
}

internal data class QuietHighlight(
    val id: String,
    val text: String,
    val attribution: String,
    val connectionId: String?,
    val updatedAt: Long,
) {
    fun toPassage(): QuietPassage =
        QuietPassage(text.take(QuietDisplayPreferences.MAX_PASSAGE_LENGTH), attribution, connectionId)
}

internal object QuietHighlights {
    const val BOOK_LIMIT = 6
    const val LIMIT = 12

    fun attribution(book: Book): String =
        listOfNotNull(book.title, book.author?.takeIf(String::isNotBlank)).joinToString(" · ")

    fun recent(byBook: List<Pair<Book, List<ReaderAnnotation>>>): List<QuietHighlight> =
        byBook.flatMap { (book, annotations) ->
            annotations
                .filter { it.kind == AnnotationKind.HIGHLIGHT.name && it.deletedAt == null && it.selectedText.isNotBlank() }
                .map { QuietHighlight(it.id, it.selectedText.trim(), attribution(book), book.connectionId, it.updatedAt) }
        }
            .distinctBy(QuietHighlight::id)
            .sortedByDescending(QuietHighlight::updatedAt)
            .take(LIMIT)

    fun isIdlePassage(highlight: QuietHighlight, passage: QuietPassage?): Boolean =
        passage != null && highlight.toPassage() == passage
}

internal data class QuietSyncStatus(
    val headline: String,
    val detail: String,
    val actionLabel: String,
    val working: Boolean,
    val failed: Boolean,
) {
    val description: String get() = "$headline. $detail"
}

internal fun quietSyncStatus(
    refreshing: Boolean,
    outcome: LibrarySyncOutcome?,
    refreshError: String?,
    interrupted: Boolean,
): QuietSyncStatus {
    if (refreshing) {
        return QuietSyncStatus("Syncing", "Checking your sources once.", "Syncing…", working = true, failed = false)
    }
    val line = settingsSyncStatus(outcome, refreshError)
    return when {
        line.failed -> QuietSyncStatus("Sync failed", line.text, "Try again", working = false, failed = true)
        interrupted -> QuietSyncStatus(
            "Sync failed",
            "The sync was interrupted. Check the connection and try again.",
            "Try again",
            working = false,
            failed = true,
        )
        outcome == null -> QuietSyncStatus("Not synced yet", line.text, "Sync now", working = false, failed = false)
        !outcome.attempted -> QuietSyncStatus("Sync off", line.text, "Sync now", working = false, failed = false)
        else -> QuietSyncStatus("Synced", line.text, "Sync now", working = false, failed = false)
    }
}

internal object QuietIdle {
    fun passage(prefs: QuietDisplayPreferences, connectionIds: Set<String>): QuietPassage? =
        prefs.passage?.takeIf { it.connectionId == null || it.connectionId in connectionIds }

    fun content(prefs: QuietDisplayPreferences, connectionIds: Set<String>): QuietIdleContent =
        if (prefs.idleContent == QuietIdleContent.PASSAGE && passage(prefs, connectionIds) == null) {
            QuietIdleContent.CALENDAR
        } else {
            prefs.idleContent
        }

    fun armed(prefs: QuietDisplayPreferences, foreground: Boolean, signedIn: Boolean, showing: Boolean): Boolean =
        prefs.idleScreenEnabled && foreground && signedIn && !showing

    fun visible(prefs: QuietDisplayPreferences, foreground: Boolean, signedIn: Boolean, showing: Boolean): Boolean =
        showing && prefs.idleScreenEnabled && foreground && signedIn

    fun delayMillis(prefs: QuietDisplayPreferences): Long = prefs.idleDelayMinutes * 60_000L

    fun delayLabel(minutes: Int): String = if (minutes == 1) "1 minute" else "$minutes minutes"
}
