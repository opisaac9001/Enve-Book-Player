package com.enve.app.data.opds

import com.enve.core.data.util.reachesFinishedThreshold
import com.enve.core.data.util.stringLiteralOrNull
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.data.sync.SyncSnapshot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.roundToLong

data class CalibreBookReference(
    val origin: HttpUrl,
    val prefixSegments: List<String>,
    val libraryId: String,
    val bookId: Long,
    val format: String,
) {
    val positionKey: String get() = "$bookId:$format"

    val supportsLocators: Boolean get() = format == CALIBRE_EPUB_FORMAT

    fun lastReadPositionsUrl(): String =
        endpoint("book-get-last-read-position", libraryId, "$bookId-$format")

    fun setLastReadPositionUrl(): String =
        endpoint("book-set-last-read-position", libraryId, bookId.toString(), format)

    private fun endpoint(vararg segments: String): String =
        origin.newBuilder()
            .encodedPath("/")
            .query(null)
            .fragment(null)
            .apply {
                prefixSegments.forEach(::addPathSegment)
                segments.forEach(::addPathSegment)
            }
            .build()
            .toString()
}

data class CalibreReadPosition(
    val device: String?,
    val cfi: String?,
    val positionFraction: Double,
    val epochMs: Long,
)

fun calibreBookReference(acquisitionUrl: String): CalibreBookReference? {
    val url = acquisitionUrl.trim().toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
    val segments = url.pathSegments.dropLastWhile { it.isEmpty() }
    if (segments.any { it.contains('/') || it.contains('\\') || it == "." || it == ".." }) return null
    val getIndex = segments.lastIndexOf("get")
    if (getIndex < 0 || segments.size - getIndex !in 4..5) return null
    val format = segments[getIndex + 1].trim().uppercase()
    if (format.isEmpty() || format.lowercase() in CALIBRE_NON_BOOK_RESOURCES) return null
    if (!format.all { it.isLetterOrDigit() || it == '_' }) return null
    val bookId = segments[getIndex + 2].toLongOrNull()?.takeIf { it > 0 } ?: return null
    val libraryId = segments[getIndex + 3].takeIf { it.isNotBlank() } ?: return null
    return CalibreBookReference(
        origin = url.newBuilder().encodedPath("/").query(null).fragment(null).build(),
        prefixSegments = segments.take(getIndex),
        libraryId = libraryId,
        bookId = bookId,
        format = format,
    )
}

fun calibreCfiFromEpubCfi(epubCfi: String?): String? {
    val raw = epubCfi?.trim()?.takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi) ?: return null
    val match = STANDARD_CFI.matchEntire(raw) ?: return null
    val spineStep = match.groupValues[1].toIntOrNull()?.takeIf { it >= 2 && it % 2 == 0 } ?: return null
    val document = match.groupValues[2]
    return "epubcfi(/$spineStep/2$document)"
}

fun epubCfiFromCalibreCfi(calibreCfi: String?): String? {
    val match = CALIBRE_CFI.matchEntire(calibreCfi?.trim() ?: return null) ?: return null
    val spineStep = match.groupValues[1].toIntOrNull()?.takeIf { it >= 2 && it % 2 == 0 } ?: return null
    val document = match.groupValues[2]
    return "epubcfi(/6/$spineStep!$document)".takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi)
}

fun parseCalibreReadPositions(payload: String?, reference: CalibreBookReference): CalibreReadPosition? {
    val root = payload?.takeIf { it.isNotBlank() }
        ?.let { runCatching { calibreJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        ?: return null
    val entries = root[reference.positionKey] as? JsonArray ?: return null
    return entries.mapNotNull { element ->
        val entry = element as? JsonObject ?: return@mapNotNull null
        val fraction = (entry["pos_frac"] as? JsonPrimitive)?.doubleOrNull
            ?.takeIf { it in 0.0..1.0 }
            ?: return@mapNotNull null
        CalibreReadPosition(
            device = entry["device"].stringLiteralOrNull(),
            cfi = entry["cfi"].stringLiteralOrNull()?.takeIf { it.isNotBlank() },
            positionFraction = fraction,
            epochMs = (entry["epoch"] as? JsonPrimitive)?.doubleOrNull
                ?.takeIf { it.isFinite() && it > 0.0 }
                ?.let { (it * 1000.0).roundToLong() } ?: return@mapNotNull null,
        )
    }.maxByOrNull { it.epochMs }
}

fun CalibreReadPosition.toSnapshot(reference: CalibreBookReference): SyncSnapshot {
    val epubCfi = if (reference.supportsLocators) epubCfiFromCalibreCfi(cfi) else null
    return SyncSnapshot(
        percentage = positionFraction.toFloat(),
        locatorJson = epubCfi?.let { calibreLocatorJson(it, positionFraction) },
        epubCfi = epubCfi,
        source = CALIBRE_SOURCE_NAME,
        updatedAt = epochMs,
        finished = positionFraction.reachesFinishedThreshold(),
    )
}

fun calibreSetPositionBody(device: String, calibreCfi: String, positionFraction: Float): String =
    buildJsonObject {
        require(device.isNotBlank() && epubCfiFromCalibreCfi(calibreCfi) != null && positionFraction in 0f..1f)
        put("device", device)
        put("cfi", calibreCfi)
        put("pos_frac", positionFraction.toDouble().coerceIn(0.0, 1.0))
    }.toString()

private fun calibreLocatorJson(epubCfi: String, positionFraction: Double): String =
    buildJsonObject {
        put("href", "")
        put("type", "application/xhtml+xml")
        put(
            "locations",
            buildJsonObject {
                put("totalProgression", positionFraction)
                put("cfi", epubCfi)
            },
        )
    }.toString()

const val CALIBRE_SOURCE_NAME = "Calibre"
private const val CALIBRE_EPUB_FORMAT = "EPUB"
private val CALIBRE_NON_BOOK_RESOURCES = setOf("cover", "thumb", "opf", "json")
private const val BODY_PATH = """/4(?:/[0-9]+(?:\[[^\],!]*\])?)*(?::[0-9]+)?"""
private val STANDARD_CFI = Regex("""^epubcfi\(/6/(\d+)(?:\[[^\]]*])?!($BODY_PATH)\)$""")
private val CALIBRE_CFI = Regex("""^epubcfi\(/(\d+)/2($BODY_PATH)\)$""")
private val calibreJson = Json { ignoreUnknownKeys = true; isLenient = true }
