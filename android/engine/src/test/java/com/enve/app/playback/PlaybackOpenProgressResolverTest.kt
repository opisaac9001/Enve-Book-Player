package com.enve.app.playback

import com.enve.app.data.sync.SyncCoordinator
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.CachedBook
import com.enve.core.data.local.PendingProgressPush
import com.enve.core.data.local.PendingProgressPushDao
import com.enve.core.data.local.toBook
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.AudiobookCheckpointOrder
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.sync.AudiobookProgressBaselineStore
import com.enve.core.data.sync.AudiobookProgressConflict
import com.enve.core.data.sync.AudiobookProgressPoint
import com.enve.core.data.sync.AudiobookProgressKey
import kotlin.io.path.createTempDirectory
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackOpenProgressResolverTest {
    private val order = AudiobookCheckpointOrder()
    private val book = Book(id = "a", title = "Audio", source = BookSource.AUDIOBOOKSHELF,
        connectionId = "one", mediaType = AppMediaType.AUDIOBOOK, duration = 1000L,
        currentTime = 120L, readProgress = 0.12f, lastReadTime = 1000L)
    private var stored = book.toCachedBook()
    private var dirty: PendingProgressPush? = null
    private var firstRead = true
    private var afterFirstCacheRead: () -> Unit = {}
    private var beforePendingRead: () -> Unit = {}
    private var remoteWrites = 0
    private var pulls = 0
    private val resolutions = mutableListOf<Boolean>()
    private var pull: suspend () -> SyncCoordinator.OpenSyncResult = { conflict() }
    private val cache = Proxy.newProxyInstance(BookCacheDao::class.java.classLoader,
        arrayOf(BookCacheDao::class.java)) { _, method, args ->
        val values = checkNotNull(args)
        when (method.name) {
            "getByCacheKey" -> {
                assertEquals(book.uniqueKey, values[0])
                val read = stored
                if (firstRead) { firstRead = false; afterFirstCacheRead() }
                read
            }
            "acceptListeningPosition" -> {
                if (stored != values[0] || dirty != values[1]) false else {
                    stored = stored.copy(currentTime = values[2] as Long, readProgress = values[3] as Float)
                    dirty = null
                    true
                }
            }
            "resolveEnveAudioConflict" -> {
                val snapshot = values[2] as SyncSnapshot
                assertEquals(null, values[1])
                assertTrue(snapshot.isReset)
                if (stored == values[0] && dirty == null) {
                    stored = stored.copy(readProgress = 0f, currentTime = 0L, lastReadTime = requireNotNull(snapshot.updatedAt))
                    true
                } else false
            }
            "updateAudiobookProgressIfUnchanged" -> {
                remoteWrites++
                val expected = values[0] as CachedBook
                if (stored == expected && dirty == null) {
                    stored = stored.copy(readProgress = values[1] as Float,
                        currentTime = values[2] as Long, lastReadTime = values[3] as Long)
                    1
                } else 0
            }
            else -> error("Unexpected cache method: ${method.name}")
        }
    } as BookCacheDao
    private val pending = Proxy.newProxyInstance(PendingProgressPushDao::class.java.classLoader,
        arrayOf(PendingProgressPushDao::class.java)) { _, method, args ->
        check(method.name == "get")
        assertEquals(book.id, checkNotNull(args)[0])
        beforePendingRead()
        dirty
    } as PendingProgressPushDao
    private val folder = createTempDirectory().toFile()
    private val baselines = AudiobookProgressBaselineStore(
        ProfileStorageLocations.forProfile(DEFAULT_ADULT_PROFILE_ID, folder, folder, folder),
    )
    private var recheck = SyncSnapshot(.25f, positionMs = 250000L, updatedAt = 3000L, source = "test")
    private val resolver = PlaybackOpenProgressResolver(cache, pending, order,
        { _, _, _ -> pulls++; pull() }, { true }, { true }, { _, _, remote -> resolutions += remote }, baselines, { Result.success(recheck) })
    private val writer = PlaybackCheckpointWriter(order) { point ->
        stored = stored.copy(currentTime = point.positionMs / 1000L,
            readProgress = point.positionMs / 1_000_000f, lastReadTime = point.capturedAtMs)
        PlayerProgressService.PersistedPlaybackProgress(stored.toBook(), stored.currentTime, stored.readProgress)
    }
    private val buffer = PlaybackCheckpointBuffer()

    private fun captureZero() = buffer.retain(PlayerProgressService.Checkpoint(book.uniqueKey,
        "book:${book.uniqueKey}", book.id, 0L, 1_000_000L, 2000L, 2000L, order.capture(book.uniqueKey)))

    private fun conflict() = SyncCoordinator.OpenSyncResult.Conflict(
        SyncCoordinator.ProgressOption(0.12f, 1000L, null, 120_000L),
        SyncCoordinator.ProgressOption(0.25f, 3000L, null, 250_000L), "test",
    )

    private fun remote() = SyncCoordinator.OpenSyncResult.Apply(
        SyncSnapshot(percentage = 0.25f, updatedAt = 3000L, positionMs = 250_000L, source = "test"), true,
    )

    @Test
    fun sentenceHandoffPreservesMillisecondsAndBypassesResume() {
        assertEquals(123_987L, playbackStartMs(123_987L) { error("Should not pull") })
        assertEquals(0L, playbackStartMs(0L) { error("Should not pull") })
        assertEquals(120_000L, playbackStartMs(null) { 120L })
    }

    @Test
    fun stalledStreamCheckUsesLatestCheckpointWithoutWritingRemoteProgress() = runBlocking {
        pull = {
            stored = stored.copy(currentTime = 137L)
            awaitCancellation()
        }
        assertEquals(137L, withTimeout(2_800) { resolver.resolveStartSeconds(book) })
        assertEquals(0, remoteWrites)
        assertTrue(resolutions.isEmpty())
    }

    @Test
    fun percentageOnlyResumeUsesCachedDurationWhenShelfHasNone() = runBlocking {
        pull = { SyncCoordinator.OpenSyncResult.Apply(
            SyncSnapshot(percentage = .25f, updatedAt = 3000L, source = "test"), true,
        ) }
        assertEquals(250L, resolver.resolveStartSeconds(book.copy(duration = 0)))
        assertEquals(250L, stored.currentTime)
    }

    @Test
    fun downloadedBookOpensAtLatestLocalPositionWhenServerStalls() = runBlocking {
        pull = {
            stored = stored.copy(currentTime = 130L)
            awaitCancellation()
        }
        assertEquals(130L, withTimeout(3_000) {
            resolver.resolveStartSeconds(book, hasLocalAudio = true)
        })
        assertEquals(0, remoteWrites)
    }

    @Test
    fun downloadedBookUsesNewerServerPositionWhenItResponds() = runBlocking {
        pull = { remote() }
        assertEquals(250L, resolver.resolveStartSeconds(book, hasLocalAudio = true))
        assertEquals(250L, stored.currentTime)
    }

    @Test
    fun datedNativeResetUsesServerTimeAndYieldsToPlaybackQueuedDuringThePull() = runBlocking {
        val native = book.copy(source = BookSource.ENVE_LIBRARY, hasEbook = true, epubProgress = .42f)
        val cleared = SyncCoordinator.OpenSyncResult.Apply(
            SyncSnapshot(0f, positionMs = 0L, source = native.source.displayName, updatedAt = 3000L, isReset = true), true,
        )
        stored = native.toCachedBook()
        pull = { cleared }
        assertEquals(0L, resolver.resolveStartSeconds(native, hasLocalAudio = true))
        assertEquals(3000L, stored.lastReadTime)
        assertEquals(.42f, requireNotNull(stored.epubProgress), 0f)
        stored = native.toCachedBook()
        pull = {
            dirty = PendingProgressPush(native.id, native.source.name, "one", "AUDIOBOOK", .12f, false, 4000L)
            cleared
        }
        assertEquals(120L, resolver.resolveStartSeconds(native))
        assertEquals(1000L, stored.lastReadTime)
        assertEquals(0, remoteWrites)
    }

    @Test
    fun pausedSessionPullsNewServerPositionWithItsConnectionScope() = runBlocking {
        pull = {
            assertEquals("one", com.enve.core.data.remote.ConnectionScope.getConnectionId())
            remote()
        }
        assertEquals(250_000L, resolver.resolveResumePositionMs(book, PlaybackState(currentPositionMs = 120_000L)))
        assertEquals(250L, stored.currentTime)
        assertEquals(1, pulls)
    }

    @Test
    fun playingOrBufferingSessionDoesNotPullOrSeek() = runBlocking {
        assertEquals(null, resolver.resolveResumePositionMs(book, PlaybackState(isPlaying = true)))
        assertEquals(null, resolver.resolveResumePositionMs(book, PlaybackState(isBuffering = true)))
        assertEquals(0, pulls)
    }

    @Test
    fun pausedSessionKeepsPendingLocalCheckpoint() = runBlocking {
        dirty = PendingProgressPush(book.id, book.source.name, book.connectionId.orEmpty(),
            AppMediaType.AUDIOBOOK.name, 0.12f, false, 2000L)
        assertEquals(120_000L, resolver.resolveResumePositionMs(book, PlaybackState(currentPositionMs = 90_000L)))
        assertEquals(0, pulls)
    }

    @Test
    fun pendingZeroCommittedBetweenCacheAndPendingQueriesReturnsCurrentZero() = runBlocking {
        beforePendingRead = {
            stored = stored.copy(currentTime = 0L, readProgress = 0f, lastReadTime = 2000L)
            dirty = PendingProgressPush(book.id, book.source.name, book.connectionId.orEmpty(),
                AppMediaType.AUDIOBOOK.name, 0f, false, 2000L)
        }
        assertEquals(0L, resolver.resolveStartSeconds(book))
        assertEquals(0, pulls)
        assertEquals(0, remoteWrites)
    }

    @Test
    fun remoteSubmissionBeforeBlockedZeroCannotGainOrderWhenContinuationResumes() = runBlocking {
        withPrompt { dispatcher, result ->
            resolver.resolveConflict(PlaybackProgressConflictChoice.REMOTE)
            val zero = captureZero()
            dispatcher.until { result.isCompleted }
            assertEquals(120L, result.await())
            assertEquals(0, remoteWrites)
            assertTrue(resolutions.isEmpty())
            assertEquals(listOf(zero), buffer.pendingSnapshots())
            assertTrue(buffer.persistCaptured(zero) { writer.persist(it, true) } is PlayerProgressService.SaveResult.Saved)
            assertEquals(0L, stored.currentTime)
            assertTrue(buffer.pendingSnapshots().isEmpty())
        }
    }

    @Test
    fun remoteSubmissionCanReplaceCaptureThatPrecedesSubmission() = runBlocking {
        withPrompt { dispatcher, result ->
            val oldZero = captureZero()
            resolver.resolveConflict(PlaybackProgressConflictChoice.REMOTE)
            dispatcher.until { result.isCompleted }
            assertEquals(250L, result.await())
            assertEquals(250L, stored.currentTime)
            assertEquals(listOf(true), resolutions)
            assertEquals(PlayerProgressService.SaveResult.Superseded,
                buffer.persistCaptured(oldZero) { writer.persist(it, true) })
        }
    }

    @Test
    fun remoteSubmissionCannotReplaceZeroSavedBeforeItsContinuationRuns() = runBlocking {
        withPrompt { dispatcher, result ->
            resolver.resolveConflict(PlaybackProgressConflictChoice.REMOTE)
            assertTrue(writer.persist(captureZero(), true) is PlayerProgressService.SaveResult.Saved)
            dispatcher.until { result.isCompleted }
            assertEquals(0L, result.await())
            assertEquals(0, remoteWrites)
            assertEquals(0L, stored.currentTime)
        }
    }

    @Test
    fun automaticPullThroughFullResolverYieldsToCapturedUnsavedZero() = runBlocking {
        val response = kotlinx.coroutines.CompletableDeferred<Unit>()
        val requested = kotlinx.coroutines.CompletableDeferred<Unit>()
        pull = { requested.complete(Unit); response.await(); remote() }
        val opening = async(start = CoroutineStart.UNDISPATCHED) { resolver.resolveStartSeconds(book) }
        requested.await()
        val zero = captureZero()
        response.complete(Unit)
        assertEquals(120L, opening.await())
        assertEquals(0, remoteWrites)
        assertTrue(buffer.persistCaptured(zero) { writer.persist(it, true) } is PlayerProgressService.SaveResult.Saved)
        assertEquals(0L, stored.currentTime)
    }

    @Test
    fun localWriterCannotCommitInsideCoherentResolverRead() = runBlocking {
        var local: Deferred<PlayerProgressService.SaveResult>? = null
        afterFirstCacheRead = {
            val zero = captureZero()
            local = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { writer.persist(zero, true) }
        }
        beforePendingRead = {
            if (stored.currentTime == 120L) assertFalse(checkNotNull(local).isCompleted)
        }
        pull = { assertTrue(checkNotNull(local).await() is PlayerProgressService.SaveResult.Saved); remote() }
        assertEquals(0L, resolver.resolveStartSeconds(book))
        assertEquals(0L, stored.currentTime)
        assertEquals(0, remoteWrites)
    }

    @Test fun unresolvedOfflineMovesSurviveLaterAndRemoteChoiceClearsOnlyTheMatchingWrite() = runBlocking {
        val key = AudiobookProgressKey.of(book)
        dirty = PendingProgressPush(book.id, book.source.name, "one", "AUDIOBOOK", .12f, false, 1000L)
        val conflict = AudiobookProgressConflict(AudiobookProgressPoint(120.0, .12f),
            AudiobookProgressPoint(250.0, .25f), 3000L, "test", 4000L)
        baselines.recordConflict(key, conflict)
        withPrompt { dispatcher, result ->
            resolver.resolveConflict(PlaybackProgressConflictChoice.LATER)
            dispatcher.until { result.isCompleted }
            assertEquals(120L, result.await())
            assertEquals(conflict, baselines.conflict(key))
        }
        withPrompt { dispatcher, result ->
            resolver.resolveConflict(PlaybackProgressConflictChoice.REMOTE)
            dispatcher.until { result.isCompleted }
            assertEquals(250L, result.await())
            assertEquals(null, dirty)
            assertEquals(null, baselines.conflict(key))
        }
    }

    @Test fun secondRemoteMoveRequiresANewDecision() = runBlocking {
        val key = AudiobookProgressKey.of(book)
        baselines.recordConflict(key, AudiobookProgressConflict(AudiobookProgressPoint(120.0, .12f),
            AudiobookProgressPoint(250.0, .25f), 3000L, "test", 4000L))
        recheck = recheck.copy(positionMs = 300000L, percentage = .3f)
        withPrompt { dispatcher, result ->
            resolver.resolveConflict(PlaybackProgressConflictChoice.LOCAL)
            dispatcher.until { result.isCompleted }
            assertEquals(120L, result.await())
            assertEquals(300.0, baselines.conflict(key)?.remote?.positionSec)
        }
        withPrompt { dispatcher, result ->
            resolver.resolveConflict(PlaybackProgressConflictChoice.LOCAL)
            dispatcher.until { result.isCompleted }
            assertEquals(120L, result.await())
            assertEquals(null, baselines.conflict(key))
        }
    }

    private suspend fun CoroutineScope.withPrompt(block: suspend (QueuedDispatcher, Deferred<Long>) -> Unit) {
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { resolver.pendingConflict.collect {} }
        val dispatcher = QueuedDispatcher()
        val result = async(dispatcher, start = CoroutineStart.UNDISPATCHED) { resolver.resolveStartSeconds(book) }
        try {
            dispatcher.until { resolver.pendingConflict.value != null }
            assertFalse(result.isCompleted)
            block(dispatcher, result)
        } finally {
            observer.cancelAndJoin()
            if (!result.isCompleted) { result.cancel(); dispatcher.drain() }
        }
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queue = ConcurrentLinkedQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
        fun drain() { while (true) (queue.poll() ?: return).run() }
        suspend fun until(condition: () -> Boolean) = withTimeout(5000L) {
            while (!condition()) { drain(); delay(1L) }
        }
    }
}
