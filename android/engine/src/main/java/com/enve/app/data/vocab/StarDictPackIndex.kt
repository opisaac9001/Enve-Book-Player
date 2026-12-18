package com.enve.app.data.vocab

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel.MapMode
import java.util.zip.GZIPInputStream

internal class StarDictPackIndex(private val folder: File) {
    private val headwords = folder.mapped("headwords")
    private val forms = folder.mapped("forms")
    private val slots = folder.mapped("lookup")
    private val index = folder.mapped("offsets")
    private val definitions = folder.mapped("definitions")
    private val mask = slots.capacity() / 4 - 1

    fun find(word: String): Int? {
        for (candidate in StarDictMorphology.candidates(word)) {
            val key = StarDictMorphology.normalize(candidate)
            var slot = bucket(key, mask)
            while (true) {
                val encoded = slots.getInt(slot * 4)
                if (encoded == 0) break
                val source = if (encoded > 0) headwords else forms
                val start = kotlin.math.abs(encoded) - 1
                val name = source.word(start)
                if (StarDictMorphology.normalize(name) == key) {
                    if (encoded > 0) return start
                    val entry = forms.getInt(start + name.toByteArray().size + 1)
                    return index.getInt(entry * 4)
                }
                slot = (slot + 1) and mask
            }
        }
        return null
    }

    fun lookup(word: String): StarDictDictionary.Definition? {
        val start = find(word) ?: return null
        val name = headwords.word(start)
        val offset = start + name.toByteArray().size + 1
        val position = headwords.getInt(offset)
        val size = headwords.getInt(offset + 4)
        val payload = ByteArray(size)
        definitions.duplicate().apply { position(position) }.get(payload)
        return StarDictDictionary.Definition(name, payload.decodeToString(), 'h', name.takeIf { it != word })
    }

    companion object {
        private fun bucket(key: String, mask: Int): Int {
            val hash = key.hashCode()
            return (hash xor (hash ushr 16)) and mask
        }

        private fun File.mapped(name: String): ByteBuffer = resolve(name).inputStream().channel.use {
            it.map(MapMode.READ_ONLY, 0, it.size())
        }

        private fun ByteBuffer.word(start: Int): String {
            var end = start
            while (get(end) != 0.toByte()) end++
            val bytes = ByteArray(end - start)
            duplicate().apply { position(start) }.get(bytes)
            return bytes.decodeToString()
        }

        suspend fun build(folder: File, limit: Long) {
            val ifo = folder.listFiles().orEmpty().single { it.extension == "ifo" }
            val metadata = ifo.readLines().associate { it.substringBefore('=') to it.substringAfter('=') }
            val words = metadata.getValue("wordcount").toInt()
            val synonyms = metadata.getValue("synwordcount").toInt()
            require(words in 1..1_000_000 && synonyms in 1..8_000_000 && metadata["sametypesequence"] == "h")
            fun original(ext: String) = folder.resolve(ifo.nameWithoutExtension + "." + ext)
            val data = original("dict.dz")
            GZIPInputStream(data.inputStream().buffered()).use { input ->
                folder.resolve("definitions").outputStream().buffered().use { output ->
                    val buffer = ByteArray(65536)
                    var size = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        require(size <= limit)
                        output.write(buffer, 0, count)
                    }
                }
            }
            data.delete()
            check(original("idx").renameTo(folder.resolve("headwords")))
            check(original("syn").renameTo(folder.resolve("forms")))
            val capacity = Integer.highestOneBit((words + synonyms) * 3 / 2) shl 1
            val mask = capacity - 1
            RandomAccessFile(folder.resolve("lookup"), "rw").use { file ->
                val slots = file.channel.map(MapMode.READ_WRITE, 0, capacity * 4L)
                java.io.DataOutputStream(folder.resolve("offsets").outputStream().buffered()).use { offsets ->
                    for (primary in listOf(true, false)) {
                        val source = folder.mapped(if (primary) "headwords" else "forms")
                        var start = 0
                        val count = if (primary) words else synonyms
                        repeat(count) { i ->
                            if (i % 4096 == 0) currentCoroutineContext().ensureActive()
                            val name = source.word(start)
                            val key = StarDictMorphology.normalize(name)
                            var slot = bucket(key, mask)
                            while (slots.getInt(slot * 4) != 0) slot = (slot + 1) and mask
                            slots.putInt(slot * 4, if (primary) start + 1 else -start - 1)
                            if (primary) offsets.writeInt(start)
                            start += name.toByteArray().size + if (primary) 9 else 5
                        }
                        require(start == source.capacity())
                    }
                }
                slots.force()
            }
        }
    }
}
