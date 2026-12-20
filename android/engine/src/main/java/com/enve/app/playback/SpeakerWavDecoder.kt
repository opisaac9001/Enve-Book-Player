package com.enve.app.playback

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

private const val CODEC_TIMEOUT_US = 10_000L

internal interface SpeakerWavPcmStream : Closeable {
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
}

internal fun speakerWavFramesFrom(offsetUs: Long, sampleRate: Int, frameCount: Int): Int {
    if (offsetUs <= 0L || frameCount <= 0 || sampleRate <= 0) return 0
    val maxOffsetUs = frameCount.toLong() * 1_000_000L / sampleRate + 1L
    if (offsetUs >= maxOffsetUs) return frameCount
    return (offsetUs * sampleRate / 1_000_000L).coerceIn(0L, frameCount.toLong()).toInt()
}

@OptIn(UnstableApi::class)
internal class SpeakerWavAudioProcessor(private val speed: Float) {

    private val sonic = SonicAudioProcessor()
    private val isNativeLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
    private var inputChannels: Int = 1
    private var inputEncoding: Int = C.ENCODING_PCM_16BIT
    private var sonicActive: Boolean = false
    private var inputEnded: Boolean = false
    private var pendingOutput: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var monoBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    private var passthrough = ByteArray(0)
    private var passthroughOffset: Int = 0
    private var passthroughLimit: Int = 0
    private var pendingBigEndianHighByte: Int = -1

    val isEnded: Boolean
        get() = inputEnded &&
            pendingBigEndianHighByte < 0 &&
            passthroughOffset >= passthroughLimit &&
            !pendingOutput.hasRemaining() &&
            (!sonicActive || sonic.isEnded())

    fun configure(sampleRate: Int, channels: Int, encoding: Int) {
        if (sampleRate <= 0) throw IOException("Invalid audio sample rate $sampleRate")
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) {
            throw IOException("Unsupported decoder output encoding $encoding")
        }
        inputChannels = channels.coerceAtLeast(1)
        inputEncoding = encoding
        sonic.reset()
        sonic.setSpeed(speed)
        sonic.setPitch(1f)
        sonic.setOutputSampleRateHz(SPEAKER_WAV_SAMPLE_RATE)
        sonic.configure(AudioProcessor.AudioFormat(sampleRate, SPEAKER_WAV_CHANNELS, C.ENCODING_PCM_16BIT))
        sonic.flush(AudioProcessor.StreamMetadata.DEFAULT)
        sonicActive = sonic.isActive()
        inputEnded = false
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        passthroughOffset = 0
        passthroughLimit = 0
        pendingBigEndianHighByte = -1
    }

    fun queueInput(buffer: ByteBuffer, offset: Int, size: Int, firstFrame: Int, lastFrame: Int) {
        val bytesPerSample = if (inputEncoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val bytesPerFrame = inputChannels * bytesPerSample
        val availableFrames = size / bytesPerFrame
        val start = firstFrame.coerceIn(0, availableFrames)
        val end = lastFrame.coerceIn(start, availableFrames)
        val frameCount = end - start
        if (frameCount <= 0) return

        val requiredBytes = frameCount * SPEAKER_WAV_BYTES_PER_SAMPLE
        if (monoBuffer.capacity() < requiredBytes) {
            monoBuffer = ByteBuffer.allocateDirect(requiredBytes).order(ByteOrder.nativeOrder())
        }
        monoBuffer.clear()

        val slice = buffer.duplicate().order(ByteOrder.nativeOrder())
        val byteStart = offset + start * bytesPerFrame
        val byteCount = frameCount * bytesPerFrame
        slice.limit(byteStart + byteCount)
        slice.position(byteStart)

        when {
            inputEncoding == C.ENCODING_PCM_16BIT && inputChannels == 1 -> {
                monoBuffer.put(slice)
            }
            inputEncoding == C.ENCODING_PCM_16BIT && inputChannels == 2 -> {
                val shorts = slice.asShortBuffer()
                repeat(frameCount) {
                    val left = shorts.get().toInt()
                    val right = shorts.get().toInt()
                    monoBuffer.putShort(((left + right) shr 1).toShort())
                }
            }
            inputEncoding == C.ENCODING_PCM_16BIT -> {
                val shorts = slice.asShortBuffer()
                repeat(frameCount) {
                    var sum = 0
                    repeat(inputChannels) { sum += shorts.get().toInt() }
                    monoBuffer.putShort((sum / inputChannels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                }
            }
            else -> {
                val floats = slice.asFloatBuffer()
                repeat(frameCount) {
                    var sum = 0f
                    repeat(inputChannels) { sum += floats.get() }
                    val sample = (sum / inputChannels).coerceIn(-1f, 1f) * Short.MAX_VALUE
                    monoBuffer.putShort(sample.toInt().toShort())
                }
            }
        }
        monoBuffer.flip()

        if (sonicActive) {
            sonic.queueInput(monoBuffer)
        } else {
            appendPassthrough(monoBuffer)
        }
    }

    fun queueEndOfStream() {
        inputEnded = true
        if (sonicActive) {
            sonic.queueEndOfStream()
        }
    }

    fun readOutput(dest: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        if (!sonicActive) {
            val available = passthroughLimit - passthroughOffset
            if (available <= 0) return 0
            val count = minOf(length, available)
            System.arraycopy(passthrough, passthroughOffset, dest, offset, count)
            passthroughOffset += count
            if (passthroughOffset == passthroughLimit) {
                passthroughOffset = 0
                passthroughLimit = 0
            }
            return count
        }

        if (!pendingOutput.hasRemaining() && pendingBigEndianHighByte < 0) {
            pendingOutput = sonic.getOutput()
        }
        if (isNativeLittleEndian) {
            val available = pendingOutput.remaining()
            if (available <= 0) return 0
            val count = minOf(length, available)
            pendingOutput.get(dest, offset, count)
            return count
        }

        var written = 0
        if (pendingBigEndianHighByte >= 0) {
            dest[offset] = pendingBigEndianHighByte.toByte()
            pendingBigEndianHighByte = -1
            written = 1
        }
        while (written < length && pendingOutput.remaining() >= 2) {
            val high = pendingOutput.get()
            val low = pendingOutput.get()
            dest[offset + written++] = low
            if (written < length) {
                dest[offset + written++] = high
            } else {
                pendingBigEndianHighByte = high.toInt() and 0xFF
            }
        }
        return written
    }

    fun reset() {
        sonic.reset()
        sonicActive = false
        inputEnded = false
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        passthroughOffset = 0
        passthroughLimit = 0
        pendingBigEndianHighByte = -1
    }

    private fun appendPassthrough(source: ByteBuffer) {
        val count = source.remaining()
        if (count <= 0) return
        val existing = passthroughLimit - passthroughOffset
        if (passthroughOffset > 0) {
            if (existing > 0) {
                System.arraycopy(passthrough, passthroughOffset, passthrough, 0, existing)
            }
            passthroughOffset = 0
            passthroughLimit = existing
        }
        val needed = passthroughLimit + count
        if (passthrough.size < needed) {
            passthrough = passthrough.copyOf(maxOf(needed, passthrough.size * 2))
        }
        if (isNativeLittleEndian) {
            source.get(passthrough, passthroughLimit, count)
            passthroughLimit += count
        } else {
            val shorts = source.asShortBuffer()
            while (shorts.hasRemaining()) {
                val value = shorts.get().toInt()
                passthrough[passthroughLimit++] = (value and 0xFF).toByte()
                passthrough[passthroughLimit++] = ((value ushr 8) and 0xFF).toByte()
            }
            source.position(source.limit())
        }
    }
}

@OptIn(UnstableApi::class)
internal fun probeSpeakerWavDurationMs(factory: DataSource.Factory, uri: Uri): Long {
    val mediaDataSource = SpeakerWavMediaDataSource(factory, uri)
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(mediaDataSource)
        mediaDataSource.lastError?.let { throw it }
        val track = findAudioTrack(extractor) ?: throw IOException("No audio track")
        val format = extractor.getTrackFormat(track)
        if (!format.containsKey(MediaFormat.KEY_DURATION)) return 0L
        val durationUs = format.getLong(MediaFormat.KEY_DURATION)
        return if (durationUs > 0L) durationUs / 1_000L else 0L
    } finally {
        try {
            extractor.release()
        } catch (_: Throwable) {
        }
        try {
            mediaDataSource.close()
        } catch (_: Throwable) {
        }
    }
}

@OptIn(UnstableApi::class)
internal class SpeakerWavDecoder private constructor(
    private val mediaDataSource: SpeakerWavMediaDataSource,
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val inputFormat: MediaFormat,
    private val targetSourceUs: Long,
    private val endSourceUs: Long,
    speed: Float,
) : SpeakerWavPcmStream {

    private val info = MediaCodec.BufferInfo()
    private val processor = SpeakerWavAudioProcessor(speed)
    private var pcmLayout: PcmLayout? = null
    private var inputDone = false
    private var decoderDone = false
    private var closed = false

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (closed) throw IOException("Decoder closed")
        if (length <= 0) return 0
        try {
            while (true) {
                val copied = processor.readOutput(buffer, offset, length)
                if (copied > 0) return copied
                if (processor.isEnded) return -1
                if (Thread.currentThread().isInterrupted) {
                    throw IOException("Transcode interrupted")
                }
                pumpCodec()
            }
        } catch (error: CancellationException) {
            close()
            throw error
        } catch (error: IOException) {
            close()
            throw error
        } catch (error: RuntimeException) {
            close()
            throw IOException("Audio decode failed", error)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            codec.stop()
        } catch (_: Throwable) {
        }
        try {
            codec.release()
        } catch (_: Throwable) {
        }
        try {
            extractor.release()
        } catch (_: Throwable) {
        }
        try {
            mediaDataSource.close()
        } catch (_: Throwable) {
        }
        try {
            processor.reset()
        } catch (_: Throwable) {
        }
    }

    private fun pumpCodec() {
        var queuedInput = false
        if (!inputDone) {
            val inputIndex = codec.dequeueInputBuffer(0L)
            if (inputIndex >= 0) {
                val inputBuffer = codec.getInputBuffer(inputIndex)
                    ?: throw IOException("Missing decoder input buffer")
                val sampleSize = extractor.readSampleData(inputBuffer, 0)
                if (sampleSize < 0) {
                    mediaDataSource.lastError?.let { throw it }
                }
                val sampleTimeUs = extractor.sampleTime
                val reachedEnd = sampleSize < 0 || (sampleTimeUs >= 0L && sampleTimeUs >= endSourceUs)
                if (reachedEnd) {
                    inputDone = true
                    codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                } else {
                    codec.queueInputBuffer(inputIndex, 0, sampleSize, sampleTimeUs.coerceAtLeast(0L), 0)
                    extractor.advance()
                }
                queuedInput = true
            }
        }

        if (decoderDone) return

        val outputTimeoutUs = if (queuedInput) 0L else CODEC_TIMEOUT_US
        val outputIndex = codec.dequeueOutputBuffer(info, outputTimeoutUs)
        when {
            outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                val layout = PcmLayout.of(codec.outputFormat, inputFormat)
                pcmLayout = layout
                processor.configure(layout.sampleRate, layout.channels, layout.encoding)
            }
            outputIndex >= 0 -> {
                var endOfStream = false
                try {
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && info.size > 0) {
                        val layout = pcmLayout ?: PcmLayout.of(codec.outputFormat, inputFormat).also {
                            pcmLayout = it
                            processor.configure(it.sampleRate, it.channels, it.encoding)
                        }
                        val outputBuffer = codec.getOutputBuffer(outputIndex)
                            ?: throw IOException("Missing decoder output buffer")
                        val bytesPerFrame = layout.channels * layout.bytesPerSample
                        val frameCount = info.size / bytesPerFrame
                        val firstFrame = speakerWavFramesFrom(targetSourceUs - info.presentationTimeUs, layout.sampleRate, frameCount)
                        val lastFrame = speakerWavFramesFrom(endSourceUs - info.presentationTimeUs, layout.sampleRate, frameCount)
                        if (lastFrame > firstFrame) {
                            processor.queueInput(outputBuffer, info.offset, info.size, firstFrame, lastFrame)
                        }
                    }
                    endOfStream = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ||
                        (!isConfig && info.presentationTimeUs >= endSourceUs)
                } finally {
                    codec.releaseOutputBuffer(outputIndex, false)
                }
                if (endOfStream) {
                    decoderDone = true
                    processor.queueEndOfStream()
                }
            }
        }
    }

    private class PcmLayout(val sampleRate: Int, val channels: Int, val encoding: Int) {
        val bytesPerSample: Int
            get() = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2

        companion object {
            fun of(output: MediaFormat, input: MediaFormat): PcmLayout {
                val encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }
                if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
                    throw IOException("Unsupported decoder output encoding $encoding")
                }
                fun intValue(key: String): Int =
                    if (output.containsKey(key)) output.getInteger(key) else input.getInteger(key)
                return PcmLayout(
                    sampleRate = intValue(MediaFormat.KEY_SAMPLE_RATE),
                    channels = intValue(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1),
                    encoding = encoding,
                )
            }
        }
    }

    companion object {
        fun open(
            factory: DataSource.Factory,
            uri: Uri,
            speed: Float,
            targetSourceUs: Long,
            endSourceUs: Long,
        ): SpeakerWavDecoder {
            val mediaDataSource = SpeakerWavMediaDataSource(factory, uri)
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var started = false
            try {
                extractor.setDataSource(mediaDataSource)
                mediaDataSource.lastError?.let { throw it }
                val track = findAudioTrack(extractor) ?: throw IOException("No audio track")
                extractor.selectTrack(track)
                val format = extractor.getTrackFormat(track).apply {
                    setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                }
                val mime = format.getString(MediaFormat.KEY_MIME)
                    ?: throw IOException("Missing audio MIME type")
                extractor.seekTo(targetSourceUs.coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val decoder = MediaCodec.createDecoderByType(mime)
                codec = decoder
                decoder.configure(format, null, null, 0)
                decoder.start()
                started = true
                return SpeakerWavDecoder(
                    mediaDataSource = mediaDataSource,
                    extractor = extractor,
                    codec = decoder,
                    inputFormat = format,
                    targetSourceUs = targetSourceUs.coerceAtLeast(0L),
                    endSourceUs = endSourceUs.coerceAtLeast(0L),
                    speed = speed,
                )
            } catch (error: Throwable) {
                if (started) {
                    try {
                        codec?.stop()
                    } catch (_: Throwable) {
                    }
                }
                try {
                    codec?.release()
                } catch (_: Throwable) {
                }
                try {
                    extractor.release()
                } catch (_: Throwable) {
                }
                try {
                    mediaDataSource.close()
                } catch (_: Throwable) {
                }
                if (error is CancellationException) throw error
                if (error is IOException) throw error
                if (error is Error) throw error
                throw IOException("Failed to open audio decoder", error)
            }
        }
    }
}

private fun findAudioTrack(extractor: MediaExtractor): Int? =
    (0 until extractor.trackCount).firstOrNull { index ->
        extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
    }
