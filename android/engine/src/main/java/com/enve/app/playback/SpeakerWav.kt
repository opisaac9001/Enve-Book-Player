package com.enve.app.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import java.util.concurrent.CancellationException
import kotlin.math.floor
import kotlin.math.roundToLong

internal const val SPEAKER_WAV_HEADER_SIZE = 44
internal const val SPEAKER_WAV_SAMPLE_RATE = 22_050
internal const val SPEAKER_WAV_CHANNELS = 1
internal const val SPEAKER_WAV_BITS_PER_SAMPLE = 16
internal const val SPEAKER_WAV_BYTES_PER_SAMPLE = SPEAKER_WAV_BITS_PER_SAMPLE / 8
internal const val SPEAKER_WAV_BYTE_RATE =
    SPEAKER_WAV_SAMPLE_RATE * SPEAKER_WAV_CHANNELS * SPEAKER_WAV_BYTES_PER_SAMPLE
internal const val SPEAKER_WAV_MAX_OUTPUT_MS = 20L * 60L * 60L * 1_000L

private const val SPEAKER_WAV_MAX_OUTPUT_SAMPLES =
    SPEAKER_WAV_MAX_OUTPUT_MS * SPEAKER_WAV_SAMPLE_RATE / 1_000L
private const val RIFF_CHUNK_OVERHEAD_BYTES = 36L
private const val PCM_AUDIO_FORMAT: Short = 1

@OptIn(UnstableApi::class)
internal class SpeakerWav(
    private val factory: DataSource.Factory,
    private val uri: Uri,
    private val speed: Float,
) {
    init {
        require(speed.isFinite() && speed > 0f) { "speed must be positive and finite" }
    }

    fun durationMs(): Long = probeSpeakerWavDurationMs(factory, uri)

    fun open(positionMs: Long, durationMs: Long): DataSource {
        val spec = SpeakerWavSpec.create(positionMs, durationMs, speed)
        return SpeakerWavDataSource(spec) { targetSourceUs, endSourceUs ->
            SpeakerWavDecoder.open(factory, uri, speed, targetSourceUs, endSourceUs)
        }
    }

    companion object {
        fun windowMs(positionMs: Long, durationMs: Long, speed: Float): Long {
            require(speed.isFinite() && speed > 0f) { "speed must be positive and finite" }
            val startMs = positionMs.coerceAtLeast(0L)
            if (durationMs <= startMs) return 0L
            val remainingMs = durationMs - startMs
            val maxOriginalMs = floor(SPEAKER_WAV_MAX_OUTPUT_MS.toDouble() * speed.toDouble())
                .coerceAtMost(Long.MAX_VALUE.toDouble())
                .toLong()
            if (maxOriginalMs <= 0L) return 0L
            return minOf(remainingMs, maxOriginalMs)
        }
    }
}

internal data class SpeakerWavSpec(
    val startOriginalMs: Long,
    val windowOriginalMs: Long,
    val speed: Float,
    val dataBytes: Long,
) {
    val startSourceUs: Long
        get() = startOriginalMs * 1_000L

    val endSourceUs: Long
        get() = (startOriginalMs + windowOriginalMs) * 1_000L

    val totalBytes: Long
        get() = SPEAKER_WAV_HEADER_SIZE.toLong() + dataBytes

    fun buildHeader(): ByteArray {
        val riffChunkSize = RIFF_CHUNK_OVERHEAD_BYTES + dataBytes
        return ByteBuffer.allocate(SPEAKER_WAV_HEADER_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
            .putInt(riffChunkSize.toInt())
            .put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())
            .put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
            .putInt(16)
            .putShort(PCM_AUDIO_FORMAT)
            .putShort(SPEAKER_WAV_CHANNELS.toShort())
            .putInt(SPEAKER_WAV_SAMPLE_RATE)
            .putInt(SPEAKER_WAV_BYTE_RATE)
            .putShort((SPEAKER_WAV_CHANNELS * SPEAKER_WAV_BYTES_PER_SAMPLE).toShort())
            .putShort(SPEAKER_WAV_BITS_PER_SAMPLE.toShort())
            .put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
            .putInt(dataBytes.toInt())
            .array()
    }

    fun sourceTimeUsForPcmByte(alignedPcmByteOffset: Long): Long {
        if (alignedPcmByteOffset <= 0L) return startSourceUs
        if (alignedPcmByteOffset >= dataBytes) return endSourceUs
        val outputSamples = alignedPcmByteOffset / SPEAKER_WAV_BYTES_PER_SAMPLE
        val outputTimeUs = outputSamples.toDouble() * 1_000_000.0 / SPEAKER_WAV_SAMPLE_RATE.toDouble()
        val relativeSourceUs = (outputTimeUs * speed.toDouble()).toLong()
        return (startSourceUs + relativeSourceUs).coerceIn(startSourceUs, endSourceUs)
    }

    companion object {
        fun create(positionMs: Long, durationMs: Long, speed: Float): SpeakerWavSpec {
            val startMs = positionMs.coerceAtLeast(0L)
            val windowOriginalMs = SpeakerWav.windowMs(startMs, durationMs, speed)
            val outputSamples = if (windowOriginalMs <= 0L) {
                0L
            } else {
                ((windowOriginalMs.toDouble() * SPEAKER_WAV_SAMPLE_RATE.toDouble()) / (1_000.0 * speed.toDouble()))
                    .roundToLong()
                    .coerceIn(0L, SPEAKER_WAV_MAX_OUTPUT_SAMPLES)
            }
            return SpeakerWavSpec(
                startOriginalMs = startMs,
                windowOriginalMs = windowOriginalMs,
                speed = speed,
                dataBytes = outputSamples * SPEAKER_WAV_BYTES_PER_SAMPLE,
            )
        }
    }
}

@OptIn(UnstableApi::class)
internal class SpeakerWavRangeReader(
    private val spec: SpeakerWavSpec,
    private val decoderFactory: (targetSourceUs: Long, endSourceUs: Long) -> SpeakerWavPcmStream,
) : Closeable {

    private val headerBytes = spec.buildHeader()
    private val skipScratch = ByteArray(1)
    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var decoder: SpeakerWavPcmStream? = null
    private var decoderEnded: Boolean = false
    private var leadingSkipBytes: Int = 0
    private var opened: Boolean = false

    fun open(position: Long, length: Long): Long {
        close()
        if (position < 0L || position > spec.totalBytes) {
            throw DataSourceException(androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        val available = spec.totalBytes - position
        bytesRemaining = if (length == C.LENGTH_UNSET.toLong()) available else minOf(available, length.coerceAtLeast(0L))
        currentPosition = position
        decoderEnded = false
        leadingSkipBytes = 0
        opened = true
        return bytesRemaining
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!opened) throw IOException("DataSource not open")
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        if (currentPosition < SPEAKER_WAV_HEADER_SIZE) {
            val headerOffset = currentPosition.toInt()
            val count = minOf(toRead, SPEAKER_WAV_HEADER_SIZE - headerOffset)
            System.arraycopy(headerBytes, headerOffset, buffer, offset, count)
            currentPosition += count
            bytesRemaining -= count
            return count
        }

        if (!decoderEnded) {
            val read = try {
                val activeDecoder = ensureDecoder()
                if (activeDecoder != null) {
                    readFromDecoder(activeDecoder, buffer, offset, toRead)
                } else {
                    -1
                }
            } catch (error: CancellationException) {
                closeDecoder()
                throw error
            } catch (error: IOException) {
                closeDecoder()
                throw error
            } catch (error: RuntimeException) {
                closeDecoder()
                throw IOException("Transcode read failed", error)
            }
            if (read > 0) {
                currentPosition += read
                bytesRemaining -= read
                return read
            }
            closeDecoder()
            decoderEnded = true
        }

        Arrays.fill(buffer, offset, offset + toRead, 0)
        currentPosition += toRead
        bytesRemaining -= toRead
        return toRead
    }

    override fun close() {
        closeDecoder()
        opened = false
        currentPosition = 0L
        bytesRemaining = 0L
        decoderEnded = false
        leadingSkipBytes = 0
    }

    private fun ensureDecoder(): SpeakerWavPcmStream? {
        decoder?.let { return it }
        val pcmOffset = currentPosition - SPEAKER_WAV_HEADER_SIZE
        val alignedPcmOffset = pcmOffset and 1L.inv()
        val targetSourceUs = spec.sourceTimeUsForPcmByte(alignedPcmOffset)
        if (targetSourceUs >= spec.endSourceUs) {
            decoderEnded = true
            return null
        }
        leadingSkipBytes = (pcmOffset and 1L).toInt()
        val created = decoderFactory(targetSourceUs, spec.endSourceUs)
        decoder = created
        return created
    }

    private fun readFromDecoder(
        stream: SpeakerWavPcmStream,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        while (leadingSkipBytes > 0) {
            val skipped = stream.read(skipScratch, 0, leadingSkipBytes)
            if (skipped <= 0) {
                leadingSkipBytes = 0
                return -1
            }
            leadingSkipBytes -= skipped
        }
        return stream.read(buffer, offset, length)
    }

    private fun closeDecoder() {
        val active = decoder ?: return
        decoder = null
        try {
            active.close()
        } catch (_: IOException) {
        }
    }
}

@OptIn(UnstableApi::class)
private class SpeakerWavDataSource(
    spec: SpeakerWavSpec,
    decoderFactory: (targetSourceUs: Long, endSourceUs: Long) -> SpeakerWavPcmStream,
) : BaseDataSource(false) {

    private val reader = SpeakerWavRangeReader(spec, decoderFactory)
    private var currentUri: Uri? = null
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        if (opened) {
            close()
        }
        transferInitializing(dataSpec)
        val length = reader.open(dataSpec.position, dataSpec.length)
        currentUri = dataSpec.uri
        opened = true
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = reader.read(buffer, offset, length)
        if (count > 0) {
            bytesTransferred(count)
        }
        return count
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        reader.close()
        currentUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
