package com.enve.app.playback

import android.content.Context
import android.os.PowerManager
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import com.enve.app.playback.upnp.Speaker
import com.enve.app.playback.upnp.SpeakerClient
import com.enve.app.playback.upnp.SpeakerStatus
import com.enve.app.playback.upnp.UpnpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable

internal data class SpeakerWindow(
    val start: Long,
    val duration: Long,
    val speed: Float,
    val trackDuration: Long,
) {
    val end = start + duration
    val outputDuration = (duration / speed.toDouble()).toLong()

    fun trackTime(elapsed: Long): Long = (start + (elapsed * speed.toDouble()).toLong()).coerceIn(start, end)
}

@UnstableApi
internal class SpeakerOutput(
    context: Context,
    private val client: SpeakerClient,
    private val speaker: Speaker,
    private val factory: DataSource.Factory,
) : Closeable {
    private val relay = SpeakerRelay(factory, speaker.host)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "enve:speaker")
        ?.apply { setReferenceCounted(false) }
    private var started = false
    private var item: MediaItem? = null
    private var currentUrl: String? = null
    private var trackDuration = 0L
    private var window: SpeakerWindow? = null

    suspend fun load(item: MediaItem, durationMs: Long, positionMs: Long, play: Boolean, speed: Float) {
        val config = requireNotNull(item.localConfiguration)
        val uri = config.uri
        val metadata = item.mediaMetadata
        val mime = config.mimeType ?: AudioPlaybackManager.guessMimeType(uri.toString())
        val convert = speed != 1f || mime != MimeTypes.AUDIO_MPEG
        val source = if (convert) SpeakerWav(factory, uri, speed) else null
        val duration = if (source != null && durationMs <= 0) {
            withContext(Dispatchers.IO) { source.durationMs() }
        } else durationMs
        val offset = positionMs.coerceAtLeast(0)
        val segment = if (source != null) {
            require(duration > offset)
            SpeakerWindow(offset, SpeakerWav.windowMs(offset, duration, speed), speed, duration)
        } else null
        val contentType = if (convert) "audio/wav" else mime
        if (!started) {
            withContext(Dispatchers.IO) { relay.start() }
            started = true
        }
        val (url, artwork) = withContext(Dispatchers.IO) {
            val audio = relay.register(uri, contentType, dataSource = if (source == null) factory else {
                DataSource.Factory { source.open(offset, duration) }
            })
            val image = metadata.artworkUri?.let {
                relay.register(it, if (it.path?.endsWith(".png", true) == true) "image/png" else "image/jpeg", true)
            }
            audio to image
        }
        trackDuration = duration
        currentUrl = url
        window = segment
        this.item = item
        client.load(
            speaker, url, contentType, metadata.title?.toString().orEmpty(),
            metadata.artist?.toString().orEmpty(), artwork, segment?.outputDuration ?: duration.coerceAtLeast(0),
        )
        currentCoroutineContext().ensureActive()
        if (!convert && offset >= 1_000) {
            try {
                client.seek(speaker, offset)
            } catch (e: CancellationException) {
                throw e
            } catch (_: UpnpException) {
                load(item.buildUpon().setMimeType("audio/wav").build(), duration, offset, play, speed)
                return
            }
        }
        if (play) play()
    }

    suspend fun play() {
        client.play(speaker)
    }

    suspend fun pause() {
        client.pause(speaker)
    }

    suspend fun seek(positionMs: Long, play: Boolean) {
        val segment = window
        if (segment == null) {
            try {
                client.seek(speaker, positionMs)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (_: UpnpException) {
                val source = checkNotNull(item).buildUpon().setMimeType("audio/wav").build()
                load(source, trackDuration, positionMs, play, 1f)
            }
        } else {
            load(checkNotNull(item), segment.trackDuration, positionMs, play, segment.speed)
        }
    }

    suspend fun status(): SpeakerStatus {
        val value = client.status(speaker)
        check(value.uri.isNullOrBlank() || value.uri == currentUrl)
        if (value.state == "PLAYING") {
            wakeLock?.acquire(60_000L)
        } else if (wakeLock?.isHeld == true) {
            wakeLock.release()
        }
        val segment = window ?: return value
        val position = value.positionMs?.let(segment::trackTime)
        if (value.state == "STOPPED" && segment.end < segment.trackDuration &&
            position != null && segment.end - position <= 2_000
        ) {
            load(checkNotNull(item), segment.trackDuration, segment.end, true, segment.speed)
            return value.copy(state = "TRANSITIONING", positionMs = segment.end, durationMs = segment.trackDuration)
        }
        return value.copy(positionMs = position, durationMs = segment.trackDuration)
    }

    override fun close() {
        if (wakeLock?.isHeld == true) wakeLock.release()
        val owned = currentUrl
        currentUrl = null
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (owned != null && client.status(speaker).uri == owned) client.stop(speaker)
            } catch (_: Exception) {
                Unit
            } finally {
                relay.close()
            }
        }
    }
}
