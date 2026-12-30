package com.enve.app.playback

import com.enve.app.playback.history.SessionHistoryStore
import com.enve.app.playback.history.playingBookKey
import com.enve.app.playback.smartrewind.SmartRewindStore
import com.enve.core.di.ApplicationScope
import com.enve.engine.sessionhistory.SessionHistoryKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.atomic.AtomicReference

internal fun cumulativeTrackOffsets(durationsMs: List<Long>): List<Long> =
    buildList(durationsMs.size) {
        var running = 0L
        durationsMs.forEach { duration ->
            add(running)
            running += duration.coerceAtLeast(0L)
        }
    }

internal fun resolveAbsolutePlaybackPosition(
    localPositionMs: Long,
    currentIndex: Int,
    trackOffsetsMs: List<Long>,
): Long {
    val localPosition = localPositionMs.coerceAtLeast(0L)
    if (trackOffsetsMs.isEmpty()) return localPosition
    val index = currentIndex.coerceIn(trackOffsetsMs.indices)
    return (trackOffsetsMs[index] + localPosition).coerceAtLeast(0L)
}

internal fun hasReliableMultiTrackTimeline(
    itemCount: Int,
    trackDurationsMs: List<Long>,
): Boolean =
    itemCount > 1 &&
        trackDurationsMs.size == itemCount &&
        trackDurationsMs.all { it > 0L }

internal fun resolveTrackDurationMs(
    metadataDurationMs: Long,
    timelineDurationMs: Long,
    currentDurationMs: Long,
    isCurrentItem: Boolean,
): Long = when {
    metadataDurationMs > 0L -> metadataDurationMs
    timelineDurationMs > 0L -> timelineDurationMs
    isCurrentItem && currentDurationMs > 0L -> currentDurationMs
    else -> 0L
}

internal fun resolveCheckpointPositionMs(
    localPositionMs: Long,
    currentIndex: Int,
    itemCount: Int,
    trackDurationsMs: List<Long>,
): Long? {
    val localPosition = localPositionMs.coerceAtLeast(0L)
    if (currentIndex !in 0 until itemCount) return null
    if (itemCount == 1) return localPosition
    val previousDurationsMs = trackDurationsMs.take(currentIndex)
    if (previousDurationsMs.size != currentIndex) return null
    return knownAbsolutePositionMs(previousDurationsMs, localPosition)
}

internal data class QueueSeekTarget(
    val mediaItemIndex: Int,
    val positionMs: Long,
)

internal fun resolveRelativeQueueSeek(
    durationsMs: List<Long>,
    currentIndex: Int,
    currentPositionMs: Long,
    deltaMs: Long,
): QueueSeekTarget {
    if (durationsMs.isEmpty()) {
        return QueueSeekTarget(0, (currentPositionMs + deltaMs).coerceAtLeast(0L))
    }

    var index = currentIndex.coerceIn(durationsMs.indices)
    var position = currentPositionMs.coerceAtLeast(0L) + deltaMs

    while (position < 0L && index > 0) {
        val previousDuration = durationsMs[index - 1]
        if (previousDuration <= 0L) {
            return QueueSeekTarget(index, 0L)
        }
        index -= 1
        position += previousDuration
    }

    while (index < durationsMs.lastIndex) {
        val duration = durationsMs[index]
        if (duration <= 0L || position <= duration) break
        position -= duration
        index += 1
    }

    val duration = durationsMs[index]
    return QueueSeekTarget(
        mediaItemIndex = index,
        positionMs = position.coerceAtLeast(0L).let { value ->
            if (duration > 0L) value.coerceAtMost(duration) else value
        },
    )
}

data class NowPlayingMetadata(
    val bookId: String,
    val mediaId: String,
    val title: String,
    val author: String?,
    val coverUrl: String?,
)

data class PlaybackState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentMediaItemIndex: Int = -1,
    val mediaItemCount: Int = 0,
    val playbackSpeed: Float = 1.0f,
    val isReady: Boolean = false,
    val playbackCompleted: Boolean = false,
    val mediaId: String? = null,
    val errorMessage: String? = null,
    val checkpointPositionMs: Long? = null,
    val checkpointDurationMs: Long = 0L,
)

@Singleton
@androidx.annotation.OptIn(UnstableApi::class)
class AudioPlaybackManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val autoArtworkCache: AutoArtworkCache,
    val smartRewind: SmartRewindStore,
    private val sessionHistory: SessionHistoryStore,
    @ApplicationScope parentScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var positionJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.Main)
    private var activeTrackDurationsMs: List<Long> = emptyList()
    private var activeTrackOffsetsMs: List<Long> = emptyList()
    private var activeQueueKey: String? = null
    private val pendingPlayback = AtomicReference<PendingPlayback?>(null)

    val hasPendingPlayback: Boolean
        get() = pendingPlayback.get()?.let { it.requestJob?.isCancelled != true } == true

    val pendingMediaId: String?
        get() = pendingPlayback.get()?.takeUnless { it.requestJob?.isCancelled == true }?.mediaId

    private val _currentBookId = MutableStateFlow<String?>(null)
    val currentBookIdFlow: StateFlow<String?> = _currentBookId.asStateFlow()
    private val _nowPlayingMetadata = MutableStateFlow<NowPlayingMetadata?>(null)
    val nowPlayingMetadata: StateFlow<NowPlayingMetadata?> = _nowPlayingMetadata.asStateFlow()
    var currentBookId: String?
        get() = _currentBookId.value
        private set(value) { _currentBookId.value = value }

    private fun resetTransientStateForNewBook(bookId: String) {
        if (_currentBookId.value != bookId) {
            _state.value = _state.value.copy(
                currentPositionMs = 0L,
                durationMs = 0L,
                checkpointPositionMs = null,
                checkpointDurationMs = 0L,
                playbackCompleted = false,
            )
        }
    }

    fun adoptExternalPlayback(bookId: String) {
        resetTransientStateForNewBook(bookId)
        currentBookId = bookId
        connect()
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runControllerCommand(block)
        } else {
            scope.launch { runControllerCommand(block) }
        }
    }

    private fun runControllerCommand(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w("AudioPlaybackManager", "MediaController command failed", e)
            _state.value = _state.value.copy(errorMessage = e.message ?: e::class.java.simpleName)
        }
    }

    fun connect() {
        runOnMain(::connectOnMain)
    }

    private fun connectOnMain() {
        if (!scope.isActive) return
        controller?.let { current ->
            if (current.isConnected) return
            releaseController()
        }
        if (controllerFuture != null) return
        val sessionToken = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        lateinit var future: ListenableFuture<MediaController>
        future = MediaController.Builder(context, sessionToken)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(disconnected: MediaController) {
                    onControllerDisconnected(future)
                }
            })
            .buildAsync()
        controllerFuture = future
        future.addListener({ scope.launch { onControllerFutureDone(future) } }, MoreExecutors.directExecutor())
    }

    private fun onControllerFutureDone(future: ListenableFuture<MediaController>) {
        if (controllerFuture !== future) return
        val connected = try {
            future.get()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            controllerFuture = null
            Log.w("AudioPlaybackManager", "MediaController connection failed", e)
            failPlayback(e.message ?: e::class.java.simpleName)
            return
        }
        controller = connected
        setupPlayerListener()
        pendingPlayback.getAndSet(null)?.let(::playPending)
    }

    private fun onControllerDisconnected(future: ListenableFuture<MediaController>) {
        if (controllerFuture !== future) return
        Log.w("AudioPlaybackManager", "MediaController disconnected")
        releaseController()
        failPlayback(CONTROLLER_DISCONNECTED)
    }

    private fun failPlayback(message: String) {
        pendingPlayback.set(null)
        _state.value = _state.value.copy(isPlaying = false, isBuffering = false, isReady = false, errorMessage = message)
    }

    private fun releaseController() {
        positionJob?.cancel()
        val future = controllerFuture
        controllerFuture = null
        controller = null
        future?.let { MediaController.releaseFuture(it) }
    }

    fun play(
        streamUrl: String,
        bookId: String,
        title: String,
        author: String?,
        coverUrl: String?,
        startPositionMs: Long = 0L,
        mediaId: String = "",
        authToken: String? = null,
        format: String? = null,
        connectionId: String? = null,
        requestJob: Job? = null,
    ) {
        val pending = PendingPlayback.Single(
            streamUrl = streamUrl,
            bookId = bookId,
            title = title,
            author = author,
            coverUrl = coverUrl,
            startPositionMs = startPositionMs,
            mediaId = mediaId,
            authToken = authToken,
            format = format,
            connectionId = connectionId,
            requestJob = requestJob,
        )
        submitPlayback(pending)
    }

    private fun playSingleOnController(
        player: MediaController,
        streamUrl: String,
        bookId: String,
        title: String,
        author: String?,
        coverUrl: String?,
        startPositionMs: Long,
        mediaId: String,
        authToken: String?,
        format: String?,
        connectionId: String?,
    ) {
        activeTrackDurationsMs = emptyList()
        activeTrackOffsetsMs = emptyList()
        activeQueueKey = queueKeyFor(mediaId, itemCount = 1)
        _state.value = _state.value.copy(errorMessage = null)

        val cacheKey = AutoMediaBrowserHelper.cacheKeyFrom(mediaId) ?: bookId
        val cachedArtwork = autoArtworkCache.cachedUriFor(null, cacheKey, coverUrl)
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(author)
            .apply { cachedArtwork?.let(::setArtworkUri) }
            .build()

        val resolvedUrl = connectionStreamUrl(withAuthToken(streamUrl, authToken), connectionId)
        val mediaItem = MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(resolvedUrl)
            .setMimeType(mimeTypeForAudioFormat(format) ?: guessMimeType(resolvedUrl))
            .setMediaMetadata(metadata)
            .build()

        if (startPositionMs > 0) {
            player.setMediaItem(mediaItem, startPositionMs)
        } else {
            player.setMediaItem(mediaItem)
        }
        player.prepare()
        player.play()
        if (cachedArtwork == null) {
            updateQueueArtwork(bookId, cacheKey, coverUrl, activeQueueKey)
        }
    }

    fun playMultiTrack(
        tracks: List<TrackInfo>,
        bookId: String,
        title: String,
        author: String?,
        coverUrl: String? = null,
        startPositionMs: Long = 0L,
        mediaId: String = "",
        authToken: String? = null,
        connectionId: String? = null,
        requestJob: Job? = null,
    ) {
        val pending = PendingPlayback.Multi(
            tracks = tracks,
            bookId = bookId,
            title = title,
            author = author,
            coverUrl = coverUrl,
            startPositionMs = startPositionMs,
            mediaId = mediaId,
            authToken = authToken,
            connectionId = connectionId,
            requestJob = requestJob,
        )
        submitPlayback(pending)
    }

    private fun submitPlayback(pending: PendingPlayback) {
        if (!scope.isActive || pending.requestJob?.isCancelled == true) return
        pendingPlayback.set(pending)
        runOnMain {
            if (pendingPlayback.get() !== pending) return@runOnMain
            if (controller?.isConnected != true) {
                connectOnMain()
            } else if (pendingPlayback.compareAndSet(pending, null)) {
                playPending(pending)
            }
        }
    }

    fun cancelPendingPlayback() {
        pendingPlayback.set(null)
    }

    private fun playMultiTrackOnController(
        player: MediaController,
        tracks: List<TrackInfo>,
        bookId: String,
        title: String,
        author: String?,
        coverUrl: String?,
        startPositionMs: Long,
        mediaId: String,
        authToken: String?,
        connectionId: String?,
    ) {
        activeTrackDurationsMs = tracks.map { it.durationMs.coerceAtLeast(0L) }
        activeTrackOffsetsMs = cumulativeTrackOffsets(activeTrackDurationsMs)
        activeQueueKey = queueKeyFor(mediaId, tracks.size)
        _state.value = _state.value.copy(errorMessage = null)

        val cacheKey = AutoMediaBrowserHelper.cacheKeyFrom(mediaId) ?: bookId
        val cachedArtwork = autoArtworkCache.cachedUriFor(null, cacheKey, coverUrl)
        val mediaItems = tracks.mapIndexed { index, track ->
            val itemMediaId = if (mediaId.isNotBlank() && tracks.size > 1) "$mediaId#track=$index" else mediaId
            val resolvedUrl = connectionStreamUrl(withAuthToken(track.url, authToken), connectionId)
            MediaItem.Builder()
                .setMediaId(itemMediaId)
                .setUri(resolvedUrl)
                .setMimeType(mimeTypeForAudioFormat(track.format) ?: guessMimeType(resolvedUrl))
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.title ?: title)
                        .setArtist(author)
                        .apply { cachedArtwork?.let(::setArtworkUri) }
                        .apply {
                            if (track.durationMs > 0L) setDurationMs(track.durationMs)
                        }
                        .build()
                )
                .build()
        }

        var startWindowIndex = 0
        var startWindowPositionMs = 0L
        if (startPositionMs > 0 && tracks.isNotEmpty()) {
            var accumulated = 0L
            for ((index, track) in tracks.withIndex()) {
                if (accumulated + track.durationMs > startPositionMs) {
                    startWindowIndex = index
                    startWindowPositionMs = (startPositionMs - accumulated).coerceAtLeast(0L)
                    break
                }
                accumulated += track.durationMs
                if (index == tracks.size - 1) {
                    startWindowIndex = index
                    startWindowPositionMs = track.durationMs.coerceAtLeast(0L)
                }
            }
        }

        if (mediaItems.isNotEmpty()) {
            player.setMediaItems(mediaItems, startWindowIndex, startWindowPositionMs)
        } else {
            player.setMediaItems(mediaItems)
        }
        player.prepare()

        player.play()
        if (cachedArtwork == null) {
            updateQueueArtwork(bookId, cacheKey, coverUrl, activeQueueKey)
        }
    }

    fun togglePlayPause() {
        runOnMain {
            val player = controller ?: return@runOnMain
            if (player.isPlaying) player.pause() else player.play()
        }
    }

    fun currentAudioTracks(): List<com.enve.core.data.model.AudioTrack> {
        val player = controller ?: return emptyList()
        refreshTrackOffsetsFromQueue(player)
        return (0 until player.mediaItemCount).mapNotNull { index ->
            val item = player.getMediaItemAt(index)
            val uri = item.localConfiguration?.uri ?: return@mapNotNull null
            com.enve.core.data.model.AudioTrack(
                index = index,
                fileName = uri.lastPathSegment.orEmpty(),
                durationMs = activeTrackDurationsMs.getOrNull(index) ?: if (player.mediaItemCount == 1) player.duration.coerceAtLeast(0L) else 0L,
                contentUrl = uri.toString(),
            )
        }
    }

    fun resume() {
        runOnMain {
            val player = controller ?: return@runOnMain
            if (!player.isPlaying) player.play()
        }
    }

    fun restorePosition(bookKey: String, positionMs: Long): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val player = controller ?: return false
        val activeKey = player.currentMediaItem?.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom)
        if (playingBookKey(currentBookId, activeKey) != bookKey) return false
        refreshTrackOffsetsFromQueue(player)
        if (player.mediaItemCount > 1 && !hasReliableMultiTrackTimeline(player.mediaItemCount, activeTrackDurationsMs)) return false
        seekTo(positionMs)
        return true
    }

    fun seekTo(positionMs: Long) {
        runOnMain {
            val player = controller ?: return@runOnMain
            refreshTrackOffsetsFromQueue(player)
            recordHistory(player, SessionHistoryKind.SEEK)
            seekToAbsolute(player, positionMs.coerceAtLeast(0L))
        }
    }

    fun seekToMediaItem(index: Int, positionMs: Long = 0L) {
        runOnMain {
            val player = controller ?: return@runOnMain
            if (index !in 0 until player.mediaItemCount) return@runOnMain
            refreshTrackOffsetsFromQueue(player)
            recordHistory(player, SessionHistoryKind.SEEK)
            player.seekTo(index, positionMs.coerceAtLeast(0L))
        }
    }

    fun skipForward(ms: Long = 30_000) {
        runOnMain {
            val player = controller ?: return@runOnMain
            refreshTrackOffsetsFromQueue(player)
            recordHistory(player, SessionHistoryKind.SKIP)
            if (!hasReliableMultiTrackTimeline(player.mediaItemCount, activeTrackDurationsMs)) {
                seekRelativeInQueue(player, ms.coerceAtLeast(0L))
                return@runOnMain
            }
            val duration = resolveAbsoluteDurationMs(player)
            val target = resolveAbsolutePositionMs(player) + ms
            seekToAbsolute(player, if (duration > 0L) target.coerceAtMost(duration) else target)
        }
    }

    fun skipBackward(ms: Long = 30_000) {
        runOnMain {
            val player = controller ?: return@runOnMain
            refreshTrackOffsetsFromQueue(player)
            recordHistory(player, SessionHistoryKind.SKIP)
            if (!hasReliableMultiTrackTimeline(player.mediaItemCount, activeTrackDurationsMs)) {
                seekRelativeInQueue(player, -ms.coerceAtLeast(0L))
                return@runOnMain
            }
            seekToAbsolute(player, resolveAbsolutePositionMs(player) - ms)
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clampedSpeed = speed.coerceIn(0.5f, 3.0f)
        _state.value = _state.value.copy(playbackSpeed = clampedSpeed)
        runOnMain {
            controller?.playbackParameters = PlaybackParameters(clampedSpeed)
        }
    }

    fun setVolume(volume: Float) {
        runOnMain {
            controller?.volume = volume.coerceIn(0f, 1f)
        }
    }

    fun clearCompletionFlag() {
        _state.value = _state.value.copy(playbackCompleted = false)
    }

    fun stop() {
        currentBookId = null
        _nowPlayingMetadata.value = null
        cancelPendingPlayback()
        activeTrackDurationsMs = emptyList()
        activeTrackOffsetsMs = emptyList()
        activeQueueKey = null
        _state.value = PlaybackState()
        positionJob?.cancel()
        runOnMain {
            controller?.stop()
            controller?.clearMediaItems()
        }
    }

    fun release() {
        currentBookId = null
        _nowPlayingMetadata.value = null
        cancelPendingPlayback()
        activeTrackDurationsMs = emptyList()
        activeTrackOffsetsMs = emptyList()
        activeQueueKey = null
        _state.value = PlaybackState()
        positionJob?.cancel()
        runOnMain {
            controller?.stop()
            controller?.clearMediaItems()
            releaseController()
            scope.cancel()
        }
    }

    private fun setupPlayerListener() {
        val player = controller ?: return

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncPlaybackSnapshot(player)
                if (isPlaying) startPositionTracking() else positionJob?.cancel()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason in HISTORY_PAUSE_REASONS) {
                    refreshTrackOffsetsFromQueue(player)
                    recordHistory(player, SessionHistoryKind.PAUSE)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                syncPlaybackSnapshot(player)
                if (playbackState == Player.STATE_READY) _state.value = _state.value.copy(errorMessage = null)
                if (playbackState == Player.STATE_ENDED) {
                    _state.value = _state.value.copy(playbackCompleted = true)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e("AudioPlaybackManager", "Playback failed: ${error.errorCodeName}")
                _state.value = _state.value.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = error.errorCodeName,
                )
            }

            override fun onPlaybackParametersChanged(params: PlaybackParameters) {
                syncPlaybackSnapshot(player)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                syncPlaybackSnapshot(player)
            }
        })
        syncPlaybackSnapshot(player)
        if (player.isPlaying) startPositionTracking()
    }

    private fun startPositionTracking() {
        positionJob?.cancel()
        positionJob = scope.launch {
            while (isActive) {
                controller?.let { player ->
                    _state.value = _state.value.withTimeline(player)
                }
                delay(250)
            }
        }
    }

    private fun syncPlaybackSnapshot(player: MediaController) {
        val playbackState = player.playbackState
        _state.value = _state.value.withTimeline(player).copy(
            isPlaying = player.isPlaying,
            isBuffering = playbackState == Player.STATE_BUFFERING,
            playbackSpeed = player.playbackParameters.speed,
            isReady = playbackState == Player.STATE_READY,
        )
    }

    private fun PlaybackState.withTimeline(player: MediaController): PlaybackState {
        refreshTrackOffsetsFromQueue(player)
        val itemCount = player.mediaItemCount
        val absoluteDurationMs = resolveAbsoluteDurationMs(player)
        val completeTimeline = itemCount <= 1 || hasReliableMultiTrackTimeline(itemCount, activeTrackDurationsMs)
        return copy(
            currentPositionMs = resolveAbsolutePositionMs(player),
            durationMs = absoluteDurationMs,
            checkpointPositionMs = resolveCheckpointPositionMs(
                localPositionMs = player.currentPosition,
                currentIndex = player.currentMediaItemIndex,
                itemCount = itemCount,
                trackDurationsMs = activeTrackDurationsMs,
            ),
            checkpointDurationMs = if (completeTimeline) absoluteDurationMs else 0L,
            currentMediaItemIndex = player.currentMediaItemIndex,
            mediaItemCount = itemCount,
            mediaId = player.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() },
        )
    }

    private fun resolveAbsolutePositionMs(player: MediaController): Long {
        val localPosition = player.currentPosition.coerceAtLeast(0)
        if (!hasReliableMultiTrackTimeline(player.mediaItemCount, activeTrackDurationsMs)) return localPosition
        return resolveAbsolutePlaybackPosition(
            localPositionMs = localPosition,
            currentIndex = player.currentMediaItemIndex,
            trackOffsetsMs = activeTrackOffsetsMs,
        )
    }

    private fun resolveAbsoluteDurationMs(player: MediaController): Long {
        val trackTotal = activeTrackDurationsMs.sum().coerceAtLeast(0)
        if (trackTotal > 0L) return trackTotal
        return player.duration.coerceAtLeast(0)
    }

    private fun seekToAbsolute(player: MediaController, positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        if (!hasReliableMultiTrackTimeline(player.mediaItemCount, activeTrackDurationsMs)) {
            val index = player.currentMediaItemIndex.coerceIn(0, (player.mediaItemCount - 1).coerceAtLeast(0))
            player.seekTo(index, target)
            return
        }

        val index = activeTrackOffsetsMs
            .indexOfLast { target >= it }
            .coerceIn(0, activeTrackOffsetsMs.lastIndex)
        val localDuration = activeTrackDurationsMs.getOrNull(index)?.takeIf { it > 0L }
        val localPosition = (target - activeTrackOffsetsMs[index])
            .coerceAtLeast(0L)
            .let { position -> localDuration?.let(position::coerceAtMost) ?: position }
        player.seekTo(index, localPosition)
    }

    private fun refreshTrackOffsetsFromQueue(player: MediaController) {
        val queueKey = queueKeyFor(player.currentMediaItem?.mediaId.orEmpty(), player.mediaItemCount)
        if (queueKey != activeQueueKey) {
            activeQueueKey = queueKey
            activeTrackDurationsMs = if (player.mediaItemCount > 1) {
                (0 until player.mediaItemCount).map { index ->
                    player.getMediaItemAt(index).mediaMetadata.durationMs?.coerceAtLeast(0L) ?: 0L
                }
            } else {
                emptyList()
            }
        }

        if (player.mediaItemCount <= 1 || activeTrackDurationsMs.size != player.mediaItemCount) {
            activeTrackDurationsMs = emptyList()
            activeTrackOffsetsMs = emptyList()
            return
        }

        val window = Timeline.Window()
        activeTrackDurationsMs = activeTrackDurationsMs.mapIndexed { index, knownDuration ->
            val timelineDuration = runCatching {
                player.currentTimeline.getWindow(index, window).durationMs
            }.getOrDefault(0L)
            resolveTrackDurationMs(
                metadataDurationMs = knownDuration,
                timelineDurationMs = timelineDuration,
                currentDurationMs = player.duration,
                isCurrentItem = index == player.currentMediaItemIndex,
            )
        }
        activeTrackOffsetsMs = cumulativeTrackOffsets(activeTrackDurationsMs)
    }

    private fun seekRelativeInQueue(player: MediaController, deltaMs: Long) {
        val target = resolveRelativeQueueSeek(
            durationsMs = activeTrackDurationsMs,
            currentIndex = player.currentMediaItemIndex,
            currentPositionMs = player.currentPosition,
            deltaMs = deltaMs,
        )
        player.seekTo(target.mediaItemIndex, target.positionMs)
    }

    private fun recordHistory(player: MediaController, kind: SessionHistoryKind) {
        val bookId = currentBookId ?: return
        val bookKey = playingBookKey(
            bookId,
            player.currentMediaItem?.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom),
        ) ?: return
        val positionMs = resolveCheckpointPositionMs(
            localPositionMs = player.currentPosition,
            currentIndex = player.currentMediaItemIndex,
            itemCount = player.mediaItemCount,
            trackDurationsMs = activeTrackDurationsMs,
        ) ?: return
        sessionHistory.record(bookKey, bookId, kind, positionMs, System.currentTimeMillis())
    }

    private fun queueKeyFor(mediaId: String, itemCount: Int): String {
        val baseId = AutoMediaBrowserHelper.cacheKeyFrom(mediaId) ?: mediaId
        return "$baseId:$itemCount"
    }

    private fun updateQueueArtwork(
        bookId: String,
        cacheKey: String,
        coverUrl: String?,
        queueKey: String?,
    ) {
        scope.launch {
            val artworkUri = autoArtworkCache.uriFor(null, cacheKey, coverUrl) ?: return@launch
            val player = controller ?: return@launch
            if (currentBookId != bookId || activeQueueKey != queueKey) return@launch
            for (index in 0 until player.mediaItemCount) {
                val item = player.getMediaItemAt(index)
                val metadata = item.mediaMetadata.buildUpon()
                    .setArtworkUri(artworkUri)
                    .build()
                player.replaceMediaItem(
                    index,
                    item.buildUpon().setMediaMetadata(metadata).build(),
                )
            }
        }
    }

    private fun playPending(pending: PendingPlayback) {
        val player = controller ?: return
        if (pending.requestJob?.isCancelled == true) return
        resetTransientStateForNewBook(pending.bookId)
        currentBookId = pending.bookId
        _nowPlayingMetadata.value = when (pending) {
            is PendingPlayback.Single -> NowPlayingMetadata(pending.bookId, pending.mediaId, pending.title, pending.author, pending.coverUrl)
            is PendingPlayback.Multi -> NowPlayingMetadata(pending.bookId, pending.mediaId, pending.title, pending.author, pending.coverUrl)
        }
        when (pending) {
            is PendingPlayback.Single -> playSingleOnController(
                player = player,
                streamUrl = pending.streamUrl,
                bookId = pending.bookId,
                title = pending.title,
                author = pending.author,
                coverUrl = pending.coverUrl,
                startPositionMs = pending.startPositionMs,
                mediaId = pending.mediaId,
                authToken = pending.authToken,
                format = pending.format,
                connectionId = pending.connectionId,
            )
            is PendingPlayback.Multi -> playMultiTrackOnController(
                player = player,
                tracks = pending.tracks,
                bookId = pending.bookId,
                title = pending.title,
                author = pending.author,
                coverUrl = pending.coverUrl,
                startPositionMs = pending.startPositionMs,
                mediaId = pending.mediaId,
                authToken = pending.authToken,
                connectionId = pending.connectionId,
            )
        }
    }

    data class TrackInfo(
        val url: String,
        val title: String?,
        val durationMs: Long,
        val format: String? = null,
    )

    private sealed interface PendingPlayback {
        val bookId: String
        val mediaId: String
        val requestJob: Job?

        data class Single(
            val streamUrl: String,
            override val bookId: String,
            val title: String,
            val author: String?,
            val coverUrl: String?,
            val startPositionMs: Long,
            override val mediaId: String,
            val authToken: String?,
            val format: String?,
            val connectionId: String?,
            override val requestJob: Job?,
        ) : PendingPlayback

        data class Multi(
            val tracks: List<TrackInfo>,
            override val bookId: String,
            val title: String,
            val author: String?,
            val coverUrl: String?,
            val startPositionMs: Long,
            override val mediaId: String,
            val authToken: String?,
            val connectionId: String?,
            override val requestJob: Job?,
        ) : PendingPlayback
    }

    companion object {
        private const val CONTROLLER_DISCONNECTED = "Playback service disconnected"
        private val HISTORY_PAUSE_REASONS = setOf(
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
        )

        internal fun withAuthToken(url: String, token: String?): String {
            val trimmed = token?.trim().orEmpty()
            if (trimmed.isEmpty()) return url

            if (url.contains("?token=") || url.contains("&token=") ||
                url.contains("?X-Plex-Token=") || url.contains("&X-Plex-Token=")
            ) {
                return url
            }
            val sep = if (url.contains('?')) '&' else '?'
            return "$url${sep}token=$trimmed"
        }

        internal fun guessMimeType(url: String): String {
            if (url.substringBefore('#').contains("format=audiobook", ignoreCase = true)) {
                return MimeTypes.AUDIO_MP4
            }
            val path = url.substringBefore('?').substringBefore('#').lowercase()
            val extension = path.substringAfterLast('/').substringAfterLast('.', missingDelimiterValue = "")
            return mimeTypeForAudioFormat(extension) ?: MimeTypes.AUDIO_MPEG
        }

        internal fun mimeTypeForAudioFormat(format: String?): String? {
            val normalized = format?.trim()?.lowercase()?.removePrefix(".")?.takeIf { it.isNotEmpty() } ?: return null
            if ('/' in normalized) return normalized
            return when (normalized) {
                "mp3" -> MimeTypes.AUDIO_MPEG
                "m4a", "m4b", "mp4", "aac" -> MimeTypes.AUDIO_MP4
                "flac" -> MimeTypes.AUDIO_FLAC
                "ogg", "opus" -> MimeTypes.AUDIO_OGG
                "wav" -> MimeTypes.AUDIO_WAV
                "m3u8" -> MimeTypes.APPLICATION_M3U8
                else -> null
            }
        }
    }
}
