package com.enve.hearth.player

import com.enve.engine.clubs.ClubCheckpoint
import com.enve.engine.playback.ReadAloudLyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerStopPolicyTest {
    private val lines = listOf(
        ReadAloudLyricLine("a", "First sentence.", 0, 10_000, 14_000),
        ReadAloudLyricLine("b", "Second sentence.", 0, 14_000, 19_000),
        ReadAloudLyricLine("c", "A very long passage.", 0, 30_000, 80_000),
    )

    @Test
    fun lineAtMapsPositionsToTimedCues() {
        assertEquals("b", PlayerPracticePolicy.lineAt(lines, 15_000)?.id)
        assertEquals("a", PlayerPracticePolicy.lineAt(lines, 10_000)?.id)
        assertNull(PlayerPracticePolicy.lineAt(lines, 20_000))
        assertNull(PlayerPracticePolicy.lineAt(lines, 5_000))
        assertNull(PlayerPracticePolicy.lineAt(emptyList(), 15_000))
    }

    @Test
    fun stopsFinishTheSentenceUnlessItRunsLong() {
        assertEquals(19_000L, PlayerPracticePolicy.stopAtMs(lines, 15_500))
        assertEquals(22_000L, PlayerPracticePolicy.stopAtMs(lines, 22_000))
        assertEquals(40_000L, PlayerPracticePolicy.stopAtMs(lines, 40_000))
        assertEquals(15_500L, PlayerPracticePolicy.stopAtMs(emptyList(), 15_500))
    }

    @Test
    fun releasedStopsAreNotArmed() {
        val stops = listOf(StopPoint("one", 15_500, "One"), StopPoint("two", 22_000, "Two"))
        assertEquals(listOf(19_000L, 22_000L), PlayerPracticePolicy.armedStops(stops, null, lines))
        assertEquals(listOf(22_000L), PlayerPracticePolicy.armedStops(stops, "one", lines))
    }

    @Test
    fun reachedPositionMapsBackToTheSnappedStop() {
        val stops = listOf(StopPoint("one", 15_500, "One"), StopPoint("two", 75_000, "Two"))
        assertEquals("one", PlayerPracticePolicy.stopReached(stops, lines, 19_000)?.id)
        assertEquals("two", PlayerPracticePolicy.stopReached(stops, lines, 80_300)?.id)
        assertNull(PlayerPracticePolicy.stopReached(stops, lines, 40_000))
    }

    @Test
    fun releasedStopRearmsOnlyAfterRewindingBeforeIt() {
        val stop = StopPoint("one", 60_000, "One")
        assertFalse(PlayerPracticePolicy.rearms(stop, 59_000))
        assertFalse(PlayerPracticePolicy.rearms(stop, 120_000))
        assertTrue(PlayerPracticePolicy.rearms(stop, 50_000))
        assertTrue(PlayerPracticePolicy.rearms(null, 120_000))
    }

    @Test
    fun ownStopsKeepTheirDistance() {
        val existing = listOf(StopPoint("own-60000", 60_000, "One"))
        assertNull(PlayerPracticePolicy.ownStop(61_000, "Close", existing))
        assertEquals(StopPoint("own-90000", 90_000, "Later"), PlayerPracticePolicy.ownStop(90_000, "Later", existing))
    }

    @Test
    fun clubCheckpointsBecomeStopsUntilDone() {
        val checkpoints = listOf(
            ClubCheckpoint("late", "Part two", trackPosition = 0.5, sortOrder = 2),
            ClubCheckpoint("early", "Part one", trackPosition = 0.25, sortOrder = 1),
            ClubCheckpoint("dated", "By Friday", sortOrder = 3),
            ClubCheckpoint("end", "Finish", trackPosition = 1.0, sortOrder = 4),
        )
        val stops = PlayerPracticePolicy.clubStops("club", "Night owls", "read", checkpoints, setOf("late"), 400_000)
        assertEquals(listOf("club-club-early", "club-club-end"), stops.map { it.id })
        assertEquals(100_000L, stops[0].positionMs)
        assertEquals(399_999L, stops[1].positionMs)
        assertEquals("Night owls · Part one", stops[0].label)
        assertEquals(ClubCheckpointRef("club", "read", "early"), stops[0].checkpoint)
        assertTrue(PlayerPracticePolicy.clubStops("club", "Night owls", "read", checkpoints, emptySet(), 0).isEmpty())
    }
}
