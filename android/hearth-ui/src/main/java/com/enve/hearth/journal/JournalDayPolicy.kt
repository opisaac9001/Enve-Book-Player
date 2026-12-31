package com.enve.hearth.journal

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.HistorySession
import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import com.enve.engine.clubs.ClubReadDetails
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal data class JournalDayTitle(
    val bookKey: String,
    val readingSeconds: Long,
    val listeningSeconds: Long,
    val sessions: List<HistorySession>,
    val completed: Boolean,
) {
    val totalSeconds: Long get() = readingSeconds + listeningSeconds
}

internal data class JournalDaySummary(
    val day: LocalDate,
    val readingSeconds: Long = 0L,
    val listeningSeconds: Long = 0L,
    val sessionCount: Int = 0,
    val titles: List<JournalDayTitle> = emptyList(),
) {
    val totalSeconds: Long get() = readingSeconds + listeningSeconds
    val isEmpty: Boolean get() = sessionCount == 0
    val completedKeys: List<String> get() = titles.filter(JournalDayTitle::completed).map(JournalDayTitle::bookKey)
}

internal data class JournalHabitDay(
    val date: LocalDate,
    val readingSeconds: Long,
    val listeningSeconds: Long,
    val future: Boolean,
) {
    val active: Boolean get() = readingSeconds + listeningSeconds > 0L
}

internal data class JournalWeekHabit(val days: List<JournalHabitDay>) {
    val activeDays: Int get() = days.count(JournalHabitDay::active)
    val elapsedDays: Int get() = days.count { !it.future }
    val readingSeconds: Long get() = days.sumOf(JournalHabitDay::readingSeconds)
    val listeningSeconds: Long get() = days.sumOf(JournalHabitDay::listeningSeconds)
}

internal data class JournalStreaks(val current: Int = 0, val longest: Int = 0)

internal data class JournalClubDate(
    val day: LocalDate,
    val clubId: String,
    val title: String,
    val label: String,
)

internal object JournalDayPolicy {
    fun isReading(session: HistorySession): Boolean = session.mediaType == AppMediaType.EBOOK

    fun completions(sessions: Collection<HistorySession>, zone: ZoneId): Map<LocalDate, Set<String>> {
        val finishedOn = mutableMapOf<LocalDate, MutableSet<String>>()
        sessions.groupBy(HistorySession::bookKey).forEach { (bookKey, entries) ->
            var finished = false
            for (session in entries.sortedBy(HistorySession::endTimeMs)) {
                val end = session.endProgress ?: continue
                val reached = end >= FINISHED_PROGRESS_THRESHOLD
                if (reached && !finished) {
                    finishedOn.getOrPut(ReadingHistory.day(session.endTimeMs, zone)) { mutableSetOf() }.add(bookKey)
                }
                finished = reached
            }
        }
        return finishedOn
    }

    fun summary(
        day: LocalDate,
        activity: Map<LocalDate, List<HistorySession>>,
        completions: Map<LocalDate, Set<String>> = emptyMap(),
    ): JournalDaySummary {
        val sessions = activity[day].orEmpty()
        val completed = completions[day].orEmpty()
        val titles = sessions.groupBy(HistorySession::bookKey).map { (bookKey, entries) ->
            JournalDayTitle(
                bookKey = bookKey,
                readingSeconds = entries.filter(::isReading).sumOf(HistorySession::activeDurationSeconds),
                listeningSeconds = entries.filterNot(::isReading).sumOf(HistorySession::activeDurationSeconds),
                sessions = entries,
                completed = bookKey in completed,
            )
        }
        return JournalDaySummary(
            day = day,
            readingSeconds = titles.sumOf(JournalDayTitle::readingSeconds),
            listeningSeconds = titles.sumOf(JournalDayTitle::listeningSeconds),
            sessionCount = sessions.size,
            titles = titles,
        )
    }

    fun week(
        day: LocalDate,
        today: LocalDate,
        firstDayOfWeek: DayOfWeek,
        activity: Map<LocalDate, List<HistorySession>>,
    ): JournalWeekHabit {
        val start = day.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
        return JournalWeekHabit(
            List(7) { offset ->
                val date = start.plusDays(offset.toLong())
                val sessions = activity[date].orEmpty()
                JournalHabitDay(
                    date = date,
                    readingSeconds = sessions.filter(::isReading).sumOf(HistorySession::activeDurationSeconds),
                    listeningSeconds = sessions.filterNot(::isReading).sumOf(HistorySession::activeDurationSeconds),
                    future = date.isAfter(today),
                )
            },
        )
    }

    fun streaks(activeDays: Set<LocalDate>, today: LocalDate): JournalStreaks {
        var longest = 0
        activeDays.forEach { day ->
            if (day.minusDays(1) in activeDays) return@forEach
            var run = 0
            var cursor = day
            while (cursor in activeDays) {
                run += 1
                cursor = cursor.plusDays(1)
            }
            longest = maxOf(longest, run)
        }
        var cursor = when {
            today in activeDays -> today
            today.minusDays(1) in activeDays -> today.minusDays(1)
            else -> return JournalStreaks(0, longest)
        }
        var current = 0
        while (cursor in activeDays) {
            current += 1
            cursor = cursor.minusDays(1)
        }
        return JournalStreaks(current, longest)
    }

    fun clubDates(clubId: String, read: ClubReadDetails, zone: ZoneId): List<JournalClubDate> {
        if (read.read.closedAt != null) return emptyList()
        return read.checkpoints.sortedBy { it.sortOrder }.mapNotNull { checkpoint ->
            val due = checkpoint.dueAt ?: return@mapNotNull null
            JournalClubDate(ReadingHistory.day(due, zone), clubId, read.read.title, checkpoint.label)
        }
    }
}
