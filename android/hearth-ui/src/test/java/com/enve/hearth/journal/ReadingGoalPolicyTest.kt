package com.enve.hearth.journal

import com.enve.core.data.local.DailyReadingGoal
import com.enve.core.data.local.ReadingGoalMedia
import com.enve.core.data.local.ReadingGoalPeriod
import com.enve.core.data.local.ReadingGoalRule
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class ReadingGoalPolicyTest {
    private val pacific = ZoneId.of("America/Los_Angeles")
    private val goal = DailyReadingGoal(enabled = true, minutes = 20)

    @Test
    fun completionRequiresTheExactGoalSeconds() {
        val now = local("2026-11-14T21:00")
        val almost = ReadingGoalPolicy.progress(goal, listOf(session("a", local("2026-11-14T20:00"), 1_199L)), now, pacific)
        val exact = ReadingGoalPolicy.progress(goal, listOf(session("a", local("2026-11-14T20:00"), 1_200L)), now, pacific)

        assertFalse(almost.complete)
        assertEquals(19L, almost.readMinutes)
        assertEquals(1L, almost.remainingMinutes)
        assertTrue(exact.complete)
        assertEquals(0L, exact.remainingMinutes)
        assertEquals(1f, exact.fraction)
    }

    @Test
    fun onlyTodaysEbookReadingCounts() {
        val now = local("2026-11-14T21:00")
        val reading = session("reading", local("2026-11-14T08:00"), 300L)
        val sessions = listOf(
            reading,
            reading,
            reading.copy(id = "mirrored"),
            session("listening", local("2026-11-14T09:00"), 900L, AppMediaType.AUDIOBOOK),
            session("podcast", local("2026-11-14T10:00"), 900L, AppMediaType.PODCAST),
            session("yesterday", local("2026-11-13T23:59"), 900L),
            session("future", local("2026-11-14T21:01"), 900L),
            session("empty", local("2026-11-14T11:00"), 0L),
        )

        val progress = ReadingGoalPolicy.progress(goal, sessions, now, pacific)

        assertEquals(300L, progress.readSeconds)
        assertEquals(LocalDate.of(2026, 11, 14), progress.day)
    }

    @Test
    fun dayBoundaryFollowsTheZoneAcrossDaylightSaving() {
        val sessions = listOf(
            session("before-midnight", local("2026-03-07T23:59"), 600L),
            session("after-midnight", local("2026-03-08T00:30"), 300L),
            session("after-gap", local("2026-03-08T03:30"), 300L),
        )

        val springForward = ReadingGoalPolicy.progress(goal, sessions, local("2026-03-08T23:00"), pacific)
        val nextDay = ReadingGoalPolicy.progress(goal, sessions, local("2026-03-09T00:01"), pacific)

        assertEquals(600L, springForward.readSeconds)
        assertEquals(LocalDate.of(2026, 3, 8), springForward.day)
        assertEquals(0L, nextDay.readSeconds)
        assertEquals(LocalDate.of(2026, 3, 9), nextDay.day)
    }

    @Test
    fun disabledGoalIsNeverComplete() {
        val now = local("2026-11-14T21:00")
        val progress = ReadingGoalPolicy.progress(
            DailyReadingGoal(enabled = false, minutes = 1),
            listOf(session("a", local("2026-11-14T20:00"), 3_600L)),
            now,
            pacific,
        )

        assertEquals(3_600L, progress.readSeconds)
        assertFalse(progress.complete)
    }

    @Test
    fun keepsEarlierTargetsAndProtectsOneRestPerWeek() {
        val history = mapOf(LocalDate.parse("2026-12-05") to 10, LocalDate.parse("2026-12-08") to 20)
        val sessions = listOf(
            session("saturday", local("2026-12-05T08:30"), 600),
            session("tuesday", local("2026-12-08T08:30"), 1200),
            session("wednesday", local("2026-12-09T08:30"), 60),
            session("friday", local("2026-12-11T08:30"), 1800),
            session("winter", local("2026-01-01T08:30"), 120),
            session("last year", local("2025-12-31T08:30"), 900),
        )
        fun progress(day: String) = ReadingGoalPolicy.progress(goal, sessions, local("2026-12-" + day + "T10:00"), pacific, history)
        val run = progress("09")
        assertEquals(2, run.streak)
        assertEquals(listOf("REST", "MET", "PENDING", "FUTURE", "FUTURE", "FUTURE", "FUTURE"), run.week.map { it.state.name })
        assertEquals(1260L, run.weekSeconds)
        assertEquals(1860L, run.monthSeconds)
        assertEquals(1980L, run.yearSeconds)
        assertEquals(0, progress("10").streak)
        assertEquals(1, progress("11").streak)
    }

    @Test
    fun combinedGoalCountsSimultaneousReadingAndListeningOnce() {
        val both = goal.copy(media = ReadingGoalMedia.BOTH)
        val sessions = listOf(
            session("reading", local("2026-11-14T08:30"), 1_800L),
            session("listening", local("2026-11-14T08:45"), 1_800L, AppMediaType.AUDIOBOOK),
            session("podcast", local("2026-11-14T12:00"), 900L, AppMediaType.PODCAST),
        )

        val progress = ReadingGoalPolicy.progress(both, sessions, local("2026-11-14T21:00"), pacific)

        assertEquals(2_700L, progress.progressSeconds)
        assertEquals(1_800L, progress.periodReadingSeconds)
        assertEquals(1_800L, progress.periodListeningSeconds)
        assertEquals(900L, progress.overlapSeconds)
        assertTrue(progress.complete)
    }

    @Test
    fun listeningGoalIgnoresEbookTime() {
        val listening = goal.copy(media = ReadingGoalMedia.LISTENING)
        val sessions = listOf(
            session("reading", local("2026-11-14T08:00"), 1_800L),
            session("listening", local("2026-11-14T10:00"), 600L, AppMediaType.AUDIOBOOK),
        )

        val progress = ReadingGoalPolicy.progress(listening, sessions, local("2026-11-14T21:00"), pacific)

        assertEquals(600L, progress.progressSeconds)
        assertFalse(progress.complete)
        assertEquals(10L, progress.remainingMinutes)
    }

    @Test
    fun weeklyGoalTotalsTheWeekAndPacesTheChosenDaysLeft() {
        val weekly = goal.copy(
            period = ReadingGoalPeriod.WEEKLY,
            weeklyMinutes = 120,
            weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.SATURDAY),
        )
        val sessions = listOf(
            session("last sunday", local("2026-12-06T09:00"), 3_600L),
            session("monday", local("2026-12-07T09:00"), 1_800L),
            session("tuesday", local("2026-12-08T09:00"), 600L),
        )

        val progress = ReadingGoalPolicy.progress(weekly, sessions, local("2026-12-09T08:00"), pacific)

        assertEquals(2_400L, progress.progressSeconds)
        assertEquals(7_200L, progress.targetSeconds)
        assertEquals(40L, progress.dailyPaceMinutes)
        assertFalse(progress.complete)
        assertEquals(0, progress.streak)
    }

    @Test
    fun monthlyGoalCompletesFromTheFirstOfTheMonth() {
        val monthly = goal.copy(period = ReadingGoalPeriod.MONTHLY, monthlyMinutes = 60)
        val sessions = listOf(
            session("november", local("2026-11-30T09:00"), 3_000L),
            session("first", local("2026-12-01T09:00"), 1_800L),
            session("tenth", local("2026-12-10T09:00"), 1_800L),
        )

        val progress = ReadingGoalPolicy.progress(monthly, sessions, local("2026-12-10T20:00"), pacific)

        assertEquals(3_600L, progress.progressSeconds)
        assertTrue(progress.complete)
        assertNull(progress.dailyPaceMinutes)
    }

    @Test
    fun daysOffKeepTheStreakAndAreNotScheduled() {
        val weekdaysOnly = goal.copy(weekdays = DayOfWeek.entries.toSet() - DayOfWeek.SATURDAY - DayOfWeek.SUNDAY)
        val rule = ReadingGoalRule(weekdaysOnly.weekdays, ReadingGoalMedia.READING)
        val history = mapOf(LocalDate.parse("2026-12-10") to 20)
        val sessions = listOf(
            session("thursday", local("2026-12-10T09:00"), 1_200L),
            session("friday", local("2026-12-11T09:00"), 1_200L),
            session("monday", local("2026-12-14T09:00"), 1_200L),
        )

        val sunday = ReadingGoalPolicy.progress(
            weekdaysOnly, sessions, local("2026-12-13T20:00"), pacific, history, mapOf(LocalDate.parse("2026-12-10") to rule),
        )
        val monday = ReadingGoalPolicy.progress(
            weekdaysOnly, sessions, local("2026-12-14T20:00"), pacific, history, mapOf(LocalDate.parse("2026-12-10") to rule),
        )

        assertFalse(sunday.scheduledToday)
        assertFalse(sunday.complete)
        assertEquals(2, sunday.streak)
        assertEquals(
            listOf("INACTIVE", "INACTIVE", "INACTIVE", "MET", "MET", "OFF", "OFF"),
            sunday.week.map { it.state.name },
        )
        assertEquals(3, monday.streak)
        assertEquals(
            listOf("MET", "FUTURE", "FUTURE", "FUTURE", "FUTURE", "OFF", "OFF"),
            monday.week.map { it.state.name },
        )
    }

    private fun local(value: String): Long =
        LocalDateTime.parse(value).atZone(pacific).toInstant().toEpochMilli()

    private fun session(
        id: String,
        endMs: Long,
        seconds: Long,
        mediaType: AppMediaType = AppMediaType.EBOOK,
    ) = HistorySession(
        id = id,
        bookId = "book",
        bookKey = "LOCAL:book",
        source = BookSource.LOCAL,
        mediaType = mediaType,
        startTimeMs = endMs - seconds * 1_000L,
        endTimeMs = endMs,
        activeDurationSeconds = seconds,
    )
}
