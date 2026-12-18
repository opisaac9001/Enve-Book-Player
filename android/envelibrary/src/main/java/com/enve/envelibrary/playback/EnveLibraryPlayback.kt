package com.enve.envelibrary.playback

import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Chapter
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.ProviderPlaybackSession
import com.enve.core.data.provider.synthesizeChaptersFromTracks
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.runSuspendCatching
import com.enve.envelibrary.EnveLibraryEndpoints
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.Response
import retrofit2.Retrofit

@Singleton
class EnveLibraryPlayback @Inject constructor(
    retrofit: Retrofit,
    private val endpoints: EnveLibraryEndpoints,
    private val serverSync: ProfileServerSyncStore,
) {
    private val api = retrofit.create(EnveAudioApi::class.java)
    private val progress = EnveAudioProgressWriter(api)

    suspend fun session(book: Book): Result<ProviderPlaybackSession> = runSuspendCatching {
        scoped(book) { connection, bookId ->
            val manifest = manifest(bookId).withKnownDurations(book.audioTracks)
            var offsetMs = 0L
            val tracks = manifest.assets.sortedBy { it.sequence }.mapIndexed { index, asset ->
                val duration = asset.durationMs?.coerceAtLeast(0) ?: 0
                val named = book.audioTracks.firstOrNull { it.fileId == asset.fileId?.toString() || it.fileId == asset.assetId }
                AudioTrack(
                    index = index,
                    fileName = named?.fileName ?: "Track ${index + 1}",
                    title = named?.title,
                    durationMs = duration,
                    fileSizeBytes = asset.sizeBytes ?: 0,
                    cumulativeStartMs = offsetMs,
                    fileId = asset.assetId,
                    contentUrl = "${connection.serverUrl.trimEnd('/')}/api/v1/audiobooks/$bookId/assets/${asset.assetId}/content",
                    format = asset.format,
                ).also { offsetMs += duration }
            }
            check(tracks.isNotEmpty()) { "No playable audio tracks are available" }
            val duration = manifest.totalDurationMs.takeIf { it > 0 } ?: offsetMs
            val ordered = manifest.chapters.sortedBy { it.startMs }
            val chapters = ordered.mapIndexed { index, chapter ->
                val start = chapter.startMs.toLong()
                val end = ordered.getOrNull(index + 1)?.startMs?.toLong() ?: duration
                Chapter(index, chapter.title, start / 1000, end.coerceAtLeast(start) / 1000)
            }.ifEmpty { synthesizeChaptersFromTracks(tracks, duration / 1000) }
            ProviderPlaybackSession("envelibrary:$bookId", tracks, chapters)
        }
    }

    suspend fun save(book: Book, positionSec: Long): Result<Unit> = runSuspendCatching {
        val startedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return@runSuspendCatching
        scoped(book) { connection, _ ->
            progress.write(connection, book, positionSec * 1000L, startedAt) {
                serverSync.accepts(startedAt) && endpoints.currentConnection() == connection
            }
        }
    }

    suspend fun load(book: Book): Result<SyncSnapshot?> = runSuspendCatching {
        if (!serverSync.isEnabled) return@runSuspendCatching null
        scoped(book) { connection, bookId ->
            val response = api.audiobookPlaybackState(bookId)
            if (response.code() == 204) {
                check(endpoints.currentConnection() == connection) { "Library connection changed" }
                val header = response.headers().values("X-Enve-Playback-Reset-At").singleOrNull() ?: return@scoped null
                val resetAt = runCatching { Instant.parse(header).toEpochMilli() }.getOrNull()?.takeIf { it > 0 } ?: return@scoped null
                return@scoped SyncSnapshot(
                    percentage = 0f, positionMs = 0L, updatedAt = resetAt, source = BookSource.ENVE_LIBRARY.displayName,
                    isReset = true,
                )
            }
            if (response.code() == 404) return@scoped null
            val state = playbackBody("Could not load the listening position", response)
            val snapshot = manifest(bookId).withKnownDurations(book.audioTracks).snapshot(state, book.source)
            check(endpoints.currentConnection() == connection) { "Library connection changed" }
            snapshot
        }
    }

    fun invalidate(connectionId: String? = null) = progress.invalidate(connectionId)

    private suspend fun manifest(bookId: Int): AudiobookManifest =
        playbackBody("Could not load the audiobook manifest", api.audiobookManifest(bookId))

    private suspend fun <T> scoped(book: Book, action: suspend (ProviderConnection, Int) -> T): T {
        require(book.source == BookSource.ENVE_LIBRARY)
        val scope = ConnectionScope.getConnectionId()
        val connectionId = book.connectionId ?: scope ?: error("Missing Enve Library connection")
        check(scope == null || scope == connectionId) { "Library connection changed" }
        val bookId = book.id.toIntOrNull()?.takeIf { it > 0 } ?: error("Invalid audiobook ID")
        return withContext(ConnectionScope.asContextElement(connectionId)) {
            val connection = requireNotNull(endpoints.currentConnection()) { "Enve Library connection unavailable" }
            check(connection.enabled) { "Enve Library connection unavailable" }
            action(connection, bookId)
        }
    }
}

internal fun playbackFailure(message: String, response: Response<*>): IllegalStateException {
    val details = response.errorBody()?.use { body ->
        runCatching { Json.parseToJsonElement(body.string()).jsonObject["message"]?.jsonPrimitive?.content }.getOrNull()
    }
    return IllegalStateException(details?.takeIf { it.isNotBlank() } ?: "$message (HTTP ${response.code()})")
}

internal fun <T : Any> playbackBody(message: String, response: Response<T>): T {
    if (!response.isSuccessful) throw playbackFailure(message, response)
    return response.body() ?: error(message)
}
