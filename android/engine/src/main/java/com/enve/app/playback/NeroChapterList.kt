package com.enve.app.playback

internal data class NeroChapterMark(val title: String, val startMs: Long)

internal object NeroChapterList {
    private const val MAX_CHAPTERS = 255
    private const val HUNDRED_NANOS_PER_MS = 10_000L
    private const val MS_UNIT_CEILING = 3_600_000L

    fun parse(bytes: ByteArray, start: Int, end: Int, durationMs: Long): List<NeroChapterMark>? {
        if (start < 0 || end > bytes.size || start + 5 > end) return null
        val version = bytes[start].toInt() and 0xff
        val layouts = listOf(
            Layout(if (version == 0) start + 4 else start + 8, wideCount = false),
            Layout(start + 5, wideCount = true),
            Layout(start + 5, wideCount = false),
            Layout(start + 8, wideCount = true),
        )
        val parsed = layouts.mapNotNull { parseAt(bytes, it, end) }
        val entries = (parsed.firstOrNull { it.exact } ?: parsed.firstOrNull())?.entries ?: return null

        val maxRaw = entries.maxOf { it.first }
        val scale = if (maxRaw > MS_UNIT_CEILING || (durationMs > 0L && maxRaw > durationMs)) HUNDRED_NANOS_PER_MS else 1L
        return entries
            .sortedBy { it.first }
            .map { (raw, title) -> NeroChapterMark(title, raw / scale) }
    }

    private fun parseAt(bytes: ByteArray, layout: Layout, end: Int): Parsed? {
        val countOffset = layout.countOffset
        if (countOffset >= end) return null
        val count = if (layout.wideCount) {
            readUInt32(bytes, countOffset, end)?.takeIf { it <= MAX_CHAPTERS }?.toInt() ?: return null
        } else {
            bytes[countOffset].toInt() and 0xff
        }
        if (count <= 0) return null

        val entries = ArrayList<Pair<Long, String>>(count)
        var cursor = countOffset + if (layout.wideCount) 4 else 1
        repeat(count) {
            val startRaw = readUInt64(bytes, cursor, end) ?: return null
            cursor += 8
            if (cursor >= end) return null
            val titleLength = bytes[cursor].toInt() and 0xff
            cursor += 1
            if (cursor + titleLength > end) return null
            entries += startRaw to String(bytes, cursor, titleLength, Charsets.UTF_8).trim()
            cursor += titleLength
        }
        if (entries.map { it.first }.distinct().size < minOf(2, count)) return null
        return Parsed(entries, exact = cursor == end)
    }

    private fun readUInt32(bytes: ByteArray, offset: Int, end: Int): Long? {
        if (offset < 0 || offset + 4 > end) return null
        var value = 0L
        repeat(4) { value = (value shl 8) or (bytes[offset + it].toLong() and 0xff) }
        return value
    }

    private fun readUInt64(bytes: ByteArray, offset: Int, end: Int): Long? {
        if (offset < 0 || offset + 8 > end) return null
        var value = 0L
        repeat(8) { value = (value shl 8) or (bytes[offset + it].toLong() and 0xff) }
        return value.takeIf { it >= 0L }
    }

    private data class Layout(val countOffset: Int, val wideCount: Boolean)

    private data class Parsed(val entries: List<Pair<Long, String>>, val exact: Boolean)
}
