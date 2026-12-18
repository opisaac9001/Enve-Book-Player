package com.enve.hearth.player

import com.enve.core.data.model.AudiobookBookmark
import com.enve.engine.playback.AudiobookClip
import kotlin.math.abs

enum class LandmarkKind(val label: String, val singular: String) {
    STOP("Stop points", "Stop point"),
    BOOKMARK("Bookmarks", "Bookmark"),
    NOTE("Notes", "Note"),
    CLIP("Clips", "Clip"),
    SLEEP("Sleep starts", "Sleep start"),
}

data class TimelineLandmark(
    val kind: LandmarkKind,
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val label: String,
)

data class VisibleLandmarks(val shown: List<TimelineLandmark>, val collapsed: Set<LandmarkKind>)

data class BookPosition(val bookKey: String, val positionMs: Long)

data class ReturnChoices(val heldMs: Long, val liveMs: Long)

object PlayerTimelinePolicy {
    const val HOLD_THRESHOLD_MS = 15_000L
    const val LANDMARK_MIN_GAP_FRACTION = 0.015f
    private const val LANDMARK_STEP_GRACE_MS = 1_500L

    fun landmarks(
        bookKey: String?,
        bookmarks: List<AudiobookBookmark>,
        clips: List<AudiobookClip>,
        clipBookKey: String?,
        sleepStarts: List<BookPosition>,
        stops: List<StopPoint>,
    ): List<TimelineLandmark> {
        if (bookKey == null) return emptyList()
        val bookClips = if (clipBookKey == bookKey) clips.filter { it.bookKey == bookKey } else emptyList()
        val clipIds = bookClips.mapTo(HashSet()) { it.bookmarkId }
        val titles = bookmarks.associate { it.id to it.title }
        val marks = bookmarks.filter { it.id !in clipIds && !it.isRemotePlaceholder }.map { mark ->
            val note = mark.note?.trim().orEmpty()
            TimelineLandmark(
                kind = if (note.isEmpty()) LandmarkKind.BOOKMARK else LandmarkKind.NOTE,
                id = mark.id,
                startMs = mark.position * 1000L,
                endMs = mark.position * 1000L,
                label = note.ifEmpty { mark.title },
            )
        }
        val clipMarks = bookClips.map { clip ->
            TimelineLandmark(LandmarkKind.CLIP, clip.bookmarkId, clip.startMs, clip.endMs, titles[clip.bookmarkId] ?: "Clip")
        }
        val sleepMarks = sleepStarts.filter { it.bookKey == bookKey }.distinct().map { start ->
            TimelineLandmark(LandmarkKind.SLEEP, "sleep-${start.positionMs}", start.positionMs, start.positionMs, "Sleep timer started")
        }
        val stopMarks = stops.map { TimelineLandmark(LandmarkKind.STOP, it.id, it.positionMs, it.positionMs, it.label) }
        return (stopMarks + marks + clipMarks + sleepMarks).sortedBy { it.startMs }
    }

    fun visible(
        landmarks: List<TimelineLandmark>,
        hidden: Set<LandmarkKind>,
        spanStartMs: Long,
        spanLenMs: Long,
        minGapMs: Long,
    ): VisibleLandmarks {
        val spanEnd = spanStartMs + spanLenMs
        var shown = landmarks.filter { it.kind !in hidden && it.endMs >= spanStartMs && it.startMs <= spanEnd }
        val collapsed = mutableSetOf<LandmarkKind>()
        while (true) {
            val kinds = shown.mapTo(HashSet()) { it.kind }
            if (kinds.size <= 1) break
            val involved = collidingKinds(shown, minGapMs)
            val highest = LandmarkKind.entries.first { it in kinds }
            val drop = LandmarkKind.entries.lastOrNull { it in involved && it in kinds && it != highest } ?: break
            collapsed += drop
            shown = shown.filter { it.kind != drop }
        }
        return VisibleLandmarks(shown, collapsed)
    }

    fun nextLandmark(landmarks: List<TimelineLandmark>, positionMs: Long): TimelineLandmark? =
        landmarks.filter { it.startMs > positionMs + LANDMARK_STEP_GRACE_MS }.minByOrNull { it.startMs }

    fun previousLandmark(landmarks: List<TimelineLandmark>, positionMs: Long): TimelineLandmark? =
        landmarks.filter { it.startMs < positionMs - LANDMARK_STEP_GRACE_MS }.maxByOrNull { it.startMs }

    fun holdBeforeJump(current: BookPosition?, bookKey: String, fromMs: Long, toMs: Long): BookPosition? = when {
        current?.bookKey == bookKey -> current
        abs(toMs - fromMs) >= HOLD_THRESHOLD_MS -> BookPosition(bookKey, fromMs)
        else -> null
    }

    fun returnChoices(held: BookPosition?, bookKey: String?, liveMs: Long): ReturnChoices? =
        held?.takeIf { it.bookKey == bookKey && abs(liveMs - it.positionMs) >= HOLD_THRESHOLD_MS }
            ?.let { ReturnChoices(it.positionMs, liveMs) }

    private fun collidingKinds(shown: List<TimelineLandmark>, minGapMs: Long): Set<LandmarkKind> {
        val involved = HashSet<LandmarkKind>()
        shown.sortedBy { it.startMs }.zipWithNext().forEach { (a, b) ->
            if (b.startMs - a.startMs < minGapMs) {
                involved += a.kind
                involved += b.kind
            }
        }
        return involved
    }
}
