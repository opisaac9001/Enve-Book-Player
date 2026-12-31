package com.enve.hearth.journal

import com.enve.core.data.local.DailyReadingGoal
import com.enve.core.data.local.ReadingGoalMedia
import com.enve.core.data.local.ReadingGoalPeriod
import com.enve.core.data.local.ReadingGoalRule
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.HistorySession
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

data class ReadingGoalDay(val date: LocalDate, val state: State) {
    enum class State { MET, REST, MISSED, PENDING, INACTIVE, FUTURE, OFF }
}

data class DailyGoalProgress(
    val goal: DailyReadingGoal,
    val readSeconds: Long,
    val day: LocalDate,
    val streak: Int,
    val week: List<ReadingGoalDay>,
    val weekSeconds: Long,
    val monthSeconds: Long,
    val yearSeconds: Long,
    val progressSeconds: Long,
    val targetSeconds: Long,
    val periodReadingSeconds: Long,
    val periodListeningSeconds: Long,
    val dailyPaceMinutes: Long?,
    val history: Map<LocalDate, ReadingGoalDay.State> = emptyMap(),
) {
    val scheduledToday: Boolean get() = targetSeconds > 0L
    val complete: Boolean get() = goal.enabled && scheduledToday && progressSeconds >= targetSeconds
    val fraction: Float get() = if (scheduledToday) (progressSeconds.toFloat() / targetSeconds).coerceIn(0f, 1f) else 0f
    val readMinutes: Long get() = progressSeconds / 60L
    val remainingSeconds: Long get() = (targetSeconds - progressSeconds).coerceAtLeast(0L)
    val remainingMinutes: Long get() = (remainingSeconds + 59L) / 60L
    val overlapSeconds: Long
        get() = if (goal.media == ReadingGoalMedia.BOTH) {
            (periodReadingSeconds + periodListeningSeconds - progressSeconds).coerceAtLeast(0L)
        } else {
            0L
        }
}

internal object ReadingGoalPolicy {
    private val defaultRule = ReadingGoalRule(DayOfWeek.entries.toSet(), ReadingGoalMedia.READING)

    fun progress(
        goal: DailyReadingGoal,
        sessions: List<HistorySession>,
        nowMs: Long,
        zone: ZoneId,
        changes: Map<LocalDate, Int> = emptyMap(),
        rules: Map<LocalDate, ReadingGoalRule> = emptyMap(),
    ): DailyGoalProgress {
        val today = ReadingHistory.day(nowMs, zone)
        val monday = today.minusDays(today.dayOfWeek.value - 1L)
        val monthStart = today.withDayOfMonth(1)
        val valid = ReadingHistory.validSessions(sessions, nowMs)
        val reading = summed(valid.filter { it.mediaType == AppMediaType.EBOOK }, zone)
        val listening = summed(valid.filter { it.mediaType == AppMediaType.AUDIOBOOK }, zone)
        val combined = overlapFree(
            valid.filter { it.mediaType == AppMediaType.EBOOK || it.mediaType == AppMediaType.AUDIOBOOK },
            zone,
        )
        fun counted(media: ReadingGoalMedia) = when (media) {
            ReadingGoalMedia.READING -> reading
            ReadingGoalMedia.LISTENING -> listening
            ReadingGoalMedia.BOTH -> combined
        }

        var target = 0
        var rule = defaultRule
        var streak = 0
        var rested = false
        val week = mutableListOf<ReadingGoalDay>()
        val history = mutableMapOf<LocalDate, ReadingGoalDay.State>()
        var date = listOfNotNull(changes.keys.minOrNull(), rules.keys.minOrNull(), monday).min()
        while (week.size < 7) {
            if (date.dayOfWeek.value == 1) rested = false
            if (date == today) {
                target = if (goal.enabled && goal.period == ReadingGoalPeriod.DAILY) goal.minutes else 0
                rule = ReadingGoalRule(goal.weekdays, goal.media)
            } else {
                target = changes[date] ?: target
                rule = rules[date] ?: rule
            }
            val state = when {
                target == 0 && date <= today -> {
                    streak = 0
                    ReadingGoalDay.State.INACTIVE
                }
                target > 0 && date.dayOfWeek !in rule.weekdays -> ReadingGoalDay.State.OFF
                date > today -> ReadingGoalDay.State.FUTURE
                counted(rule.media).getOrDefault(date, 0L) >= target * 60L -> {
                    streak++
                    ReadingGoalDay.State.MET
                }
                date == today -> ReadingGoalDay.State.PENDING
                streak > 0 && !rested -> {
                    rested = true
                    ReadingGoalDay.State.REST
                }
                else -> {
                    streak = 0
                    ReadingGoalDay.State.MISSED
                }
            }
            if (date <= today) history[date] = state
            if (date >= monday) week.add(ReadingGoalDay(date, state))
            date = date.plusDays(1)
        }

        val daily = counted(goal.media)
        val periodStart = when (goal.period) {
            ReadingGoalPeriod.DAILY -> today
            ReadingGoalPeriod.WEEKLY -> monday
            ReadingGoalPeriod.MONTHLY -> monthStart
        }
        val periodEnd = when (goal.period) {
            ReadingGoalPeriod.DAILY -> today
            ReadingGoalPeriod.WEEKLY -> monday.plusDays(6)
            ReadingGoalPeriod.MONTHLY -> today.withDayOfMonth(today.lengthOfMonth())
        }
        fun since(totals: Map<LocalDate, Long>, start: LocalDate) = totals.filterKeys { it >= start }.values.sum()
        val progressSeconds = since(daily, periodStart)
        val targetSeconds =
            if (goal.period == ReadingGoalPeriod.DAILY && today.dayOfWeek !in goal.weekdays) 0L else goal.targetMinutes * 60L
        val remainingDays = generateSequence(today) { it.plusDays(1) }
            .takeWhile { it <= periodEnd }
            .count { it.dayOfWeek in goal.weekdays }
        val remaining = (targetSeconds - progressSeconds).coerceAtLeast(0L)
        return DailyGoalProgress(
            goal = goal,
            readSeconds = daily.getOrDefault(today, 0L),
            day = today,
            streak = streak,
            week = week,
            weekSeconds = since(daily, monday),
            monthSeconds = since(daily, monthStart),
            yearSeconds = daily.filterKeys { it.year == today.year }.values.sum(),
            progressSeconds = progressSeconds,
            targetSeconds = targetSeconds,
            periodReadingSeconds = since(reading, periodStart),
            periodListeningSeconds = since(listening, periodStart),
            dailyPaceMinutes = if (goal.period != ReadingGoalPeriod.DAILY && remaining > 0L && remainingDays > 0) {
                (remaining / remainingDays + 59L) / 60L
            } else {
                null
            },
            history = history,
        )
    }

    private fun summed(sessions: List<HistorySession>, zone: ZoneId): Map<LocalDate, Long> =
        sessions.groupingBy { ReadingHistory.day(it.endTimeMs, zone) }
            .fold(0L) { seconds, entry -> seconds + entry.activeDurationSeconds }

    private fun overlapFree(sessions: List<HistorySession>, zone: ZoneId): Map<LocalDate, Long> {
        val totalsMs = mutableMapOf<LocalDate, Long>()
        var start = 0L
        var end = Long.MIN_VALUE
        fun flush() {
            if (end == Long.MIN_VALUE) return
            val day = ReadingHistory.day(end, zone)
            totalsMs[day] = totalsMs.getOrDefault(day, 0L) + (end - start)
        }
        sessions
            .map { (it.endTimeMs - it.activeDurationSeconds * 1_000L) to it.endTimeMs }
            .sortedBy { it.first }
            .forEach { (from, to) ->
                if (from > end) {
                    flush()
                    start = from
                    end = to
                } else if (to > end) {
                    end = to
                }
            }
        flush()
        return totalsMs.mapValues { it.value / 1_000L }
    }
}
