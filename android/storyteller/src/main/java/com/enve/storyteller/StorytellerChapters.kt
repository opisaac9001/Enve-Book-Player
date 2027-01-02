package com.enve.storyteller

import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Chapter
import com.enve.storyteller.dto.StorytellerAudioManifestDto
import java.net.URLDecoder

internal fun StorytellerAudioManifestDto.toChapters(tracks: List<AudioTrack>): List<Chapter> {
    val totalSeconds = tracks.sumOf { it.durationMs } / 1000L
    val byPath = readingOrder.zip(tracks).groupBy { (item, _) -> chapterPath(item.href) }
    val starts = sortedMapOf<Long, String?>()
    val pending = ArrayDeque(toc.orEmpty())
    while (pending.isNotEmpty()) {
        val item = pending.removeFirst()
        item.children?.asReversed()?.forEach(pending::addFirst)
        val href = item.href?.takeIf { it.isNotBlank() } ?: continue
        val matches = byPath[chapterPath(href)] ?: continue
        val track = (matches.singleOrNull() ?: matches.singleOrNull {
            it.first.href == href.substringBefore('#')
        })?.second ?: continue
        val offset = chapterOffsetMs(href) ?: continue
        if (offset >= track.durationMs) continue
        val start = (track.cumulativeStartMs + offset) / 1000L
        if (start < totalSeconds && starts[start] == null) {
            starts[start] = item.title?.takeIf { it.isNotBlank() }
        }
    }

    if (starts.size < 2 && tracks.size > 1) {
        starts.clear()
        for (track in tracks) {
            val start = track.cumulativeStartMs / 1000L
            if (track.durationMs > 0 && start < totalSeconds) starts[start] = null
        }
    }

    val times = starts.keys.toList()
    return times.mapIndexed { index, start ->
        Chapter(
            index = index,
            title = starts[start] ?: "Chapter ${index + 1}",
            startTime = start,
            endTime = times.getOrNull(index + 1) ?: totalSeconds,
        )
    }
}

private fun chapterPath(href: String): String {
    val path = href.substringBefore('#').substringBefore('?').removePrefix("./")
    return runCatching { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrDefault(path)
}

private fun chapterOffsetMs(href: String): Long? {
    val time = href.substringAfter('#', "").split('&').firstOrNull { it.startsWith("t=") } ?: return 0L
    val seconds = time.drop(2).substringBefore(',').toDoubleOrNull() ?: return null
    if (!seconds.isFinite() || seconds < 0) return null
    return (seconds * 1000).toLong()
}
