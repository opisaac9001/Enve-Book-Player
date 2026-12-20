package com.enve.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(UnstableApi::class)
class SpeakerWavTest {

    @Test
    fun windowMsReturnsRemainingDurationWhenUnderOutputCap() {
        assertEquals(60_000L, SpeakerWav.windowMs(positionMs = 0L, durationMs = 60_000L, speed = 1.0f))
        assertEquals(45_000L, SpeakerWav.windowMs(positionMs = 15_000L, durationMs = 60_000L, speed = 1.5f))
        assertEquals(3_600_000L, SpeakerWav.windowMs(positionMs = -500L, durationMs = 3_600_000L, speed = 1.0f))
    }

    @Test
    fun windowMsCapsOutputAtTwentyHoursAcrossSpeeds() {
        val fiftyHoursMs = 50L * 60L * 60L * 1_000L
        assertEquals(20L * 60L * 60L * 1_000L, SpeakerWav.windowMs(0L, fiftyHoursMs, 1.0f))
        assertEquals(10L * 60L * 60L * 1_000L, SpeakerWav.windowMs(0L, fiftyHoursMs, 0.5f))
        assertEquals(30L * 60L * 60L * 1_000L, SpeakerWav.windowMs(0L, fiftyHoursMs, 1.5f))
        assertEquals(40L * 60L * 60L * 1_000L, SpeakerWav.windowMs(0L, fiftyHoursMs, 2.0f))

        val firstWindow = SpeakerWav.windowMs(0L, fiftyHoursMs, 1.5f)
        val secondWindow = SpeakerWav.windowMs(firstWindow, fiftyHoursMs, 1.5f)
        assertEquals(20L * 60L * 60L * 1_000L, secondWindow)
        assertEquals(0L, SpeakerWav.windowMs(firstWindow + secondWindow, fiftyHoursMs, 1.5f))
    }

    @Test
    fun windowMsReturnsZeroWhenAtOrPastDuration() {
        assertEquals(0L, SpeakerWav.windowMs(10_000L, 10_000L, 1.0f))
        assertEquals(0L, SpeakerWav.windowMs(20_000L, 10_000L, 1.0f))
        assertEquals(0L, SpeakerWav.windowMs(0L, 0L, 1.0f))
    }

    @Test(expected = IllegalArgumentException::class)
    fun windowMsRejectsNonPositiveSpeed() {
        SpeakerWav.windowMs(0L, 10_000L, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun windowMsRejectsInfiniteSpeed() {
        SpeakerWav.windowMs(0L, 10_000L, Float.POSITIVE_INFINITY)
    }

    @Test
    fun specBuildsCanonicalMono22050Pcm16Header() {
        val spec = SpeakerWavSpec.create(positionMs = 10_000L, durationMs = 25_000L, speed = 1.5f)
        assertEquals(15_000L, spec.windowOriginalMs)
        assertEquals(441_000L, spec.dataBytes)
        assertEquals(441_044L, spec.totalBytes)

        val header = spec.buildHeader()
        assertEquals(44, header.size)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", readAscii(header, 0, 4))
        assertEquals(441_036L, buf.getInt(4).toLong() and 0xFFFFFFFFL)
        assertEquals("WAVE", readAscii(header, 8, 4))
        assertEquals("fmt ", readAscii(header, 12, 4))
        assertEquals(16, buf.getInt(16))
        assertEquals(1.toShort(), buf.getShort(20))
        assertEquals(1.toShort(), buf.getShort(22))
        assertEquals(22_050, buf.getInt(24))
        assertEquals(44_100, buf.getInt(28))
        assertEquals(2.toShort(), buf.getShort(32))
        assertEquals(16.toShort(), buf.getShort(34))
        assertEquals("data", readAscii(header, 36, 4))
        assertEquals(441_000L, buf.getInt(40).toLong() and 0xFFFFFFFFL)
    }

    @Test
    fun specEncodesUnsignedRiffSizesForMaxTwentyHourWindow() {
        val fortyHoursMs = 40L * 60L * 60L * 1_000L
        val spec = SpeakerWavSpec.create(positionMs = 0L, durationMs = fortyHoursMs, speed = 1.0f)
        val expectedDataBytes = 20L * 3_600L * 44_100L
        assertEquals(expectedDataBytes, spec.dataBytes)
        assertTrue(spec.dataBytes > Int.MAX_VALUE.toLong())
        assertTrue(spec.dataBytes + 36L <= 0xFFFFFFFFL)

        val buf = ByteBuffer.wrap(spec.buildHeader()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(expectedDataBytes + 36L, buf.getInt(4).toLong() and 0xFFFFFFFFL)
        assertEquals(expectedDataBytes, buf.getInt(40).toLong() and 0xFFFFFFFFL)
    }

    @Test
    fun sourceTimeForPcmByteMapsBackToOriginalTimeline() {
        val spec = SpeakerWavSpec.create(positionMs = 60_000L, durationMs = 660_000L, speed = 1.5f)
        assertEquals(60_000_000L, spec.sourceTimeUsForPcmByte(0L))
        assertEquals(360_000_000L, spec.sourceTimeUsForPcmByte(spec.dataBytes / 2L))
        assertEquals(660_000_000L, spec.sourceTimeUsForPcmByte(spec.dataBytes))
    }

    @Test
    fun headAndHeaderOnlyReadsDoNotStartDecoder() {
        val spec = SpeakerWavSpec.create(positionMs = 5_000L, durationMs = 15_000L, speed = 1.0f)
        var decoderCreations = 0
        val reader = SpeakerWavRangeReader(spec) { _, _ ->
            decoderCreations++
            FakePcmStream(ByteArray(0))
        }

        val fullLength = reader.open(0L, C.LENGTH_UNSET.toLong())
        assertEquals(spec.totalBytes, fullLength)
        reader.close()
        assertEquals(0, decoderCreations)

        val headerLength = reader.open(0L, 44L)
        assertEquals(44L, headerLength)
        val headerBuf = ByteArray(44)
        assertEquals(44, reader.read(headerBuf, 0, 44))
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(headerBuf, 0, 1))
        assertArrayEquals(spec.buildHeader(), headerBuf)
        reader.close()
        assertEquals(0, decoderCreations)
    }

    @Test
    fun fullReadServesHeaderThenPcmAndZeroFillsShortDecoderEos() {
        val spec = SpeakerWavSpec.create(positionMs = 0L, durationMs = 10L, speed = 1.0f)
        val pcmPayload = byteArrayOf(1, 2, 3, 4, 5, 6)
        val stream = FakePcmStream(pcmPayload)
        var openedStartUs = -1L
        var openedEndUs = -1L
        val reader = SpeakerWavRangeReader(spec) { startUs, endUs ->
            openedStartUs = startUs
            openedEndUs = endUs
            stream
        }

        val length = reader.open(0L, C.LENGTH_UNSET.toLong())
        assertEquals(spec.totalBytes, length)
        val all = readAll(reader)
        reader.close()

        assertEquals(0L, openedStartUs)
        assertEquals(10_000L, openedEndUs)
        assertTrue(stream.closed)
        assertEquals(spec.totalBytes.toInt(), all.size)
        assertArrayEquals(spec.buildHeader(), all.copyOfRange(0, 44))
        assertArrayEquals(pcmPayload, all.copyOfRange(44, 44 + pcmPayload.size))
        for (index in (44 + pcmPayload.size) until all.size) {
            assertEquals(0.toByte(), all[index])
        }
    }

    @Test
    fun rangeReadTruncatesExcessDecoderOutputAtRequestedLength() {
        val spec = SpeakerWavSpec.create(positionMs = 0L, durationMs = 1_000L, speed = 1.0f)
        val pcmPayload = ByteArray(200) { (it + 1).toByte() }
        val stream = FakePcmStream(pcmPayload)
        val reader = SpeakerWavRangeReader(spec) { _, _ -> stream }

        val length = reader.open(44L, 16L)
        assertEquals(16L, length)
        val result = readAll(reader)
        reader.close()

        assertTrue(stream.closed)
        assertArrayEquals(pcmPayload.copyOfRange(0, 16), result)
    }

    @Test
    fun oddByteRangeAlignsSourceSeekAndSkipsLeadingByte() {
        val spec = SpeakerWavSpec.create(positionMs = 10_000L, durationMs = 20_000L, speed = 2.0f)
        val alignedPcmOffset = 44_100L
        val oddPosition = SPEAKER_WAV_HEADER_SIZE + alignedPcmOffset + 1L
        val pcmPayload = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55)
        var capturedStartUs = -1L
        val reader = SpeakerWavRangeReader(spec) { startUs, _ ->
            capturedStartUs = startUs
            FakePcmStream(pcmPayload)
        }

        val length = reader.open(oddPosition, 4L)
        assertEquals(4L, length)
        val result = readAll(reader)
        reader.close()

        assertEquals(spec.sourceTimeUsForPcmByte(alignedPcmOffset), capturedStartUs)
        assertArrayEquals(byteArrayOf(0x22, 0x33, 0x44, 0x55), result)
    }

    @Test
    fun decoderIoErrorPropagatesAndClosesStream() {
        val spec = SpeakerWavSpec.create(positionMs = 0L, durationMs = 1_000L, speed = 1.0f)
        val failingStream = FailingPcmStream()
        val reader = SpeakerWavRangeReader(spec) { _, _ -> failingStream }

        reader.open(44L, 64L)
        val buf = ByteArray(64)
        try {
            reader.read(buf, 0, buf.size)
            fail("Expected IOException")
        } catch (expected: IOException) {
            assertEquals("upstream failed", expected.message)
        }
        assertTrue(failingStream.closed)
        reader.close()
    }

    @Test
    fun openOutOfRangeThrowsDataSourcePositionOutOfRange() {
        val spec = SpeakerWavSpec.create(positionMs = 0L, durationMs = 100L, speed = 1.0f)
        val reader = SpeakerWavRangeReader(spec) { _, _ -> FakePcmStream(ByteArray(0)) }

        try {
            reader.open(spec.totalBytes + 1L, C.LENGTH_UNSET.toLong())
            fail("Expected DataSourceException")
        } catch (expected: DataSourceException) {
            assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, expected.reason)
        }
    }

    @Test
    fun openAtExactEndReturnsZeroLengthAndImmediateEofWithoutDecoding() {
        val spec = SpeakerWavSpec.create(positionMs = 0L, durationMs = 100L, speed = 1.0f)
        var decoderOpened = false
        val reader = SpeakerWavRangeReader(spec) { _, _ ->
            decoderOpened = true
            FakePcmStream(ByteArray(0))
        }

        assertEquals(0L, reader.open(spec.totalBytes, C.LENGTH_UNSET.toLong()))
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(ByteArray(8), 0, 8))
        assertFalse(decoderOpened)
        reader.close()
    }

    private fun readAll(reader: SpeakerWavRangeReader): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(19)
        while (true) {
            val read = reader.read(chunk, 0, chunk.size)
            if (read == C.RESULT_END_OF_INPUT) break
            out.write(chunk, 0, read)
        }
        return out.toByteArray()
    }

    private fun readAscii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.US_ASCII)

    private class FakePcmStream(private val data: ByteArray) : SpeakerWavPcmStream {
        private var position = 0
        var closed = false

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return -1
            val count = minOf(length, data.size - position)
            System.arraycopy(data, position, buffer, offset, count)
            position += count
            return count
        }

        override fun close() {
            closed = true
        }
    }

    private class FailingPcmStream : SpeakerWavPcmStream {
        var closed = false

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            throw IOException("upstream failed")
        }

        override fun close() {
            closed = true
        }
    }
}
