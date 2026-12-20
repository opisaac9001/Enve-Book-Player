package com.enve.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@OptIn(UnstableApi::class)
class SpeakerWavPipelineTest {

    @Test
    fun stereo44100AtOnePointFiveSpeedOutputsResampledTempoScaledMono22050() {
        val inputSampleRate = 44_100
        val durationSeconds = 2
        val totalFrames = inputSampleRate * durationSeconds
        val speed = 1.5f
        val processor = SpeakerWavAudioProcessor(speed)
        processor.configure(inputSampleRate, channels = 2, encoding = C.ENCODING_PCM_16BIT)

        val pcm = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.nativeOrder())
        for (frame in 0 until totalFrames) {
            val sample = (sin(2.0 * PI * 440.0 * frame / inputSampleRate) * 16_000.0).toInt().toShort()
            pcm.putShort(sample)
            pcm.putShort(sample)
        }
        pcm.flip()

        val output = drainProcessor(processor, pcm, totalFrames, bytesPerFrame = 4)
        val expectedBytes = (durationSeconds * SPEAKER_WAV_BYTE_RATE / speed).toInt()
        assertTrue(output.size % 2 == 0)
        assertTrue(abs(output.size - expectedBytes) < expectedBytes / 10)
        assertTrue(hasNonZeroSignal(output))
    }

    @Test
    fun mono48000AtSlowSpeedExpandsDurationAt22050() {
        val inputSampleRate = 48_000
        val totalFrames = inputSampleRate
        val speed = 0.75f
        val processor = SpeakerWavAudioProcessor(speed)
        processor.configure(inputSampleRate, channels = 1, encoding = C.ENCODING_PCM_16BIT)

        val pcm = ByteBuffer.allocate(totalFrames * 2).order(ByteOrder.nativeOrder())
        for (frame in 0 until totalFrames) {
            val sample = (sin(2.0 * PI * 330.0 * frame / inputSampleRate) * 12_000.0).toInt().toShort()
            pcm.putShort(sample)
        }
        pcm.flip()

        val output = drainProcessor(processor, pcm, totalFrames, bytesPerFrame = 2)
        val expectedBytes = (SPEAKER_WAV_BYTE_RATE / speed).toInt()
        assertTrue(output.size % 2 == 0)
        assertTrue(abs(output.size - expectedBytes) < expectedBytes / 10)
        assertTrue(hasNonZeroSignal(output))
    }

    @Test
    fun mono22050AtUnitSpeedPassesThroughExactSamples() {
        val samples = shortArrayOf(-12_000, -1, 0, 1, 12_000, 32_767, -32_768)
        val pcm = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach { pcm.putShort(it) }
        pcm.flip()

        val processor = SpeakerWavAudioProcessor(1.0f)
        processor.configure(SPEAKER_WAV_SAMPLE_RATE, channels = 1, encoding = C.ENCODING_PCM_16BIT)
        val output = drainProcessor(processor, pcm, samples.size, bytesPerFrame = 2)

        val expected = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { expected.putShort(it) }
        assertArrayEquals(expected.array(), output)
    }

    @Test
    fun stereo22050AtUnitSpeedDownmixesExactAverageAndSlicesFrames() {
        val frames = listOf(
            1000.toShort() to 3000.toShort(),
            4000.toShort() to 8000.toShort(),
            (-2000).toShort() to 2000.toShort(),
            6000.toShort() to 6000.toShort(),
        )
        val pcm = ByteBuffer.allocate(frames.size * 4).order(ByteOrder.nativeOrder())
        frames.forEach { (left, right) ->
            pcm.putShort(left)
            pcm.putShort(right)
        }
        pcm.flip()

        val processor = SpeakerWavAudioProcessor(1.0f)
        processor.configure(SPEAKER_WAV_SAMPLE_RATE, channels = 2, encoding = C.ENCODING_PCM_16BIT)
        processor.queueInput(pcm, offset = 0, size = pcm.limit(), firstFrame = 1, lastFrame = 3)
        processor.queueEndOfStream()

        val out = ByteArray(16)
        val read = processor.readOutput(out, 0, out.size)
        assertEquals(4, read)
        assertTrue(processor.isEnded)

        val decoded = ByteBuffer.wrap(out, 0, read).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(6000.toShort(), decoded.getShort())
        assertEquals(0.toShort(), decoded.getShort())
    }

    @Test
    fun stereoFloatPcmDownmixesToMonoPcm16() {
        val processor = SpeakerWavAudioProcessor(1.0f)
        processor.configure(SPEAKER_WAV_SAMPLE_RATE, channels = 2, encoding = C.ENCODING_PCM_FLOAT)

        val pcm = ByteBuffer.allocate(16).order(ByteOrder.nativeOrder())
        pcm.putFloat(0.5f)
        pcm.putFloat(0.5f)
        pcm.putFloat(-1.0f)
        pcm.putFloat(1.0f)
        pcm.flip()

        processor.queueInput(pcm, offset = 0, size = pcm.limit(), firstFrame = 0, lastFrame = 2)
        processor.queueEndOfStream()

        val out = ByteArray(8)
        val read = processor.readOutput(out, 0, out.size)
        assertEquals(4, read)
        val decoded = ByteBuffer.wrap(out, 0, read).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals((0.5f * Short.MAX_VALUE).toInt().toShort(), decoded.getShort())
        assertEquals(0.toShort(), decoded.getShort())
    }

    @Test
    fun framesFromClampsSafelyWithoutOverflow() {
        assertEquals(0, speakerWavFramesFrom(-5_000L, 44_100, 1_024))
        assertEquals(0, speakerWavFramesFrom(0L, 44_100, 1_024))
        assertEquals(441, speakerWavFramesFrom(10_000L, 44_100, 1_024))
        assertEquals(1_024, speakerWavFramesFrom(50_000L, 44_100, 1_024))
        assertEquals(1_024, speakerWavFramesFrom(Long.MAX_VALUE, 192_000, 1_024))
    }

    private fun drainProcessor(
        processor: SpeakerWavAudioProcessor,
        pcm: ByteBuffer,
        totalFrames: Int,
        bytesPerFrame: Int,
    ): ByteArray {
        val result = ByteArrayOutputStream()
        val scratch = ByteArray(1_024)
        val chunkFrames = 1_024
        var frameOffset = 0
        while (frameOffset < totalFrames) {
            val count = minOf(chunkFrames, totalFrames - frameOffset)
            processor.queueInput(
                buffer = pcm,
                offset = frameOffset * bytesPerFrame,
                size = count * bytesPerFrame,
                firstFrame = 0,
                lastFrame = count,
            )
            drainAvailable(processor, scratch, result)
            frameOffset += count
        }
        processor.queueEndOfStream()
        while (!processor.isEnded) {
            val count = processor.readOutput(scratch, 0, scratch.size)
            if (count > 0) result.write(scratch, 0, count) else break
        }
        assertTrue(processor.isEnded)
        return result.toByteArray()
    }

    private fun drainAvailable(
        processor: SpeakerWavAudioProcessor,
        scratch: ByteArray,
        out: ByteArrayOutputStream,
    ) {
        while (true) {
            val count = processor.readOutput(scratch, 0, scratch.size)
            if (count <= 0) break
            out.write(scratch, 0, count)
        }
    }

    private fun hasNonZeroSignal(bytes: ByteArray): Boolean {
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        while (shorts.hasRemaining()) {
            if (abs(shorts.get().toInt()) > 100) return true
        }
        return false
    }
}
