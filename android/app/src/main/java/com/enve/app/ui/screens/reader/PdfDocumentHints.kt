package com.enve.app.ui.screens.reader

import java.io.File
import java.io.RandomAccessFile

internal data class PdfDocumentHints(val extractionAllowed: Boolean = true, val rightToLeft: Boolean = false)

internal object PdfDocumentHintsParser {
    private const val WINDOW_BYTES = 1 shl 20
    private const val DICTIONARY_REACH = 1024
    private const val COPY_BIT = 1 shl 4
    private const val ACCESSIBILITY_BIT = 1 shl 9
    private val standardSecurity = Regex("/Filter\\s*/Standard")
    private val permissions = Regex("/P\\s+(-?\\d+)\\b(?!\\s+\\d+\\s+R)")
    private val rightToLeft = Regex("/Direction\\s*/R2L")

    fun read(file: File): PdfDocumentHints = RandomAccessFile(file, "r").use { input ->
        val length = input.length()
        val head = ByteArray(minOf(length, WINDOW_BYTES.toLong()).toInt()).also { input.readFully(it) }
        val tailStart = maxOf(head.size.toLong(), length - WINDOW_BYTES)
        val tail = ByteArray((length - tailStart).toInt()).also {
            input.seek(tailStart)
            input.readFully(it)
        }
        parse(String(head, Charsets.ISO_8859_1) + "\n" + String(tail, Charsets.ISO_8859_1))
    }

    fun parse(text: String): PdfDocumentHints {
        val security = standardSecurity.find(text)
        val allowed = security?.let { match ->
            val from = (match.range.first - DICTIONARY_REACH).coerceAtLeast(0)
            val to = (match.range.last + DICTIONARY_REACH).coerceAtMost(text.length)
            permissions.find(text.substring(from, to))?.groupValues?.get(1)?.toLongOrNull()?.toInt()
        }?.let { bits -> (bits and COPY_BIT) != 0 || (bits and ACCESSIBILITY_BIT) != 0 } ?: true
        return PdfDocumentHints(extractionAllowed = allowed, rightToLeft = rightToLeft.containsMatchIn(text))
    }
}
