package com.enve.app.widgets

import com.enve.core.data.local.DailyPassagePreferences
import com.enve.core.data.local.DailyPassageSource
import com.enve.core.data.local.DailyReadingGoal
import com.enve.core.data.local.ReadingGoalTimeline
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.playback.PlaybackQueueItem
import com.enve.engine.playback.PlaybackQueueOrigin
import com.enve.hearth.journal.JournalGlancePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class WidgetJournalTest {
    private val pacific = ZoneId.of("America/Los_Angeles")
    private val ebook = book("atlas", AppMediaType.EBOOK)
    private val audio = book("voyage", AppMediaType.AUDIOBOOK)
    private val goalShelf = WidgetDemand(shelves = listOf(ShelfWidgetConfig(content = ShelfWidgetContent.GOAL)))
    private val highlightShelf = WidgetDemand(shelves = listOf(ShelfWidgetConfig(content = ShelfWidgetContent.HIGHLIGHT)))
    private val timeline = ReadingGoalTimeline(
        goal = DailyReadingGoal(enabled = true, minutes = 20),
        changes = mapOf(LocalDate.of(2026, 7, 1) to 20),
    )
    private val highlight = ReaderAnnotation(
        id = "highlight",
        bookId = ebook.id,
        selectedText = "A room without books is like a body without a soul. ".repeat(10),
        createdAt = instant("2025-07-29T18:00:00Z"),
    )

    @Test fun bookShelvesNeverRequestGoalOrHighlightContent() {
        val demand = WidgetDemand(covers = listOf(CoverWidgetConfig()), shelves = listOf(ShelfWidgetConfig(), ShelfWidgetConfig(listOf("a"))))
        assertFalse(demand.needsGoal)
        assertFalse(demand.needsHighlight)
        val snapshot = buildWidgetJournal(demand, inputs(), instant("2026-07-29T20:00:00Z"), pacific)
        assertNull(snapshot.goal)
        assertNull(snapshot.passage)
    }

    @Test fun olderShelfConfigsStayOnBooks() {
        assertEquals(ShelfWidgetContent.BOOKS, WidgetConfigStore.decodeShelf("""{"pinnedKeys":["a"]}""").content)
        assertEquals(ShelfWidgetContent.GOAL, WidgetConfigStore.decodeShelf("""{"content":"GOAL"}""").content)
        assertEquals(ShelfWidgetConfig(), WidgetConfigStore.decodeShelf("""{"content":"UNKNOWN"}"""))
    }

    @Test fun goalAndHighlightShelvesDoNotPullBooksIntoTheLibrarySnapshot() {
        assertTrue(goalShelf.isEmpty)
        assertFalse(highlightShelf.needsAutomaticShelf)
        val build = buildWidgetLibrary(goalShelf, listOf(audio), emptyList(), emptyList(), listOf(audio), WidgetLiveAudio())
        assertTrue(build.snapshot.entries.isEmpty())
    }

    @Test fun goalGlanceUsesTheLocalDayAndOnlyWhenSelected() {
        val now = instant("2026-07-30T05:30:00Z")
        val sessions = listOf(session("a", "2026-07-30T05:00:00Z", 600L), session("b", "2026-07-29T05:00:00Z", 1_200L))
        val snapshot = buildWidgetJournal(goalShelf, inputs(sessions = sessions), now, pacific)
        assertEquals("2026-07-29", snapshot.day)
        assertEquals("Today's reading", snapshot.goal?.title)
        assertEquals("10 of 20 min", snapshot.goal?.detail)
        assertEquals(0.5f, snapshot.goal?.fraction)
        assertNull(snapshot.passage)
        assertNull(buildWidgetJournal(highlightShelf, inputs(sessions = sessions), now, pacific).goal)
    }

    @Test fun disabledGoalPublishesNoProgress() {
        val off = timeline.copy(goal = timeline.goal.copy(enabled = false))
        assertNull(buildWidgetJournal(goalShelf, inputs().copy(timeline = off), instant("2026-07-29T20:00:00Z"), pacific).goal)
        assertNull(buildWidgetJournal(goalShelf, inputs().copy(timeline = null), instant("2026-07-29T20:00:00Z"), pacific).goal)
    }

    @Test fun highlightGlanceIsTrimmedAndCarriesNoIdentifiersOrLocations() {
        val snapshot = buildWidgetJournal(highlightShelf, inputs(), instant("2026-07-29T20:00:00Z"), pacific)
        val passage = snapshot.passage!!
        assertTrue(passage.text.length <= JournalGlancePolicy.PASSAGE_LENGTH + 1)
        assertTrue(passage.text.endsWith("…"))
        assertEquals("atlas", passage.attribution)
        assertNull(snapshot.goal)
        assertNull(snapshot.profileId)
    }

    @Test fun highlightGlanceHonoursDismissalExclusionDeletionAndRevokedBooks() {
        val now = instant("2026-07-29T20:00:00Z")
        val today = LocalDate.of(2026, 7, 29)
        fun passage(inputs: WidgetJournalInputs) = buildWidgetJournal(highlightShelf, inputs, now, pacific).passage
        assertNull(passage(inputs(preferences = DailyPassagePreferences(seed = "s", dismissedDay = today))))
        assertNull(passage(inputs(preferences = DailyPassagePreferences(seed = "s", excludedPassageIds = setOf(highlight.id)))))
        assertNull(passage(inputs(preferences = DailyPassagePreferences(seed = "s", excludedBookKeys = setOf(ebook.uniqueKey)))))
        assertNull(passage(inputs().copy(entries = listOf(ebook to listOf(highlight.copy(deletedAt = 1L))))))
        assertNull(passage(inputs().copy(entries = emptyList())))
    }

    @Test fun highlightWidgetKeepsOnThisDayButNeverFallsBackToQuotesSource() {
        assertEquals(DailyPassageSource.HIGHLIGHTS, widgetPassageSource(DailyPassageSource.QUOTES))
        assertEquals(DailyPassageSource.HIGHLIGHTS, widgetPassageSource(DailyPassageSource.HIGHLIGHTS))
        assertEquals(DailyPassageSource.ON_THIS_DAY, widgetPassageSource(DailyPassageSource.ON_THIS_DAY))
        val onThisDay = DailyPassagePreferences(source = DailyPassageSource.ON_THIS_DAY, seed = "s")
        assertEquals("atlas", buildWidgetJournal(highlightShelf, inputs(preferences = onThisDay), instant("2026-07-29T20:00:00Z"), pacific).passage?.attribution)
        assertNull(buildWidgetJournal(highlightShelf, inputs(preferences = onThisDay), instant("2026-07-30T20:00:00Z"), pacific).passage)
    }

    @Test fun snapshotIsShownOnlyForItsProfileAndLocalDay() {
        val snapshot = WidgetJournalSnapshot(profileId = "owner", day = "2026-07-29")
        assertTrue(snapshot.visibleFor("owner", LocalDate.of(2026, 7, 29)))
        assertFalse(snapshot.visibleFor("child", LocalDate.of(2026, 7, 29)))
        assertFalse(snapshot.visibleFor(null, LocalDate.of(2026, 7, 29)))
        assertFalse(snapshot.visibleFor("owner", LocalDate.of(2026, 7, 30)))
        assertFalse(WidgetJournalSnapshot().visibleFor(null, LocalDate.of(2026, 7, 29)))
    }

    @Test fun nextUpMarksQueuedBooksThatHaveNotBeenStarted() {
        val next = book("next", AppMediaType.AUDIOBOOK)
        val demand = WidgetDemand(shelves = listOf(ShelfWidgetConfig()))
        val queue = listOf(queued(audio), queued(next))
        val build = buildWidgetLibrary(demand, listOf(audio, ebook), queue, emptyList(), listOf(audio, ebook, next), WidgetLiveAudio())
        assertEquals(listOf(audio.uniqueKey, ebook.uniqueKey, next.uniqueKey), build.snapshot.shelf)
        assertEquals(listOf(next.uniqueKey), build.snapshot.nextUp)
        val playing = buildWidgetLibrary(demand, emptyList(), queue, emptyList(), listOf(audio, next), WidgetLiveAudio(audio.uniqueKey, isPlaying = true))
        assertEquals(listOf(next.uniqueKey), playing.snapshot.nextUp)
    }

    private fun inputs(
        sessions: List<HistorySession> = emptyList(),
        preferences: DailyPassagePreferences = DailyPassagePreferences(seed = "s"),
    ) = WidgetJournalInputs(timeline, sessions, listOf(ebook to listOf(highlight)), preferences)

    private fun session(id: String, endedAt: String, durationSeconds: Long) = HistorySession(
        id = id,
        bookId = ebook.id,
        bookKey = ebook.uniqueKey,
        source = BookSource.LOCAL,
        mediaType = AppMediaType.EBOOK,
        startTimeMs = instant(endedAt) - durationSeconds * 1_000L,
        endTimeMs = instant(endedAt),
        activeDurationSeconds = durationSeconds,
    )

    private fun queued(book: Book) = PlaybackQueueItem(book, PlaybackQueueOrigin.MANUAL)
    private fun book(id: String, type: AppMediaType) = Book(id = id, title = id, source = BookSource.LOCAL, mediaType = type)
    private fun instant(value: String): Long = Instant.parse(value).toEpochMilli()
}
