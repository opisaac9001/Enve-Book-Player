package com.enve.app.ui.screens

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.reader.EpubBridgeCheckpointStore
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
import com.enve.engine.library.SavedBookList
import com.enve.hearth.MarkUnreadAction
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val BASELINE_ISO = "2026-12-01T10:00:00Z"

@RunWith(AndroidJUnit4::class)
class GrimmoryReadStatusTest {

    private class GrimmoryBackend {
        val server = MockWebServer()
        val writes = CopyOnWriteArrayList<String>()
        val progress = ConcurrentHashMap<Long, Double>()

        @Volatile var lastReadTime: String? = BASELINE_ISO

        @Volatile var readStatus: String = "READ"

        @Volatile var alternativeFormats: String = "[]"

        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    when (request.requestUrl?.encodedPath) {
                        "/api/v1/shelves" -> MockResponse().setBody("""[{"id":1,"name":"Favorites"}]""")
                        "/api/v1/shelves/1/books" -> MockResponse().setBody("[]")
                        "/api/v1/books/shelves" -> {
                            writes += checkNotNull(request.path)
                            MockResponse().setResponseCode(204)
                        }
                        "/api/v1/books/42" -> MockResponse().setBody(detailBody())
                        "/api/v1/books/progress" -> {
                            val body = request.body.readUtf8()
                            val file = Json.parseToJsonElement(body).jsonObject.getValue("fileProgress").jsonObject
                            progress[file.getValue("bookFileId").jsonPrimitive.long] =
                                file.getValue("progressPercent").jsonPrimitive.double
                            writes += checkNotNull(request.path)
                            MockResponse().setResponseCode(204)
                        }
                        "/api/v1/books/status", "/api/v1/books/reset-progress" -> {
                            writes += checkNotNull(request.path)
                            MockResponse().setBody("[]")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
            }
        }

        private fun detailBody(): String = buildString {
            append("""{"id":42,"title":"Fixture","readStatus":"$readStatus"""")
            lastReadTime?.let { append(""","lastReadTime":"$it"""") }
            append(""","epubProgress":{"percentage":${progress[501L] ?: 0.0}}""")
            append(""","primaryFile":{"id":501,"bookType":"EPUB"},"alternativeFormats":$alternativeFormats}""")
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

    @Test
    fun unconfirmedFavoriteIsRevertedWithoutRepeatedWrites() {
        val backend = GrimmoryBackend()
        runWithProfile(backend) { component, connectionId ->
            val book = soleFileBook(connectionId)
            component.bookCacheDao().upsert(listOf(book.toCachedBook()))
            val saved = component.savedBooks()
            saved.toggle(book, SavedBookList.FAVORITES)
            assertFalse(saved.contains(book, SavedBookList.FAVORITES))
            assertTrue(book.uniqueKey in saved.syncErrors.value)
            saved.refresh()
            assertEquals(listOf("/api/v1/books/shelves"), backend.writes.toList())
        }
    }

    @Test
    fun resetOnlyClearsOlderCheckpointsForTheSelectedFileAfterClockRollback() {
        val backend = GrimmoryBackend()
        backend.progress[501L] = 70.0
        runWithProfile(backend) { component, connectionId ->
            val now = System.currentTimeMillis()
            val book = soleFileBook(connectionId).copy(epubLocator = "invalid", lastReadTime = now + 60_000L)
            val cache = component.bookCacheDao()
            cache.upsert(listOf(book.toCachedBook()))
            val store = component.epubBridgeCheckpointStore()
            val edits = component.pendingBookMutations()

            fun checkpoint(sha: String, fileId: String?, epoch: Long, revision: Long, observedAt: Long) =
                EpubBridgeCheckpoint(
                    publicationSha256 = sha, providerFileId = fileId, revision = revision,
                    writerEpoch = epoch, observedAt = observedAt, sourceEngine = ReaderEngineKind.FOLIATE,
                )

            val prefix = ReaderCheckpointIdentity.bookPrefix(BookSource.GRIMMORY, connectionId, "42")
            val alternateKey = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", "601", "eee")
            val alternateLease = store.beginSession(alternateKey, "eee", "601", ReaderEngineKind.FOLIATE, prefix)
            val alternate = checkpoint("eee", "601", alternateLease.writerEpoch, 0L, now - 60_000L)
            val saved = checkNotNull(store.commit(alternateLease, alternate.copy(totalProgression = .45)))

            val staleKey = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", "501", "aaa")
            val staleLease = store.beginSession(staleKey, "aaa", "501", ReaderEngineKind.FOLIATE, prefix)
            assertNotNull(store.commit(staleLease, checkpoint("aaa", "501", staleLease.writerEpoch, 0L, now + 60_000L)))

            val unknownKey = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", null, "ddd")
            val unknownLease = store.beginSession(unknownKey, "ddd", null, ReaderEngineKind.FOLIATE)
            assertNotNull(store.commit(unknownLease, checkpoint("ddd", null, unknownLease.writerEpoch, 0L, now - 30_000L)))

            val newerKey = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", "501", "bbb")
            val newerLease = store.beginSession(newerKey, "bbb", "501", ReaderEngineKind.FOLIATE)
            val newer = checkpoint("bbb", "501", newerLease.writerEpoch, 0L, now + 120_000L)
            val savedNewer = checkNotNull(store.commit(newerLease, newer.copy(totalProgression = .6)))

            val otherKey = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "77", "701", "ccc")
            val otherLease = store.beginSession(otherKey, "ccc", "701", ReaderEngineKind.FOLIATE)
            assertNotNull(store.commit(otherLease, checkpoint("ccc", "701", otherLease.writerEpoch, 0L, now - 60_000L)))

            component.markUnreadAction().invoke(book)

            assertTrue(backend.writes.isEmpty())
            assertEquals(70.0, backend.progress.getValue(501L), 0.0)
            val kept = edits.pending.value.single()
            assertEquals("UNREAD", kept.value)
            assertEquals(PendingBookMutationFailure.LOCAL_ONLY, kept.failure)
            assertTrue(checkNotNull(kept.failureReason).contains("this device only"))

            val local = checkNotNull(cache.getByCacheKey(book.uniqueKey))
            assertEquals(kept.createdAt, local.lastReadTime)
            assertEquals(0, cache.updateUnifiedProgress(book.id, connectionId, .7f, 0L, null, now - 1, now))
            assertEquals(0, cache.updateUnifiedProgress(book.id, connectionId, .7f, 0L, null, now + 50_000L, kept.createdAt + 1))
            assertEquals(1, cache.updateUnifiedProgress(book.id, connectionId, .1f, 0L, null, kept.createdAt + 1, kept.createdAt + 2))
            assertEquals("READING", checkNotNull(cache.getByCacheKey(book.uniqueKey)).serverReadStatus)
            assertEquals(0f, local.readProgress, 0f)
            assertNull(local.epubLocator)
            assertFalse(local.isFinished)
            assertEquals("UNREAD", local.serverReadStatus)

            assertEquals(0.0, checkNotNull(store.checkpoint(staleKey)?.totalProgression), 0.0)
            assertEquals(0.0, checkNotNull(store.checkpoint(unknownKey)?.totalProgression), 0.0)
            assertEquals(saved, store.checkpoint(alternateKey))
            assertEquals(savedNewer, store.checkpoint(newerKey))
            assertNotNull(store.checkpoint(otherKey))
            assertNull(store.commit(staleLease, checkpoint("aaa", "501", staleLease.writerEpoch, 1L, now)))

            assertEquals(BookEditOutcome.LOCAL_ONLY, edits.retry(kept))
            assertTrue(backend.writes.isEmpty())
        }
    }

    @Test
    fun openingAnotherEditionFinishesInterruptedResetForKnownFile(): Unit = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resources = ProfileResources.open(context, UUID.randomUUID().toString())
        try {
            val prefix = ReaderCheckpointIdentity.bookPrefix(BookSource.GRIMMORY, "conn", "42")
            val selected = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, "conn", "42", "501", "abc")
            val other = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, "conn", "42", "502", "xyz")
            val store = EpubBridgeCheckpointStore(resources.database, resources.profilePreferences)
            val lease = store.beginSession(selected, "abc", "501", ReaderEngineKind.READIUM, prefix)
            val checkpoint = EpubBridgeCheckpoint(
                publicationSha256 = "abc", providerFileId = "501", revision = 0L, writerEpoch = lease.writerEpoch,
                observedAt = 100L, sourceEngine = ReaderEngineKind.READIUM, totalProgression = .7,
            )
            assertNotNull(store.commit(lease, checkpoint))
            resources.profilePreferences.enve.edit {
                it[longPreferencesKey("grimmory.reader.reset.$prefix")] = 200L
            }
            val reopened = EpubBridgeCheckpointStore(resources.database, resources.profilePreferences)
            reopened.beginSession(other, "xyz", "502", ReaderEngineKind.READIUM, prefix)
            assertEquals(0.0, checkNotNull(reopened.checkpoint(selected)?.totalProgression), 0.0)
        } finally {
            resources.close()
            resources.locations.filesDirectory.deleteRecursively()
            resources.locations.cacheDirectory.deleteRecursively()
            resources.locations.readerDatabaseFile.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun unknownFileFromOlderInstallResetsOnlyTheFirstFileOpened() {
        runWithProfile(GrimmoryBackend()) { component, connectionId ->
            val store = component.epubBridgeCheckpointStore()
            val prefix = ReaderCheckpointIdentity.bookPrefix(BookSource.GRIMMORY, connectionId, "42")
            val engine = ReaderEngineKind.FOLIATE
            fun key(id: String) = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", id, "abc")
            for (id in listOf("501", "601")) {
                val lease = store.beginSession(key(id), "abc", id, engine)
                val saved = EpubBridgeCheckpoint(
                    publicationSha256 = "abc", providerFileId = id, revision = 0L, writerEpoch = lease.writerEpoch,
                    observedAt = 100L, sourceEngine = engine, totalProgression = .6,
                )
                assertNotNull(store.commit(lease, saved))
            }

            component.markUnreadAction().invoke(soleFileBook(connectionId))
            val unknown = ReaderCheckpointIdentity.key(BookSource.GRIMMORY, connectionId, "42", null, "abc")
            store.beginSession(unknown, "abc", null, engine, prefix)
            val selected = store.beginSession(key("601"), "abc", "601", engine, prefix)
            val alternate = store.beginSession(key("501"), "abc", "501", engine, prefix)
            assertEquals(0.0, checkNotNull(selected.checkpoint?.totalProgression), 0.0)
            assertEquals(.6, checkNotNull(alternate.checkpoint?.totalProgression), 0.0)
        }
    }

    @Test
    fun mixedFormatResetIsLocalOnlyWithTheSameReason() {
        val backend = GrimmoryBackend()
        backend.alternativeFormats = """[{"id":502,"bookType":"AUDIOBOOK"},{"id":503,"bookType":"PDF"}]"""
        backend.progress.putAll(mapOf(501L to 70.0, 502L to 45.0, 503L to 28.0))
        runWithProfile(backend) { component, connectionId ->
            val book = soleFileBook(connectionId).copy(primaryFileType = "PDF", epubLocator = """{"page":8}""")
            val cache = component.bookCacheDao()
            cache.upsert(listOf(book.toCachedBook()))
            val edits = component.pendingBookMutations()

            component.markUnreadAction().invoke(book)

            assertTrue(backend.writes.isEmpty())
            assertEquals(mapOf(501L to 70.0, 502L to 45.0, 503L to 28.0), backend.progress)
            assertEquals(PendingBookMutationFailure.LOCAL_ONLY, edits.pending.value.single().failure)
            val local = checkNotNull(cache.getByCacheKey(book.uniqueKey))
            assertEquals(0f, local.readProgress, 0f)
            assertNull(local.epubLocator)
        }
    }

    @Test
    fun stalePullIsIgnoredButNewerServerReadingIsAccepted() {
        val backend = GrimmoryBackend()
        backend.progress[501L] = 70.0
        runWithProfile(backend) { component, connectionId ->
            val book = soleFileBook(connectionId)
            component.bookCacheDao().upsert(listOf(book.toCachedBook()))

            val ahead = System.currentTimeMillis() + 60_000L
            backend.lastReadTime = Instant.ofEpochMilli(ahead).toString()
            assertNotNull(component.syncCoordinator().fetchSnapshot(book))
            assertTrue(component.library().setFinished(book, false))
            assertNull(component.syncCoordinator().fetchSnapshot(book))

            backend.readStatus = "READING"
            backend.lastReadTime = Instant.ofEpochMilli(ahead + 1_000L).toString()
            backend.progress[501L] = 12.0
            val fresh = checkNotNull(component.syncCoordinator().fetchSnapshot(book))
            assertEquals(.12f, fresh.percentage, .001f)
            assertTrue(backend.writes.isEmpty())
        }
    }

    @Test
    fun readingAfterTheResetPushesNormallyAndLaterReadReplacesTheIndicator() {
        val backend = GrimmoryBackend()
        backend.progress[501L] = 70.0
        runWithProfile(backend) { component, connectionId ->
            val book = soleFileBook(connectionId)
            val cache = component.bookCacheDao()
            cache.upsert(listOf(book.toCachedBook()))
            val edits = component.pendingBookMutations()

            assertTrue(component.library().setFinished(book, false))
            val reset = edits.pending.value.single()
            val locator = """{"href":"chap1","type":"application/xhtml+xml","locations":{"totalProgression":0.375}}"""
            component.aggregator().stageGrimmoryReaderCheckpoint(book, .375f, locator, reset.createdAt + 1)
            component.pendingProgressReplay().replay()

            assertEquals(listOf("/api/v1/books/progress"), backend.writes.toList())
            assertEquals(37.5, backend.progress.getValue(501L), 0.0)
            val local = checkNotNull(cache.getByCacheKey(book.uniqueKey))
            assertEquals(.375f, checkNotNull(local.epubProgress), 0f)
            assertEquals(locator, local.epubLocator)

            assertTrue(component.library().setFinished(book, true))
            assertTrue(edits.pending.value.none { it.value == "UNREAD" })
            assertTrue(backend.writes.none { it.contains("reset-progress") })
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
}
