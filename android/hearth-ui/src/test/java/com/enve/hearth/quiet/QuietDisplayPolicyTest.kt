package com.enve.hearth.quiet

import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.eink.QuietDisplayPreferences
import com.enve.engine.eink.QuietIdleContent
import com.enve.engine.eink.QuietPassage
import com.enve.engine.library.LibrarySyncOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Locale

class QuietDisplayPolicyTest {
    private val zone = ZoneOffset.UTC
    private val march = YearMonth.of(2026, 3)

    private fun at(day: Int, hour: Int = 10, month: Int = 3): Long =
        LocalDate.of(2026, month, day).atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun session(id: String, endMs: Long, seconds: Long) = HistorySession(
        id = id,
        bookId = "book",
        bookKey = "abs:book",
        source = BookSource.AUDIOBOOKSHELF,
        mediaType = AppMediaType.AUDIOBOOK,
        startTimeMs = endMs - seconds * 1000L,
        endTimeMs = endMs,
        activeDurationSeconds = seconds,
    )

    private fun ebook(id: String, progress: Float = 0f, finished: Boolean = false) = Book(
        id = id,
        title = "Book $id",
        author = "Author $id",
        mediaType = AppMediaType.EBOOK,
        epubProgress = progress,
        isFinished = finished,
        connectionId = "kavita",
    )

    private fun audiobook(id: String, currentTime: Long = 0L) = Book(
        id = id,
        title = "Book $id",
        mediaType = AppMediaType.AUDIOBOOK,
        duration = 7200L,
        currentTime = currentTime,
        connectionId = "abs",
    )

    @Test
    fun pagesAreFixedSizeAndClampWhenTheShelfShrinks() {
        val books = (1..9).toList()

        val first = QuietPaging.page(books, requested = 0, size = 4)
        assertEquals(listOf(1, 2, 3, 4), first.items)
        assertEquals("Page 1 of 3", first.label)
        assertFalse(first.hasPrevious)
        assertTrue(first.hasNext)

        val last = QuietPaging.page(books, requested = 7, size = 4)
        assertEquals(listOf(9), last.items)
        assertEquals(2, last.index)
        assertTrue(last.hasPrevious)
        assertFalse(last.hasNext)

        val empty = QuietPaging.page(emptyList<Int>(), requested = 3, size = 4)
        assertEquals(0, empty.index)
        assertEquals(1, empty.count)
        assertFalse(empty.hasPrevious || empty.hasNext)
    }

    @Test
    fun resumePrefersTheLastOpenedBookAndRespectsAudiobookOnlyMode() {
        val reading = ebook("reading", progress = 0.4f)
        val listening = audiobook("listening", currentTime = 600L)

        assertEquals(reading, QuietBooks.resume(reading, listOf(listening), readingEnabled = true))
        assertEquals(listening, QuietBooks.resume(reading, listOf(listening), readingEnabled = false))
        assertEquals(listening, QuietBooks.resume(ebook("done", finished = true), listOf(listening), readingEnabled = true))
        assertNull(QuietBooks.resume(null, emptyList(), readingEnabled = true))
    }

    @Test
    fun bookLabelsNameFormatAndProgressInWords() {
        val reading = ebook("reading", progress = 0.5f)
        val listening = audiobook("listening", currentTime = 3600L)

        assertEquals("Ebook · 50% read", QuietBooks.statusLine(reading, readingEnabled = true))
        assertEquals("Audiobook · 1h 0m left", QuietBooks.statusLine(listening, readingEnabled = true))
        assertEquals("Ebook · Finished", QuietBooks.statusLine(ebook("done", finished = true), readingEnabled = true))
        assertEquals("Ebook · Not started", QuietBooks.statusLine(ebook("new"), readingEnabled = true))
        assertEquals("Resume reading", QuietBooks.resumeLabel(reading, readingEnabled = true))
        assertEquals("Resume listening", QuietBooks.resumeLabel(listening, readingEnabled = true))
        assertEquals(
            "Book reading, by Author reading, Ebook, 50% read",
            QuietBooks.description(reading, readingEnabled = true),
        )
        assertNotEquals(
            QuietBooks.statusLine(reading, readingEnabled = true),
            QuietBooks.statusLine(listening, readingEnabled = true),
        )
    }

    @Test
    fun calendarLaysOutTheMonthAndCountsOnlyRecordedPastSessions() {
        val now = at(day = 15, hour = 12)
        val sessions = listOf(
            session("a", at(day = 4), seconds = 1500L),
            session("b", at(day = 4, hour = 20), seconds = 61L),
            session("a", at(day = 4), seconds = 1500L),
            session("c", at(day = 9), seconds = 30L),
            session("empty", at(day = 10), seconds = 0L),
            session("future", at(day = 20), seconds = 600L),
            session("february", at(day = 27, month = 2), seconds = 600L),
        )

        val monday = QuietCalendar.month(sessions, march, now, zone, DayOfWeek.MONDAY)
        assertEquals(DayOfWeek.MONDAY, monday.weekdays.first())
        assertEquals(6, monday.weeks.size)
        assertTrue(monday.weeks.all { it.size == 7 })
        assertEquals(6, monday.weeks.first().count { it == null })
        assertEquals(1, monday.weeks.first().last()?.date?.dayOfMonth)

        val sunday = QuietCalendar.month(sessions, march, now, zone, DayOfWeek.SUNDAY)
        assertEquals(5, sunday.weeks.size)
        assertEquals(1, sunday.weeks.first().first()?.date?.dayOfMonth)

        val days = monday.weeks.flatten().filterNotNull().associateBy { it.date.dayOfMonth }
        assertEquals(31, days.size)
        assertEquals(27, days.getValue(4).minutesRead)
        assertEquals(1, days.getValue(9).minutesRead)
        assertFalse(days.getValue(10).read)
        assertFalse(days.getValue(20).read)
        assertTrue(days.getValue(15).today)
        assertEquals(1, days.values.count { it.today })
        assertEquals(2, monday.daysRead)
        assertEquals(28, monday.minutesRead)
        assertEquals("2 days with reading or listening, 28 min in total.", QuietCalendar.summary(monday))
    }

    @Test
    fun calendarDaysAreDescribedWithoutRelyingOnColor() {
        val now = at(day = 15, hour = 12)
        val month = QuietCalendar.month(listOf(session("a", at(day = 15, hour = 9), 3900L)), march, now, zone, DayOfWeek.MONDAY)
        val days = month.weeks.flatten().filterNotNull().associateBy { it.date.dayOfMonth }

        assertEquals(
            "Sunday, March 15, 2026, today, 1 h 5 min read or listened",
            QuietCalendar.dayDescription(days.getValue(15), Locale.US),
        )
        assertEquals(
            "Monday, March 16, 2026, nothing recorded",
            QuietCalendar.dayDescription(days.getValue(16), Locale.US),
        )
        assertEquals("March 2026", QuietCalendar.title(march, Locale.US))
        assertEquals(
            "No reading or listening recorded this month.",
            QuietCalendar.summary(QuietCalendar.month(emptyList(), march, now, zone, DayOfWeek.MONDAY)),
        )
    }

    @Test
    fun clockWaitsForTheNextDayInsteadOfPolling() {
        assertEquals(12L * 60L * 60L * 1000L, QuietCalendar.millisUntilNextDay(at(day = 15, hour = 12), zone))
        assertEquals(1_000L, QuietCalendar.millisUntilNextDay(at(day = 16, hour = 0) - 1L, zone))
    }

    @Test
    fun manualSyncReportsFailureAndRecoversOnRetry() {
        val offline = quietSyncStatus(refreshing = false, outcome = null, refreshError = "timeout", interrupted = false)
        assertTrue(offline.failed)
        assertEquals("Sync failed", offline.headline)
        assertEquals("Try again", offline.actionLabel)
        assertTrue(offline.detail.contains("Check your source connection"))

        val retrying = quietSyncStatus(refreshing = true, outcome = null, refreshError = "timeout", interrupted = false)
        assertTrue(retrying.working)
        assertFalse(retrying.failed)
        assertEquals("Syncing", retrying.headline)

        val recovered = quietSyncStatus(
            refreshing = false,
            outcome = LibrarySyncOutcome(attempted = true, pulled = 3, pushed = 1, failedSources = emptyList()),
            refreshError = null,
            interrupted = false,
        )
        assertFalse(recovered.failed)
        assertFalse(recovered.working)
        assertEquals("Synced", recovered.headline)
        assertEquals("Sync now", recovered.actionLabel)
        assertEquals("Synced. Last sync finished: 3 pulled, 1 pushed.", recovered.description)
    }

    @Test
    fun manualSyncNamesSourcesThatCouldNotBeReached() {
        val partial = quietSyncStatus(
            refreshing = false,
            outcome = LibrarySyncOutcome(attempted = true, pulled = 0, pushed = 0, failedSources = listOf("Audiobookshelf")),
            refreshError = null,
            interrupted = false,
        )
        assertTrue(partial.failed)
        assertTrue(partial.detail.contains("Audiobookshelf"))
        assertEquals("Try again", partial.actionLabel)

        val interrupted = quietSyncStatus(refreshing = false, outcome = null, refreshError = null, interrupted = true)
        assertTrue(interrupted.failed)
        assertEquals("Try again", interrupted.actionLabel)

        val never = quietSyncStatus(refreshing = false, outcome = null, refreshError = null, interrupted = false)
        assertFalse(never.failed)
        assertEquals("Not synced yet", never.headline)

        val off = quietSyncStatus(
            refreshing = false,
            outcome = LibrarySyncOutcome(attempted = false, pulled = 0, pushed = 0, failedSources = emptyList()),
            refreshError = null,
            interrupted = false,
        )
        assertEquals("Sync off", off.headline)
        assertEquals(4, setOf(never.headline, off.headline, interrupted.headline, "Synced").size)
    }

    @Test
    fun idleScreenStaysOffUntilTheUserTurnsItOn() {
        val defaults = QuietDisplayPreferences()

        assertFalse(defaults.idleScreenEnabled)
        assertFalse(defaults.showHighlights)
        assertFalse(QuietIdle.armed(defaults, foreground = true, signedIn = true, showing = false))
        assertFalse(QuietIdle.visible(defaults, foreground = true, signedIn = true, showing = true))
    }

    @Test
    fun idleScreenHidesOnBackgroundLockAndSignOut() {
        val enabled = QuietDisplayPreferences(idleScreenEnabled = true, idleDelayMinutes = 2)

        assertTrue(QuietIdle.armed(enabled, foreground = true, signedIn = true, showing = false))
        assertFalse(QuietIdle.armed(enabled, foreground = true, signedIn = true, showing = true))
        assertFalse(QuietIdle.armed(enabled, foreground = false, signedIn = true, showing = false))
        assertFalse(QuietIdle.armed(enabled, foreground = true, signedIn = false, showing = false))

        assertTrue(QuietIdle.visible(enabled, foreground = true, signedIn = true, showing = true))
        assertFalse(QuietIdle.visible(enabled, foreground = false, signedIn = true, showing = true))
        assertFalse(QuietIdle.visible(enabled, foreground = true, signedIn = false, showing = true))
        assertFalse(QuietIdle.visible(enabled, foreground = true, signedIn = true, showing = false))

        assertEquals(120_000L, QuietIdle.delayMillis(enabled))
        assertEquals("1 minute", QuietIdle.delayLabel(1))
        assertEquals("5 minutes", QuietIdle.delayLabel(5))
    }

    @Test
    fun idlePassageIsShownOnlyWhileItsSourceIsConnected() {
        val passage = QuietPassage("A chosen line.", "Book · Author", connectionId = "kavita")
        val prefs = QuietDisplayPreferences(
            idleScreenEnabled = true,
            idleContent = QuietIdleContent.PASSAGE,
            passage = passage,
        )

        assertEquals(passage, QuietIdle.passage(prefs, setOf("kavita", "abs")))
        assertEquals(QuietIdleContent.PASSAGE, QuietIdle.content(prefs, setOf("kavita")))
        assertNull(QuietIdle.passage(prefs, setOf("abs")))
        assertEquals(QuietIdleContent.CALENDAR, QuietIdle.content(prefs, setOf("abs")))
        assertEquals(QuietIdleContent.CALENDAR, QuietIdle.content(prefs.copy(passage = null), setOf("kavita")))
        assertEquals(QuietIdleContent.ART, QuietIdle.content(prefs.copy(idleContent = QuietIdleContent.ART), emptySet()))

        val local = prefs.copy(passage = passage.copy(connectionId = null))
        assertEquals(QuietIdleContent.PASSAGE, QuietIdle.content(local, setOf("abs")))
    }

    @Test
    fun highlightsKeepRecentLocalPassagesAndBecomeIdlePassages() {
        val book = ebook("reading")
        val other = ebook("other")
        fun annotation(
            id: String,
            text: String,
            updatedAt: Long,
            kind: AnnotationKind = AnnotationKind.HIGHLIGHT,
            deletedAt: Long? = null,
        ) =
            ReaderAnnotation(
                id = id,
                bookId = book.id,
                kind = kind.name,
                selectedText = text,
                updatedAt = updatedAt,
                deletedAt = deletedAt,
            )

        val highlights = QuietHighlights.recent(
            listOf(
                book to listOf(
                    annotation("old", "  An older line.  ", updatedAt = 10L),
                    annotation("note", "A note.", updatedAt = 50L, kind = AnnotationKind.NOTE),
                    annotation("deleted", "Removed.", updatedAt = 60L, deletedAt = 61L),
                    annotation("blank", "   ", updatedAt = 70L),
                ),
                other to listOf(annotation("new", "A newer line.", updatedAt = 40L)),
            ),
        )

        assertEquals(listOf("new", "old"), highlights.map(QuietHighlight::id))
        assertEquals("An older line.", highlights.last().text)
        assertEquals("Book reading · Author reading", highlights.last().attribution)

        val passage = highlights.first().toPassage()
        assertEquals(QuietPassage("A newer line.", "Book other · Author other", "kavita"), passage)
        assertTrue(QuietHighlights.isIdlePassage(highlights.first(), passage))
        assertFalse(QuietHighlights.isIdlePassage(highlights.last(), passage))
        assertFalse(QuietHighlights.isIdlePassage(highlights.first(), null))

        val long = QuietHighlight("long", "x".repeat(900), "Book", null, 1L)
        assertEquals(QuietDisplayPreferences.MAX_PASSAGE_LENGTH, long.toPassage().text.length)

        val many = (1..30).map { annotation("h$it", "Line $it", updatedAt = it.toLong()) }
        assertEquals(QuietHighlights.LIMIT, QuietHighlights.recent(listOf(book to many)).size)
    }
}
