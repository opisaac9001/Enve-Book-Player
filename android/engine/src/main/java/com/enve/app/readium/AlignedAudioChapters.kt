package com.enve.app.readium

import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Chapter
import com.enve.core.reader.EpubArchive
import com.enve.core.reader.EpubPackage
import com.enve.core.reader.MediaOverlayTimeline
import java.io.IOException
import kotlin.math.abs
import org.jsoup.Jsoup

internal object AlignedAudioChapters {
    data class Link(val path: String, val fragment: String, val title: String)

    fun navigation(archive: EpubArchive): List<Link> {
        val path = archive.epubPackage.navigationHref ?: return emptyList()
        val html = try {
            archive.html(path)
        } catch (_: IOException) {
            return emptyList()
        }
        val nav = Jsoup.parse(html).select("nav").firstOrNull {
            "toc" in it.attr("epub:type").split(' ') || it.attr("role") == "doc-toc"
        } ?: return emptyList()
        val directory = path.substringBeforeLast('/', "")
        return nav.select("a[href]").mapNotNull { anchor ->
            val href = anchor.attr("href")
            val file = EpubPackage.percentDecoded(href.substringBefore('#'))
            val title = anchor.text().trim()
            if (title.isBlank() || ':' in file) return@mapNotNull null
            val resolved = if (file.isEmpty()) path else EpubPackage.resolvingDotSegments("$directory/$file")
            Link(resolved, EpubPackage.percentDecoded(href.substringAfter('#', "")), title)
        }
    }

    fun build(timeline: MediaOverlayTimeline, navigation: List<Link>): List<Chapter> {
        if (navigation.isEmpty()) return emptyList()
        val first = mutableMapOf<String, Int>()
        timeline.clips.forEachIndexed { index, clip -> first.putIfAbsent(clip.textHref, index) }
        val starts = sortedMapOf<Long, String>()
        val duration = timeline.totalAudioDuration.toLong()
        val counts = navigation.groupingBy { it.path }.eachCount()
        for (link in navigation) {
            val index = if (link.fragment.isEmpty()) first[link.path] else {
                timeline.narrationClipIndex(link.path, link.fragment) ?: first[link.path]?.takeIf { counts[link.path] == 1 }
            } ?: continue
            val start = timeline.clipTimings[index].audioStart.toLong()
            if (start in 0 until duration) starts.putIfAbsent(start, link.title)
        }
        val times = starts.keys.toList()
        return times.mapIndexed { index, start ->
            Chapter(index, starts.getValue(start), start, times.getOrNull(index + 1) ?: duration)
        }
    }

    fun matchingTimeline(timeline: MediaOverlayTimeline, tracks: List<AudioTrack>): MediaOverlayTimeline? {
        val files = timeline.audioDurationBySource.entries.toList()
        if (tracks.isEmpty() || tracks.size != files.size) return null
        val durations = mutableMapOf<String, Double>()
        val seen = mutableSetOf<String>()
        tracks.sortedBy { it.index }.forEachIndexed { index, track ->
            val (source, duration) = files[index]
            val name = audioResourceKey(source)
            val key = audioResourceKey(track.fileName)
            val numbered = key.substringBeforeLast('.') == "${index.toString().padStart(5, '0')}-00001" &&
                storytellerReadAloudAudioStem(key) == name.substringBeforeLast('.')
            val seconds = track.durationMs / 1000.0
            if (name.isBlank() || !seen.add(name) || (name != key && !numbered) ||
                seconds <= 0 || !duration.isFinite() || abs(duration - seconds) > 1.0
            ) return null
            durations[source] = seconds
        }
        if (timeline.clips.any { it.clipEnd > durations.getValue(it.audioSrc) + 0.001 }) return null
        return MediaOverlayTimeline(timeline.clips, durations)
    }

    private val generic = Regex("""^(chapter|track)\s*\d+$|\.(m4b|m4a|mp3|aac|flac|ogg|opus|wav)$""", RegexOption.IGNORE_CASE)

    private fun placeholder(title: String) = title.isBlank() || generic.containsMatchIn(title.trim())

    fun merge(original: List<Chapter>, aligned: List<Chapter>): List<Chapter> {
        val duration = aligned.lastOrNull()?.endTime ?: return original
        val usable = original.filter { it.startTime in 0 until duration && it.endTime > it.startTime }
        val result = usable.toMutableList()
        for (cue in aligned) {
            val i = result.indexOfFirst { abs(it.startTime - cue.startTime) <= 1 }
            if (i >= 0) {
                if (placeholder(result[i].title) && !placeholder(cue.title)) result[i] = result[i].copy(title = cue.title)
            } else if (usable.size <= 1 || usable.none { it.startTime < cue.startTime && cue.startTime < it.endTime && !placeholder(it.title) }) {
                result.add(cue)
            }
        }
        if (result == usable) return original
        val sorted = result.distinctBy { it.startTime }.sortedBy { it.startTime }
        return sorted.mapIndexed { index, chapter ->
            chapter.copy(index = index, endTime = sorted.getOrNull(index + 1)?.startTime ?: duration)
        }
    }
}
