package com.enve.app.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class SpeakerWavMediaDataSourceTest {

    @Test
    fun getSizeAndSequentialSmallReadsReuseSingleOpenStream() {
        val payload = ByteArray(2_048) { (it * 31).toByte() }
        val opener = RecordingOpener(payload, maxChunkSize = 97)
        val reader = SpeakerWavBufferedReader(opener, readAheadBytes = 256, maxForwardSkipBytes = 512)

        assertEquals(payload.size.toLong(), reader.getSize())
        assertEquals(listOf(0L), opener.openedPositions)

        val actual = ByteArray(payload.size)
        var offset = 0
        while (offset < payload.size) {
            val size = minOf(37, payload.size - offset)
            val read = reader.readAt(offset.toLong(), actual, offset, size)
            assertEquals(size, read)
            offset += read
        }
        assertArrayEquals(payload, actual)
        assertEquals(listOf(0L), opener.openedPositions)
        assertEquals(-1, reader.readAt(payload.size.toLong(), ByteArray(8), 0, 8))

        reader.close()
        assertEquals(1, opener.closedCount)
    }

    @Test
    fun backwardReadWithinReadAheadWindowHitsMemoryWithoutReopen() {
        val payload = ByteArray(1_024) { it.toByte() }
        val opener = RecordingOpener(payload)
        val reader = SpeakerWavBufferedReader(opener, readAheadBytes = 256, maxForwardSkipBytes = 256)

        val first = ByteArray(16)
        assertEquals(16, reader.readAt(0L, first, 0, 16))
        val second = ByteArray(16)
        assertEquals(16, reader.readAt(4L, second, 0, 16))

        assertArrayEquals(payload.copyOfRange(4, 20), second)
        assertEquals(listOf(0L), opener.openedPositions)
        reader.close()
    }

    @Test
    fun smallForwardSkipReusesActiveStreamWhileLargeJumpReopens() {
        val payload = ByteArray(4_096) { (it xor 0x5A).toByte() }
        val opener = RecordingOpener(payload)
        val reader = SpeakerWavBufferedReader(opener, readAheadBytes = 128, maxForwardSkipBytes = 256)

        val head = ByteArray(16)
        assertEquals(16, reader.readAt(0L, head, 0, 16))
        assertArrayEquals(payload.copyOfRange(0, 16), head)

        val nearSkip = ByteArray(24)
        assertEquals(24, reader.readAt(250L, nearSkip, 0, 24))
        assertArrayEquals(payload.copyOfRange(250, 274), nearSkip)
        assertEquals(listOf(0L), opener.openedPositions)

        val farJump = ByteArray(32)
        assertEquals(32, reader.readAt(3_500L, farJump, 0, 32))
        assertArrayEquals(payload.copyOfRange(3_500, 3_532), farJump)
        assertEquals(listOf(0L, 3_500L), opener.openedPositions)
        assertEquals(1, opener.closedCount)

        reader.close()
        assertEquals(2, opener.closedCount)
    }

    @Test
    fun unknownLengthStreamReadsUntilTrueEofAndRecordsDiscoveredSize() {
        val payload = ByteArray(300) { (it + 7).toByte() }
        val opener = RecordingOpener(payload, reportLength = false, maxChunkSize = 41)
        val reader = SpeakerWavBufferedReader(opener, readAheadBytes = 64, maxForwardSkipBytes = 128)

        assertEquals(-1L, reader.getSize())
        val buffer = ByteArray(500)
        val read = reader.readAt(0L, buffer, 0, buffer.size)
        assertEquals(payload.size, read)
        assertArrayEquals(payload, buffer.copyOfRange(0, read))
        assertEquals(payload.size.toLong(), reader.getSize())
        assertEquals(-1, reader.readAt(payload.size.toLong(), buffer, 0, 8))

        reader.close()
        assertEquals(1, opener.closedCount)
    }

    @Test
    fun readErrorRecordsLastErrorAndClosesActiveStream() {
        var streamClosed = false
        val opener = SpeakerWavStreamOpener {
            object : SpeakerWavByteStream {
                override val remainingLength: Long = 1_000L
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    throw IOException("socket reset")
                }

                override fun close() {
                    streamClosed = true
                }
            }
        }
        val reader = SpeakerWavBufferedReader(opener, readAheadBytes = 64, maxForwardSkipBytes = 64)

        try {
            reader.readAt(0L, ByteArray(16), 0, 16)
            fail("Expected IOException")
        } catch (expected: IOException) {
            assertEquals("socket reset", expected.message)
        }
        assertTrue(streamClosed)
        assertNotNull(reader.lastError)
        assertEquals("socket reset", reader.lastError?.message)
        reader.close()
    }

    private class RecordingOpener(
        private val data: ByteArray,
        private val reportLength: Boolean = true,
        private val maxChunkSize: Int = Int.MAX_VALUE,
    ) : SpeakerWavStreamOpener {

        val openedPositions = mutableListOf<Long>()
        var closedCount = 0
            private set

        override fun open(position: Long): SpeakerWavByteStream {
            openedPositions += position
            val clamped = position.coerceIn(0L, data.size.toLong()).toInt()
            val remaining = (data.size - clamped).toLong()
            return object : SpeakerWavByteStream {
                private var cursor = clamped
                private var closed = false

                override val remainingLength: Long = if (reportLength) remaining else -1L

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (cursor >= data.size) return -1
                    val count = minOf(length, maxChunkSize, data.size - cursor)
                    System.arraycopy(data, cursor, buffer, offset, count)
                    cursor += count
                    return count
                }

                override fun close() {
                    if (!closed) {
                        closed = true
                        closedCount++
                    }
                }
            }
        }
    }
}
