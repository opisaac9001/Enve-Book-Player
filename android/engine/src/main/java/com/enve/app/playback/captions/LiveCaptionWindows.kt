package com.enve.app.playback.captions

import com.enve.engine.playback.LiveCaptionCue
import com.enve.engine.playback.LiveCaptionPause
import kotlin.math.abs

internal const val CAPTION_WINDOW_MS = 15_000L
private const val LOOKAHEAD_WINDOWS = 2
private const val CACHED_WINDOWS = 8
private const val LOW_BATTERY_PERCENT = 15

private val NON_SPEECH = Regex("""^[\[(*♪].*[\])*♪]$""")
private val WHITESPACE = Regex("\\s+")

internal data class SpokenSegment(val startMs: Long, val endMs: Long, val text: String)

internal fun captionWindowAt(positionMs: Long): Long = positionMs.coerceAtLeast(0L) / CAPTION_WINDOW_MS

internal fun captionWindowPlan(current: Long, totalMs: Long): List<Long> =
    (current..current + LOOKAHEAD_WINDOWS).filter { it * CAPTION_WINDOW_MS < totalMs }

internal fun captionWindowsToKeep(cached: Set<Long>, current: Long): Set<Long> =
    cached.sortedWith(compareBy<Long> { abs(it - current) }.thenByDescending { it }).take(CACHED_WINDOWS).toSet()

internal fun captionCues(segments: List<SpokenSegment>, offsetMs: Long, endMs: Long): List<LiveCaptionCue> =
    segments.mapNotNull { segment ->
        val text = segment.text.replace(WHITESPACE, " ").trim()
        if (text.isEmpty() || NON_SPEECH.matches(text)) return@mapNotNull null
        val start = (offsetMs + segment.startMs.coerceAtLeast(0L)).coerceAtMost(endMs)
        LiveCaptionCue(start, (offsetMs + segment.endMs).coerceIn(start, endMs), text)
    }

internal fun captionPause(powerSave: Boolean, thermalThrottled: Boolean, batteryPercent: Int?, charging: Boolean): LiveCaptionPause? =
    when {
        thermalThrottled -> LiveCaptionPause.HEAT
        powerSave -> LiveCaptionPause.BATTERY_SAVER
        !charging && batteryPercent != null && batteryPercent <= LOW_BATTERY_PERCENT -> LiveCaptionPause.LOW_BATTERY
        else -> null
    }
