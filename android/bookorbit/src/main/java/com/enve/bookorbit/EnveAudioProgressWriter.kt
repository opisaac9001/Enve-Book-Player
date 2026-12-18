package com.enve.bookorbit

import com.enve.bookorbit.api.BookOrbitApi
import com.enve.bookorbit.dto.BookOrbitAudiobookManifestDto
import com.enve.bookorbit.dto.BookOrbitAudiobookPlaybackStateDto
import com.enve.bookorbit.dto.BookOrbitAudiobookPlaybackStateRequest
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.sync.SupersededAudioProgress
import com.enve.core.data.sync.SyncSnapshot
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EnveAudioProgressWriter @Inject constructor(private val api: BookOrbitApi) {
    private data class Key(val connectionId: String, val server: String, val username: String?, val bookId: Int)
    private data class Accepted(val manifest: BookOrbitAudiobookManifestDto, val state: BookOrbitAudiobookPlaybackStateDto)
    private class Session {
        val mutex = Mutex()
        var accepted: Accepted? = null
    }

    private val sessions = LinkedHashMap<Key, Session>(16, 0.75f, true)

    internal fun invalidate(connectionId: String? = null) {
        synchronized(sessions) {
            if (connectionId == null) sessions.clear() else sessions.keys.removeAll { it.connectionId == connectionId }
        }
    }

    internal suspend fun write(
        connection: ProviderConnection,
        book: Book,
        globalPositionMs: Long,
        syncStartedAt: Long,
        canWrite: () -> Boolean,
    ) {
        require(connection.source == BookSource.ENVE_LIBRARY && connection.enabled && book.source == connection.source)
        require(book.connectionId == null || book.connectionId == connection.id)
        val bookId = book.id.toIntOrNull() ?: error("Invalid book id")
        val key = Key(connection.id, connection.serverUrl, connection.username, bookId)
        val session = synchronized(sessions) {
            sessions.getOrPut(key) { Session() }.also {
                if (sessions.size > 16) sessions.remove(sessions.keys.first())
            }
        }
        fun active() = synchronized(sessions) { sessions[key] === session } && canWrite()

        session.mutex.withLock {
            check(active()) { "Library connection changed" }
            val previous = session.accepted
            session.accepted = null
            var manifest = previous?.manifest ?: fetchManifest(bookId)
            val selected = manifest.withKnownDurations(book.audioTracks).assetAt(globalPositionMs)
            val capturedAt = book.lastReadTime.takeIf { it > 0L } ?: syncStartedAt
            val operationId = UUID.randomUUID().toString()
            var current = previous?.state?.takeIf { (captureMillis(it.capturedAt) ?: Long.MAX_VALUE) <= capturedAt }
                ?: playbackState(bookId)
            for (attempt in 0..2) {
                check(active()) { "Library connection changed" }
                val remoteAt = captureMillis(current?.capturedAt)
                if (current != null) {
                    check(current.revision > 0 && remoteAt != null) { "Could not verify the server listening position" }
                    if (remoteAt > capturedAt) {
                        check(book.lastReadTime > 0L && current.manifestRevision == manifest.revision &&
                            current.positionMs >= 0L && current.percentage?.let { it in 0.0..100.0 } != false
                        ) { "Could not verify the server listening position" }
                        val snapshot = checkNotNull(manifest.withKnownDurations(book.audioTracks).snapshot(current, book.source)) {
                            "Could not locate the server listening position"
                        }
                        throw SupersededAudioProgress(snapshot)
                    }
                    if (remoteAt == capturedAt) {
                        check(current.assetId == selected.assetId && current.positionMs == selected.positionMs) {
                            "Listening positions have the same capture time"
                        }
                        if (attempt == 0) session.accepted = previous
                        return
                    }
                }
                check(attempt < 2) { "Listening position changed again" }
                val request = BookOrbitAudiobookPlaybackStateRequest(
                    assetId = selected.assetId,
                    positionMs = selected.positionMs,
                    capturedAt = Instant.ofEpochMilli(capturedAt).toString(),
                    operationId = operationId,
                    baseRevision = current?.revision ?: 0,
                    manifestRevision = manifest.revision,
                )
                val response = api.updateAudiobookPlaybackState(bookId, request)
                if (response.isSuccessful) {
                    val saved = response.body() ?: return
                    if (saved.revision > request.baseRevision && saved.assetId == selected.assetId &&
                        saved.manifestRevision == manifest.revision && bookOrbitDateMillis(saved.capturedAt) != null
                    ) {
                        session.accepted = Accepted(manifest, saved)
                    }
                    return
                }
                val status = response.code()
                if (book.lastReadTime <= 0L || status != 409 && (status != 412 || attempt > 0)) {
                    throw bookOrbitFailure("Enve Library audio progress sync failed", response)
                }
                val resetAt = response.errorBody()?.use { if (status == 409) resetMillis(it.string()) else null }
                check(active()) { "Library connection changed" }
                if (resetAt != null && resetAt >= capturedAt) {
                    throw SupersededAudioProgress(SyncSnapshot(
                        percentage = 0f, positionMs = 0L, updatedAt = resetAt, source = book.source.displayName, isReset = true,
                    ))
                }
                if (status == 412) {
                    manifest = fetchManifest(bookId)
                    check(manifest.withKnownDurations(book.audioTracks).assetAt(globalPositionMs) == selected) {
                        "Audio tracks have changed. Reopen the book before syncing."
                    }
                }
                current = playbackState(bookId)
                check(status != 409 || current != null) { "Could not verify the server listening position" }
            }
        }
    }

    private fun captureMillis(raw: String?): Long? = raw?.let {
        runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
    }

    private fun resetMillis(body: String): Long? = runCatching {
        val error = Json.parseToJsonElement(body).jsonObject
        if (error["errorCode"]?.jsonPrimitive?.content != "PLAYBACK_RESET") return null
        captureMillis(error["errorMeta"]?.jsonObject?.get("resetAt")?.jsonPrimitive?.content)
    }.getOrNull()

    private suspend fun fetchManifest(bookId: Int): BookOrbitAudiobookManifestDto =
        bookOrbitBody("Enve Library audiobook manifest failed", api.audiobookManifest(bookId)).copy(chapters = emptyList())

    private suspend fun playbackState(bookId: Int): BookOrbitAudiobookPlaybackStateDto? {
        val response = api.audiobookPlaybackState(bookId)
        if (response.code() == 204) return null
        return bookOrbitBody("Enve Library audio progress pull failed", response)
    }
}
