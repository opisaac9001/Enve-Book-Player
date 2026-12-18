package com.enve.hearth.player

import com.enve.core.data.model.AudiobookBookmark
import com.enve.core.data.model.Chapter
import com.enve.engine.clubs.ClubCheckpoint
import com.enve.engine.playback.ReadAloudLyricLine
import kotlin.math.abs
import kotlinx.serialization.Serializable

@Serializable
data class PracticeLoop(
    val bookKey: String,
    val returnPositionMs: Long,
    val returnSpeed: Float,
    val speed: Float,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val running: Boolean = false,
) {
    val ready: Boolean
        get() = startMs != null && endMs != null && endMs - startMs >= PlayerPracticePolicy.MIN_LOOP_MS
}

enum class LoopEdge { START, END }

sealed interface PlayerRecovery {
    val bookKey: String
    val stoppedMs: Long

    @Serializable
    data class SleepStop(override val bookKey: String, val timerStartedMs: Long, override val stoppedMs: Long) : PlayerRecovery
    data class LongBreak(override val bookKey: String, override val stoppedMs: Long, val awayMs: Long) : PlayerRecovery
}

data class RecoveryChoice(val label: String, val detail: String?, val positionMs: Long)

data class PlaybackSample(
    val bookKey: String?,
    val playing: Boolean,
    val positionMs: Long,
    val sleepRemainingSec: Long?,
)

object PlayerPracticePolicy {
    const val MIN_LOOP_MS = 1_000L
    const val CHAPTER_RESTART_GRACE_MS = 3_000L
    const val SENTENCE_RESTART_GRACE_MS = 1_500L
    const val PREVIEW_MS = 5_000L
    const val BRIEF_REWIND_MS = 30_000L
    const val LONG_BREAK_MS = 20 * 60_000L
    const val SLEEP_EXPIRY_WINDOW_SEC = 5L
    const val LOOP_EDGE_TOLERANCE_MS = 2_000L
    private const val RECAP_LINES = 3
    private const val RECAP_WINDOW_MS = 60_000L

    val practiceSpeeds = listOf(0.5f, 0.6f, 0.75f, 0.9f, 1.0f)

    fun begin(bookKey: String, positionMs: Long, speed: Float): PracticeLoop =
        PracticeLoop(bookKey = bookKey, returnPositionMs = positionMs, returnSpeed = speed, speed = minOf(speed, 0.75f))

    fun reliableLines(lines: List<ReadAloudLyricLine>): List<ReadAloudLyricLine> {
        if (lines.isEmpty()) return emptyList()
        val ordered = lines.zipWithNext().all { (a, b) -> b.startMs >= a.startMs && b.startMs >= a.endMs - 50 }
        val timed = lines.all { it.startMs >= 0 && it.endMs > it.startMs }
        return if (ordered && timed) lines else emptyList()
    }

    fun mark(loop: PracticeLoop, edge: LoopEdge, positionMs: Long, durationMs: Long): PracticeLoop {
        val at = positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        return when (edge) {
            LoopEdge.START -> loop.copy(
                startMs = at,
                endMs = loop.endMs?.takeIf { it - at >= MIN_LOOP_MS },
                running = false,
            )
            LoopEdge.END -> {
                val start = loop.startMs
                if (start == null || at - start < MIN_LOOP_MS) loop else loop.copy(endMs = at, running = false)
            }
        }
    }

    fun nudge(loop: PracticeLoop, edge: LoopEdge, deltaMs: Long, durationMs: Long): PracticeLoop {
        val start = loop.startMs ?: return loop
        return when (edge) {
            LoopEdge.START -> {
                val upper = (loop.endMs ?: durationMs) - MIN_LOOP_MS
                loop.copy(startMs = (start + deltaMs).coerceIn(0L, upper.coerceAtLeast(0L)))
            }
            LoopEdge.END -> {
                val end = loop.endMs ?: return loop
                loop.copy(endMs = (end + deltaMs).coerceIn(start + MIN_LOOP_MS, durationMs.coerceAtLeast(start + MIN_LOOP_MS)))
            }
        }
    }

    fun selectLine(loop: PracticeLoop, line: ReadAloudLyricLine): PracticeLoop {
        val start = loop.startMs
        return if (start == null || loop.endMs != null || line.endMs - start < MIN_LOOP_MS) {
            loop.copy(startMs = line.startMs, endMs = null, running = false)
        } else {
            loop.copy(endMs = line.endMs, running = false)
        }
    }

    fun wrapDelayMs(positionMs: Long, speed: Float, startMs: Long, endMs: Long): Long? {
        if (positionMs < startMs - LOOP_EDGE_TOLERANCE_MS || positionMs > endMs + LOOP_EDGE_TOLERANCE_MS) return null
        if (positionMs >= endMs) return 0L
        return ((endMs - positionMs) / speed.coerceAtLeast(0.1f).toDouble()).toLong()
    }

    fun launchBreak(bookKey: String, positionMs: Long, lastListenedAtMs: Long?, nowMs: Long): PlayerRecovery.LongBreak? {
        val ended = lastListenedAtMs ?: return null
        val away = nowMs - ended
        return if (away >= LONG_BREAK_MS) PlayerRecovery.LongBreak(bookKey, positionMs, away) else null
    }

    fun previousChapterTarget(chapters: List<Chapter>, index: Int, positionMs: Long): Chapter? {
        val current = chapters.getOrNull(index) ?: return null
        return if (positionMs - current.startTime * 1000L > CHAPTER_RESTART_GRACE_MS) current else chapters.getOrNull(index - 1)
    }

    fun previousSentence(lines: List<ReadAloudLyricLine>, positionMs: Long): ReadAloudLyricLine? {
        val index = lines.indexOfLast { it.startMs <= positionMs }
        val current = lines.getOrNull(index) ?: return null
        return if (positionMs - current.startMs > SENTENCE_RESTART_GRACE_MS) current else lines.getOrNull(index - 1)
    }

    fun nextSentence(lines: List<ReadAloudLyricLine>, positionMs: Long): ReadAloudLyricLine? =
        lines.firstOrNull { it.startMs > positionMs }

    fun recap(lines: List<ReadAloudLyricLine>, stoppedMs: Long): List<ReadAloudLyricLine> =
        lines.filter { it.endMs <= stoppedMs }
            .takeLast(RECAP_LINES)
            .filter { stoppedMs - it.startMs <= RECAP_WINDOW_MS }

    fun briefRewindTarget(stoppedMs: Long): Long = (stoppedMs - BRIEF_REWIND_MS).coerceAtLeast(0L)

    fun nearestEarlierBookmark(bookmarks: List<AudiobookBookmark>, stoppedMs: Long): AudiobookBookmark? =
        bookmarks.filter { it.position * 1000L <= stoppedMs }.maxByOrNull { it.position }

    fun recoveryChoices(
        recovery: PlayerRecovery,
        lines: List<ReadAloudLyricLine>,
        bookmarks: List<AudiobookBookmark>,
    ): List<RecoveryChoice> = when (recovery) {
        is PlayerRecovery.SleepStop -> listOfNotNull(
            RecoveryChoice("Timer started", lineAt(lines, recovery.timerStartedMs)?.text, recovery.timerStartedMs),
            RecoveryChoice("Playback stopped", lineAt(lines, recovery.stoppedMs)?.text, recovery.stoppedMs),
            nearestEarlierBookmark(bookmarks, recovery.stoppedMs)?.let { RecoveryChoice("Nearest bookmark", it.title, it.position * 1000L) },
        )
        is PlayerRecovery.LongBreak -> listOfNotNull(
            recap(lines, recovery.stoppedMs).firstOrNull()?.let { RecoveryChoice("Last lines", it.text, it.startMs) },
            briefRewindTarget(recovery.stoppedMs).let { RecoveryChoice("A little earlier", lineAt(lines, it)?.text, it) },
            RecoveryChoice("Where you stopped", lineAt(lines, recovery.stoppedMs)?.text, recovery.stoppedMs),
        )
    }.distinctBy { it.positionMs }

    fun restoresAfterAudition(auditioned: PlayerRecovery, active: PlayerRecovery?, playingBookKey: String?): Boolean =
        active == auditioned && auditioned.bookKey == playingBookKey

    fun lineAt(lines: List<ReadAloudLyricLine>, positionMs: Long): ReadAloudLyricLine? {
        val i = lines.binarySearchBy(positionMs) { it.startMs }
        return lines.getOrNull(if (i >= 0) i else -i - 2)?.takeIf { positionMs < it.endMs }
    }

    fun stopAtMs(lines: List<ReadAloudLyricLine>, positionMs: Long): Long =
        lineAt(lines, positionMs)?.endMs?.takeIf { it - positionMs <= MAX_STOP_SNAP_MS } ?: positionMs

    fun armedStops(stops: List<StopPoint>, releasedId: String?, lines: List<ReadAloudLyricLine>): List<Long> =
        stops.filter { it.id != releasedId }.map { stopAtMs(lines, it.positionMs) }.distinct().sorted()

    fun stopReached(stops: List<StopPoint>, lines: List<ReadAloudLyricLine>, positionMs: Long): StopPoint? =
        stops.minByOrNull { abs(stopAtMs(lines, it.positionMs) - positionMs) }
            ?.takeIf { abs(stopAtMs(lines, it.positionMs) - positionMs) <= STOP_MATCH_MS }

    fun rearms(stop: StopPoint?, positionMs: Long): Boolean =
        stop == null || positionMs < stop.positionMs - STOP_REARM_MS

    fun ownStop(positionMs: Long, label: String, existing: List<StopPoint>): StopPoint? =
        if (existing.any { abs(it.positionMs - positionMs) < MIN_STOP_GAP_MS }) null
        else StopPoint("own-$positionMs", positionMs, label)

    fun clubStops(
        clubId: String,
        clubName: String,
        readId: String,
        checkpoints: List<ClubCheckpoint>,
        done: Set<String>,
        durationMs: Long,
    ): List<StopPoint> {
        if (durationMs <= 0L) return emptyList()
        return checkpoints.sortedBy { it.sortOrder }.mapNotNull { point ->
            val fraction = point.trackPosition?.takeIf { it in 0.0..1.0 } ?: return@mapNotNull null
            if (point.id in done) return@mapNotNull null
            StopPoint(
                id = "club-$clubId-${point.id}",
                positionMs = (fraction * durationMs).toLong().coerceAtMost(durationMs - 1),
                label = "$clubName · ${point.label}",
                checkpoint = ClubCheckpointRef(clubId, readId, point.id),
            )
        }
    }

    private const val MAX_STOP_SNAP_MS = 20_000L
    private const val STOP_MATCH_MS = 2_000L
    const val STOP_REARM_MS = 5_000L
    const val MIN_STOP_GAP_MS = 2_000L
}

class PlayerRecoveryTracker(private val longBreakMs: Long = PlayerPracticePolicy.LONG_BREAK_MS) {
    private data class Pause(val positionMs: Long, val clockMs: Long, val offered: Boolean)

    private var previous: PlaybackSample? = null
    private var timerStartedMs: Long? = null
    private var pause: Pause? = null

    val sleepStartedMs: Long?
        get() = timerStartedMs

    fun markOffered() {
        pause = pause?.copy(offered = true)
    }

    fun observe(sample: PlaybackSample, clockMs: Long): PlayerRecovery? {
        val prev = previous
        previous = sample
        if (prev?.bookKey != sample.bookKey) {
            timerStartedMs = null
            pause = null
        }
        val bookKey = sample.bookKey ?: return null
        if (sample.sleepRemainingSec != null && timerStartedMs == null) timerStartedMs = sample.positionMs
        val started = timerStartedMs
        if (sample.sleepRemainingSec == null) timerStartedMs = null
        if (sample.playing) {
            pause = null
            return null
        }
        val prevRemaining = prev?.sleepRemainingSec
        val sleepStopped = prev != null && prev.bookKey == bookKey && prev.playing && prevRemaining != null &&
            (prevRemaining <= PlayerPracticePolicy.SLEEP_EXPIRY_WINDOW_SEC || sample.sleepRemainingSec == null)
        val current = pause
        if (current == null || current.positionMs != sample.positionMs) {
            pause = Pause(sample.positionMs, clockMs, offered = sleepStopped)
        }
        return if (sleepStopped && started != null) PlayerRecovery.SleepStop(bookKey, started, sample.positionMs) else null
    }

    fun longBreak(clockMs: Long): PlayerRecovery? {
        val last = previous ?: return null
        val bookKey = last.bookKey ?: return null
        if (last.playing) return null
        val paused = pause ?: return null
        val away = clockMs - paused.clockMs
        if (paused.offered || away < longBreakMs) return null
        pause = paused.copy(offered = true)
        return PlayerRecovery.LongBreak(bookKey, paused.positionMs, away)
    }
}
