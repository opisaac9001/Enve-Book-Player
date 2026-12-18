package com.enve.hearth.player

import com.enve.engine.playback.PlaybackStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPracticeStateTest {
    @Test
    fun recordsEachSleepTimerStartOnce() {
        val state = PlayerPracticeState()
        state.observe(PlaybackSample("book", true, 30_000, 600), 0)
        state.observe(PlaybackSample("book", true, 31_000, 599), 1_000)
        state.observe(PlaybackSample("book", true, 40_000, null), 10_000)
        state.observe(PlaybackSample("book", true, 90_000, 300), 60_000)
        assertEquals(listOf(BookPosition("book", 30_000), BookPosition("book", 90_000)), state.sleepStarts)
    }

    @Test
    fun switchingBooksDropsLoopRecoveryAndBrowse() {
        val state = PlayerPracticeState()
        state.observe(PlaybackSample("one", true, 1_000_000, 3), 0)
        state.loop = PlayerPracticePolicy.begin("one", 1_000_000, 1f)
        state.observe(PlaybackSample("one", false, 1_002_000, null), 2_000)
        assertTrue(state.recovery is PlayerRecovery.SleepStop)
        state.observe(PlaybackSample("two", false, 0, null), 3_000)
        assertNull(state.loop)
        assertNull(state.recovery)
        assertNull(state.browse)
    }

    @Test
    fun launchBreakOffersOncePerBook() {
        val state = PlayerPracticeState()
        val now = 100 * PlayerPracticePolicy.LONG_BREAK_MS
        state.observe(PlaybackSample("book", false, 45_000, null), 0)
        state.offerLaunchBreak("book", 45_000, now - 2 * PlayerPracticePolicy.LONG_BREAK_MS, now)
        assertEquals(PlayerRecovery.LongBreak("book", 45_000, 2 * PlayerPracticePolicy.LONG_BREAK_MS), state.recovery)
        state.recovery = null
        state.offerLaunchBreak("book", 45_000, now - 2 * PlayerPracticePolicy.LONG_BREAK_MS, now)
        assertNull(state.recovery)
        state.offerLongBreak(PlayerPracticePolicy.LONG_BREAK_MS * 2)
        assertNull(state.recovery)
    }

    @Test
    fun perBookPlacesSurviveSwitchingAndRestore() {
        val state = PlayerPracticeState()
        state.restore(PlayerRecall())
        state.observe(PlaybackSample("one", true, 30_000, 600), 0)
        state.loop = PlayerPracticePolicy.begin("one", 30_000, 1.25f).copy(startMs = 10_000, endMs = 20_000)
        state.hiddenLandmarks = setOf(LandmarkKind.CLIP)
        state.addStop(120_000, "Here")
        state.enableAutoStop(false)
        state.observe(PlaybackSample("two", false, 0, null), 1_000)
        assertNull(state.loop)
        assertTrue(state.ownStops.isEmpty())
        assertTrue(state.autoStop)

        val restored = PlayerPracticeState()
        restored.restore(state.snapshot())
        restored.observe(PlaybackSample("one", false, 30_000, null), 0)
        assertEquals(10_000L, restored.loop?.startMs)
        assertEquals(1.25f, restored.loop?.returnSpeed)
        assertEquals(setOf(LandmarkKind.CLIP), restored.hiddenLandmarks)
        assertEquals(listOf(BookPosition("one", 30_000)), restored.sleepStarts)
        assertEquals(listOf("own-120000"), restored.ownStops.map { it.id })
        assertFalse(restored.autoStop)
    }

    @Test
    fun sleepStopRecoverySurvivesRestore() {
        val state = PlayerPracticeState()
        state.restore(PlayerRecall())
        state.observe(PlaybackSample("book", true, 1_000_000, 3), 0)
        state.observe(PlaybackSample("book", false, 1_002_000, null), 2_000)
        val restored = PlayerPracticeState()
        restored.restore(state.snapshot())
        restored.observe(PlaybackSample("book", false, 1_002_000, null), 0)
        assertEquals(PlayerRecovery.SleepStop("book", 1_000_000, 1_002_000), restored.recovery)
    }

    @Test
    fun reachedStopIsReleasedUntilRewound() {
        val state = PlayerPracticeState()
        state.restore(PlayerRecall())
        state.observe(PlaybackSample("book", true, 50_000, null), 0)
        state.addStop(60_000, "Club")
        assertEquals(listOf(60_000L), state.armedStops(emptyList()))
        state.reached(PlaybackStop("book", 60_000), emptyList())
        assertEquals("own-60000", state.stopReached?.id)
        assertTrue(state.armedStops(emptyList()).isEmpty())
        state.observe(PlaybackSample("book", true, 61_000, null), 1_000)
        assertTrue(state.armedStops(emptyList()).isEmpty())
        state.observe(PlaybackSample("book", true, 40_000, null), 2_000)
        assertEquals(listOf(60_000L), state.armedStops(emptyList()))
        state.enableAutoStop(false)
        assertTrue(state.armedStops(emptyList()).isEmpty())
    }

    @Test
    fun clubStopsOnlyApplyToTheirBookAndClearOnCompletion() {
        val state = PlayerPracticeState()
        state.restore(PlayerRecall())
        state.observe(PlaybackSample("book", true, 0, null), 0)
        val club = StopPoint("club-c-p", 90_000, "Club · Part", ClubCheckpointRef("c", "r", "p"))
        state.replaceClubStops("other", listOf(club))
        assertTrue(state.clubStops.isEmpty())
        state.replaceClubStops("book", listOf(club))
        state.reached(PlaybackStop("book", 90_000), emptyList())
        assertEquals(club, state.stopReached)
        state.completeClubStop(club)
        assertNull(state.stopReached)
        assertTrue(state.stops.isEmpty())
    }

    @Test
    fun editsAdvanceOnlyOnChanges() {
        val state = PlayerPracticeState()
        state.restore(PlayerRecall())
        state.observe(PlaybackSample("book", true, 0, null), 0)
        val before = state.edits.value
        state.observe(PlaybackSample("book", true, 1_000, null), 1_000)
        state.hiddenLandmarks = emptySet()
        assertEquals(before, state.edits.value)
        state.hiddenLandmarks = setOf(LandmarkKind.SLEEP)
        assertTrue(state.edits.value > before)
    }

    @Test
    fun playbackClearsRecoveryUnlessPreviewing() {
        val state = PlayerPracticeState()
        state.observe(PlaybackSample("book", false, 10_000, null), 0)
        state.offerLaunchBreak("book", 10_000, 0, PlayerPracticePolicy.LONG_BREAK_MS)
        state.previewMs = 5_000
        state.observe(PlaybackSample("book", true, 5_000, null), 1_000)
        assertTrue(state.recovery is PlayerRecovery.LongBreak)
        state.previewMs = null
        state.observe(PlaybackSample("book", true, 6_000, null), 2_000)
        assertNull(state.recovery)
    }
}
