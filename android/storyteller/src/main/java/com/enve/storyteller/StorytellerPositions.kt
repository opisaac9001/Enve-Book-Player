package com.enve.storyteller

import com.enve.core.data.sync.AudioLocatorPosition
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.storyteller.dto.StorytellerAudioManifestDto
import com.enve.storyteller.dto.StorytellerProgressDocument
import java.net.URLDecoder
import java.time.Instant
import kotlin.math.roundToLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal class StorytellerAudioTimeline private constructor(private val entries: List<Track>) {
    private data class Track(val href: String, val type: String, val start: Long, val duration: Long)

    val durationMs = entries.last().let { it.start + it.duration }

    fun locator(absoluteMs: Long, progression: Float): JsonObject {
        val time = absoluteMs.coerceIn(0L, durationMs)
        val entry = entries.last { it.start <= time }
        val offset = time - entry.start
        return JsonObject(mapOf(
            "href" to JsonPrimitive(entry.href),
            "type" to JsonPrimitive(entry.type),
            "locations" to JsonObject(mapOf(
                "totalProgression" to JsonPrimitive(progression.coerceIn(0f, 1f)),
                "progression" to JsonPrimitive(offset.toDouble() / entry.duration),
                "fragments" to JsonArray(listOf(JsonPrimitive("t=${offset / 1000.0}"))),
            )),
        ))
    }

    fun absoluteMs(reference: String): Long? {
        val seconds = reference.substringAfter("#t=", "").substringBefore(',').toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0 } ?: return null
        return absoluteMs(reference.substringBefore('#'), (seconds * 1000).roundToLong())
    }

    fun absoluteMs(href: String, timeMs: Long): Long? {
        val path = decodedPath(href)
        val track = entries.singleOrNull { decodedPath(it.href) == path }
            ?: entries.singleOrNull { decodedPath(it.href).substringAfterLast('/') == path.substringAfterLast('/') }
            ?: return null
        return track.start + (timeMs.takeIf { it in 0..track.duration } ?: return null)
    }

    private fun decodedPath(value: String): String =
        runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value).trimStart('/')

    companion object {
        fun from(manifest: StorytellerAudioManifestDto): StorytellerAudioTimeline? {
            if (manifest.readingOrder.isEmpty()) return null
            var start = 0L
            val entries = manifest.readingOrder.map { item ->
                val seconds = item.duration?.takeIf { it.isFinite() && it > 0 } ?: return null
                val duration = (seconds * 1000).roundToLong().takeIf { it > 0 && it <= Long.MAX_VALUE - start } ?: return null
                val clean = item.href.substringBefore('?').substringBefore('#')
                val href = if (clean.contains("://")) clean.substringAfterLast('/') else clean
                if (href.isBlank()) return null
                val mime = item.type?.takeIf { it.startsWith("audio/") } ?: when (href.substringAfterLast('.').lowercase()) {
                    "m4b", "m4a", "mp4" -> "audio/mp4"
                    "flac" -> "audio/flac"
                    "ogg", "opus" -> "audio/ogg"
                    else -> "audio/mpeg"
                }
                Track(href, mime, start, duration).also { start += duration }
            }
            return StorytellerAudioTimeline(entries)
        }
    }
}

internal fun storytellerTextLocator(locator: String?, percentage: Float): JsonObject {
    val checkpoint = EpubBridgeCheckpointCodec.decode(locator)
    val raw = checkpoint?.let(EpubBridgeCheckpointCodec::toReadiumLocatorJson) ?: locator
    val position = raw?.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it) as? JsonObject }
    val locations = (position?.get("locations") as? JsonObject).orEmpty().toMutableMap()
    checkpoint?.epubCfi?.takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi)?.let {
        locations["cfi"] = JsonPrimitive(it)
    }
    checkpoint?.narration?.audioTimeMs?.takeIf { it >= 0L }?.let {
        locations["enveSpokenTime"] = JsonPrimitive(it / 1000.0)
    }
    return JsonObject(mapOf(
        "href" to (position?.get("href") ?: JsonPrimitive("")),
        "type" to (position?.get("type") ?: JsonPrimitive("application/xhtml+xml")),
        "locations" to JsonObject(locations + ("totalProgression" to JsonPrimitive(percentage.coerceIn(0f, 1f)))),
    ) + position.orEmpty().filterKeys { it == "text" || it == "title" })
}

internal fun SyncSnapshot.audioHref(): String? {
    val locator = locatorJson ?: return null
    val root = runCatching { Json.parseToJsonElement(locator) }.getOrNull() as? JsonObject ?: return null
    return (root["href"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && !it.startsWith("audiobook://") }
}

internal fun SyncSnapshot.absoluteAudioMs(timeline: StorytellerAudioTimeline?): Long? {
    val time = AudioLocatorPosition.parse(locatorJson)?.timeMs ?: return null
    val href = audioHref() ?: return time
    return timeline?.absoluteMs(href, time)
}

internal fun SyncSnapshot.supersedes(legacy: SyncSnapshot?): Boolean =
    legacy == null || (updatedAt ?: 0L) >= (legacy.updatedAt ?: 0L)

internal fun StorytellerProgressDocument.mappedAudio(
    timeline: StorytellerAudioTimeline,
    minimumTimestamp: Long,
): SyncSnapshot? {
    val observed = runCatching { Instant.parse(modified).toEpochMilli() }.getOrNull() ?: return null
    if (observed < minimumTimestamp || progression !in 0.0..1.0) return null
    val time = references.firstNotNullOfOrNull { timeline.absoluteMs(it) } ?: return null
    return SyncSnapshot(
        percentage = time.toFloat() / timeline.durationMs,
        positionMs = time,
        source = "Storyteller",
        updatedAt = observed,
    )
}

internal fun JsonObject.progressReference(audio: Boolean): String? {
    val locations = get("locations") as? JsonObject ?: return null
    val href = (get("href") as? JsonPrimitive)?.contentOrNull.orEmpty().substringBefore('?')
    val resource = href.substringBefore('#').removePrefix("./")
    if (resource.contains(':') || resource.startsWith('/') || ".." in resource.split('/')) return null
    val fragments = (locations["fragments"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    if (audio) {
        val time = fragments.firstOrNull { it.startsWith("t=") }?.drop(2)?.toDoubleOrNull() ?: return null
        if (resource.isBlank() || !time.isFinite() || time < 0) return null
        return "$resource#t=$time"
    }
    val offset = (locations["charOffset"] as? JsonPrimitive)?.longOrNull
    if (resource.isNotBlank() && offset != null && offset >= 0) return "$resource#char=$offset"
    val cfi = (locations["cfi"] as? JsonPrimitive)?.contentOrNull ?: fragments.firstOrNull { it.startsWith("epubcfi(") }
    if (cfi != null && EpubBridgeCheckpointCodec.isFullEpubCfi(cfi)) return "#$cfi"
    val anchor = fragments.firstOrNull() ?: href.substringAfter('#', "")
    if (resource.isBlank() || anchor.isBlank() || anchor.any { it in "#=()?" }) return null
    return "$resource#$anchor"
}

internal fun StorytellerProgressDocument.textSnapshot(): SyncSnapshot? {
    val observed = runCatching { Instant.parse(modified).toEpochMilli() }.getOrNull() ?: return null
    if (progression !in 0.0..1.0 || observed <= 0L) return null
    val refs = references.filter {
        val path = it.substringBefore('#')
        '#' in it && ':' !in path && '?' !in it && !path.startsWith('/') && ".." !in path.split('/')
    }
    val cfi = refs.map { it.substringAfter('#') }.firstOrNull(EpubBridgeCheckpointCodec::isFullEpubCfi)
    val char = refs.firstOrNull { "#char=" in it && it.substringAfter("#char=").substringBefore(',').toLongOrNull()?.let { n -> n >= 0 } == true }
    val anchor = refs.firstOrNull { ref ->
        val fragment = ref.substringAfter('#')
        fragment.isNotBlank() && fragment.none { it in "#=()" }
    }
    val resource = (char ?: anchor)?.substringBefore('#').orEmpty()
    if (resource.isBlank() && cfi == null) return null
    val locations = buildJsonObject {
        put("totalProgression", progression)
        if (cfi != null) put("cfi", cfi)
        if (char != null) put("charOffset", char.substringAfter("#char=").substringBefore(',').toLong())
        if (anchor != null && anchor.substringBefore('#') == resource) {
            val id = anchor.substringAfter('#')
            val decoded = runCatching { URLDecoder.decode(id.replace("+", "%2B"), "UTF-8") }.getOrDefault(id)
            put("fragments", JsonArray(listOf(JsonPrimitive(decoded))))
        }
    }
    val locator = buildJsonObject {
        put("href", resource)
        put("type", "application/xhtml+xml")
        put("locations", locations)
    }
    return SyncSnapshot(
        percentage = progression.toFloat(), locatorJson = locator.toString(), epubCfi = cfi,
        source = "Storyteller", updatedAt = observed,
    )
}
