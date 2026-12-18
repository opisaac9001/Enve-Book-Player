package com.enve.app.playback.smartrewind

import org.junit.Assert.assertEquals
import org.junit.Test

class SmartRewindTrackerTest {
    private val defaults = SmartRewindSettings()

    private fun rewindAfter(
        pausedForMs: Long,
        interrupted: Boolean = false,
        settings: SmartRewindSettings = defaults,
    ): Long {
        val tracker = SmartRewindTracker()
        tracker.paused("book", 0, 60_000L, nowMs = 1_000L, interrupted = interrupted)
        return tracker.resumed(settings, "book", 0, 60_000L, nowMs = 1_000L + pausedForMs)
    }

    @Test
    fun briefOrdinaryPauseDoesNotRewind() {
        assertEquals(0L, rewindAfter(29_999L))
    }

    @Test
    fun shortPauseRewindsFiveSecondsByDefault() {
        assertEquals(5_000L, rewindAfter(30_000L))
        assertEquals(5_000L, rewindAfter(299_999L))
    }

    @Test
    fun longPauseRewindsFifteenSecondsByDefault() {
        assertEquals(15_000L, rewindAfter(300_000L))
        assertEquals(15_000L, rewindAfter(86_400_000L))
    }

    @Test
    fun interruptionRewindsThreeSecondsEvenWhenBrief() {
        assertEquals(3_000L, rewindAfter(1_500L, interrupted = true))
    }

    @Test
    fun longInterruptionUsesTheLargerPauseRewind() {
        assertEquals(5_000L, rewindAfter(45_000L, interrupted = true))
        assertEquals(15_000L, rewindAfter(600_000L, interrupted = true))
    }

    @Test
    fun disabledNeverRewinds() {
        val disabled = defaults.copy(enabled = false)
        assertEquals(0L, rewindAfter(600_000L, settings = disabled))
        assertEquals(0L, rewindAfter(1_000L, interrupted = true, settings = disabled))
    }

    @Test
    fun customThresholdsAndLengthsApply() {
        val custom = SmartRewindSettings(
            interruptionRewindSeconds = 10,
            shortPauseThresholdSeconds = 10,
            shortPauseRewindSeconds = 2,
            longPauseThresholdSeconds = 120,
            longPauseRewindSeconds = 30,
        )
        assertEquals(2_000L, rewindAfter(10_000L, settings = custom))
        assertEquals(30_000L, rewindAfter(120_000L, settings = custom))
        assertEquals(10_000L, rewindAfter(500L, interrupted = true, settings = custom))
    }

    @Test
    fun differentBookDoesNotRewind() {
        val tracker = SmartRewindTracker()
        tracker.paused("book-a", 0, 60_000L, nowMs = 0L, interrupted = false)
        assertEquals(0L, tracker.resumed(defaults, "book-b", 0, 60_000L, nowMs = 600_000L))
    }

    @Test
    fun explicitSeekWhilePausedCancelsRewind() {
        val tracker = SmartRewindTracker()
        tracker.paused("book", 0, 60_000L, nowMs = 0L, interrupted = false)
        assertEquals(0L, tracker.resumed(defaults, "book", 0, 120_000L, nowMs = 600_000L))
    }

    @Test
    fun trackChangeWhilePausedCancelsRewind() {
        val tracker = SmartRewindTracker()
        tracker.paused("book", 2, 60_000L, nowMs = 0L, interrupted = false)
        assertEquals(0L, tracker.resumed(defaults, "book", 3, 60_000L, nowMs = 600_000L))
    }

    @Test
    fun smallPositionDriftStillRewinds() {
        val tracker = SmartRewindTracker()
        tracker.paused("book", 0, 60_000L, nowMs = 0L, interrupted = false)
        assertEquals(15_000L, tracker.resumed(defaults, "book", 0, 60_800L, nowMs = 600_000L))
    }

    @Test
    fun rewindIsConsumedOnlyOnce() {
        val tracker = SmartRewindTracker()
        tracker.paused("book", 0, 60_000L, nowMs = 0L, interrupted = false)
        assertEquals(15_000L, tracker.resumed(defaults, "book", 0, 60_000L, nowMs = 600_000L))
        assertEquals(0L, tracker.resumed(defaults, "book", 0, 60_000L, nowMs = 900_000L))
    }

    @Test
    fun userPauseDuringInterruptionKeepsInterruptionAndOriginalStart() {
        val tracker = SmartRewindTracker()
        tracker.paused("book", 0, 60_000L, nowMs = 0L, interrupted = true)
        tracker.paused("book", 0, 60_000L, nowMs = 20_000L, interrupted = false)
        assertEquals(5_000L, tracker.resumed(defaults, "book", 0, 60_000L, nowMs = 35_000L))

        tracker.paused("book", 0, 60_000L, nowMs = 0L, interrupted = true)
        tracker.paused("book", 0, 60_000L, nowMs = 1_000L, interrupted = false)
        assertEquals(3_000L, tracker.resumed(defaults, "book", 0, 60_000L, nowMs = 2_000L))
    }

    @Test
    fun clearDropsPendingRewind() {
        val tracker = SmartRewindTracker()
        tracker.paused("book", 0, 60_000L, nowMs = 0L, interrupted = true)
        tracker.clear()
        assertEquals(0L, tracker.resumed(defaults, "book", 0, 60_000L, nowMs = 600_000L))
    }

    @Test
    fun resumeWithoutPauseDoesNotRewind() {
        assertEquals(0L, SmartRewindTracker().resumed(defaults, "book", 0, 60_000L, nowMs = 600_000L))
    }

    @Test
    fun sanitizeKeepsLongThresholdAtOrAboveShortAndClampsLengths() {
        val sanitized = SmartRewindSettings(
            interruptionRewindSeconds = -4,
            shortPauseThresholdSeconds = 90,
            shortPauseRewindSeconds = 999,
            longPauseThresholdSeconds = 60,
            longPauseRewindSeconds = 15,
        ).sanitized()
        assertEquals(0, sanitized.interruptionRewindSeconds)
        assertEquals(90, sanitized.shortPauseThresholdSeconds)
        assertEquals(120, sanitized.shortPauseRewindSeconds)
        assertEquals(90, sanitized.longPauseThresholdSeconds)
    }

    @Test
    fun defaultsMatchSpecification() {
        assertEquals(SmartRewindSettings(true, 3, 30, 5, 300, 15), defaults)
    }
}
