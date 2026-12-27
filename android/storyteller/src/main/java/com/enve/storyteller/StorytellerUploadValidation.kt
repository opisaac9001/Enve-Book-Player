package com.enve.storyteller

import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

internal object StorytellerUploadValidation {
    private const val MAX_ENTRIES = 100_000
    private const val MAX_DIRECTORY = 16 * 1024 * 1024
    private const val MAX_STREAM_SCAN = 32 * 1024 * 1024
    private const val INVALID = "Choose a valid EPUB. A narrated EPUB must include synchronized text and embedded audio."

    suspend fun check(asset: StorytellerUploadAsset) {
        if (asset.format == StorytellerUploadFormat.AUDIOBOOK) return
        val context = currentCoroutineContext()
        val entries = Entries(asset.format == StorytellerUploadFormat.READALOUD)
        runInterruptible {
            try {
                asset.open().use { input ->
                    val channel = (input as? FileInputStream)?.channel
                    if (channel != null && runCatching { channel.size() }.getOrNull() == asset.size) {
                        readDirectory(channel, asset.size, entries) { context.ensureActive() }
                    } else {
                        scanStream(input, entries) { context.ensureActive() }
                    }
                }
            } catch (_: IOException) {
                context.ensureActive()
                throw StorytellerUploadError(INVALID)
            }
        }
        if (!entries.complete) throw StorytellerUploadError(INVALID)
    }

    private class Entries(private val narrated: Boolean) {
        private var container = false
        private var packageFile = false
        private var smil = false
        private var audio = false
        val complete: Boolean get() = container && packageFile && (!narrated || smil && audio)

        fun visit(path: String) {
            if (path == "META-INF/container.xml") container = true
            when (path.substringAfterLast('.', "").lowercase()) {
                "opf" -> packageFile = true
                "smil" -> smil = true
                "mp3", "mp4", "m4a", "m4b", "aac", "wav", "oga", "ogg", "opus", "flac" -> audio = true
            }
        }
    }

    private fun readDirectory(channel: FileChannel, size: Long, entries: Entries, checkActive: () -> Unit) {
        fun read(offset: Long, length: Int): ByteBuffer {
            val data = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
            while (data.hasRemaining()) {
                checkActive()
                if (channel.read(data, offset + data.position()) <= 0) throw StorytellerUploadError(INVALID)
            }
            data.rewind()
            return data
        }

        val length = minOf(size, 65_535L + 22).toInt()
        val tail = read(size - length, length)
        val end = (length - 22 downTo 0).firstOrNull {
            tail.getInt(it) == 0x06054b50 && it + 22 + tail.unsignedShort(it + 20) == length
        } ?: throw StorytellerUploadError(INVALID)
        val directorySize = tail.getInt(end + 12)
        val directoryOffset = tail.getInt(end + 16).toLong() and 0xffffffffL
        if (directorySize !in 1..MAX_DIRECTORY || directoryOffset + directorySize > size - length + end) {
            throw StorytellerUploadError(INVALID)
        }
        val directory = read(directoryOffset, directorySize)
        var position = 0
        var count = 0
        while (position < directorySize && count++ < MAX_ENTRIES) {
            checkActive()
            if (position + 46 > directorySize || directory.getInt(position) != 0x02014b50) throw StorytellerUploadError(INVALID)
            val name = directory.unsignedShort(position + 28)
            val next = position + 46 + name + directory.unsignedShort(position + 30) + directory.unsignedShort(position + 32)
            if (next > directorySize) throw StorytellerUploadError(INVALID)
            entries.visit(String(directory.array(), position + 46, name, Charsets.UTF_8))
            position = next
        }
        if (position != directorySize) throw StorytellerUploadError(INVALID)
    }

    private fun ByteBuffer.unsignedShort(at: Int) = getShort(at).toInt() and 0xffff

    private fun scanStream(input: InputStream, entries: Entries, checkActive: () -> Unit) {
        ZipInputStream(input.buffered()).use { zip ->
            val buffer = ByteArray(32 * 1024)
            var scanned = 0
            repeat(MAX_ENTRIES) {
                checkActive()
                val entry = zip.nextEntry ?: return
                entries.visit(entry.name)
                if (entries.complete) return
                while (true) {
                    checkActive()
                    val read = zip.read(buffer)
                    if (read < 0) break
                    scanned += read
                    if (scanned > MAX_STREAM_SCAN) {
                        throw StorytellerUploadError("This file provider does not support quick EPUB checks. Save a local copy and choose it again.")
                    }
                }
            }
        }
    }
}
