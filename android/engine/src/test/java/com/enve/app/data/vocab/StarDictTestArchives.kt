package com.enve.app.data.vocab

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream

object StarDictTestArchives {

    class TarEntry(val name: String, val data: ByteArray, val type: Char = '0')

    fun ifo(bookName: String, idxSize: Int): ByteArray =
        "StarDict's dict ifo file\nversion=2.4.2\nbookname=$bookName\nwordcount=1\nidxfilesize=$idxSize\nsametypesequence=m\n"
            .toByteArray()

    fun idx(word: String, definitionSize: Int): ByteArray {
        val wordBytes = word.toByteArray()
        return ByteBuffer.allocate(wordBytes.size + 9)
            .put(wordBytes)
            .put(0)
            .putInt(0)
            .putInt(definitionSize)
            .array()
    }

    fun dictionaryEntries(prefix: String = "French-English"): List<TarEntry> {
        val definition = "a greeting".toByteArray()
        val idx = idx("bonjour", definition.size)
        return listOf(
            TarEntry("$prefix/", ByteArray(0), type = '5'),
            TarEntry("$prefix/dict.ifo", ifo("French-English Wiktionary", idx.size)),
            TarEntry("$prefix/dict.idx", idx),
            TarEntry("$prefix/dict.dict.dz", gzip(definition)),
        )
    }

    fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    fun tarGz(entries: List<TarEntry>): ByteArray = gzip(tar(entries))

    fun tar(entries: List<TarEntry>): ByteArray {
        val out = ByteArrayOutputStream()
        for (entry in entries) {
            out.write(header(entry.name, entry.data.size.toLong(), entry.type))
            out.write(entry.data)
            val padding = (512 - entry.data.size % 512) % 512
            out.write(ByteArray(padding))
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    fun header(name: String, size: Long, type: Char): ByteArray {
        val header = ByteArray(512)
        put(header, 0, name.toByteArray(), 100)
        put(header, 100, "0000644\u0000".toByteArray(), 8)
        put(header, 108, "0000000\u0000".toByteArray(), 8)
        put(header, 116, "0000000\u0000".toByteArray(), 8)
        put(header, 124, "%011o\u0000".format(size).toByteArray(), 12)
        put(header, 136, "00000000000\u0000".toByteArray(), 12)
        put(header, 148, "        ".toByteArray(), 8)
        header[156] = type.code.toByte()
        put(header, 257, "ustar\u0000".toByteArray(), 6)
        put(header, 263, "00".toByteArray(), 2)
        val checksum = header.sumOf { it.toInt() and 0xFF }
        put(header, 148, "%06o\u0000 ".format(checksum).toByteArray(), 8)
        return header
    }

    private fun put(header: ByteArray, offset: Int, value: ByteArray, length: Int) {
        require(value.size <= length)
        value.copyInto(header, offset)
    }
}
