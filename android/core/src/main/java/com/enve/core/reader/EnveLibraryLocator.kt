package com.enve.core.reader

import com.enve.core.data.util.optArray
import com.enve.core.data.util.optDouble
import com.enve.core.data.util.optInt
import com.enve.core.data.util.optNonBlankString
import com.enve.core.data.util.optObject
import com.enve.core.data.util.stringOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

private const val MAX_HREF_LENGTH = 2048
private const val MAX_FIELD_LENGTH = 512
private const val MAX_HIGHLIGHT_LENGTH = 2048
private const val MAX_FRAGMENTS = 8
private const val DEFAULT_LOCATOR_TYPE = "application/xhtml+xml"
private val locatorTypes = setOf(DEFAULT_LOCATOR_TYPE, "text/html")

fun enveReadiumLocator(locator: String?): JsonObject? {
    val raw = locator?.trim()?.takeIf { it.startsWith("{") } ?: return null
    EpubBridgeCheckpointCodec.decode(raw)?.let { checkpoint ->
        return listOfNotNull(
            checkpoint.nativeReadiumLocatorJson,
            EpubBridgeCheckpointCodec.toReadiumLocatorJson(checkpoint),
        ).firstNotNullOfOrNull { candidate -> parseLocatorObject(candidate)?.let(::sanitizeReadiumLocator) }
    }
    return parseLocatorObject(raw)?.let(::sanitizeReadiumLocator)
}

fun sanitizeReadiumLocator(root: JsonObject): JsonObject? {
    val href = root.optNonBlankString("href")?.normalizedLocatorHref()
        ?.takeIf { it.isNotBlank() && it.length <= MAX_HREF_LENGTH } ?: return null
    val type = root.optNonBlankString("type")?.takeIf { it in locatorTypes } ?: DEFAULT_LOCATOR_TYPE
    val source = root.optObject("locations") ?: JsonObject(emptyMap())
    val locations = buildJsonObject {
        source.optDouble("progression")?.takeIf { it.isFinite() }?.let { put("progression", it.coerceIn(0.0, 1.0)) }
        source.optDouble("totalProgression")?.takeIf { it.isFinite() }?.let { put("totalProgression", it.coerceIn(0.0, 1.0)) }
        source.optInt("position")?.takeIf { it > 0 }?.let { put("position", it) }
        source.optNonBlankString("cssSelector")?.takeIf { it.length <= MAX_FIELD_LENGTH }?.let { put("cssSelector", it) }
        val fragments = source.optArray("fragments").orEmpty()
            .mapNotNull { it.stringOrNull() }
            .filter { it.isNotBlank() && it.length <= MAX_FIELD_LENGTH && '=' !in it && !it.startsWith("epubcfi(") }
            .take(MAX_FRAGMENTS)
        if (fragments.isNotEmpty()) put("fragments", JsonArray(fragments.map(::JsonPrimitive)))
    }
    val sourceText = root.optObject("text")
    val highlight = sourceText?.optNonBlankString("highlight")?.takeIf { it.length <= MAX_HIGHLIGHT_LENGTH }
    return buildJsonObject {
        put("href", href)
        put("type", type)
        if (locations.isNotEmpty()) put("locations", locations)
        if (highlight != null) {
            put("text", buildJsonObject {
                sourceText.optNonBlankString("before")?.let { put("before", it.takeLast(MAX_FIELD_LENGTH)) }
                put("highlight", highlight)
                sourceText.optNonBlankString("after")?.let { put("after", it.take(MAX_FIELD_LENGTH)) }
            })
        }
    }
}

fun enveLocalReadiumLocator(
    server: JsonObject,
    percentage: Float,
    fileId: Int?,
    updatedAt: Long?,
    narration: EpubNarrationPosition? = null,
): String {
    val locations = server.optObject("locations") ?: JsonObject(emptyMap())
    val base = buildJsonObject {
        fileId?.let { put("providerFileId", it.toString()) }
        updatedAt?.let { put("observedAt", it) }
        put("href", server.optNonBlankString("href").orEmpty())
        put("type", server.optNonBlankString("type") ?: DEFAULT_LOCATOR_TYPE)
        put("locations", buildJsonObject {
            locations.forEach { (key, value) -> put(key, value) }
            if ("totalProgression" !in locations) {
                put("totalProgression", percentage.coerceIn(0f, 1f))
            }
        })
        server.optObject("text")?.let { put("text", it) }
    }
    return (narration?.let { EpubBridgeCheckpointCodec.withNarration(base, it) } ?: base).toString()
}

private fun parseLocatorObject(raw: String): JsonObject? =
    runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()

private fun String.normalizedLocatorHref(): String =
    trim()
        .substringBefore('#')
        .removePrefix("./")
        .removePrefix("/")
        .replace("%20", " ")
