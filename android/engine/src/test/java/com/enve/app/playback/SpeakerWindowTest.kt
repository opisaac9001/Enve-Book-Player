package com.enve.app.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerWindowTest {
    @Test
    fun acceleratedAudioReportsTimeInOriginalBook() {
        val segment = SpeakerWindow(3_600_000, 120_000, 1.5f, 3_720_000)
        assertEquals(80_000L, segment.outputDuration)
        assertEquals(3_600_000L, segment.trackTime(0))
        assertEquals(3_645_000L, segment.trackTime(30_000))
        assertEquals(3_720_000L, segment.trackTime(82_000))
    }

    @Test
    fun slowPlaybackAndWindowBoundariesDoNotResetTheBook() {
        val window = SpeakerWindow(12_345_678, 1_800_000, 0.5f, 89_000_000)
        assertEquals(3_600_000L, window.outputDuration)
        assertEquals(12_345_678L, window.trackTime(-1))
        assertEquals(12_375_678L, window.trackTime(60_000))
        assertEquals(window.end, window.trackTime(window.outputDuration))
    }
}
