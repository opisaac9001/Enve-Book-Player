package com.enve.app.data.grimmory

import android.content.Context
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.remote.dto.ReadingSessionRequest
import com.enve.core.data.remote.ConnectionScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

private const val PREFS_NAME = "grimmory_pending_sessions"
private const val KEY_PENDING = "pending"
private const val MAX_PENDING = 500
private const val SESSION_PAGE_SIZE = 50
private val SESSION_CONTENT_TYPE = "application/json; charset=utf-8".toMediaType()

@Serializable
private data class PendingSession(val connectionId: String, val request: ReadingSessionRequest)

@Singleton
class GrimmoryReadingSessionUploader @Inject constructor(
    @ApplicationContext context: Context,
    private val api: GrimmoryApi,
    private val locations: ProfileStorageLocations = ProfileStorageLocations.forProfile(context, DEFAULT_ADULT_PROFILE_ID),
    private val serverSync: com.enve.core.data.local.ProfileServerSyncStore = com.enve.core.data.local.ProfileServerSyncStore(context, locations),
) {
    private val prefs = context.getSharedPreferences(if (locations.profileId == DEFAULT_ADULT_PROFILE_ID) PREFS_NAME else "${PREFS_NAME}_profile_${locations.profileId}", Context.MODE_PRIVATE)
    private val serializer = ListSerializer(PendingSession.serializer())
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    suspend fun upload(request: ReadingSessionRequest): Result<Unit> = mutex.withLock {
        if (!serverSync.isEnabled) return@withLock Result.success(Unit)

        val current = PendingSession(ConnectionScope.getConnectionId().orEmpty(), request)
        val queued = load()
        var remaining = (queued.filterNot { it == current } + current).takeLast(MAX_PENDING)
        val persisted = withContext(Dispatchers.IO) { pendingEdit(remaining).commit() }
        if (!persisted) return@withLock Result.failure(IllegalStateException("Could not save the Grimmory reading session"))

        var outcome = Outcome.RETRY
        for (entry in remaining.filter { it.connectionId == current.connectionId }) {
            val result = send(entry.request, reconcile = entry != current || current in queued)
            if (result != Outcome.RETRY) {
                remaining = remaining.filterNot { it == entry }
                pendingEdit(remaining).apply()
            }
            if (entry == current) outcome = result
        }

        when (outcome) {
            Outcome.SENT -> Result.success(Unit)
            Outcome.REJECTED -> Result.failure(IllegalStateException("Grimmory rejected the reading session"))
            Outcome.RETRY -> Result.failure(IllegalStateException("Grimmory unreachable; reading session queued"))
        }
    }

    private enum class Outcome { SENT, REJECTED, RETRY }

    private suspend fun send(request: ReadingSessionRequest, reconcile: Boolean): Outcome {
        val start = Instant.parse(request.startTime)
        if (!serverSync.accepts(start.toEpochMilli())) return Outcome.REJECTED
        return try {
            if (reconcile) {
                val existing = findDeliveredSession(request, start)
                if (existing != null) return existing
            }
            if (!serverSync.accepts(start.toEpochMilli())) return Outcome.REJECTED
            val payload = json.encodeToString(ReadingSessionRequest.serializer(), request).encodeToByteArray()
            val response = api.createReadingSession(object : RequestBody() {
                override fun contentType() = SESSION_CONTENT_TYPE
                override fun contentLength() = payload.size.toLong()
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) {
                    sink.write(payload)
                }
            })
            if (response.isSuccessful) Outcome.SENT else failedRequest(response.code())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Outcome.RETRY
        }
    }

    private suspend fun findDeliveredSession(request: ReadingSessionRequest, start: Instant): Outcome? {
        val end = Instant.parse(request.endTime)
        var page = 0
        while (true) {
            val response = api.getReadingSessionsForBook(request.bookId.toString(), page, SESSION_PAGE_SIZE)
            if (!response.isSuccessful) return Outcome.RETRY
            val history = response.body() ?: return Outcome.RETRY
            val sessions = history.content
            if (sessions.any { session ->
                    session.bookType.equals(request.bookType, ignoreCase = true) &&
                        session.durationSeconds == request.durationSeconds &&
                        session.startTime.epochSecond() == start.epochSecond &&
                        session.endTime.epochSecond() == end.epochSecond
                }
            ) return Outcome.SENT
            if (sessions.isEmpty() || sessions.last().startTime.epochSecond()?.let { it < start.epochSecond } == true ||
                (history.totalPages?.let { page + 1 >= it } ?: (sessions.size < SESSION_PAGE_SIZE))
            ) return null
            page++
        }
    }

    private fun failedRequest(code: Int): Outcome =
        if (code in 400..499 && code != 401 && code != 408 && code != 429) Outcome.REJECTED else Outcome.RETRY

    private fun String?.epochSecond(): Long? = this?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() }

    private fun load(): List<PendingSession> =
        prefs.getString(KEY_PENDING, null)
            ?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
            .orEmpty()

    private fun pendingEdit(sessions: List<PendingSession>) =
        prefs.edit().putString(KEY_PENDING, json.encodeToString(serializer, sessions))
}
