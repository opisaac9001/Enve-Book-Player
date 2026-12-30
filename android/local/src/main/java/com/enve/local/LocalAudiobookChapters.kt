package com.enve.local

import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Chapter

object LocalAudiobookChapters {
    private val continuedSuffix = Regex(
        "[\\s\\-\\u2013\\u2014:,.]*[(\\[]?\\s*\\b(?:continued|cont'd|contd|cont\\.)\\s*[)\\]]?\\s*$",
        RegexOption.IGNORE_CASE,
    )

    fun resolve(
        tracks: List<AudioTrack>,
        cueSheets: List<CueSheet>,
        mediaMarkers: Map<String, List<MediaMarker>>,
    ): List<Chapter> {
        val totalMs = tracks.sumOf { it.durationMs.coerceAtLeast(0L) }
        if (totalMs <= 0L) return emptyList()
        fromCueSheets(tracks, cueSheets, totalMs)?.let { return it }
        fromMediaMarkers(tracks, mediaMarkers, totalMs)?.let { return it }
        if (tracks.size < 2) return emptyList()
        return chapters(
            tracks.filter { it.durationMs > 0L }.map { Point(it.displayTitle(), it.cumulativeStartMs) },
            totalMs,
        )
    }

    private fun fromCueSheets(tracks: List<AudioTrack>, cueSheets: List<CueSheet>, totalMs: Long): List<Chapter>? {
        if (tracks.size > 1 && tracks.any { it.durationMs <= 0L }) return null
        val byName = tracks.associateBy { it.fileName.lowercase() }
        val byStem = tracks.groupBy { it.fileName.stem() }.mapNotNull { (stem, matches) -> matches.singleOrNull()?.let { stem to it } }.toMap()
        val single = tracks.singleOrNull()
        return cueSheets
            .map { sheet ->
                val sheetFallback = single?.takeIf { sheet.fileNames.size <= 1 && sheet.name.stem() == it.fileName.stem() }
                sheet.entries.mapNotNull { entry ->
                    val track = entry.fileName?.let { byName[it.lowercase()] ?: byStem[it.stem()] }
                        ?: sheetFallback
                        ?: return@mapNotNull null
                    if (track.durationMs > 0L && entry.startMs >= track.durationMs) return@mapNotNull null
                    Point(entry.title.orEmpty(), track.cumulativeStartMs + entry.startMs)
                }
            }
            .maxByOrNull { it.size }
            ?.let { chapters(it, totalMs) }
            ?.takeIf { it.size >= 2 }
    }

    private fun fromMediaMarkers(
        tracks: List<AudioTrack>,
        mediaMarkers: Map<String, List<MediaMarker>>,
        totalMs: Long,
    ): List<Chapter>? {
        val timed = tracks.filter { it.durationMs > 0L }
        if (timed.isEmpty() || timed.any { mediaMarkers[it.fileName].isNullOrEmpty() }) return null
        val points = timed.flatMap { track ->
            mediaMarkers.getValue(track.fileName)
                .filter { it.startMs < track.durationMs }
                .map { Point(it.title, track.cumulativeStartMs + it.startMs) }
        }
        if (points.isEmpty()) return null
        val leading = if (points.minOf { it.startMs } > 0L) listOf(Point(timed.first().displayTitle(), 0L)) else emptyList()
        return chapters(leading + points, totalMs).takeIf { it.size >= 2 }
    }

    private fun chapters(points: List<Point>, totalMs: Long): List<Chapter> {
        val kept = mutableListOf<Point>()
        points
            .filter { it.startMs in 0 until totalMs }
            .sortedBy { it.startMs }
            .distinctBy { it.startMs }
            .forEach { point ->
                val previous = kept.lastOrNull()
                if (previous == null || !point.continues(previous)) kept += point
            }
        return kept.mapIndexedNotNull { index, point ->
            val endMs = kept.getOrNull(index + 1)?.startMs ?: totalMs
            if (endMs / 1_000L <= point.startMs / 1_000L) return@mapIndexedNotNull null
            point to endMs
        }.mapIndexed { index, (point, endMs) ->
            Chapter(
                index = index,
                title = point.title.ifBlank { "Chapter ${index + 1}" },
                startTime = point.startMs / 1_000L,
                endTime = endMs / 1_000L,
            )
        }
    }

    private fun Point.continues(previous: Point): Boolean {
        val match = continuedSuffix.find(title) ?: return false
        val base = title.substring(0, match.range.first).trim()
        if (base.isEmpty()) return true
        val previousBase = previous.baseTitle()
        if (previousBase.equals(base, ignoreCase = true)) return true
        return previousBase.length > base.length &&
            previousBase.startsWith(base, ignoreCase = true) &&
            !previousBase[base.length].isLetterOrDigit()
    }

    private fun Point.baseTitle(): String =
        continuedSuffix.find(title)?.let { title.substring(0, it.range.first).trim() } ?: title.trim()

    private fun AudioTrack.displayTitle(): String = title?.takeIf { it.isNotBlank() } ?: fileName.substringBeforeLast('.')

    private fun String.stem(): String = substringBeforeLast('.').lowercase()

    private data class Point(val title: String, val startMs: Long)
}
