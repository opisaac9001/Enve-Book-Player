package com.enve.app.playback.history

import android.util.Log
import com.enve.app.playback.ProfileJsonFile
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.di.ApplicationScope
import com.enve.engine.sessionhistory.SessionHistoryEntry
import com.enve.engine.sessionhistory.SessionHistoryKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

private const val SESSION_HISTORY_FILE = "playback/session-history.json"
private const val TAG = "SessionHistoryStore"

@Serializable
data class SessionHistoryMark(
    val id: String,
    val profileId: String,
    val bookKey: String,
    val bookId: String,
    val kind: SessionHistoryKind,
    val positionMs: Long,
    val recordedAtMs: Long,
)

@Serializable
internal data class SessionHistoryFile(val marks: List<SessionHistoryMark> = emptyList())

internal data class SeekEvent(val bookKey: String, val atMs: Long)

internal fun playingBookKey(bookId: String?, cacheKey: String?): String? =
    cacheKey?.takeIf { bookId != null && it.endsWith(":$bookId") }

internal fun SessionHistoryMark.toEntry() = SessionHistoryEntry(
    id = id,
    bookKey = bookKey,
    kind = kind,
    positionMs = positionMs,
    recordedAtMs = recordedAtMs,
)

internal object SessionHistoryPolicy {
    const val MAX_MARKS_PER_BOOK = 100
    const val MAX_MARKS = 2_000
    const val SCRUB_WINDOW_MS = 4_000L
    const val DUPLICATE_POSITION_MS = 2_000L
    const val DUPLICATE_WINDOW_MS = 30 * 60_000L
    private const val DUPLICATE_LOOKBACK = 5

    fun continuesScrub(previous: SeekEvent?, bookKey: String, nowMs: Long): Boolean =
        previous != null && previous.bookKey == bookKey && nowMs - previous.atMs in 0 until SCRUB_WINDOW_MS

    fun isDuplicate(existing: List<SessionHistoryMark>, candidate: SessionHistoryMark): Boolean =
        existing.asReversed().asSequence()
            .filter { it.belongsWith(candidate) }
            .take(DUPLICATE_LOOKBACK)
            .any {
                abs(it.positionMs - candidate.positionMs) <= DUPLICATE_POSITION_MS &&
                    candidate.recordedAtMs - it.recordedAtMs in 0..DUPLICATE_WINDOW_MS
            }

    fun append(existing: List<SessionHistoryMark>, mark: SessionHistoryMark): List<SessionHistoryMark> {
        val sameBook = existing.filter { it.belongsWith(mark) }
        val dropped = sameBook.take((sameBook.size - MAX_MARKS_PER_BOOK + 1).coerceAtLeast(0)).mapTo(HashSet()) { it.id }
        return (existing.filterNot { it.id in dropped } + mark).takeLast(MAX_MARKS)
    }

    private fun SessionHistoryMark.belongsWith(other: SessionHistoryMark) =
        profileId == other.profileId && bookKey == other.bookKey
}

@Singleton
class SessionHistoryStore @Inject constructor(
    private val locations: ProfileStorageLocations,
    @ApplicationScope parentScope: CoroutineScope,
) {
    private val file = ProfileJsonFile(
        File(locations.filesDirectory, SESSION_HISTORY_FILE),
        SessionHistoryFile.serializer(),
    ) { SessionHistoryFile() }
    private val scope = CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.IO)
    private val mutex = Mutex()
    private val marks = MutableStateFlow<List<SessionHistoryMark>>(emptyList())
    private val pending = Channel<SessionHistoryMark>(Channel.UNLIMITED)
    private var loaded = false
    private var lastSeek: SeekEvent? = null

    init {
        scope.launch {
            for (mark in pending) persist(mark)
        }
    }

    fun marks(bookKey: String): Flow<List<SessionHistoryMark>> = flow {
        mutex.withLock { ensureLoaded() }
        emitAll(
            marks.map { all -> all.filter { it.profileId == locations.profileId && it.bookKey == bookKey } }
                .distinctUntilChanged(),
        )
    }

    fun record(bookKey: String, bookId: String, kind: SessionHistoryKind, positionMs: Long, recordedAtMs: Long) {
        if (kind != SessionHistoryKind.PAUSE) {
            synchronized(this) {
                val continuation = SessionHistoryPolicy.continuesScrub(lastSeek, bookKey, recordedAtMs)
                lastSeek = SeekEvent(bookKey, recordedAtMs)
                if (continuation) return
            }
        }
        pending.trySend(
            SessionHistoryMark(
                id = UUID.randomUUID().toString(),
                profileId = locations.profileId,
                bookKey = bookKey,
                bookId = bookId,
                kind = kind,
                positionMs = positionMs.coerceAtLeast(0L),
                recordedAtMs = recordedAtMs,
            ),
        )
    }

    private suspend fun persist(mark: SessionHistoryMark) {
        try {
            mutex.withLock {
                ensureLoaded()
                if (!loaded || SessionHistoryPolicy.isDuplicate(marks.value, mark)) return@withLock
                val updated = SessionHistoryPolicy.append(marks.value, mark)
                file.write(SessionHistoryFile(updated))
                marks.value = updated
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save session history", e)
        }
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        try {
            marks.value = file.read().marks
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't read session history", e)
        }
    }
}
