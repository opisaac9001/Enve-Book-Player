package com.enve.hearth.player

import com.enve.core.data.model.AudiobookBookmark
import com.enve.core.data.model.Chapter
import com.enve.engine.playback.ReadAloudLyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPracticePolicyTest {
    private val lines = listOf(
        line("a", 10_000, 14_000),
        line("b", 14_000, 19_000),
        line("c", 19_000, 25_000),
        line("d", 25_000, 31_000),
    )

    @Test
    fun beginKeepsListeningPositionAndSlowsRate() {
        val loop = PlayerPracticePolicy.begin("book", 42_000, 1.5f)
        assertEquals(42_000L, loop.returnPositionMs)
        assertEquals(1.5f, loop.returnSpeed)
        assertEquals(0.75f, loop.speed)
        assertFalse(loop.ready)
    }

    @Test
    fun markingRequiresEndAfterStart() {
        val begun = PlayerPracticePolicy.begin("book", 0, 1f)
        val started = PlayerPracticePolicy.mark(begun, LoopEdge.START, 20_000, 60_000)
        assertEquals(started, PlayerPracticePolicy.mark(started, LoopEdge.END, 20_500, 60_000))
        val ready = PlayerPracticePolicy.mark(started, LoopEdge.END, 26_000, 60_000)
        assertTrue(ready.ready)
        val moved = PlayerPracticePolicy.mark(ready.copy(running = true), LoopEdge.START, 25_500, 60_000)
        assertNull(moved.endMs)
        assertFalse(moved.running)
    }

    @Test
    fun nudgeKeepsMinimumSpan() {
        val loop = PlayerPracticePolicy.begin("book", 0, 1f).copy(startMs = 10_000, endMs = 11_500)
        assertEquals(10_500L, PlayerPracticePolicy.nudge(loop, LoopEdge.START, 1_000, 60_000).startMs)
        assertEquals(11_000L, PlayerPracticePolicy.nudge(loop, LoopEdge.END, -1_000, 60_000).endMs)
        assertEquals(60_000L, PlayerPracticePolicy.nudge(loop, LoopEdge.END, 90_000, 60_000).endMs)
    }

    @Test
    fun selectingLinesSetsStartThenEnd() {
        val begun = PlayerPracticePolicy.begin("book", 0, 1f)
        val first = PlayerPracticePolicy.selectLine(begun, lines[1])
        assertEquals(14_000L, first.startMs)
        val second = PlayerPracticePolicy.selectLine(first, lines[2])
        assertEquals(25_000L, second.endMs)
        val restarted = PlayerPracticePolicy.selectLine(second, lines[0])
        assertEquals(10_000L, restarted.startMs)
        assertNull(restarted.endMs)
        val earlier = PlayerPracticePolicy.selectLine(first, lines[0])
        assertEquals(10_000L, earlier.startMs)
        assertNull(earlier.endMs)
    }

    @Test
    fun unreliableTimingDisablesTextSelection() {
        assertEquals(lines, PlayerPracticePolicy.reliableLines(lines))
        assertTrue(PlayerPracticePolicy.reliableLines(lines + line("e", 40_000, 40_000)).isEmpty())
        assertTrue(PlayerPracticePolicy.reliableLines(listOf(lines[2], lines[0])).isEmpty())
    }

    @Test
    fun wrapDelayScalesWithRate() {
        assertEquals(4_000L, PlayerPracticePolicy.wrapDelayMs(20_000, 0.5f, 10_000, 22_000))
        assertEquals(0L, PlayerPracticePolicy.wrapDelayMs(22_100, 0.5f, 10_000, 22_000))
    }

    @Test
    fun wrapDelayReleasesWhenListenerLeavesSpan() {
        assertEquals(12_000L, PlayerPracticePolicy.wrapDelayMs(9_000, 1f, 10_000, 21_000))
        assertNull(PlayerPracticePolicy.wrapDelayMs(5_000, 1f, 10_000, 22_000))
        assertNull(PlayerPracticePolicy.wrapDelayMs(60_000, 1f, 10_000, 22_000))
    }

    @Test
    fun launchBreakNeedsLongAbsence() {
        val now = 10 * PlayerPracticePolicy.LONG_BREAK_MS
        assertNull(PlayerPracticePolicy.launchBreak("book", 40_000, null, now))
        assertNull(PlayerPracticePolicy.launchBreak("book", 40_000, now - 60_000, now))
        val away = PlayerPracticePolicy.launchBreak("book", 40_000, now - PlayerPracticePolicy.LONG_BREAK_MS * 3, now)
        assertEquals(PlayerRecovery.LongBreak("book", 40_000, PlayerPracticePolicy.LONG_BREAK_MS * 3), away)
    }

    @Test
    fun trackerExposesActiveSleepStartAndCanSuppressOffers() {
        val tracker = PlayerRecoveryTracker(longBreakMs = 1_000)
        tracker.observe(PlaybackSample("book", true, 30_000, 600), 0)
        assertEquals(30_000L, tracker.sleepStartedMs)
        tracker.observe(PlaybackSample("book", true, 31_000, null), 1_000)
        assertNull(tracker.sleepStartedMs)
        assertNull(tracker.observe(PlaybackSample("book", false, 31_000, null), 2_000))
        tracker.markOffered()
        assertNull(tracker.longBreak(10_000))
    }

    @Test
    fun previousChapterRestartsCurrentAfterGrace() {
        val chapters = listOf(Chapter(0, "One", 0, 600), Chapter(1, "Two", 600, 1_200))
        assertEquals(chapters[1], PlayerPracticePolicy.previousChapterTarget(chapters, 1, 610_000))
        assertEquals(chapters[0], PlayerPracticePolicy.previousChapterTarget(chapters, 1, 601_000))
        assertEquals(chapters[0], PlayerPracticePolicy.previousChapterTarget(chapters, 0, 30_000))
        assertNull(PlayerPracticePolicy.previousChapterTarget(chapters, 0, 1_000))
    }

    @Test
    fun sentenceStepsUseLineBoundaries() {
        assertEquals(lines[1], PlayerPracticePolicy.previousSentence(lines, 17_000))
        assertEquals(lines[0], PlayerPracticePolicy.previousSentence(lines, 14_500))
        assertNull(PlayerPracticePolicy.previousSentence(lines, 5_000))
        assertEquals(lines[2], PlayerPracticePolicy.nextSentence(lines, 17_000))
        assertNull(PlayerPracticePolicy.nextSentence(lines, 26_000))
    }

    @Test
    fun recapNeverIncludesTextPastStop() {
        val recap = PlayerPracticePolicy.recap(lines, 24_000)
        assertEquals(listOf(lines[0], lines[1]), recap)
        assertTrue(recap.all { it.endMs <= 24_000 })
        assertTrue(PlayerPracticePolicy.recap(lines, 200_000).isEmpty())
    }

    @Test
    fun nearestBookmarkIsAtOrBeforeStop() {
        val marks = listOf(bookmark("x", 10), bookmark("y", 30), bookmark("z", 90))
        assertEquals("y", PlayerPracticePolicy.nearestEarlierBookmark(marks, 60_000)?.id)
        assertNull(PlayerPracticePolicy.nearestEarlierBookmark(marks, 5_000))
    }

    @Test
    fun trackerReportsSleepStopWithTimerStart() {
        val tracker = PlayerRecoveryTracker()
        assertNull(tracker.observe(PlaybackSample("book", true, 100_000, null), 0))
        assertNull(tracker.observe(PlaybackSample("book", true, 105_000, 900), 5_000))
        assertNull(tracker.observe(PlaybackSample("book", true, 1_000_000, 2), 900_000))
        val stop = tracker.observe(PlaybackSample("book", false, 1_002_000, null), 902_000)
        assertEquals(PlayerRecovery.SleepStop("book", 105_000, 1_002_000), stop)
        assertNull(tracker.longBreak(902_000 + PlayerPracticePolicy.LONG_BREAK_MS))
    }

    @Test
    fun trackerIgnoresManualPauseAndCancelledTimer() {
        val tracker = PlayerRecoveryTracker()
        tracker.observe(PlaybackSample("book", true, 0, 600), 0)
        assertNull(tracker.observe(PlaybackSample("book", false, 60_000, 540), 60_000))
        tracker.observe(PlaybackSample("book", true, 60_000, 540), 61_000)
        assertNull(tracker.observe(PlaybackSample("book", true, 61_000, null), 62_000))
        assertNull(tracker.observe(PlaybackSample("book", false, 62_000, null), 63_000))
    }

    @Test
    fun trackerOffersLongBreakOnce() {
        val tracker = PlayerRecoveryTracker(longBreakMs = 1_000)
        tracker.observe(PlaybackSample("book", true, 5_000, null), 0)
        tracker.observe(PlaybackSample("book", false, 6_000, null), 1_000)
        assertNull(tracker.longBreak(1_500))
        assertEquals(PlayerRecovery.LongBreak("book", 6_000, 1_500), tracker.longBreak(2_500))
        assertNull(tracker.longBreak(9_000))
        tracker.observe(PlaybackSample("book", false, 8_000, null), 9_000)
        assertEquals(PlayerRecovery.LongBreak("book", 8_000, 1_000), tracker.longBreak(10_000))
    }

    @Test
    fun trackerResetsOnBookChange() {
        val tracker = PlayerRecoveryTracker(longBreakMs = 1_000)
        tracker.observe(PlaybackSample("one", true, 0, 3), 0)
        assertNull(tracker.observe(PlaybackSample("two", false, 0, null), 100))
        assertEquals("two", tracker.longBreak(1_200)?.bookKey)
    }

    private fun line(id: String, start: Long, end: Long) = ReadAloudLyricLine(id, id, 0, start, end)

    private fun bookmark(id: String, seconds: Long) =
        AudiobookBookmark(id = id, bookId = "book", position = seconds, title = id)
}
