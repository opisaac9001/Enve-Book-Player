package com.enve.app.data.vocab

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException

object StarDictArchiveExtractor {

    private const val BLOCK_SIZE = 512
    private const val BUFFER_SIZE = 64 * 1024
    private const val MAX_ENTRIES = 4096
    private const val MAX_METADATA_BYTES = 64 * 1024

    suspend fun extractTarGz(archive: File, destination: File, maxUnpackedBytes: Long) {
        archive.inputStream().buffered().use { raw ->
            try {
                LimitedInputStream(GZIPInputStream(raw, BUFFER_SIZE), maxUnpackedBytes).use { tar ->
                    extractTar(tar, destination, maxUnpackedBytes)
                }
            } catch (e: ZipException) {
                throw invalidArchive()
            } catch (e: EOFException) {
                throw invalidArchive()
            }
        }
        validateInstall(destination)
    }

    private suspend fun extractTar(tar: InputStream, destination: File, maxUnpackedBytes: Long) {
        val header = ByteArray(BLOCK_SIZE)
        val written = mutableSetOf<String>()
        var remainingBudget = maxUnpackedBytes
        var pendingName: String? = null
        var entries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!readBlock(tar, header)) throw invalidArchive()
            if (header.all { it == 0.toByte() }) return
            if (++entries > MAX_ENTRIES) throw invalidArchive()
            verifyChecksum(header)
            val size = parseOctal(header, 124, 12)
            when (val type = header[156].toInt().toChar()) {
                'L', 'x' -> {
                    if (size > MAX_METADATA_BYTES) throw invalidArchive()
                    val data = ByteArray(size.toInt())
                    readFully(tar, data)
                    skipFully(tar, padding(size))
                    pendingName = if (type == 'L') {
                        String(data, Charsets.UTF_8).trimEnd('\u0000')
                    } else {
                        paxPath(data) ?: pendingName
                    }
                }
                '0', '\u0000' -> {
                    val name = pendingName ?: headerName(header)
                    pendingName = null
                    val entry = EntryInputStream(tar, size)
                    val output = outputName(name)
                    if (output != null) {
                        if (!written.add(output.name)) throw invalidArchive()
                        val source = if (output.gzipped) GZIPInputStream(entry, BUFFER_SIZE) else entry
                        source.use { input ->
                            File(destination, output.name).outputStream().use { out ->
                                remainingBudget -= copyBounded(input, out, remainingBudget)
                            }
                        }
                    }
                    skipFully(entry, entry.remaining)
                    skipFully(tar, padding(size))
                }
                else -> {
                    pendingName = null
                    skipFully(tar, size + padding(size))
                }
            }
        }
    }

    private class OutputName(val name: String, val gzipped: Boolean)

    private fun outputName(path: String): OutputName? {
        val name = path.substringAfterLast('/')
        if (name.isEmpty() || name.startsWith('.') || name.contains('\\') || name.contains('\u0000')) return null
        val lower = name.lowercase()
        return when {
            lower.endsWith(".idx.gz") || lower.endsWith(".syn.dz") -> OutputName(name.dropLast(3), gzipped = true)
            lower.endsWith(".ifo") || lower.endsWith(".idx") || lower.endsWith(".dict") ||
                lower.endsWith(".dict.dz") || lower.endsWith(".syn") -> OutputName(name, gzipped = false)
            else -> null
        }
    }

    private fun validateInstall(destination: File) {
        val ifo = destination.listFiles { file -> file.name.lowercase().endsWith(".ifo") }.orEmpty()
            .singleOrNull()
            ?: throw InstalledDictionariesStore.InstallException("The download didn't contain a single StarDict dictionary.")
        val base = ifo.nameWithoutExtension
        if (!File(destination, "$base.dict").exists() && !File(destination, "$base.dict.dz").exists()) {
            throw InstalledDictionariesStore.InstallException("The downloaded dictionary is missing its definitions file.")
        }
        if (File(destination, "$base.idx").length() == 0L) throw invalidArchive()
    }

    private suspend fun copyBounded(input: InputStream, output: OutputStream, budget: Long): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var copied = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) return copied
            copied += read
            if (copied > budget) throw tooLarge()
            output.write(buffer, 0, read)
        }
    }

    private fun readBlock(input: InputStream, block: ByteArray): Boolean {
        var offset = 0
        while (offset < block.size) {
            val read = input.read(block, offset, block.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private fun readFully(input: InputStream, data: ByteArray) {
        if (!readBlock(input, data)) throw invalidArchive()
    }

    private fun skipFully(input: InputStream, count: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = count
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw invalidArchive()
            remaining -= read
        }
    }

    private fun padding(size: Long): Long = (BLOCK_SIZE - size % BLOCK_SIZE) % BLOCK_SIZE

    private fun verifyChecksum(header: ByteArray) {
        val expected = parseOctal(header, 148, 8)
        var unsigned = 0L
        var signed = 0L
        for (i in header.indices) {
            val byte = if (i in 148 until 156) ' '.code.toByte() else header[i]
            unsigned += byte.toInt() and 0xFF
            signed += byte.toInt()
        }
        if (expected != unsigned && expected != signed) throw invalidArchive()
    }

    private fun parseOctal(header: ByteArray, offset: Int, length: Int): Long {
        var value = 0L
        var seenDigit = false
        for (i in offset until offset + length) {
            val c = header[i].toInt().toChar()
            when (c) {
                in '0'..'7' -> {
                    value = value * 8 + (c - '0')
                    seenDigit = true
                }
                ' ', '\u0000' -> if (seenDigit) break
                else -> throw invalidArchive()
            }
        }
        return value
    }

    private fun headerName(header: ByteArray): String {
        val name = cString(header, 0, 100)
        val isUstar = cString(header, 257, 6).startsWith("ustar")
        val prefix = if (isUstar) cString(header, 345, 155) else ""
        return if (prefix.isEmpty()) name else "$prefix/$name"
    }

    private fun cString(header: ByteArray, offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    private fun paxPath(data: ByteArray): String? =
        String(data, Charsets.UTF_8).lineSequence()
            .map { it.substringAfter(' ', "") }
            .firstOrNull { it.startsWith("path=") }
            ?.removePrefix("path=")

    private fun invalidArchive() =
        InstalledDictionariesStore.InstallException("The downloaded dictionary archive is damaged.")

    private fun tooLarge() =
        InstalledDictionariesStore.InstallException("The dictionary is larger than expected and wasn't installed.")

    private class EntryInputStream(input: InputStream, size: Long) : FilterInputStream(input) {
        var remaining: Long = size
            private set

        override fun read(): Int {
            if (remaining <= 0) return -1
            val value = super.read()
            if (value < 0) throw invalidArchive()
            remaining--
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val read = super.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (read < 0) throw invalidArchive()
            remaining -= read
            return read
        }

        override fun skip(n: Long): Long = 0

        override fun available(): Int = minOf(super.available().toLong(), remaining).toInt()

        override fun close() = Unit

        override fun markSupported(): Boolean = false
    }

    private class LimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var consumed = 0L

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) count(1)
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = super.read(b, off, len)
            if (read > 0) count(read.toLong())
            return read
        }

        override fun skip(n: Long): Long = 0

        override fun markSupported(): Boolean = false

        private fun count(bytes: Long) {
            consumed += bytes
            if (consumed > limit) throw tooLarge()
        }
    }
}
