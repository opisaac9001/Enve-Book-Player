package com.enve.hearth.journal

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.HistorySessionOrigin
import com.enve.engine.clubs.ClubCheckpoint
import com.enve.engine.clubs.ClubRead
import com.enve.engine.clubs.ClubReadDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class JournalDayPolicyTest {
    private val pacific = ZoneId.of("America/Los_Angeles")

    @Test
    fun daySummaryKeepsReadingAndListeningApartAndGroupsByTitle() {
        val now = instant("2026-07-29T23:00:00Z")
        val sessions = listOf(
            session("r1", "atlas", AppMediaType.EBOOK, "2026-07-29T08:00:00Z", 600L),
            session("r2", "atlas", AppMediaType.EBOOK, "2026-07-29T12:00:00Z", 300L),
            session("l1", "atlas", AppMediaType.AUDIOBOOK, "2026-07-29T13:00:00Z", 120L),
            session("l2", "voyage", AppMediaType.AUDIOBOOK, "2026-07-29T14:00:00Z", 1_800L),
        )
        val activity = JournalActivityPolicy.dailySessions(sessions, now, ZoneOffset.UTC)

        val summary = JournalDayPolicy.summary(LocalDate.of(2026, 7, 29), activity)

        assertEquals(900L, summary.readingSeconds)
        assertEquals(1_920L, summary.listeningSeconds)
        assertEquals(4, summary.sessionCount)
        assertEquals(listOf("LOCAL:voyage", "LOCAL:atlas"), summary.titles.map(JournalDayTitle::bookKey))
        assertEquals(900L, summary.titles.last().readingSeconds)
        assertEquals(120L, summary.titles.last().listeningSeconds)
    }

    @Test
    fun emptyDaysHaveNoTotalsTitlesOrCompletions() {
        val summary = JournalDayPolicy.summary(LocalDate.of(2026, 7, 29), emptyMap())

        assertTrue(summary.isEmpty)
        assertEquals(0L, summary.totalSeconds)
        assertTrue(summary.titles.isEmpty())
        assertTrue(summary.completedKeys.isEmpty())
    }

    @Test
    fun completionIsRecordedOnTheDayEachReadFirstCrossesTheFinishLine() {
        val sessions = listOf(
            session("a", "atlas", AppMediaType.EBOOK, "2026-07-01T10:00:00Z", 60L, endProgress = 0.5f),
            session("b", "atlas", AppMediaType.EBOOK, "2026-07-02T10:00:00Z", 60L, endProgress = 0.995f),
            session("c", "atlas", AppMediaType.EBOOK, "2026-07-03T10:00:00Z", 60L, endProgress = 1f),
            session("d", "atlas", AppMediaType.EBOOK, "2026-07-10T10:00:00Z", 60L, endProgress = 0.2f),
            session("e", "atlas", AppMediaType.EBOOK, "2026-07-20T10:00:00Z", 60L, endProgress = 1f),
            session("f", "voyage", AppMediaType.AUDIOBOOK, "2026-07-20T11:00:00Z", 60L),
        )

        val completions = JournalDayPolicy.completions(sessions, ZoneOffset.UTC)

        assertEquals(
            mapOf(LocalDate.of(2026, 7, 2) to setOf("LOCAL:atlas"), LocalDate.of(2026, 7, 20) to setOf("LOCAL:atlas")),
            completions,
        )
        val activity = JournalActivityPolicy.dailySessions(sessions, instant("2026-07-21T00:00:00Z"), ZoneOffset.UTC)
        assertEquals(listOf("LOCAL:atlas"), JournalDayPolicy.summary(LocalDate.of(2026, 7, 20), activity, completions).completedKeys)
        assertTrue(JournalDayPolicy.summary(LocalDate.of(2026, 7, 3), activity, completions).completedKeys.isEmpty())
    }

    @Test
    fun weekUsesLocalDatesAcrossTheSpringDaylightSavingChange() {
        val now = instant("2026-03-12T20:00:00Z")
        val sessions = listOf(
            session("before", "atlas", AppMediaType.EBOOK, "2026-03-08T09:30:00Z", 600L),
            session("after", "atlas", AppMediaType.EBOOK, "2026-03-08T10:30:00Z", 600L),
            session("late", "voyage", AppMediaType.AUDIOBOOK, "2026-03-09T06:30:00Z", 300L),
            session("monday", "voyage", AppMediaType.AUDIOBOOK, "2026-03-09T07:30:00Z", 300L),
        )
        val activity = JournalActivityPolicy.dailySessions(sessions, now, pacific)

        val week = JournalDayPolicy.week(LocalDate.of(2026, 3, 10), LocalDate.of(2026, 3, 12), DayOfWeek.SUNDAY, activity)

        assertEquals((8..14).map { LocalDate.of(2026, 3, it) }, week.days.map(JournalHabitDay::date))
        assertEquals(1_200L, week.days[0].readingSeconds)
        assertEquals(300L, week.days[0].listeningSeconds)
        assertEquals(300L, week.days[1].listeningSeconds)
        assertEquals(2, week.activeDays)
        assertEquals(5, week.elapsedDays)
        assertTrue(week.days.last().future)
    }

    @Test
    fun changingTimeZoneRegroupsTheSameSessionsWithoutChangingTotals() {
        val now = instant("2026-11-03T00:00:00Z")
        val sessions = listOf(
            session("a", "atlas", AppMediaType.EBOOK, "2026-11-01T08:30:00Z", 600L),
            session("b", "atlas", AppMediaType.EBOOK, "2026-11-01T09:30:00Z", 600L),
            session("c", "voyage", AppMediaType.AUDIOBOOK, "2026-11-02T07:30:00Z", 300L),
        )

        val home = JournalActivityPolicy.dailySessions(sessions, now, pacific)
        val away = JournalActivityPolicy.dailySessions(sessions, now, ZoneId.of("Asia/Tokyo"))

        assertEquals(setOf(LocalDate.of(2026, 11, 1)), home.keys)
        assertEquals(setOf(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 2)), away.keys)
        assertEquals(1_500L, home.values.flatten().sumOf(HistorySession::activeDurationSeconds))
        assertEquals(1_500L, away.values.flatten().sumOf(HistorySession::activeDurationSeconds))
    }

    @Test
    fun streaksCountFromTodayOrYesterdayAndRememberTheLongestRun() {
        val today = LocalDate.of(2026, 7, 29)
        val days = setOf(today.minusDays(1), today.minusDays(2)) + (10L..14L).map(today::minusDays)

        assertEquals(JournalStreaks(current = 2, longest = 5), JournalDayPolicy.streaks(days, today))
        assertEquals(JournalStreaks(current = 0, longest = 5), JournalDayPolicy.streaks(days, today.plusDays(1)))
        assertEquals(JournalStreaks(), JournalDayPolicy.streaks(emptySet(), today))
    }

    @Test
    fun syncedCopiesOfALocalSessionAreCountedOnce() {
        val now = instant("2026-07-29T12:00:00Z")
        val local = session("local", "atlas", AppMediaType.EBOOK, "2026-07-28T10:00:00Z", 1_800L)
        val synced = local.copy(id = "server", origin = HistorySessionOrigin.BOOKORBIT)
        val edited = local.copy(activeDurationSeconds = 900L)

        assertEquals(30, JournalActivityPolicy.stats(emptyList(), listOf(local, synced), now, ZoneOffset.UTC).readingMinutes)
        assertEquals(1, JournalActivityPolicy.stats(emptyList(), listOf(local, synced), now, ZoneOffset.UTC).streakNights)
        assertEquals(15, JournalActivityPolicy.stats(emptyList(), listOf(edited), now, ZoneOffset.UTC).readingMinutes)
    }

    @Test
    fun clubDatesUseLocalDaysAndSkipClosedReads() {
        val read = ClubReadDetails(
            read = ClubRead(id = "read", title = "A summer atlas"),
            checkpoints = listOf(
                ClubCheckpoint(id = "two", label = "Part two", dueAt = instant("2026-08-02T03:00:00Z"), sortOrder = 1),
                ClubCheckpoint(id = "one", label = "Part one", dueAt = instant("2026-07-26T18:00:00Z"), sortOrder = 0),
                ClubCheckpoint(id = "open", label = "No date", sortOrder = 2),
            ),
            progress = emptyList(),
            completions = emptyList(),
        )

        val dates = JournalDayPolicy.clubDates("club", read, pacific)

        assertEquals(listOf(LocalDate.of(2026, 7, 26), LocalDate.of(2026, 8, 1)), dates.map(JournalClubDate::day))
        assertEquals(listOf("Part one", "Part two"), dates.map(JournalClubDate::label))
        assertFalse(dates.any { it.title != "A summer atlas" })
        assertTrue(JournalDayPolicy.clubDates("club", read.copy(read = read.read.copy(closedAt = 1L)), pacific).isEmpty())
    }

    private fun session(
        id: String,
        book: String,
        mediaType: AppMediaType,
        endedAt: String,
        durationSeconds: Long,
        endProgress: Float? = null,
    ) = HistorySession(
        id = id,
        bookId = book,
        bookKey = "LOCAL:$book",
        source = BookSource.LOCAL,
        mediaType = mediaType,
        startTimeMs = instant(endedAt) - durationSeconds * 1_000L,
        endTimeMs = instant(endedAt),
        activeDurationSeconds = durationSeconds,
        endProgress = endProgress,
    )

    private fun instant(value: String): Long = Instant.parse(value).toEpochMilli()
}
