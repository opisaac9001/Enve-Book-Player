package com.enve.app.playback.smartrewind

import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
data class SmartRewindSettings(
    val enabled: Boolean = true,
    val interruptionRewindSeconds: Int = 3,
    val shortPauseThresholdSeconds: Int = 30,
    val shortPauseRewindSeconds: Int = 5,
    val longPauseThresholdSeconds: Int = 300,
    val longPauseRewindSeconds: Int = 15,
) {
    fun sanitized(): SmartRewindSettings {
        val shortThreshold = shortPauseThresholdSeconds.coerceIn(1, MAX_THRESHOLD_SECONDS)
        return copy(
            interruptionRewindSeconds = interruptionRewindSeconds.coerceIn(0, MAX_REWIND_SECONDS),
            shortPauseThresholdSeconds = shortThreshold,
            shortPauseRewindSeconds = shortPauseRewindSeconds.coerceIn(0, MAX_REWIND_SECONDS),
            longPauseThresholdSeconds = longPauseThresholdSeconds.coerceIn(shortThreshold, MAX_THRESHOLD_SECONDS),
            longPauseRewindSeconds = longPauseRewindSeconds.coerceIn(0, MAX_REWIND_SECONDS),
        )
    }

    fun rewindMs(pausedForMs: Long, interrupted: Boolean): Long {
        if (!enabled) return 0L
        val pauseRewindSeconds = when {
            pausedForMs >= longPauseThresholdSeconds * 1_000L -> longPauseRewindSeconds
            pausedForMs >= shortPauseThresholdSeconds * 1_000L -> shortPauseRewindSeconds
            else -> 0
        }
        val interruptionSeconds = if (interrupted) interruptionRewindSeconds else 0
        return maxOf(pauseRewindSeconds, interruptionSeconds) * 1_000L
    }

    companion object {
        const val MAX_REWIND_SECONDS = 120
        const val MAX_THRESHOLD_SECONDS = 86_400
    }
}

internal class SmartRewindTracker {
    private data class Pause(
        val bookKey: String,
        val mediaItemIndex: Int,
        val positionMs: Long,
        val startedAtMs: Long,
        val interrupted: Boolean,
    ) {
        fun matches(bookKey: String, mediaItemIndex: Int, positionMs: Long): Boolean =
            this.bookKey == bookKey &&
                this.mediaItemIndex == mediaItemIndex &&
                abs(this.positionMs - positionMs) <= POSITION_TOLERANCE_MS
    }

    private var pause: Pause? = null

    fun paused(bookKey: String, mediaItemIndex: Int, positionMs: Long, nowMs: Long, interrupted: Boolean) {
        val current = pause
        pause = if (current != null && current.matches(bookKey, mediaItemIndex, positionMs)) {
            current.copy(interrupted = current.interrupted || interrupted)
        } else {
            Pause(bookKey, mediaItemIndex, positionMs, nowMs, interrupted)
        }
    }

    fun resumed(
        settings: SmartRewindSettings,
        bookKey: String,
        mediaItemIndex: Int,
        positionMs: Long,
        nowMs: Long,
    ): Long {
        val current = pause ?: return 0L
        pause = null
        if (!current.matches(bookKey, mediaItemIndex, positionMs)) return 0L
        return settings.rewindMs((nowMs - current.startedAtMs).coerceAtLeast(0L), current.interrupted)
    }

    fun clear() {
        pause = null
    }

    companion object {
        const val POSITION_TOLERANCE_MS = 1_000L
    }
}
