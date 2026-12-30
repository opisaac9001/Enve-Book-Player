package com.enve.app.playback

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import com.enve.silo.SiloPlaybackFailure
import com.enve.silo.SiloRepository
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlinx.coroutines.runBlocking

@UnstableApi
class SiloStreamLoader(private val repository: SiloRepository) :
    DefaultLoadErrorHandlingPolicy(), ResolvingDataSource.Resolver {
    private data class Outage(val started: Long, val bytesLoaded: Long)
    private val outages = ConcurrentHashMap<Long, Outage>()
    private val recovered = ConcurrentHashMap.newKeySet<Long>()

    fun mediaSourceFactory(upstream: DataSource.Factory): MediaSource.Factory {
        val default = DefaultMediaSourceFactory(upstream)
        val silo = DefaultMediaSourceFactory(ResolvingDataSource.Factory(upstream, this))
            .setLoadErrorHandlingPolicy(this)
        return object : MediaSource.Factory by default {
            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val route = mediaItem.localConfiguration?.uri?.toString()?.substringBefore('#')
                val factory = if (route != null && repository.ownsStream(route)) silo else default
                return factory.createMediaSource(mediaItem)
            }
        }
    }

    // Media3 otherwise surfaces a fatal error after three failures even while retries are scheduled.
    override fun getMinimumLoadableRetryCount(dataType: Int): Int = Int.MAX_VALUE

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val route = dataSpec.uri.toString().substringBefore('#')
        // Media3 opens the data source on its loader thread, including range retries.
        try {
            val (url, connection) = runBlocking { repository.resolveStream(route) }
                ?: throw IOException("Silo session closed")
            return dataSpec.withUri(Uri.parse(connectionStreamUrl(url, connection)))
        } catch (e: InterruptedException) {
            throw InterruptedIOException()
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Silo stream unavailable")
        }
    }

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
        val event = loadErrorInfo.loadEventInfo
        val route = event.dataSpec.uri.toString().substringBefore('#')
        if (!repository.ownsStream(route)) return C.TIME_UNSET
        val now = SystemClock.elapsedRealtime()
        val previous = outages[event.loadTaskId]
        val outage = if (previous == null || event.bytesLoaded > previous.bytesLoaded) {
            recovered.remove(event.loadTaskId)
            Outage(now, event.bytesLoaded).also { outages[event.loadTaskId] = it }
        } else previous
        val elapsed = now - outage.started
        val error = loadErrorInfo.exception
        val status = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: (error as? SiloPlaybackFailure)?.status
        val delay = siloRetryDelay(error, status, loadErrorInfo.errorCount, elapsed)
        if (delay != C.TIME_UNSET) return delay
        val exhausted = elapsed >= 90_000 && siloRetryDelay(error, status, 1, 0) != C.TIME_UNSET
        if (!exhausted && status != 404 && status != 410) return C.TIME_UNSET
        if (!recovered.add(event.loadTaskId)) return C.TIME_UNSET
        val classification = if (status == null) "transport_failure" else "http_failure"
        return if (repository.requestRecovery(route, classification)) 0L else C.TIME_UNSET
    }

    override fun onLoadTaskConcluded(loadTaskId: Long) {
        outages.remove(loadTaskId)
        recovered.remove(loadTaskId)
        super.onLoadTaskConcluded(loadTaskId)
    }
}

internal fun siloRetryDelay(error: IOException, status: Int?, count: Int, elapsed: Long): Long {
    if (elapsed >= 90_000) return C.TIME_UNSET
    if (status != null) {
        if (status !in setOf(408, 429, 500, 502, 503, 504)) return C.TIME_UNSET
    } else {
        val causes = generateSequence<Throwable>(error) { it.cause }
        if (causes.any { it is SSLException || it is ParserException }) return C.TIME_UNSET
        if (causes.none { it is SocketException || it is SocketTimeoutException || it is EOFException || it is UnknownHostException }) {
            return C.TIME_UNSET
        }
    }
    return minOf(500L shl (count - 1).coerceIn(0, 4), 90_000 - elapsed)
}
