package com.enve.app.playback.captions

import com.enve.engine.playback.LiveCaptionCue
import com.enve.engine.playback.LiveCaptionPause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveCaptionWindowsTest {
    @Test
    fun planStartsAtPlayheadWindowAndLooksAhead() {
        val current = captionWindowAt(47_000L)
        assertEquals(3L, current)
        assertEquals(listOf(3L, 4L, 5L), captionWindowPlan(current, 600_000L))
    }

    @Test
    fun planStopsAtEndOfBook() {
        assertEquals(listOf(3L), captionWindowPlan(3L, 50_000L))
        assertEquals(emptyList<Long>(), captionWindowPlan(4L, 50_000L))
        assertEquals(0L, captionWindowAt(-1L))
    }

    @Test
    fun cacheKeepsWindowsNearestThePlayheadPreferringAhead() {
        val cached = (0L..20L).toSet()
        val kept = captionWindowsToKeep(cached, 10L)
        assertEquals(8, kept.size)
        assertEquals(setOf(7L, 8L, 9L, 10L, 11L, 12L, 13L, 14L), kept)
        assertEquals(setOf(0L, 1L), captionWindowsToKeep(setOf(0L, 1L), 30L))
    }

    @Test
    fun cuesAreOffsetClampedAndFiltered() {
        val cues = captionCues(
            listOf(
                SpokenSegment(0L, 2_400L, "  Call me   Ishmael. "),
                SpokenSegment(2_400L, 3_000L, "[BLANK_AUDIO]"),
                SpokenSegment(3_000L, 4_000L, "(music)"),
                SpokenSegment(4_000L, 4_500L, "♪ ♪"),
                SpokenSegment(9_000L, 20_000L, "Some years ago"),
                SpokenSegment(5_000L, 6_000L, " "),
            ),
            offsetMs = 60_000L,
            endMs = 75_000L,
        )
        assertEquals(
            listOf(
                LiveCaptionCue(60_000L, 62_400L, "Call me Ishmael."),
                LiveCaptionCue(69_000L, 75_000L, "Some years ago"),
            ),
            cues,
        )
    }

    @Test
    fun pausesForHeatBatterySaverAndLowBattery() {
        assertEquals(LiveCaptionPause.HEAT, captionPause(true, true, 5, false))
        assertEquals(LiveCaptionPause.BATTERY_SAVER, captionPause(true, false, 80, true))
        assertEquals(LiveCaptionPause.LOW_BATTERY, captionPause(false, false, 15, false))
        assertNull(captionPause(false, false, 15, true))
        assertNull(captionPause(false, false, 16, false))
        assertNull(captionPause(false, false, null, false))
    }
}
