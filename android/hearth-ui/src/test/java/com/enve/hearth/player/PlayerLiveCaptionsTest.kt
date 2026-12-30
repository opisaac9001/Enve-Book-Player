package com.enve.hearth.player

import com.enve.engine.playback.LiveCaptionCue
import com.enve.engine.playback.LiveCaptionPause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLiveCaptionsTest {
    private val cues = listOf(
        LiveCaptionCue(10_000L, 12_000L, "One"),
        LiveCaptionCue(12_000L, 15_000L, "Two"),
        LiveCaptionCue(30_000L, 33_000L, "Three"),
    )

    @Test
    fun activeCueFollowsPlayhead() {
        assertEquals(-1, activeCaptionIndex(cues, 9_999L))
        assertEquals(0, activeCaptionIndex(cues, 10_000L))
        assertEquals(1, activeCaptionIndex(cues, 14_000L))
        assertEquals(1, activeCaptionIndex(cues, 20_000L))
        assertEquals(2, activeCaptionIndex(cues, 40_000L))
        assertEquals(-1, activeCaptionIndex(emptyList(), 40_000L))
    }

    @Test
    fun everyPauseHasALabel() {
        LiveCaptionPause.entries.forEach { assertTrue(captionPauseLabel(it).startsWith("Paused")) }
    }
}
