package com.enve.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.reader.EnveReadingProgressStore
import com.enve.app.data.reader.EpubBridgeCheckpointStore
import com.enve.app.data.sync.AudiobookProgressPushService
import com.enve.app.data.sync.EnveHearthProgressStore
import com.enve.app.data.sync.RemoteRewindTracker
import com.enve.core.data.local.PendingProgressPush
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.AudiobookCheckpointOrder
import com.enve.core.data.sync.AudiobookProgressWriteCoordinator
import com.enve.core.data.sync.SupersededAudioProgress
import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderCheckpointIdentity
import com.enve.core.reader.ReaderEngineKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EnveProgressQueueTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), ReaderDatabase::class.java,
    ).build()
    private val checkpointStore = EpubBridgeCheckpointStore(db, ApplicationProvider.getApplicationContext<Context>())
    private val books = db.bookCacheDao()
    private val reading = EnveReadingProgressStore(db, checkpointStore)
    private val pending = db.pendingProgressPushDao()
    private val order = AudiobookCheckpointOrder()
    private val push = AudiobookProgressPushService(
        books, pending, RemoteRewindTracker(), AudiobookProgressWriteCoordinator(), order,
    )
    private val mixed = Book(
        "4", "Winter Atlas", source = BookSource.ENVE_LIBRARY, connectionId = "library",
        mediaType = AppMediaType.AUDIOBOOK, hasAudio = true, hasEbook = true,
        duration = 100, currentTime = 30, readProgress = .3f, lastReadTime = 200L,
        epubProgress = .42f, epubLocator = """{"observedAt":150,"providerFileId":"4"}""",
    )
    private val audio = PendingProgressPush("4", mixed.source.name, "library", "AUDIOBOOK", .3f, false, 200L)
    private val reset = SyncSnapshot(0f, positionMs = 0L, updatedAt = 300L, source = mixed.source.displayName)

    @Before fun seed() = runBlocking {
        books.upsert(listOf(mixed.toCachedBook()))
        pending.upsert(audio)
    }

    @After fun close() = db.close()

    private suspend fun conflict(snapshot: SyncSnapshot = reset, duringWrite: suspend () -> Unit = {}) {
        val result = push.push(mixed, 30L, .3f, acknowledgePending = false) { checkpoint, _, _ ->
            assertEquals(200L, checkpoint.lastReadTime)
            duringWrite()
            Result.failure(SupersededAudioProgress(snapshot))
        }
        assertTrue(result.exceptionOrNull() is SupersededAudioProgress)
    }

    @Test fun hearthClearsOnlyTheMatchingClosedEditionWithoutPendingReading() = runBlocking {
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { false }
        val row = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        val clear = SyncSnapshot(0f, updatedAt = 300L, isReset = true, source = mixed.source.displayName,
            locatorJson = """{"providerFileId":"4","observedAt":300}""")
        assertFalse(hearth.apply(row, clear.copy(locatorJson = """{"providerFileId":"9","observedAt":300}"""), order.newSequence()))
        assertFalse(hearth.apply(row, clear.copy(updatedAt = 100L), order.newSequence()))
        assertFalse(hearth.apply(row.copy(source = BookSource.BOOKORBIT.name), clear, order.newSequence()))
        val open = checkpointStore.holdReader(mixed.id, mixed.connectionId)
        assertFalse(hearth.apply(row, clear, order.newSequence()))
        open.close()
        val other = checkpointStore.holdReader(mixed.id, "elsewhere")
        reading.stage(mixed, .42f, mixed.epubLocator, 160L, queue = true)
        assertFalse(hearth.apply(row, clear, order.newSequence()))
        assertEquals(2, pending.getAll().size)
        reading.acknowledge(mixed, .42f, mixed.epubLocator, 160L)
        assertTrue(hearth.apply(row, clear, order.newSequence()))
        other.close()
        assertFalse(hearth.apply(row, clear, order.newSequence()))
        val saved = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        assertEquals(clear.locatorJson, saved.epubLocator)
        assertEquals(0f, requireNotNull(saved.epubProgress), 0f)
        assertEquals(30L, saved.currentTime)
        assertTrue(saved.inProgress)
        assertEquals(audio, pending.getAll().single())
    }

    @Test fun hearthAudioRequiresIdleUnchangedPlaybackAndNeverClearsTheTextAnchor() = runBlocking {
        var playing = true
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { playing }
        val row = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        val clear = reset.copy(isReset = true)
        assertFalse(hearth.apply(row, clear, order.newSequence()))
        playing = false
        assertFalse(hearth.apply(row, clear, order.newSequence()))
        pending.delete(mixed.id, mixed.source.name, "library")
        playing = true
        assertFalse(hearth.apply(row, clear, order.newSequence()))
        playing = false
        assertFalse(hearth.apply(row, clear.copy(updatedAt = 100L), order.newSequence()))
        assertTrue(hearth.apply(row, clear, order.newSequence()))
        val saved = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        assertEquals(0L, saved.currentTime)
        assertEquals(300L, saved.lastReadTime)
        assertEquals(mixed.epubLocator, saved.epubLocator)
        assertEquals(mixed.epubProgress, saved.epubProgress)
        assertTrue(saved.inProgress)
        assertFalse(hearth.apply(saved, clear, order.newSequence()))
    }

    @Test fun resettingBothFormatsRemovesOnlyThatAccountFromContinue() = runBlocking {
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { false }
        val other = mixed.copy(connectionId = "other")
        books.upsert(listOf(other.toCachedBook()))
        pending.delete(mixed.id, mixed.source.name, "library")
        val row = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        val sequence = order.newSequence()
        val text = SyncSnapshot(0f, updatedAt = 300L, isReset = true, source = mixed.source.displayName,
            locatorJson = """{"providerFileId":"4","observedAt":300}""")
        assertTrue(hearth.apply(row, text, sequence))
        assertTrue(hearth.apply(row, reset.copy(isReset = true), sequence))
        assertEquals(other.uniqueKey, books.observeInProgress().first().single().cacheKey)
        val saved = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        assertEquals(text.locatorJson, saved.epubLocator)
        assertEquals(0L, saved.currentTime)
        assertFalse(saved.inProgress)
    }

    @Test fun hearthCannotEraseAnInFlightCaptureOrNewerPage() = runBlocking {
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { false }
        val row = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        pending.delete(mixed.id, mixed.source.name, "library")
        val sequence = order.newSequence()
        order.capture(mixed.uniqueKey)
        assertFalse(hearth.apply(row, reset.copy(isReset = true), sequence))
        val next = """{"providerFileId":"4","observedAt":400,"page":11}"""
        reading.stage(mixed, .6f, next, 400L)
        val clear = SyncSnapshot(0f, updatedAt = 300L, isReset = true, source = mixed.source.displayName,
            locatorJson = """{"providerFileId":"4","observedAt":300}""")
        assertFalse(hearth.apply(row, clear, sequence))
        assertEquals(next, books.getByCacheKey(mixed.uniqueKey)?.epubLocator)
        assertEquals(30L, books.getByCacheKey(mixed.uniqueKey)?.currentTime)
    }

    @Test fun aNewerListeningRewindReopensACompletedTrackAndPreservesThePage() = runBlocking {
        pending.delete(mixed.id, mixed.source.name, "library")
        var playing = true
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { playing }
        val prior = mixed.toCachedBook().copy(currentTime = 100, readProgress = 1f, isFinished = true, serverReadStatus = "READ")
        books.replaceRows(listOf(prior))
        val replay = reset.copy(percentage = .16f, positionMs = 16_000L)
        assertFalse(hearth.apply(prior, replay, order.newSequence()))
        playing = false
        assertTrue(hearth.apply(prior, replay, order.newSequence()))
        val row = books.observeInProgress().first().single()
        assertEquals(16L, row.currentTime)
        assertEquals("READING", row.serverReadStatus)
        assertFalse(row.isFinished)
        assertEquals(mixed.epubLocator, row.epubLocator)
        assertFalse(hearth.apply(row, replay.copy(updatedAt = 299L), order.newSequence()))
    }

    @Test fun reopeningTheEbookKeepsTheFinishedAudiobookInPlace() = runBlocking {
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { false }
        val prior = mixed.toCachedBook().copy(currentTime = 100, readProgress = 1f, epubProgress = 1f,
            isFinished = true, inProgress = false, serverReadStatus = "READ")
        books.replaceRows(listOf(prior))
        val page = reset.copy(percentage = .16f, positionMs = null,
            locatorJson = """{"providerFileId":"4","observedAt":300,"page":7}""")
        assertTrue(hearth.apply(prior, page, order.newSequence()))
        val row = books.observeInProgress().first().single()
        assertEquals(100L, row.currentTime)
        assertEquals(200L, row.lastReadTime)
        assertEquals("READING", row.serverReadStatus)
        assertFalse(row.isFinished)
        assertEquals(page.locatorJson, row.epubLocator)
        assertEquals(audio, pending.getAll().single())
    }

    @Test fun mixedHearthBoundariesKeepOnlyTheOtherActiveFormatOnContinue() = runBlocking {
        pending.delete(mixed.id, mixed.source.name, "library")
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { false }
        val row = mixed.toCachedBook()
        for (fraction in listOf(0f, .0005f, .9999f, 1f)) {
            val finished = fraction > .999f
            val audioEdge = reset.copy(percentage = fraction, positionMs = (100_000 * fraction).toLong(), finished = finished)
            val textEdge = audioEdge.copy(positionMs = null,
                locatorJson = """{"providerFileId":"4","observedAt":300,"page":1}""")
            books.replaceRows(listOf(row))
            assertTrue(hearth.apply(row, audioEdge, order.newSequence()))
            val listened = books.observeInProgress().first().single()
            assertFalse(listened.isFinished)
            assertEquals(mixed.epubLocator, listened.epubLocator)
            assertEquals(fraction, listened.readProgress, 0f)
            assertEquals(300L, listened.lastReadTime)
            assertFalse(hearth.apply(listened, audioEdge, order.newSequence()))

            books.replaceRows(listOf(row))
            val sequence = order.newSequence()
            assertTrue(hearth.apply(row, textEdge, sequence))
            val read = books.observeInProgress().first().single()
            assertEquals(30L, read.currentTime)
            assertEquals(200L, read.lastReadTime)
            assertEquals(textEdge.locatorJson, read.epubLocator)
            assertEquals(fraction, requireNotNull(read.epubProgress), 0f)
            assertTrue(hearth.apply(row, audioEdge, sequence))
            val both = requireNotNull(books.getByCacheKey(row.cacheKey))
            assertEquals(fraction, both.readProgress, 0f)
            assertEquals(textEdge.locatorJson, both.epubLocator)
            assertFalse(both.inProgress)
            assertTrue(books.observeInProgress().first().isEmpty())
        }
    }

    @Test fun newerHearthStartReplacesAnOldCfiAfterTheReaderCloses() = runBlocking {
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { false }
        val key = ReaderCheckpointIdentity.key(mixed.source, mixed.connectionId, mixed.id, "4", "edition")
        val lease = checkpointStore.beginSession(key, "edition", "4", ReaderEngineKind.READIUM)
        val old = requireNotNull(checkpointStore.commit(lease, EpubBridgeCheckpoint(
            publicationSha256 = "edition", providerFileId = "4", observedAt = 250L,
            sourceEngine = ReaderEngineKind.FOLIATE, epubCfi = "epubcfi(/6/4!/4/2:1)", totalProgression = .5,
        )))
        reading.stage(mixed, .5f, EpubBridgeCheckpointCodec.encode(old), 250L)
        val row = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        val start = reset.copy(positionMs = null, locatorJson = """{"providerFileId":"4","observedAt":300}""")
        assertFalse(hearth.apply(row, start.copy(updatedAt = 250L), order.newSequence()))
        assertFalse(hearth.apply(row, start.copy(locatorJson = """{"providerFileId":"8","observedAt":300}"""), order.newSequence()))
        val reader = checkpointStore.holdReader(mixed.id, mixed.connectionId)
        checkpointStore.beginSession(key, "edition", "4", ReaderEngineKind.READIUM)
        assertFalse(hearth.apply(row, start, order.newSequence()))
        reader.close()
        assertTrue(hearth.apply(row, start, order.newSequence()))
        val saved = requireNotNull(checkpointStore.checkpoint(key))
        assertNull(saved.epubCfi)
        assertEquals(300L, saved.observedAt)
        assertEquals(audio, pending.getAll().single())
        assertEquals(30L, books.observeInProgress().first().single().currentTime)
    }

    @Test fun datedHearthEdgesCannotPassPendingOrNewerChanges() = runBlocking {
        val hearth = EnveHearthProgressStore(books, reading, checkpointStore, order) { false }
        val row = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        val start = reset.copy(positionMs = null, locatorJson = """{"providerFileId":"4","observedAt":300}""")
        reading.stage(mixed, .42f, mixed.epubLocator, 150L, queue = true)
        assertFalse(hearth.apply(row, start, order.newSequence()))
        assertFalse(hearth.apply(row, reset, order.newSequence()))
        assertEquals(2, pending.getAll().size)
        pending.delete(mixed.id, mixed.source.name, "library")
        assertFalse(hearth.apply(row, reset.copy(updatedAt = 200L), order.newSequence()))
        assertFalse(hearth.apply(row, reset.copy(updatedAt = 100L), order.newSequence()))
        assertFalse(hearth.apply(row, start.copy(updatedAt = 100L), order.newSequence()))
        assertEquals(mixed.epubLocator, books.getByCacheKey(row.cacheKey)?.epubLocator)
    }

    @Test fun confirmedResetRetiresOnlyAudioAndPreservesReading() = runBlocking {
        conflict()
        val saved = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        assertEquals(0L, saved.currentTime)
        assertEquals(0f, saved.readProgress, 0f)
        assertEquals(300L, saved.lastReadTime)
        assertEquals(mixed.epubProgress, saved.epubProgress)
        assertEquals(mixed.epubLocator, saved.epubLocator)
        assertTrue(saved.inProgress)
        assertTrue(pending.getAll().isEmpty())
    }

    @Test fun newerRemoteCaptureReplacesMatchingPendingAudio() = runBlocking {
        conflict(reset.copy(percentage = .65f, positionMs = 65_000L))
        val saved = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        assertEquals(65L, saved.currentTime)
        assertEquals(.65f, saved.readProgress, 0f)
        assertEquals(300L, saved.lastReadTime)
        assertEquals(mixed.epubLocator, saved.epubLocator)
        assertTrue(pending.getAll().isEmpty())
    }

    @Test fun changedQueueOrPlaybackCheckpointPreventsReconciliation() = runBlocking {
        val newer = audio.copy(percentage = .6f, createdAt = 400L)
        conflict { pending.upsert(newer) }
        assertEquals(newer, pending.getAll().single())
        assertEquals(30L, books.getByCacheKey(mixed.uniqueKey)?.currentTime)
        pending.upsert(audio)
        conflict { books.updateAudiobookProgress(mixed.uniqueKey, .6f, 60L, 400L) }
        assertEquals(60L, books.getByCacheKey(mixed.uniqueKey)?.currentTime)
        assertEquals(audio, pending.getAll().single())
    }

    @Test fun mixedAudioAndReadingRetireIndependentlyInEitherOrder() = runBlocking {
        val text = """{"providerFileId":"4","observedAt":250,"page":12}"""
        reading.stage(mixed, .55f, text, 260L, queue = true)
        val ebook = requireNotNull(pending.get("4", mixed.source.name, "library", "EBOOK"))
        assertEquals(260L, ebook.createdAt)
        assertEquals(audio, pending.get("4", mixed.source.name, "library", "AUDIOBOOK"))
        conflict()
        assertEquals(ebook, pending.getAll().single())
        assertEquals(text, books.getByCacheKey(mixed.uniqueKey)?.epubLocator)
        pending.upsert(audio)
        reading.acknowledge(mixed, .55f, text, 260L)
        assertEquals(audio, pending.getAll().single())
    }

    @Test fun siloReconcilesTheWinningPageWithoutRetiringANewerTurn() = runBlocking {
        val book = Book(
            "ebook:42", "Winter Atlas", source = BookSource.SILO, connectionId = "silo",
            mediaType = AppMediaType.EBOOK, hasEbook = true, lastReadTime = 1_000L,
        )
        books.upsert(listOf(book.toCachedBook()))
        val key = ReaderCheckpointIdentity.key(book.source, book.connectionId, book.id, "42", "edition")
        val session = checkpointStore.beginSession(key, "edition", "42", ReaderEngineKind.FOLIATE)
        val page = requireNotNull(checkpointStore.commit(session, EpubBridgeCheckpoint(
            publicationSha256 = "edition", providerFileId = "42", observedAt = 2_000L,
            sourceEngine = ReaderEngineKind.FOLIATE, epubCfi = "epubcfi(/6/6!/4/2:1)", totalProgression = .65,
        )))
        val submitted = EpubBridgeCheckpointCodec.encode(page)
        val cfi = "epubcfi(/6/2!/4/2:1)"
        val earlierPage = """{"href":"","type":"application/xhtml+xml","locations":{"cfi":"$cfi","enveSourceEngine":"foliate","totalProgression":0.25}}"""
        val winner = SyncSnapshot(.25f, locatorJson = earlierPage, epubCfi = cfi, source = book.source.displayName, updatedAt = 92_000L)
        val conflict = SupersededReadingProgress("42", winner)
        reading.stage(book, .65f, submitted, 2_000L, queue = true)
        val reopened = checkpointStore.beginSession(key, "edition", "42", ReaderEngineKind.FOLIATE)
        checkpointStore.holdReader(book.id, book.connectionId).use {
            reading.resolve(book, .65f, submitted, 2_000L, conflict)
            assertEquals(2_000L, pending.get(book.id, book.source.name, "silo", "EBOOK")?.createdAt)
        }
        reading.resolve(book, .65f, submitted, 2_000L, conflict)
        val saved = requireNotNull(books.getByCacheKey(book.uniqueKey))
        assertEquals(cfi, checkpointStore.checkpoint(key)?.epubCfi)
        assertEquals(92_000L, checkpointStore.checkpoint(key)?.observedAt)
        assertEquals(earlierPage, saved.epubLocator)
        assertEquals(.25f, saved.epubProgress)
        assertEquals(92_000L, saved.lastReadTime)
        assertNull(pending.get(book.id, book.source.name, "silo", "EBOOK"))

        val next = requireNotNull(checkpointStore.commit(reopened, page.copy(observedAt = 93_000L)))
        val latest = EpubBridgeCheckpointCodec.encode(next)
        reading.stage(book, .65f, latest, 93_000L, queue = true)
        reading.resolve(book, .65f, submitted, 2_000L, conflict)
        assertEquals(latest, books.getByCacheKey(book.uniqueKey)?.epubLocator)
        assertEquals(next, checkpointStore.checkpoint(key))
        assertEquals(93_000L, pending.get(book.id, book.source.name, "silo", "EBOOK")?.createdAt)
        reading.acknowledge(book, .65f, latest, 93_000L)
        assertEquals(audio, pending.getAll().single())
    }

    @Test fun lateReadingReplyAndOlderResetCannotRetireTheNewPage() = runBlocking {
        val page = """{"providerFileId":"4","observedAt":250,"page":12}"""
        val next = """{"providerFileId":"4","observedAt":350,"page":14}"""
        val clear = SyncSnapshot(0f, source = mixed.source.displayName, updatedAt = 300L, isReset = true,
            locatorJson = """{"providerFileId":"4","observedAt":300}""")
        reading.stage(mixed, .55f, page, 260L, queue = true)
        reading.stage(mixed, .65f, next, 360L, queue = true)
        reading.acknowledge(mixed, .55f, page, 260L)
        reading.resolve(mixed, .55f, page, 260L, SupersededReadingProgress("4", clear))
        assertFalse(reading.applyReset(mixed, clear))
        assertEquals(next, books.getByCacheKey(mixed.uniqueKey)?.epubLocator)
        assertEquals(360L, pending.get("4", mixed.source.name, "library", "EBOOK")?.createdAt)
        val later = clear.copy(updatedAt = 400L, locatorJson = """{"providerFileId":"4","observedAt":400}""")
        assertFalse(reading.applyReset(mixed, later.copy(locatorJson = """{"providerFileId":"8","observedAt":400}""")))
        assertTrue(reading.applyReset(mixed, later))
        assertEquals(audio, pending.getAll().single())
        val saved = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        assertEquals(30L, saved.currentTime)
        assertEquals(later.locatorJson, saved.epubLocator)
        assertEquals(0f, requireNotNull(saved.epubProgress), 0f)
    }

    @Test fun pulledAudioResetRequiresAnUnchangedCheckpointWithoutPendingPlayback() = runBlocking {
        val expected = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        val clear = reset.copy(isReset = true)
        assertFalse(books.resolveEnveAudioConflict(expected, null, clear))
        assertEquals(audio, pending.getAll().single())
        pending.delete(audio.bookId, audio.source, audio.connectionKey)
        assertFalse(books.resolveEnveAudioConflict(expected, null, clear.copy(updatedAt = 199L)))
        val locator = """{"providerFileId":"4","page":12,"observedAt":350}"""
        reading.stage(mixed, .55f, locator, 360L, queue = true)
        val current = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        assertTrue(books.resolveEnveAudioConflict(current, null, clear))
        val saved = requireNotNull(books.getByCacheKey(mixed.uniqueKey))
        assertEquals(0L, saved.currentTime)
        assertEquals(300L, saved.lastReadTime)
        assertEquals(locator, saved.epubLocator)
        assertTrue(saved.inProgress)
        assertEquals("EBOOK", pending.getAll().single().mediaType)
    }

    @Test fun anOfflineReopenWithoutAPageTurnDoesNotBlockAnEpubReset() = runBlocking {
        val key = ReaderCheckpointIdentity.key(mixed.source, mixed.connectionId, mixed.id, "4", "edition")
        val original = checkpointStore.beginSession(key, "edition", "4", ReaderEngineKind.READIUM)
        val page = requireNotNull(checkpointStore.commit(original, EpubBridgeCheckpoint(
            publicationSha256 = "edition", providerFileId = "4", observedAt = 220L,
            sourceEngine = ReaderEngineKind.FOLIATE, epubCfi = "epubcfi(/6/4!/4/2:1)", totalProgression = .52,
        )))
        reading.stage(mixed, .52f, EpubBridgeCheckpointCodec.encode(page), 230L, queue = true)
        val reopened = checkpointStore.beginSession(key, "edition", "4", ReaderEngineKind.READIUM)
        val clear = SyncSnapshot(0f, source = mixed.source.displayName, isReset = true, updatedAt = 300L,
            locatorJson = """{"providerFileId":"4","observedAt":300}""")
        assertTrue(reading.applyReset(mixed, clear))
        val resolved = requireNotNull(checkpointStore.checkpoint(key))
        assertNull(resolved.epubCfi)
        assertEquals(300L, resolved.observedAt)
        assertEquals(reopened.writerEpoch, resolved.writerEpoch)
        assertEquals(page.revision, resolved.revision)
        assertEquals(audio, pending.getAll().single())
        val newer = requireNotNull(checkpointStore.commit(reopened, page.copy(observedAt = 420L)))
        reading.stage(mixed, .52f, EpubBridgeCheckpointCodec.encode(newer), 430L, queue = true)
        val nextSession = checkpointStore.beginSession(key, "edition", "4", ReaderEngineKind.READIUM)
        val turned = requireNotNull(checkpointStore.commit(nextSession, newer.copy(
            observedAt = 620L, epubCfi = "epubcfi(/6/4!/4/2:9)", totalProgression = .62,
        )))
        assertFalse(reading.applyReset(mixed, clear.copy(updatedAt = 510L,
            locatorJson = """{"providerFileId":"4","observedAt":510}""")))
        assertEquals(turned, checkpointStore.checkpoint(key))
        assertEquals(430L, pending.get("4", mixed.source.name, "library", "EBOOK")?.createdAt)
    }

    @Test fun aPlaybackCaptureWaitingForRoomTakesPriority() = runBlocking {
        conflict { order.capture(mixed.uniqueKey) }
        assertEquals(30L, books.getByCacheKey(mixed.uniqueKey)?.currentTime)
        assertEquals(audio, pending.getAll().single())
    }
}
