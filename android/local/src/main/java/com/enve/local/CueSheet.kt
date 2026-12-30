package com.enve.local

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

data class CueEntry(val fileName: String?, val title: String?, val startMs: Long)

data class CueSheet(val name: String, val entries: List<CueEntry>) {
    val fileNames: Set<String> get() = entries.mapNotNullTo(mutableSetOf()) { it.fileName }
}

object CueSheetParser {
    const val MAX_BYTES = 1024 * 1024
    private const val FRAMES_PER_SECOND = 75
    private val whitespace = Regex("\\s+")

    fun parse(name: String, bytes: ByteArray): CueSheet = parse(name, decode(bytes))

    fun parse(name: String, text: String): CueSheet {
        val entries = mutableListOf<CueEntry>()
        var file: String? = null
        var inTrack = false
        var title: String? = null
        var pregap: Long? = null
        var start: Long? = null

        fun flush() {
            if (inTrack) (start ?: pregap)?.let { entries += CueEntry(file, title, it) }
            inTrack = false
            title = null
            pregap = null
            start = null
        }

        text.removePrefix("﻿").lineSequence().forEach { raw ->
            val parts = raw.trim().split(whitespace, limit = 2)
            val argument = parts.getOrNull(1).orEmpty()
            when (parts[0].uppercase()) {
                "FILE" -> {
                    flush()
                    file = fileArgument(argument)
                }
                "TRACK" -> {
                    flush()
                    inTrack = true
                }
                "TITLE" -> if (inTrack) title = unquote(argument).ifBlank { null }
                "INDEX" -> if (inTrack) {
                    val index = argument.split(whitespace, limit = 2)
                    val time = index.getOrNull(1)?.let(::parseTime)
                    when (index[0].toIntOrNull()) {
                        0 -> pregap = time
                        1 -> start = time
                    }
                }
            }
        }
        flush()
        return CueSheet(name, entries)
    }

    private fun fileArgument(argument: String): String? {
        val path = if (argument.startsWith('"')) {
            argument.drop(1).substringBefore('"')
        } else {
            argument.substringBeforeLast(' ', argument)
        }
        return path.substringAfterLast('/').substringAfterLast('\\').trim().ifBlank { null }
    }

    private fun unquote(value: String): String =
        if (value.startsWith('"')) value.drop(1).substringBeforeLast('"') else value.trim()

    private fun parseTime(value: String): Long? {
        val parts = value.split(':')
        if (parts.size != 3) return null
        val minutes = parts[0].toLongOrNull() ?: return null
        val seconds = parts[1].toLongOrNull()?.takeIf { it in 0..59 } ?: return null
        val frames = parts[2].toLongOrNull()?.takeIf { it in 0 until FRAMES_PER_SECOND } ?: return null
        if (minutes < 0) return null
        return (minutes * 60 + seconds) * 1000 + frames * 1000 / FRAMES_PER_SECOND
    }

    private fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, Charsets.UTF_16)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, Charsets.UTF_16)
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }
}
