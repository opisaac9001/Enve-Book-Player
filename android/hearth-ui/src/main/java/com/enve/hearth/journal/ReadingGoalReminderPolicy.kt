package com.enve.hearth.journal

import com.enve.core.data.local.ReadingGoalMedia
import com.enve.core.data.local.ReadingGoalPeriod
import com.enve.core.data.local.ReadingGoalTimeline
import com.enve.core.data.model.HistorySession
import java.time.LocalTime
import java.time.ZoneId

data class ReadingGoalNudge(val title: String, val text: String)

object ReadingGoalReminderPolicy {
    private const val SEARCH_DAYS = 8

    fun nextAt(timeline: ReadingGoalTimeline, nowMs: Long, zone: ZoneId): Long? {
        val goal = timeline.goal
        val reminder = timeline.reminder
        if (!goal.enabled || !reminder.enabled) return null
        val time = LocalTime.of(reminder.minuteOfDay / 60, reminder.minuteOfDay % 60)
        val today = ReadingHistory.day(nowMs, zone)
        val first = reminder.pausedThrough?.takeIf { !it.isBefore(today) }?.plusDays(1) ?: today
        return generateSequence(first) { it.plusDays(1) }
            .take(SEARCH_DAYS)
            .filter { it.dayOfWeek in goal.weekdays }
            .map { it.atTime(time).atZone(zone).toInstant().toEpochMilli() }
            .firstOrNull { it > nowMs }
    }

    fun nudge(timeline: ReadingGoalTimeline, sessions: List<HistorySession>, nowMs: Long, zone: ZoneId): ReadingGoalNudge? {
        val goal = timeline.goal
        val reminder = timeline.reminder
        val today = ReadingHistory.day(nowMs, zone)
        if (!goal.enabled || !reminder.enabled || reminder.pausedOn(today) || today.dayOfWeek !in goal.weekdays) return null
        val progress = ReadingGoalPolicy.progress(goal, sessions, nowMs, zone, timeline.changes, timeline.rules)
        if (!progress.scheduledToday || progress.complete) return null
        val title = when (goal.media) {
            ReadingGoalMedia.READING -> "Time to read"
            ReadingGoalMedia.LISTENING -> "Time to listen"
            ReadingGoalMedia.BOTH -> "Time to read or listen"
        }
        val text = when (goal.period) {
            ReadingGoalPeriod.DAILY -> "${progress.remainingMinutes} min to go on today's goal."
            ReadingGoalPeriod.WEEKLY, ReadingGoalPeriod.MONTHLY -> {
                val span = if (goal.period == ReadingGoalPeriod.WEEKLY) "week" else "month"
                progress.dailyPaceMinutes?.let { "About $it min today keeps this $span's goal on pace." }
                    ?: "${progress.remainingMinutes} min to go this $span."
            }
        }
        return ReadingGoalNudge(title, text)
    }
}
