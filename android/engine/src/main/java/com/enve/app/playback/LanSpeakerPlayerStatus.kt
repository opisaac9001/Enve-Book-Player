package com.enve.app.playback

import com.enve.app.playback.upnp.SpeakerStatus

internal data class LanSpeakerExpectation(
    val targetMs: Long,
    val issuedAtMs: Long,
    val playing: Boolean,
    val staleUri: String?,
    val reload: Boolean,
)

internal sealed interface LanSpeakerReading {
    data object Pending : LanSpeakerReading
    data class Progress(val positionMs: Long, val playing: Boolean) : LanSpeakerReading
    data class Regressed(val positionMs: Long, val playing: Boolean) : LanSpeakerReading
    data object Completed : LanSpeakerReading
    data object Stopped : LanSpeakerReading
}

internal fun SpeakerStatus.read(
    expectation: LanSpeakerExpectation?,
    nowMs: Long,
    speed: Float,
    estimatedPositionMs: Long,
    durationMs: Long?,
): LanSpeakerReading {
    val position = positionMs?.takeIf { it >= 0L }
    val playing = state == STATE_PLAYING
    val paused = state == STATE_PAUSED
    val stopped = state == STATE_STOPPED || state == STATE_NO_MEDIA

    if (expectation != null) {
        if (expectation.staleUri != null && uri == expectation.staleUri) return LanSpeakerReading.Pending
        if (!expectation.playing && stopped) return LanSpeakerReading.Progress(expectation.targetMs, false)
        if (position == null) return LanSpeakerReading.Pending
        val stateMatches = if (expectation.playing) playing else paused
        if (!stateMatches) return LanSpeakerReading.Pending
        val advancedMs = if (expectation.playing) {
            ((nowMs - expectation.issuedAtMs).coerceAtLeast(0L) * speed).toLong()
        } else {
            0L
        }
        val earliest = expectation.targetMs - CONFIRM_BACKWARD_TOLERANCE_MS
        val latest = expectation.targetMs + advancedMs + CONFIRM_FORWARD_TOLERANCE_MS
        return if (position in earliest..latest) {
            LanSpeakerReading.Progress(position, playing)
        } else {
            LanSpeakerReading.Pending
        }
    }

    return when {
        (playing || paused) && position != null ->
            if (position < NEAR_ZERO_MS && estimatedPositionMs > REGRESSION_GUARD_MS) {
                LanSpeakerReading.Regressed(position, playing)
            } else {
                LanSpeakerReading.Progress(position, playing)
            }
        stopped ->
            if (durationMs != null && durationMs > 0L && estimatedPositionMs >= durationMs - END_TOLERANCE_MS) {
                LanSpeakerReading.Completed
            } else {
                LanSpeakerReading.Stopped
            }
        else -> LanSpeakerReading.Pending
    }
}

private const val STATE_PLAYING = "PLAYING"
private const val STATE_PAUSED = "PAUSED_PLAYBACK"
private const val STATE_STOPPED = "STOPPED"
private const val STATE_NO_MEDIA = "NO_MEDIA_PRESENT"
private const val CONFIRM_BACKWARD_TOLERANCE_MS = 2_000L
private const val CONFIRM_FORWARD_TOLERANCE_MS = 5_000L
private const val NEAR_ZERO_MS = 2_000L
private const val REGRESSION_GUARD_MS = 10_000L
private const val END_TOLERANCE_MS = 5_000L
