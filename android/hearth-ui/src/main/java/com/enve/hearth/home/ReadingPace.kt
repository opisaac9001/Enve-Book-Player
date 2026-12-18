package com.enve.hearth.home

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.HistorySession

data class ObservedReadingPace(val progressPerMinute: Double, val sessions: Int)

private const val MIN_PACE_SESSIONS = 3
private const val MIN_PACE_SECONDS = 15 * 60L
private const val MIN_SESSION_SECONDS = 60L
private const val MAX_PROGRESS_PER_MINUTE = 0.05

fun observedReadingPace(bookKey: String, sessions: List<HistorySession>): ObservedReadingPace? {
    val samples = sessions.asSequence()
        .filter { it.bookKey == bookKey && it.mediaType == AppMediaType.EBOOK && it.activeDurationSeconds >= MIN_SESSION_SECONDS }
        .distinctBy { it.startTimeMs to it.endTimeMs }
        .mapNotNull { session ->
            val start = session.startProgress ?: return@mapNotNull null
            val end = session.endProgress ?: return@mapNotNull null
            val rate = (end - start) / (session.activeDurationSeconds / 60.0)
            if (rate > 0 && rate <= MAX_PROGRESS_PER_MINUTE) rate to session.activeDurationSeconds else null
        }
        .toList()
    if (samples.size < MIN_PACE_SESSIONS || samples.sumOf { it.second } < MIN_PACE_SECONDS) return null
    val rates = samples.map { it.first }.sorted()
    val middle = rates.size / 2
    val median = if (rates.size % 2 == 1) rates[middle] else (rates[middle - 1] + rates[middle]) / 2
    return ObservedReadingPace(median, samples.size)
}

fun observedReadingPaces(bookKeys: Collection<String>, sessions: List<HistorySession>): Map<String, ObservedReadingPace> {
    val byBook = sessions.groupBy { it.bookKey }
    return bookKeys.mapNotNull { key ->
        byBook[key]?.let { observedReadingPace(key, it) }?.let { key to it }
    }.toMap()
}
