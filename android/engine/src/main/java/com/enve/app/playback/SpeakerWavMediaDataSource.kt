package com.enve.app.playback

import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.Closeable
import java.io.IOException

private const val DEFAULT_READ_AHEAD_BYTES = 64 * 1024
private const val DEFAULT_MAX_FORWARD_SKIP_BYTES = 128 * 1024
private const val UNKNOWN_SIZE = -1L

internal interface SpeakerWavByteStream : Closeable {
    val remainingLength: Long
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
}

internal fun interface SpeakerWavStreamOpener {
    fun open(position: Long): SpeakerWavByteStream
}

internal class SpeakerWavBufferedReader(
    private val opener: SpeakerWavStreamOpener,
    readAheadBytes: Int = DEFAULT_READ_AHEAD_BYTES,
    private val maxForwardSkipBytes: Int = DEFAULT_MAX_FORWARD_SKIP_BYTES,
) : Closeable {

    private val windowBuffer = ByteArray(readAheadBytes.coerceAtLeast(1))
    private var activeStream: SpeakerWavByteStream? = null
    private var streamPosition: Long = -1L
    private var totalSize: Long = UNKNOWN_SIZE
    private var windowStart: Long = 0L
    private var windowLength: Int = 0
    private var closed: Boolean = false

    @Volatile
    var lastError: IOException? = null
        private set

    @Synchronized
    fun getSize(): Long {
        if (closed) throw IOException("Source closed")
        if (totalSize != UNKNOWN_SIZE) return totalSize
        if (activeStream == null) {
            openStreamAt(0L)
        }
        return totalSize
    }

    @Synchronized
    fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed) throw IOException("Source closed")
        if (position < 0L) throw IOException("Negative read position")
        if (size <= 0) return 0
        if (totalSize != UNKNOWN_SIZE && position >= totalSize) return -1

        var currentPos = position
        var destOffset = offset
        var remaining = if (totalSize != UNKNOWN_SIZE) {
            minOf(size.toLong(), totalSize - position).toInt()
        } else {
            size
        }
        if (remaining <= 0) return -1

        var totalRead = 0
        while (remaining > 0) {
            val windowEnd = windowStart + windowLength
            if (currentPos >= windowStart && currentPos < windowEnd) {
                val bufOffset = (currentPos - windowStart).toInt()
                val available = (windowEnd - currentPos).toInt()
                val copyCount = minOf(remaining, available)
                System.arraycopy(windowBuffer, bufOffset, buffer, destOffset, copyCount)
                currentPos += copyCount
                destOffset += copyCount
                remaining -= copyCount
                totalRead += copyCount
                continue
            }

            ensureStreamAt(currentPos)
            if (totalSize != UNKNOWN_SIZE && currentPos >= totalSize) break

            if (remaining >= windowBuffer.size) {
                val read = readFromActiveStream(buffer, destOffset, remaining)
                if (read <= 0) {
                    if (totalSize == UNKNOWN_SIZE) totalSize = streamPosition
                    break
                }
                currentPos += read
                destOffset += read
                remaining -= read
                totalRead += read
            } else {
                val read = readFromActiveStream(windowBuffer, 0, windowBuffer.size)
                if (read <= 0) {
                    if (totalSize == UNKNOWN_SIZE) totalSize = streamPosition
                    break
                }
                windowStart = currentPos
                windowLength = read
            }
        }

        return if (totalRead == 0) -1 else totalRead
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        windowStart = 0L
        windowLength = 0
        closeActiveStream()
    }

    private fun ensureStreamAt(targetPos: Long) {
        if (activeStream != null) {
            if (streamPosition == targetPos) return
            val skip = targetPos - streamPosition
            if (skip in 1L..maxForwardSkipBytes.toLong()) {
                skipForward(skip)
                return
            }
            closeActiveStream()
        }
        openStreamAt(targetPos)
    }

    private fun skipForward(bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val chunk = minOf(remaining, windowBuffer.size.toLong()).toInt()
            val read = readFromActiveStream(windowBuffer, 0, chunk)
            if (read <= 0) {
                if (totalSize == UNKNOWN_SIZE) totalSize = streamPosition
                windowStart = streamPosition
                windowLength = 0
                return
            }
            windowStart = streamPosition - read
            windowLength = read
            remaining -= read
        }
    }

    private fun openStreamAt(position: Long) {
        closeActiveStream()
        val stream = try {
            opener.open(position)
        } catch (error: IOException) {
            lastError = error
            throw error
        } catch (error: RuntimeException) {
            lastError = IOException("Stream open failed", error)
            throw error
        }
        activeStream = stream
        streamPosition = position
        if (totalSize == UNKNOWN_SIZE && stream.remainingLength >= 0L) {
            totalSize = position + stream.remainingLength
        }
    }

    private fun readFromActiveStream(buffer: ByteArray, offset: Int, length: Int): Int {
        val stream = activeStream ?: throw IOException("Stream not open")
        return try {
            val count = stream.read(buffer, offset, length)
            if (count > 0) {
                streamPosition += count
            }
            count
        } catch (error: IOException) {
            lastError = error
            closeActiveStream()
            throw error
        } catch (error: RuntimeException) {
            lastError = IOException("Stream read failed", error)
            closeActiveStream()
            throw error
        }
    }

    private fun closeActiveStream() {
        val stream = activeStream ?: return
        activeStream = null
        streamPosition = -1L
        try {
            stream.close()
        } catch (_: IOException) {
        }
    }
}

@OptIn(UnstableApi::class)
internal class SpeakerWavMediaDataSource(
    factory: DataSource.Factory,
    uri: Uri,
) : MediaDataSource() {

    private val reader = SpeakerWavBufferedReader(
        opener = { position -> openMedia3Stream(factory, uri, position) },
    )

    val lastError: IOException?
        get() = reader.lastError

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
        reader.readAt(position, buffer, offset, size)

    override fun getSize(): Long = reader.getSize()

    override fun close() {
        reader.close()
    }
}

@OptIn(UnstableApi::class)
private fun openMedia3Stream(
    factory: DataSource.Factory,
    uri: Uri,
    position: Long,
): SpeakerWavByteStream {
    val dataSource = factory.createDataSource()
    val spec = DataSpec.Builder()
        .setUri(uri)
        .setPosition(position)
        .setLength(C.LENGTH_UNSET.toLong())
        .build()
    val length = try {
        dataSource.open(spec)
    } catch (error: DataSourceException) {
        closeQuietly(dataSource)
        if (error.reason == androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) {
            return EmptySpeakerWavByteStream
        }
        throw error
    } catch (error: Throwable) {
        closeQuietly(dataSource)
        throw error
    }
    return Media3SpeakerWavByteStream(
        dataSource = dataSource,
        remainingLength = if (length == C.LENGTH_UNSET.toLong()) UNKNOWN_SIZE else length,
    )
}

@OptIn(UnstableApi::class)
private fun closeQuietly(dataSource: DataSource) {
    try {
        dataSource.close()
    } catch (_: IOException) {
    }
}

@OptIn(UnstableApi::class)
private class Media3SpeakerWavByteStream(
    private val dataSource: DataSource,
    override val remainingLength: Long,
) : SpeakerWavByteStream {

    private var closed = false

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = dataSource.read(buffer, offset, length)
        return if (count == C.RESULT_END_OF_INPUT) -1 else count
    }

    override fun close() {
        if (closed) return
        closed = true
        dataSource.close()
    }
}

private object EmptySpeakerWavByteStream : SpeakerWavByteStream {
    override val remainingLength: Long = UNKNOWN_SIZE
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
    override fun close() = Unit
}
