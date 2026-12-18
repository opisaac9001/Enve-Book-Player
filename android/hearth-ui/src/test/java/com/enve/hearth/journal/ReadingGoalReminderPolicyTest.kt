package com.enve.hearth.journal

import com.enve.core.data.local.DailyReadingGoal
import com.enve.core.data.local.ReadingGoalMedia
import com.enve.core.data.local.ReadingGoalPeriod
import com.enve.core.data.local.ReadingGoalReminder
import com.enve.core.data.local.ReadingGoalTimeline
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class ReadingGoalReminderPolicyTest {
    private val pacific = ZoneId.of("America/Los_Angeles")
    private val weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
    private val timeline = ReadingGoalTimeline(
        goal = DailyReadingGoal(enabled = true, minutes = 20, weekdays = weekdays),
        changes = mapOf(LocalDate.of(2026, 12, 1) to 20),
        reminder = ReadingGoalReminder(enabled = true, minuteOfDay = 19 * 60),
    )

    @Test
    fun nextReminderLandsOnTheNextChosenDayAtTheLocalTime() {
        assertEquals(local("2026-12-14T19:00"), ReadingGoalReminderPolicy.nextAt(timeline, local("2026-12-14T08:00"), pacific))
        assertEquals(local("2026-12-16T19:00"), ReadingGoalReminderPolicy.nextAt(timeline, local("2026-12-14T19:00"), pacific))
        assertEquals(local("2026-12-16T19:00"), ReadingGoalReminderPolicy.nextAt(timeline, local("2026-12-15T12:00"), pacific))
    }

    @Test
    fun pausesAndDisabledSettingsScheduleNothingUntilTheyEnd() {
        val paused = timeline.copy(reminder = timeline.reminder.copy(pausedThrough = LocalDate.of(2026, 12, 18)))
        assertEquals(local("2026-12-21T19:00"), ReadingGoalReminderPolicy.nextAt(paused, local("2026-12-14T08:00"), pacific))
        val expired = timeline.copy(reminder = timeline.reminder.copy(pausedThrough = LocalDate.of(2026, 12, 1)))
        assertEquals(local("2026-12-14T19:00"), ReadingGoalReminderPolicy.nextAt(expired, local("2026-12-14T08:00"), pacific))
        assertNull(ReadingGoalReminderPolicy.nextAt(timeline.copy(reminder = ReadingGoalReminder()), local("2026-12-14T08:00"), pacific))
        assertNull(ReadingGoalReminderPolicy.nextAt(timeline.copy(goal = timeline.goal.copy(enabled = false)), local("2026-12-14T08:00"), pacific))
    }

    @Test
    fun nudgeIsSkippedOnceTheTargetIsMet() {
        val now = local("2026-12-14T19:00")
        val partial = ReadingGoalReminderPolicy.nudge(timeline, listOf(session(local("2026-12-14T08:00"), 600L)), now, pacific)
        assertEquals(ReadingGoalNudge("Time to read", "10 min to go on today's goal."), partial)
        assertNull(ReadingGoalReminderPolicy.nudge(timeline, listOf(session(local("2026-12-14T08:00"), 1_200L)), now, pacific))
    }

    @Test
    fun nudgeRespectsDaysOffAndPauses() {
        assertNull(ReadingGoalReminderPolicy.nudge(timeline, emptyList(), local("2026-12-15T19:00"), pacific))
        val paused = timeline.copy(reminder = timeline.reminder.copy(pausedThrough = LocalDate.of(2026, 12, 14)))
        assertNull(ReadingGoalReminderPolicy.nudge(paused, emptyList(), local("2026-12-14T19:00"), pacific))
    }

    @Test
    fun combinedGoalCountsSimultaneousReadingAndListeningOnce() {
        val both = timeline.copy(goal = timeline.goal.copy(media = ReadingGoalMedia.BOTH, period = ReadingGoalPeriod.DAILY))
        val sessions = listOf(
            session(local("2026-12-14T08:10"), 600L),
            session(local("2026-12-14T08:10"), 600L, AppMediaType.AUDIOBOOK),
        )
        val nudge = ReadingGoalReminderPolicy.nudge(both, sessions, local("2026-12-14T19:00"), pacific)
        assertEquals(ReadingGoalNudge("Time to read or listen", "10 min to go on today's goal."), nudge)
    }

    private fun local(value: String): Long =
        LocalDateTime.parse(value).atZone(pacific).toInstant().toEpochMilli()

    private fun session(endMs: Long, seconds: Long, mediaType: AppMediaType = AppMediaType.EBOOK) = HistorySession(
        id = "$endMs-$mediaType",
        bookId = "book-$mediaType",
        bookKey = "LOCAL:book-$mediaType",
        source = BookSource.LOCAL,
        mediaType = mediaType,
        startTimeMs = endMs - seconds * 1_000L,
        endTimeMs = endMs,
        activeDurationSeconds = seconds,
    )
}
