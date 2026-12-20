package com.enve.app.hearth

import com.enve.app.playback.AudioPlaybackManager
import com.enve.app.playback.AutoMediaBrowserHelper
import com.enve.app.playback.history.SessionHistoryMark
import com.enve.app.playback.history.SessionHistoryStore
import com.enve.app.playback.history.playingBookKey
import com.enve.app.playback.history.toEntry
import com.enve.audiobookshelf.AbsItemListeningSession
import com.enve.audiobookshelf.AudiobookshelfPersonalRepository
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.toBook
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.di.ApplicationScope
import com.enve.engine.sessionhistory.ServerHistoryStatus
import com.enve.engine.sessionhistory.SessionHistory
import com.enve.engine.sessionhistory.SessionHistoryEntry
import com.enve.engine.sessionhistory.SessionHistoryFacade
import com.enve.engine.sessionhistory.SessionHistoryKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

private const val SERVER_SESSIONS_TIMEOUT_MS = 15_000L

internal data class ServerSessions(
    val bookKey: String? = null,
    val status: ServerHistoryStatus = ServerHistoryStatus.UNAVAILABLE,
    val entries: List<SessionHistoryEntry> = emptyList(),
)

internal fun AbsItemListeningSession.toHistoryEntry(bookKey: String, durationMs: Long): SessionHistoryEntry? {
    val recordedAtMs = updatedAtMs ?: startedAtMs ?: return null
    fun clamp(seconds: Double): Long {
        val positionMs = (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
        return if (durationMs > 0L) positionMs.coerceAtMost(durationMs) else positionMs
    }
    return SessionHistoryEntry(
        id = "abs:$id",
        bookKey = bookKey,
        kind = SessionHistoryKind.SERVER_SESSION,
        positionMs = clamp(currentTimeSeconds),
        recordedAtMs = recordedAtMs,
        sessionStartMs = clamp(startTimeSeconds),
        device = device,
    )
}

internal fun mergeSessionHistory(
    bookKey: String,
    local: List<SessionHistoryMark>,
    server: ServerSessions,
): SessionHistory {
    val remote = server.takeIf { it.bookKey == bookKey }
    val entries = (local.filter { it.bookKey == bookKey }.map { it.toEntry() } + remote?.entries.orEmpty().filter { it.bookKey == bookKey })
        .distinctBy { it.id }
        .sortedByDescending { it.recordedAtMs }
    return SessionHistory(bookKey, entries, remote?.status ?: ServerHistoryStatus.UNAVAILABLE)
}

@Singleton
class SessionHistoryFacadeImpl @Inject constructor(
    private val audioManager: AudioPlaybackManager,
    private val store: SessionHistoryStore,
    private val bookCache: BookCacheDao,
    private val connections: ConnectionRegistry,
    private val serverSync: ProfileServerSyncStore,
    private val absPersonal: AudiobookshelfPersonalRepository,
    @ApplicationScope parentScope: CoroutineScope,
) : SessionHistoryFacade {
    private val scope = CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.Default)
    private val server = MutableStateFlow(ServerSessions())
    private var serverJob: Job? = null

    private val playingBookKey: Flow<String?> = combine(
        audioManager.currentBookIdFlow,
        audioManager.state.map { it.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom) },
    ) { bookId, cacheKey -> playingBookKey(bookId, cacheKey) }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    override val history: StateFlow<SessionHistory> = playingBookKey
        .flatMapLatest { key ->
            if (key == null) flowOf(SessionHistory())
            else combine(store.marks(key), server) { local, remote -> mergeSessionHistory(key, local, remote) }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), SessionHistory())

    override fun refreshServerSessions() {
        val key = currentBookKey() ?: return
        serverJob?.cancel()
        serverJob = scope.launch {
            val book = bookCache.getByCacheKey(key)?.toBook()?.takeIf { it.source == BookSource.AUDIOBOOKSHELF }
            val connectionId = book?.connectionId
            if (book == null || connectionId == null || !serverSync.isEnabled ||
                connections.getConnectionsSync().none { it.id == connectionId && it.enabled }
            ) {
                server.value = ServerSessions(key)
                return@launch
            }
            val previous = server.value.takeIf { it.bookKey == key }?.entries.orEmpty()
            server.value = ServerSessions(key, ServerHistoryStatus.LOADING, previous)
            val sessions = withTimeoutOrNull(SERVER_SESSIONS_TIMEOUT_MS) {
                withContext(ConnectionScope.asContextElement(connectionId)) {
                    absPersonal.itemListeningSessions(book.podcastLibraryItemId ?: book.id, book.episodeId)
                }
            }?.getOrNull()
            server.value = if (sessions == null) {
                ServerSessions(key, ServerHistoryStatus.OFFLINE, previous)
            } else {
                ServerSessions(key, ServerHistoryStatus.LOADED, sessions.mapNotNull { it.toHistoryEntry(key, book.duration * 1000L) })
            }
        }
    }

    override fun jumpTo(entry: SessionHistoryEntry): Boolean {
        if (currentBookKey() != entry.bookKey) return false
        return audioManager.restorePosition(entry.bookKey, entry.positionMs)
    }

    private fun currentBookKey(): String? = playingBookKey(
        audioManager.currentBookId,
        audioManager.state.value.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom),
    )
}
