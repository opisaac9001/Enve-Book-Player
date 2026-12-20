package com.enve.app.data.metadata

import com.enve.app.data.offline.DownloadCalls
import okhttp3.Request
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater

internal class RemoteBookArchive(private val calls: DownloadCalls, private val url: String) {
    private data class Entry(val offset: Long, val packed: Long, val size: Long, val method: Int, val crc: Long)

    private val entries = mutableMapOf<String, Entry>()
    val names: Set<String> get() = entries.keys
    private var size = 0L
    private var directory = 0L
    private var tail = ByteArray(0)
    private var validator: String? = null

    private suspend fun range(start: Long?, count: Int): ByteArray {
        require(count in 1..4_194_304)
        if (start != null) {
            require(start in 0..size - count)
            val offset = start - (size - tail.size)
            if (offset >= 0) return tail.copyOfRange(offset.toInt(), offset.toInt() + count)
        }
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
            .header("Range", if (start == null) "bytes=-$count" else "bytes=$start-${start + count - 1}")
            .apply { validator?.let { header("If-Range", it) } }.build()
        return calls.execute(request).use { response ->
            check(response.code == 206 && (response.header("Content-Encoding") ?: "identity").equals("identity", true))
            val range = response.header("Content-Range").orEmpty()
            val total = range.substringAfterLast('/').toLong()
            val first = start ?: maxOf(0, total - count)
            val length = if (start == null) minOf(total, count.toLong()).toInt() else count
            check(total >= 22 && range.equals("bytes $first-${first + length - 1}/$total", true))
            val revision = response.header("ETag")?.takeUnless { it.startsWith("W/") } ?: response.header("Last-Modified")
            if (start == null) {
                size = total
                validator = revision
            } else {
                check(total == size && (revision == null || revision == validator))
            }
            val body = checkNotNull(response.body)
            check(body.contentLength() == -1L || body.contentLength() == length.toLong())
            val source = body.source()
            source.readByteArray(length.toLong()).also { check(source.exhausted()) }
        }
    }

    suspend fun open(): String? {
        tail = range(null, 65_557)
        val footer = tail.buffer()
        val end = (tail.size - 22 downTo 0).first {
            footer.getInt(it) == 0x06054b50 && it + 22 + footer.u16(it + 20) == tail.size
        }
        val count = footer.u16(end + 10)
        require(footer.getInt(end + 4) == 0 && count in 1..32_768 && count == footer.u16(end + 8))
        val length = footer.u32(end + 12)
        directory = footer.u32(end + 16)
        require(length in 46..2_097_152 && directory + length == size - tail.size + end)
        val data = range(directory, length.toInt()).buffer()
        repeat(count) {
            val i = data.position()
            require(data.getInt(i) == 0x02014b50)
            val nameLength = data.u16(i + 28)
            val next = i + 46 + nameLength + data.u16(i + 30) + data.u16(i + 32)
            require(nameLength in 1..4096 && next <= data.limit())
            if (data.u16(i + 8) and 1 == 0) {
                val name = String(data.array(), i + 46, nameLength, Charsets.UTF_8)
                entries[name] = Entry(data.u32(i + 42), data.u32(i + 20), data.u32(i + 24), data.u16(i + 10), data.u32(i + 16))
            }
            data.position(next)
        }
        require(!data.hasRemaining())
        return validator?.let { "$size:$it" }
    }

    suspend fun read(name: String, limit: Int = 1_048_576): ByteArray? {
        val entry = entries[name] ?: return null
        if (entry.size !in 1..limit.toLong() || entry.packed !in 1..limit.toLong() || entry.method !in setOf(0, 8)) return null
        val header = range(entry.offset, 30).buffer()
        require(header.getInt(0) == 0x04034b50 && header.u16(6) and 1 == 0 && header.u16(8) == entry.method)
        val start = entry.offset + 30 + header.u16(26) + header.u16(28)
        require(start + entry.packed <= directory)
        val compressed = range(start, entry.packed.toInt())
        val bytes = if (entry.method == 0) compressed else {
            val inflater = Inflater(true)
            try {
                inflater.setInput(compressed)
                val output = ByteArray(entry.size.toInt() + 1)
                val length = inflater.inflate(output)
                require(inflater.finished() && length.toLong() == entry.size)
                output.copyOf(length)
            } finally {
                inflater.end()
            }
        }
        require(bytes.size.toLong() == entry.size && CRC32().apply { update(bytes) }.value == entry.crc)
        return bytes
    }

    private fun ByteArray.buffer(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.u16(index: Int): Int = getShort(index).toInt() and 0xffff
    private fun ByteBuffer.u32(index: Int): Long = getInt(index).toLong() and 0xffffffffL
}
