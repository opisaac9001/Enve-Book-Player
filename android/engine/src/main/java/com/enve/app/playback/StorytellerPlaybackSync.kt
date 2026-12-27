package com.enve.app.playback

import com.enve.app.data.repository.AggregatorRepository
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.PeekModeStore
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.toBook
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.runSuspendCatching
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal fun storytellerJumpTarget(
    state: PlaybackState,
    lastObservedAt: Long,
    remote: SyncSnapshot,
): Long? {
    val duration = state.checkpointDurationMs.takeIf { it > 0 } ?: return null
    val here = state.checkpointPositionMs ?: return null
    if (remote.source != "Storyteller" || (remote.updatedAt ?: 0L) <= lastObservedAt ||
        remote.percentage !in 0f..1f || remote.isReset || state.isBuffering || !state.isReady ||
        state.playbackCompleted || state.errorMessage != null
    ) return null
    val target = remote.positionMs ?: (duration * remote.percentage.toDouble()).roundToLong()
    return target.takeIf { it in 0..duration && abs(it - here) > 5_000L }
}

@Singleton
class StorytellerPlaybackSync @Inject constructor(
    private val audio: AudioPlaybackManager,
    private val books: BookCacheDao,
    private val repository: AggregatorRepository,
    private val progress: PlayerProgressService,
    private val resolver: PlaybackOpenProgressResolver,
    private val sync: ProfileServerSyncStore,
    private val peek: PeekModeStore,
) {
    private var lastBookKey: String? = null
    private var seenAt = 0L

    suspend fun watch(active: () -> Boolean) {
        audio.state.map { it.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom) }
            .distinctUntilChanged()
            .collectLatest { key ->
                if (key == null) return@collectLatest
                val book = books.getByCacheKey(key)?.toBook()?.forAudioPlayback() ?: return@collectLatest
                if (book.source != BookSource.STORYTELLER || book.connectionId == null || book.uniqueKey != key) {
                    return@collectLatest
                }
                if (lastBookKey != key) {
                    lastBookKey = key
                    seenAt = 0L
                }
                while (true) {
                    delay(15_000)
                    if (canSync(book, active) && resolver.pendingConflict.value == null) {
                        runSuspendCatching { checkPosition(book, active) }
                    }
                }
            }
    }

    private suspend fun canSync(book: Book, active: () -> Boolean): Boolean {
        if (!sync.isEnabled || !active() || peek.observe(book).first()) return false
        val state = audio.state.value
        return active() && state.isReady && !state.isBuffering && state.checkpointDurationMs > 0L &&
            state.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom) == book.uniqueKey
    }

    private suspend fun checkPosition(book: Book, active: () -> Boolean) {
        if (resolver.shouldHoldPush(book)) return
        val started = System.currentTimeMillis()
        val remote = repository.fetchAudiobookProgress(book).getOrThrow() ?: return
        val timestamp = remote.updatedAt ?: return
        if (timestamp <= seenAt || !sync.accepts(started) || !canSync(book, active)) return
        val cache = books.getByCacheKey(book.uniqueKey) ?: return
        if (cache.source != book.source.name || cache.connectionId != book.connectionId) return
        val current = audio.state.value
        val target = storytellerJumpTarget(current, maxOf(cache.lastReadTime, seenAt), remote) ?: return
        val prompt = PlaybackProgressConflict(
            localPercentage = current.currentPositionMs.toFloat() / current.checkpointDurationMs,
            localUpdatedAt = cache.lastReadTime.takeIf { it > 0L },
            remotePercentage = target.toFloat() / current.checkpointDurationMs,
            remoteUpdatedAt = timestamp,
            remoteSource = remote.source,
            live = true,
        )
        val choice = resolver.chooseLivePosition(book, prompt) {
            if (canSync(book, active) && sync.accepts(started) && audio.restorePosition(book.uniqueKey, target)) {
                capture(book, target)
            }
        }
        seenAt = timestamp
        if (choice == PlaybackProgressConflictChoice.LOCAL && canSync(book, active) && sync.accepts(started)) {
            val position = audio.state.value.checkpointPositionMs ?: return
            val saved = capture(book, position) ?: return
            if (active()) progress.syncImmediate(saved.book, saved.currentTimeSec, saved.progressFraction)
        }
    }

    private suspend fun capture(book: Book, position: Long): PlayerProgressService.PersistedPlaybackProgress? {
        val state = audio.state.value
        val result = progress.persistPlayback(
            mediaId = state.mediaId, bookId = book.id, positionMs = position,
            durationMs = state.checkpointDurationMs, force = true,
        )
        return (result as? PlayerProgressService.SaveResult.Saved)?.progress
    }
}
