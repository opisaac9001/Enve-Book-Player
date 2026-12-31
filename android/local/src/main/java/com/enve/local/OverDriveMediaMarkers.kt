package com.enve.local

import kotlin.math.roundToLong

data class MediaMarker(val title: String, val startMs: Long)

data class Id3ChapterHints(
    val mediaMarkers: List<MediaMarker> = emptyList(),
    val hasChapterFrames: Boolean = false,
)

object OverDriveMediaMarkers {
    private const val MAX_MARKERS = 2_000
    private val options = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    private val markerPattern = Regex("<Marker\\b[^>]*>(.*?)</Marker>", options)
    private val namePattern = Regex("<Name\\b[^>]*>(.*?)</Name>", options)
    private val timePattern = Regex("<Time\\b[^>]*>(.*?)</Time>", options)
    private val cdataPattern = Regex("<!\\[CDATA\\[(.*?)]]>", options)
    private val numericEntity = Regex("&#(x?)([0-9a-fA-F]+);")

    fun parse(xml: String): List<MediaMarker> =
        markerPattern.findAll(xml)
            .take(MAX_MARKERS)
            .mapNotNull { match ->
                val body = match.groupValues[1]
                val time = timePattern.find(body)?.groupValues?.get(1)?.let { parseTime(text(it)) } ?: return@mapNotNull null
                MediaMarker(namePattern.find(body)?.groupValues?.get(1)?.let(::text).orEmpty(), time)
            }
            .distinctBy { it.startMs }
            .sortedBy { it.startMs }
            .toList()

    private fun text(raw: String): String {
        val content = cdataPattern.find(raw)?.groupValues?.get(1) ?: decodeEntities(raw)
        return content.trim()
    }

    private fun decodeEntities(value: String): String =
        numericEntity.replace(value) { match ->
            val code = match.groupValues[2].toIntOrNull(if (match.groupValues[1].isEmpty()) 10 else 16)
            code?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: match.value
        }
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")

    private fun parseTime(value: String): Long? {
        val parts = value.replace(',', '.').split(':')
        if (parts.size !in 1..3) return null
        val seconds = parts.last().toDoubleOrNull()?.takeIf { it >= 0.0 && it.isFinite() } ?: return null
        var wholeMinutes = 0L
        for (part in parts.dropLast(1)) {
            wholeMinutes = wholeMinutes * 60 + (part.toLongOrNull()?.takeIf { it >= 0 } ?: return null)
        }
        return wholeMinutes * 60_000 + (seconds * 1000).roundToLong()
    }
}

object Id3ChapterHintReader {
    private const val MARKERS_DESCRIPTION = "OverDrive MediaMarkers"
    private const val MAX_TAG_BYTES = 64L * 1024 * 1024
    private const val MAX_TEXT_FRAME_BYTES = 1024 * 1024
    private const val MAX_FRAMES = 4_096

    fun read(readRange: (offset: Long, length: Int) -> ByteArray): Id3ChapterHints {
        val header = readRange(0, 10)
        if (header.size < 10 || header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
            return Id3ChapterHints()
        }
        val major = header[3].toInt() and 0xff
        if (major !in 2..4) return Id3ChapterHints()
        val tagEnd = (10L + syncsafe(header, 6)).coerceAtMost(MAX_TAG_BYTES)
        val idLength = if (major == 2) 3 else 4
        val frameHeaderLength = if (major == 2) 6 else 10

        var cursor = 10L
        if (major >= 3 && (header[5].toInt() and 0x40) != 0) {
            val extended = readRange(cursor, 4)
            if (extended.size < 4) return Id3ChapterHints()
            cursor += if (major == 4) syncsafe(extended, 0) else 4 + uint(extended, 0, 4)
        }

        var markers = emptyList<MediaMarker>()
        var hasChapterFrames = false
        var frames = 0
        while (frames++ < MAX_FRAMES && cursor + frameHeaderLength <= tagEnd) {
            val frameHeader = readRange(cursor, frameHeaderLength)
            if (frameHeader.size < frameHeaderLength || frameHeader[0] == 0.toByte()) break
            val id = String(frameHeader, 0, idLength, Charsets.ISO_8859_1)
            val size = when (major) {
                2 -> uint(frameHeader, 3, 3)
                3 -> uint(frameHeader, 4, 4)
                else -> syncsafe(frameHeader, 4)
            }
            val payloadStart = cursor + frameHeaderLength
            if (size <= 0 || payloadStart + size > tagEnd) break
            when (id) {
                "CHAP" -> hasChapterFrames = true
                "TXXX", "TXX" -> if (markers.isEmpty() && size <= MAX_TEXT_FRAME_BYTES) {
                    val skip = payloadPrefix(major, frameHeader) ?: -1
                    if (skip >= 0 && skip < size) {
                        userText(readRange(payloadStart + skip, (size - skip).toInt()))
                            ?.takeIf { (description, _) -> description.equals(MARKERS_DESCRIPTION, ignoreCase = true) }
                            ?.let { (_, value) -> markers = OverDriveMediaMarkers.parse(value) }
                    }
                }
            }
            cursor = payloadStart + size
        }
        return Id3ChapterHints(markers, hasChapterFrames)
    }

    private fun payloadPrefix(major: Int, frameHeader: ByteArray): Int? {
        if (major == 2) return 0
        val format = frameHeader[9].toInt() and 0xff
        return if (major == 3) {
            if ((format and 0xC0) != 0) null else if ((format and 0x20) != 0) 1 else 0
        } else {
            if ((format and 0x0E) != 0) return null
            (if ((format and 0x40) != 0) 1 else 0) + (if ((format and 0x01) != 0) 4 else 0)
        }
    }

    private fun userText(payload: ByteArray): Pair<String, String>? {
        if (payload.isEmpty()) return null
        val encoding = payload[0].toInt()
        val charset = when (encoding) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> return null
        }
        val wide = encoding == 1 || encoding == 2
        var terminator = 1
        while (terminator < payload.size) {
            if (wide) {
                if (terminator + 1 < payload.size && payload[terminator] == 0.toByte() && payload[terminator + 1] == 0.toByte()) break
                terminator += 2
            } else {
                if (payload[terminator] == 0.toByte()) break
                terminator += 1
            }
        }
        if (terminator >= payload.size) return null
        val valueStart = terminator + if (wide) 2 else 1
        val description = String(payload, 1, terminator - 1, charset)
        val value = String(payload, valueStart, payload.size - valueStart, charset).trimEnd('\u0000')
        return description.trim() to value
    }

    private fun syncsafe(bytes: ByteArray, offset: Int): Long =
        (0 until 4).fold(0L) { value, index -> (value shl 7) or (bytes[offset + index].toLong() and 0x7f) }

    private fun uint(bytes: ByteArray, offset: Int, length: Int): Long =
        (0 until length).fold(0L) { value, index -> (value shl 8) or (bytes[offset + index].toLong() and 0xff) }
}
