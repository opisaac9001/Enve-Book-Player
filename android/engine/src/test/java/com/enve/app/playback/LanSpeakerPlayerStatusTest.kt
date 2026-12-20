package com.enve.app.playback

import com.enve.app.playback.upnp.SpeakerStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class LanSpeakerPlayerStatusTest {
    @Test
    fun loadIsPendingUntilSpeakerReachesRequestedPosition() {
        val expectation = expectation(targetMs = 3_600_000L, playing = true)

        assertEquals(
            LanSpeakerReading.Pending,
            status("TRANSITIONING", positionMs = 0L).read(expectation, 1_000L, 1f, 0L, null),
        )
        assertEquals(
            LanSpeakerReading.Pending,
            status("PLAYING", positionMs = 0L).read(expectation, 2_000L, 1f, 0L, null),
        )
        assertEquals(
            LanSpeakerReading.Progress(3_601_000L, true),
            status("PLAYING", positionMs = 3_601_000L).read(expectation, 2_000L, 1f, 0L, null),
        )
    }

    @Test
    fun staleUriFromPreviousTrackIsIgnored() {
        val expectation = expectation(targetMs = 0L, playing = true, staleUri = "http://speaker/one")

        assertEquals(
            LanSpeakerReading.Pending,
            status("PLAYING", uri = "http://speaker/one", positionMs = 500L).read(expectation, 1_000L, 1f, 0L, null),
        )
        assertEquals(
            LanSpeakerReading.Progress(500L, true),
            status("PLAYING", uri = "http://speaker/two", positionMs = 500L).read(expectation, 1_000L, 1f, 0L, null),
        )
    }

    @Test
    fun playingExpectationRequiresPlayingState() {
        val expectation = expectation(targetMs = 60_000L, playing = true)

        assertEquals(
            LanSpeakerReading.Pending,
            status("PAUSED_PLAYBACK", positionMs = 60_000L).read(expectation, 1_000L, 1f, 0L, null),
        )
    }

    @Test
    fun pausedLoadOnStoppedRendererConfirmsAtTarget() {
        val expectation = expectation(targetMs = 60_000L, playing = false)

        assertEquals(
            LanSpeakerReading.Progress(60_000L, false),
            status("STOPPED", positionMs = 0L).read(expectation, 1_000L, 1f, 0L, null),
        )
    }

    @Test
    fun confirmationWindowScalesWithSpeedAndElapsedTime() {
        val expectation = expectation(targetMs = 10_000L, playing = true)

        assertEquals(
            LanSpeakerReading.Progress(34_000L, true),
            status("PLAYING", positionMs = 34_000L).read(expectation, 10_000L, 2f, 0L, null),
        )
        assertEquals(
            LanSpeakerReading.Pending,
            status("PLAYING", positionMs = 34_000L).read(expectation, 1_000L, 2f, 0L, null),
        )
    }

    @Test
    fun nearZeroWhileMidTrackIsTreatedAsRegression() {
        assertEquals(
            LanSpeakerReading.Regressed(0L, true),
            status("PLAYING", positionMs = 0L).read(null, 1_000L, 1f, 120_000L, 600_000L),
        )
        assertEquals(
            LanSpeakerReading.Progress(121_000L, true),
            status("PLAYING", positionMs = 121_000L).read(null, 1_000L, 1f, 120_000L, 600_000L),
        )
    }

    @Test
    fun stopNearEndIsCompletionAndMidTrackIsExternalStop() {
        assertEquals(
            LanSpeakerReading.Completed,
            status("STOPPED", positionMs = 0L).read(null, 1_000L, 1f, 598_500L, 600_000L),
        )
        assertEquals(
            LanSpeakerReading.Stopped,
            status("STOPPED", positionMs = 0L).read(null, 1_000L, 1f, 300_000L, 600_000L),
        )
        assertEquals(
            LanSpeakerReading.Stopped,
            status("NO_MEDIA_PRESENT", positionMs = null).read(null, 1_000L, 1f, 598_500L, null),
        )
    }

    @Test
    fun unknownPositionIsPending() {
        assertEquals(
            LanSpeakerReading.Pending,
            status("PLAYING", positionMs = null).read(null, 1_000L, 1f, 0L, null),
        )
    }

    private fun expectation(targetMs: Long, playing: Boolean, staleUri: String? = null) =
        LanSpeakerExpectation(targetMs, issuedAtMs = 0L, playing = playing, staleUri = staleUri, reload = true)

    private fun status(state: String, uri: String? = "http://speaker/one", positionMs: Long?) =
        SpeakerStatus(state = state, uri = uri, positionMs = positionMs, durationMs = 600_000L)
}
