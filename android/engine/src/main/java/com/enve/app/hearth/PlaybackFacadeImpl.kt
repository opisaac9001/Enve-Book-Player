package com.enve.app.hearth

import com.enve.core.di.ApplicationScope
import kotlinx.coroutines.Job
import android.util.Log
import com.enve.app.data.offline.OfflineDownloadManager
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.playback.AudioPlaybackManager
import com.enve.app.playback.AutoMediaBrowserHelper
import com.enve.app.playback.PlaybackQueueCoordinator
import com.enve.app.playback.PlaybackQueuePolicy
import com.enve.app.playback.PlaybackStartException
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.PeekModeStore
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.AudiobookCheckpointOrder
import com.enve.engine.playback.NowPlaying
import com.enve.engine.playback.PlaybackFacade
import com.enve.engine.playback.PlaybackQueueItem
import com.enve.engine.playback.PlaybackStop
import com.enve.engine.playback.PlaybackTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class PlaybackFacadeImpl @Inject constructor(
    private val audioManager: AudioPlaybackManager,
    private val offline: OfflineDownloadManager,
    private val peekMode: PeekModeStore,
    private val bookCache: BookCacheDao,
    private val queueCoordinator: PlaybackQueueCoordinator,
    private val preferences: PreferencesManager,
    private val checkpointOrder: AudiobookCheckpointOrder,
    @ApplicationScope parentScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : PlaybackFacade {
    private val scope = CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.Default)
    private val skipForwardSeconds = preferences.skipForwardSeconds
        .stateIn(scope, SharingStarted.Eagerly, 30)
    private val skipBackwardSeconds = preferences.skipBackwardSeconds
        .stateIn(scope, SharingStarted.Eagerly, 30)

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    override val errors: SharedFlow<String> = _errors.asSharedFlow()

    private val armedStops = MutableStateFlow<Map<String, List<Long>>>(emptyMap())
    private val _stopsReached = MutableSharedFlow<PlaybackStop>(extraBufferCapacity = 4)
    override val stopsReached: SharedFlow<PlaybackStop> = _stopsReached.asSharedFlow()
    @Volatile private var lastReached: PlaybackStop? = null

    init {
        audioManager.connect()
        scope.launch {
            audioManager.state.map { state ->
                state.mediaId?.takeIf { state.errorMessage?.startsWith("ERROR_CODE_") == true }
            }.distinctUntilChanged().collect { mediaId ->
                val key = mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom) ?: return@collect
                if (bookCache.getByCacheKey(key)?.source == BookSource.SILO.name) {
                    _errors.emit("Silo playback stopped. Check your connection and try again.")
                }
            }
        }
    }

    override fun armStops(bookKey: String, positionsMs: List<Long>) {
        armedStops.update { armed ->
            val positions = positionsMs.filter { it >= 0L }.distinct().sorted()
            if (positions.isEmpty()) armed - bookKey else armed + (bookKey to positions)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun watchStops() {
        armedStops.flatMapLatest { armed ->
            if (armed.isEmpty()) {
                emptyFlow()
            } else {
                combine(audioManager.state, nowPlaying) { state, now ->
                    val key = now?.bookKey
                    val reached = lastReached?.takeIf { it.bookKey == key && state.currentPositionMs >= it.positionMs - STOP_REARM_MS }
                    lastReached = reached
                    val target = key?.let { armed[it] }?.firstOrNull {
                        it >= state.currentPositionMs - STOP_TOLERANCE_MS && it != reached?.positionMs
                    }
                    if (key == null || target == null || !state.isPlaying) null
                    else Triple(key, target, ((target - state.currentPositionMs).coerceAtLeast(0L) / state.playbackSpeed.coerceAtLeast(0.1f).toDouble()).toLong())
                }
            }
        }.collectLatest { pending ->
            val (key, target, waitMs) = pending ?: return@collectLatest
            delay(waitMs)
            val state = audioManager.state.value
            if (!state.isPlaying || nowPlaying.value?.bookKey != key || abs(state.currentPositionMs - target) > STOP_TOLERANCE_MS) return@collectLatest
            audioManager.togglePlayPause()
            val stop = PlaybackStop(key, target)
            lastReached = stop
            _stopsReached.tryEmit(stop)
            armedStops.update { armed ->
                val rest = armed[key].orEmpty() - target
                if (rest.isEmpty()) armed - key else armed + (key to rest)
            }
        }
    }

    override val queue: StateFlow<List<PlaybackQueueItem>> = queueCoordinator.queue
    override val starting: StateFlow<Book?> = queueCoordinator.starting

    override fun observePeekMode(book: Book) = peekMode.observe(book)

    override suspend fun setPeekMode(book: Book, peeking: Boolean) = peekMode.choose(book, peeking)

    override suspend fun audioPeek(book: Book): com.enve.engine.playback.AudioPeek? {
        val uri = kotlinx.coroutines.withContext(Dispatchers.IO) {
            offline.localTracks(book.offlineDownloadKey)?.firstOrNull()?.uri
        } ?: return null
        return LocalAudioPeek.open(uri) { audioManager.state.value.isPlaying }
    }

    override fun open(book: Book) {
        openInternal(book, positionMs = null)
    }

    override fun open(book: Book, positionMs: Long) {
        openInternal(book, positionMs = positionMs.coerceAtLeast(0L))
    }

    private fun openInternal(book: Book, positionMs: Long?) {
        if (positionMs == null && queueCoordinator.starting.value?.uniqueKey == book.uniqueKey) return
        launchStart(book, "Couldn't start \"${book.title}\". Check the source connection.") {
            queueCoordinator.open(book, positionMs)
        }
    }

    override fun playAll(books: List<Book>, groupKey: String?) {
        launchStart(PlaybackQueuePolicy.playAllCandidates(books).firstOrNull(), "Couldn't start this group. Check the source connection.") {
            queueCoordinator.playAll(books, groupKey)
        }
    }

    override fun addNext(book: Book) {
        launchPlayback("Couldn't add \"${book.title}\" to Up Next.") {
            queueCoordinator.addNext(book)
        }
    }

    override fun addLast(book: Book) {
        launchPlayback("Couldn't add \"${book.title}\" to the queue.") {
            queueCoordinator.addLast(book)
        }
    }

    override fun addLast(books: List<Book>) {
        launchPlayback("Couldn't add the selected books to Up Next.") {
            queueCoordinator.addLast(books)
        }
    }

    override fun playQueued(bookKey: String) {
        launchStart(null, "Couldn't start that queued book.") {
            queueCoordinator.playQueued(bookKey)
        }
    }

    override fun removeQueued(bookKey: String) {
        scope.launch { queueCoordinator.remove(bookKey) }
    }

    override fun moveQueued(bookKey: String, delta: Int) {
        scope.launch { queueCoordinator.move(bookKey, delta) }
    }

    override fun clearQueue() {
        scope.launch { queueCoordinator.clear() }
    }

    private fun launchStart(book: Book?, errorMessage: String, action: suspend () -> Boolean) {
        queueCoordinator.launchStart(book) { reportFailure(errorMessage, action) }
    }

    private fun launchPlayback(errorMessage: String, action: suspend () -> Boolean) {
        scope.launch { reportFailure(errorMessage, action) }
    }

    private suspend fun reportFailure(errorMessage: String, action: suspend () -> Boolean) {
        val failure = try {
            if (action()) null else errorMessage
        } catch (e: CancellationException) {
            throw e
        } catch (e: PlaybackStartException) {
            Log.w("PlaybackFacade", "Provider playback session failed: ${e.cause?.javaClass?.simpleName}")
            e.message ?: errorMessage
        } catch (e: Exception) {
            Log.e("PlaybackFacade", errorMessage, e)
            errorMessage
        }
        failure?.let { _errors.emit(it) }
    }

    override val transport: StateFlow<PlaybackTransport> =
        combine(audioManager.state, audioManager.currentBookIdFlow) { s, bookId ->
            PlaybackTransport(
                hasMedia = bookId != null || s.durationMs > 0L,
                isPlaying = s.isPlaying,
                positionMs = s.currentPositionMs,
                durationMs = s.durationMs,
                speed = s.playbackSpeed,
                bookId = bookId,
            )
        }.stateIn(scope, SharingStarted.WhileSubscribed(5000), PlaybackTransport.Empty)

    @OptIn(ExperimentalCoroutinesApi::class)
    override val nowPlaying: StateFlow<NowPlaying?> =
        combine(
            audioManager.currentBookIdFlow,
            audioManager.state,
            audioManager.nowPlayingMetadata,
        ) { bookId, state, metadata ->
            Triple(bookId, state.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom), metadata)
        }.distinctUntilChanged()
            .mapLatest { (id, key, metadata) ->
                if (id == null) return@mapLatest null
                val exact = key?.let { bookCache.getByCacheKey(it) }?.takeIf { it.id == id }
                (exact ?: bookCache.getById(id))?.let { cached ->
                    NowPlaying(
                        bookId = cached.id,
                        bookKey = cached.cacheKey,
                        title = cached.title,
                        author = cached.author,
                        coverUrl = cached.coverUrl,
                    )
                } ?: metadata?.takeIf { it.bookId == id }?.let { uncached ->
                    NowPlaying(
                        bookId = id,
                        bookKey = AutoMediaBrowserHelper.cacheKeyFrom(uncached.mediaId) ?: id,
                        title = uncached.title,
                        author = uncached.author,
                        coverUrl = uncached.coverUrl,
                    )
                }
            }
            .stateIn(scope, SharingStarted.WhileSubscribed(5000), null)

    init {
        scope.launch { watchStops() }
    }

    override fun togglePlayPause() = audioManager.togglePlayPause()

    override suspend fun stop() {
        val key = audioManager.state.value.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom)
        val marker = checkpointOrder.newSequence()
        queueCoordinator.cancelPendingStart()
        audioManager.stop()
        if (key == null) return
        withTimeoutOrNull(STOP_CHECKPOINT_TIMEOUT_MS) {
            while (!checkpointOrder.serialized { it.changedSince(key, marker) && !it.hasPendingCapture(key) }) {
                delay(STOP_CHECKPOINT_POLL_MS)
            }
        }
    }
    override fun seekTo(positionMs: Long) = audioManager.seekTo(positionMs)
    override fun skipForward() = audioManager.skipForward(skipForwardSeconds.value * 1000L)
    override fun skipBackward() = audioManager.skipBackward(skipBackwardSeconds.value * 1000L)

    override fun setSpeed(speed: Float) {
        audioManager.setPlaybackSpeed(speed)
        scope.launch { preferences.setPlaybackSpeed(speed) }
    }
}

private const val STOP_CHECKPOINT_TIMEOUT_MS = 2_000L
private const val STOP_CHECKPOINT_POLL_MS = 50L
private const val STOP_TOLERANCE_MS = 1_500L
private const val STOP_REARM_MS = 5_000L
