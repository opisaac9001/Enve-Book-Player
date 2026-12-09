package com.enve.app.ui.screens

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.profiles.DaggerProfileRuntimeComponent
import com.enve.app.profiles.ProfileResources
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.PendingBookMutationFailure
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.ReaderCheckpointIdentity
import com.enve.core.reader.ReaderEngineKind
import com.enve.engine.library.BookEditOutcome
import com.enve.hearth.MarkUnreadAction
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val BASELINE_ISO = "2026-12-01T10:00:00Z"
private const val CHANGED_ISO = "2026-12-05T10:00:00Z"

@RunWith(AndroidJUnit4::class)
class GrimmoryReadStatusTest {

    private class GrimmoryBackend {
        val server = MockWebServer()
        val online = AtomicBoolean(true)
        val writes = CopyOnWriteArrayList<Pair<String, String>>()
        val progress = ConcurrentHashMap<Long, Double>()

        @Volatile var lastReadTime: String? = BASELINE_ISO

        @Volatile var readStatus: String = "READ"

        @Volatile var primaryFile: String = """{"id":501,"bookType":"EPUB"}"""

        @Volatile var alternativeFormats: String = "[]"

        @Volatile var progressWriteLastReadTime: String? = null

        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (!online.get()) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
                    return when (request.requestUrl?.encodedPath) {
                        "/api/v1/books/42" -> MockResponse().setBody(detailBody())
                        "/api/v1/books/progress" -> {
                            val body = request.body.readUtf8()
                            val file = Json.parseToJsonElement(body).jsonObject.getValue("fileProgress").jsonObject
                            val percent = file.getValue("progressPercent").jsonPrimitive.double
                            progress[file.getValue("bookFileId").jsonPrimitive.long] = percent
                            if (percent > 0.1) readStatus = "READING"
                            progressWriteLastReadTime?.let { lastReadTime = it }
                            writes += checkNotNull(request.path) to body
                            MockResponse().setResponseCode(204)
                        }
                        "/api/v1/books/reset-progress", "/api/v1/books/status" -> {
                            val body = request.body.readUtf8()
                            if (request.requestUrl?.encodedPath == "/api/v1/books/status") {
                                readStatus = Json.parseToJsonElement(body)
                                    .jsonObject.getValue("status").jsonPrimitive.content
                            }
                            writes += checkNotNull(request.path) to body
                            MockResponse().setBody("[]")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
        }

        private fun detailBody(): String = buildString {
            append("""{"id":42,"title":"Fixture","readStatus":"$readStatus"""")
            lastReadTime?.let { append(""","lastReadTime":"$it"""") }
            append(""","epubProgress":{"percentage":${progress[501L] ?: 0.0}}""")
            append(""","primaryFile":$primaryFile,"alternativeFormats":$alternativeFormats}""")
        }
    }

    private fun runWithProfile(
        backend: GrimmoryBackend,
        block: suspend (ProfileRuntimeComponent, String) -> Unit,
    ): Unit = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resources = ProfileResources.open(context, UUID.randomUUID().toString())
        val component = DaggerProfileRuntimeComponent.factory().create(resources)
        val connectionId = UUID.randomUUID().toString()
        val tokenKey = CredentialVault.accessTokenKey(connectionId)
        try {
            backend.server.start()
            component.connections().upsert(ProviderConnection(
                connectionId, BookSource.GRIMMORY, "Fixture", backend.server.url("/").toString(), "fixture",
                urlScheme = UrlScheme.HTTP,
            ))
            component.vault().put(tokenKey, "fixture-token")
            component.serverSync().setEnabled(true)
            block(component, connectionId)
        } finally {
            component.vault().remove(tokenKey)
            resources.close()
            backend.server.close()
            resources.locations.filesDirectory.deleteRecursively()
            resources.locations.cacheDirectory.deleteRecursively()
            resources.locations.readerDatabaseFile.parentFile?.deleteRecursively()
        }
    }

    private fun soleFileBook(connectionId: String) = Book(
        "42", "Sole File", source = BookSource.GRIMMORY, connectionId = connectionId,
        mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB", readProgress = .7f,
        epubProgress = .7f, lastReadTime = Instant.parse(BASELINE_ISO).toEpochMilli(),
    )

    private fun ProfileRuntimeComponent.markUnreadAction() = MarkUnreadAction(
        library(), playback(), lastOpenedBookStore(), hearthDismissedShelfStore(),
    )

    private suspend fun ProfileRuntimeComponent.seedReaderCheckpoint(connectionId: String, sha: String): String {
        val key = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", "501", sha)
        epubBridgeCheckpointStore().beginSession(key, sha, "501", ReaderEngineKind.FOLIATE)
        return key
    }

    @Test
    fun mixedFormatBookKeepsTheResetLocalWithAClearReason() {
        val backend = GrimmoryBackend()
        backend.alternativeFormats = """[{"id":502,"bookType":"AUDIOBOOK"},{"id":503,"bookType":"PDF"}]"""
        backend.progress.putAll(mapOf(501L to 70.0, 502L to 45.0, 503L to 28.0))
        runWithProfile(backend) { component, connectionId ->
            val book = Book(
                "42", "Mixed Formats", source = BookSource.GRIMMORY, connectionId = connectionId,
                mediaType = AppMediaType.EBOOK, primaryFileType = "PDF", readProgress = .28f,
                epubProgress = .28f, epubLocator = """{"page":8}""",
            )
            val cache = component.bookCacheDao()
            cache.upsert(listOf(book.toCachedBook()))
            val edits = component.pendingBookMutations()

            component.markUnreadAction().invoke(book)

            assertTrue(backend.writes.isEmpty())
            assertEquals(mapOf(501L to 70.0, 502L to 45.0, 503L to 28.0), backend.progress)
            val held = edits.pending.value.single()
            assertEquals(PendingBookMutationFailure.REJECTED, held.failure)
            assertTrue(checkNotNull(held.failureReason).contains("multiple"))
            val local = checkNotNull(cache.getByCacheKey(book.uniqueKey))
            assertEquals(0f, local.readProgress, 0f)
            assertNull(local.epubLocator)
            assertEquals("UNREAD", local.serverReadStatus)

            assertEquals(BookEditOutcome.REJECTED, edits.retry(held))
            assertTrue(backend.writes.isEmpty())
        }
    }

    @Test
    fun offlineQueuedResetIsHeldWhenTheBookChangedRemotely() {
        val backend = GrimmoryBackend()
        backend.progress[501L] = 70.0
        runWithProfile(backend) { component, connectionId ->
            val book = soleFileBook(connectionId)
            component.bookCacheDao().upsert(listOf(book.toCachedBook()))
            component.seedReaderCheckpoint(connectionId, "aaa")
            component.aggregator().fetchEbookProgress(book).getOrThrow()
            val edits = component.pendingBookMutations()

            backend.online.set(false)
            assertTrue(component.library().setFinished(book, false))
            val queued = edits.pending.value.single()
            assertEquals("UNREAD", queued.value)
            assertEquals("501", queued.targetFileId)
            assertTrue(checkNotNull(queued.baselineRevision).contains(BASELINE_ISO))

            backend.progress[501L] = 80.0
            backend.online.set(true)

            assertEquals(BookEditOutcome.REJECTED, edits.retry(queued))
            assertTrue(backend.writes.isEmpty())
            assertEquals(80.0, backend.progress.getValue(501L), 0.0)
            val held = edits.pending.value.single()
            assertEquals(PendingBookMutationFailure.REJECTED, held.failure)
            assertTrue(checkNotNull(held.failureReason).contains("changed on Grimmory"))
        }
    }

    @Test
    fun sameDeviceReadingAfterAnOfflineResetSkipsTheZeroWrite() {
        val backend = GrimmoryBackend()
        backend.progress[501L] = 70.0
        backend.progressWriteLastReadTime = CHANGED_ISO
        runWithProfile(backend) { component, connectionId ->
            val book = soleFileBook(connectionId)
            val cache = component.bookCacheDao()
            cache.upsert(listOf(book.toCachedBook()))
            component.seedReaderCheckpoint(connectionId, "aaa")
            component.aggregator().fetchEbookProgress(book).getOrThrow()
            val edits = component.pendingBookMutations()

            backend.online.set(false)
            assertTrue(component.library().setFinished(book, false))
            val queued = edits.pending.value.single()
            val locator = """{"href":"chap1","type":"application/xhtml+xml","locations":{"totalProgression":0.375}}"""
            component.aggregator().stageGrimmoryReaderCheckpoint(book, .375f, locator, queued.createdAt + 1)

            backend.online.set(true)
            component.pendingProgressReplay().replay()
            assertEquals(listOf("/api/v1/books/progress"), backend.writes.map { it.first })
            assertEquals(37.5, backend.progress.getValue(501L), 0.0)
            assertEquals("READING", backend.readStatus)

            assertEquals(BookEditOutcome.SYNCED, edits.retry(queued))
            assertTrue(edits.pending.value.isEmpty())
            assertEquals(listOf("/api/v1/books/progress"), backend.writes.map { it.first })
            assertEquals(37.5, backend.progress.getValue(501L), 0.0)
            val local = checkNotNull(cache.getByCacheKey(book.uniqueKey))
            assertEquals(.375f, checkNotNull(local.epubProgress), 0f)
            assertEquals(locator, local.epubLocator)
        }
    }

    @Test
    fun missingTargetFileHoldsTheReplayedReset() {
        val backend = GrimmoryBackend()
        backend.progress[501L] = 70.0
        runWithProfile(backend) { component, connectionId ->
            val book = soleFileBook(connectionId)
            component.bookCacheDao().upsert(listOf(book.toCachedBook()))
            component.seedReaderCheckpoint(connectionId, "aaa")
            component.aggregator().fetchEbookProgress(book).getOrThrow()
            val edits = component.pendingBookMutations()

            backend.online.set(false)
            assertTrue(component.library().setFinished(book, false))
            val queued = edits.pending.value.single()

            backend.primaryFile = """{"id":601,"bookType":"EPUB"}"""
            backend.online.set(true)

            assertEquals(BookEditOutcome.REJECTED, edits.retry(queued))
            assertTrue(backend.writes.isEmpty())
            assertTrue(checkNotNull(edits.pending.value.single().failureReason).contains("changed on Grimmory"))
        }
    }

    @Test
    fun newCheckpointReplacesAFutureTimestampFromAnOlderBuild() {
        runWithProfile(GrimmoryBackend()) { component, connectionId ->
            val now = System.currentTimeMillis()
            val book = soleFileBook(connectionId).copy(lastReadTime = now + 120_000L)
            val cache = component.bookCacheDao()
            cache.upsert(listOf(book.toCachedBook()))

            component.aggregator().stageGrimmoryReaderCheckpoint(book, .4f, null, now)

            val cached = checkNotNull(cache.getByCacheKey(book.uniqueKey))
            assertEquals(now, cached.lastReadTime)
            assertEquals(.4f, checkNotNull(cached.epubProgress), 0f)
        }
    }

    @Test
    fun verifiedSingleFileResetClearsTheServerAndInvalidatesStaleCheckpoints() {
        val backend = GrimmoryBackend()
        backend.progress[501L] = 70.0
        runWithProfile(backend) { component, connectionId ->
            val now = System.currentTimeMillis()
            val book = soleFileBook(connectionId)
            val cache = component.bookCacheDao()
            cache.upsert(listOf(book.toCachedBook()))
            val store = component.epubBridgeCheckpointStore()
            val edits = component.pendingBookMutations()

            fun checkpoint(sha: String, epoch: Long, revision: Long, observedAt: Long) = EpubBridgeCheckpoint(
                publicationSha256 = sha, providerFileId = "501", revision = revision,
                writerEpoch = epoch, observedAt = observedAt, sourceEngine = ReaderEngineKind.FOLIATE,
            )

            val staleKey = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", "501", "aaa")
            val staleLease = store.beginSession(staleKey, "aaa", "501", ReaderEngineKind.FOLIATE)
            assertNotNull(store.commit(staleLease, checkpoint("aaa", staleLease.writerEpoch, 0L, now - 60_000L)))

            val newerKey = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", "501", "bbb")
            val newerLease = store.beginSession(newerKey, "bbb", "501", ReaderEngineKind.FOLIATE)
            assertNotNull(store.commit(newerLease, checkpoint("bbb", newerLease.writerEpoch, 0L, now + 120_000L)))

            val otherKey = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "77", "701", "ccc")
            val otherLease = store.beginSession(otherKey, "ccc", "701", ReaderEngineKind.FOLIATE)
            assertNotNull(store.commit(otherLease, checkpoint("ccc", otherLease.writerEpoch, 0L, now - 60_000L)))

            component.markUnreadAction().invoke(book)

            assertEquals(
                listOf("/api/v1/books/progress", "/api/v1/books/reset-progress?type=KOREADER", "/api/v1/books/status"),
                backend.writes.map { it.first },
            )
            assertEquals("[42]", backend.writes[1].second)
            assertEquals("UNREAD", backend.readStatus)
            assertEquals(0.0, backend.progress.getValue(501L), 0.0)
            assertTrue(edits.pending.value.isEmpty())

            val local = checkNotNull(cache.getByCacheKey(book.uniqueKey))
            assertEquals(0f, local.readProgress, 0f)
            assertNull(local.epubLocator)
            assertFalse(local.isFinished)
            assertEquals("UNREAD", local.serverReadStatus)

            assertEquals(0.0, checkNotNull(store.checkpoint(staleKey)?.totalProgression), 0.0)
            assertNotNull(store.checkpoint(newerKey))
            assertNotNull(store.checkpoint(otherKey))
            assertNull(store.commit(staleLease, checkpoint("aaa", staleLease.writerEpoch, 1L, now)))
            assertEquals(0.0, checkNotNull(store.beginSession(staleKey, "aaa", "501", ReaderEngineKind.FOLIATE)
                .checkpoint?.totalProgression), 0.0)
        }
    }
}
