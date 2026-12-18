package com.enve.app.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.reader.EnveReadingProgressStore
import com.enve.app.data.reader.EpubBridgeCheckpointStore
import com.enve.app.profiles.ProfileResources
import com.enve.bookorbit.BookOrbitEndpoints
import com.enve.bookorbit.BookOrbitRepository
import com.enve.bookorbit.EnveLibraryProviderAdapter
import com.enve.bookorbit.EnveLibrarySession
import com.enve.bookorbit.api.BookOrbitApi
import com.enve.bookorbit.auth.BookOrbitPasswordLogin
import com.enve.bookorbit.auth.BookOrbitTokenRefreshStrategy
import com.enve.bookorbit.dto.*
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.readerPercentage
import com.enve.core.data.local.readerUpdatedAt
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.ConnectionAuthMode
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderCheckpointIdentity
import com.enve.core.reader.ReaderEngineKind
import com.enve.core.data.remote.DynamicUrlInterceptor
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.remote.LoginAttempt
import com.enve.core.data.remote.LoginAttemptScope
import com.enve.core.data.remote.TokenRefreshContext
import com.enve.core.auth.CredentialVault
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Response

@RunWith(AndroidJUnit4::class)
class BookOrbitConnectionContractTest {
    private lateinit var resources: ProfileResources
    private lateinit var endpoints: BookOrbitEndpoints
    private val orbit = ProviderConnection("orbit", BookSource.BOOKORBIT, "Orbit", "https://orbit.invalid", "reader")
    private val other = ProviderConnection("other", BookSource.GRIMMORY, "Other", "https://other.invalid", "reader")
    private val narratedFiles = listOf(
        BookOrbitFileDto(99, "jpg", "primary"),
        BookOrbitFileDto(98, "mp3", "supplementary"),
        BookOrbitFileDto(10, "EPUB", "content", mediaOverlay = BookOrbitMediaOverlayDto(true, 120.0)),
    )

    @Before fun setUp() = runBlocking {
        resources = ProfileResources.open(ApplicationProvider.getApplicationContext<Context>(), "bo-contract-${UUID.randomUUID()}")
        resources.connections.upsert(orbit)
        resources.connections.upsert(other)
        resources.preferences.setActiveConnectionId(other.id)
        endpoints = BookOrbitEndpoints(resources.preferences, resources.connections)
    }

    @After fun tearDown(): Unit = runBlocking {
        resources.close()
        resources.locations.filesDirectory.deleteRecursively()
        resources.locations.cacheDirectory.deleteRecursively()
        resources.locations.readerDatabaseFile.parentFile?.deleteRecursively()
    }

    @Test fun missingAndForeignScopesNeverBorrowAnotherConnection() {
        assertEquals(orbit, endpoints.currentConnection())
        for (scope in listOf("missing", other.id)) {
            ConnectionScope.withConnectionId(scope) {
                assertNull(endpoints.currentConnection())
                assertThrows(IllegalStateException::class.java) { endpoints.apiBaseUrl() }
            }
        }
        ConnectionScope.withConnectionId(orbit.id) {
            assertEquals("https://orbit.invalid/api/v1", endpoints.apiBaseUrl())
            assertEquals("https://orbit.invalid/api/v1/books/1/cover", endpoints.coverUrl(1))
        }
    }

    @Test fun deletedScopedConnectionsNeverRewriteApiRequestsToTheActiveServer() {
        val client = OkHttpClient.Builder()
            .addInterceptor(DynamicUrlInterceptor(resources.preferences, resources.connections))
            .addInterceptor { chain ->
                assertEquals("orbit.invalid", chain.request().url.host)
                okhttp3.Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("{}".toResponseBody()).build()
            }.build()
        val request = okhttp3.Request.Builder().url("http://localhost/api/v1/libraries").build()
        ConnectionScope.withConnectionId(orbit.id) { client.newCall(request).execute().close() }
        ConnectionScope.withConnectionId("deleted") {
            assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
        }
    }

    @Test fun initialHearthRowsSeedOnlyFreshBooksAndKeepBothPositions() = runBlocking {
        val dao = resources.database.bookCacheDao()
        val book = Book("4", "Winter Atlas", source = BookSource.ENVE_LIBRARY, connectionId = "enve",
            mediaType = AppMediaType.AUDIOBOOK, duration = 18L, hasEbook = true, hasAudio = true)
        val otherAccount = book.copy(connectionId = "enve-other")
        dao.upsert(listOf(book.toCachedBook(), otherAccount.toCachedBook()))
        val locator = """{"providerFileId":"4","locations":{"cfi":"epubcfi(/6/4!/4/2:1)"}}"""
        assertEquals(1, dao.seedImportedProgress(book.uniqueKey, 0.177778f, 0.42f, locator, 3L, 250L))
        assertEquals(0, dao.seedImportedProgress(book.uniqueKey, 0.3f, 0.65f, null, 5L, 300L))
        val saved = requireNotNull(dao.getByCacheKey(book.uniqueKey))
        assertTrue(saved.inProgress)
        assertEquals(3L, saved.currentTime)
        assertEquals(0.42f, requireNotNull(saved.epubProgress), 0.0001f)
        assertEquals(locator, saved.epubLocator)
        assertEquals(250L, saved.lastReadTime)
        assertFalse(requireNotNull(dao.getByCacheKey(otherAccount.uniqueKey)).inProgress)
    }

    @Test fun mixedNativeProgressRetainsIndependentPositionsAcrossRoomReloads() = runBlocking {
        val dao = resources.database.bookCacheDao()
        val book = Book("4", "Winter Atlas", source = BookSource.ENVE_LIBRARY, connectionId = "enve",
            mediaType = AppMediaType.AUDIOBOOK, duration = 18L, hasEbook = true, hasAudio = true)
        dao.upsert(listOf(book.toCachedBook()))
        val first = """{"providerFileId":"4","observedAt":300,"locations":{"cfi":"epubcfi(/6/4!/4/2:1)"}}"""
        assertEquals(1, dao.seedImportedProgress(book.uniqueKey, 0.177778f, 0.42f, first, 3L, 200L))
        val imported = requireNotNull(dao.getByCacheKey(book.uniqueKey))
        assertEquals(200L, imported.lastReadTime)
        assertEquals(300L, imported.readerUpdatedAt)
        assertEquals(1, dao.updateAudiobookProgressIfUnchanged(imported, 0.55f, 10L, 400L))
        assertEquals(1, dao.updateAudiobookCommand(book.uniqueKey, 0.6f, 11L, false, false, "READING", 500L))
        val listened = requireNotNull(dao.getByCacheKey(book.uniqueKey))
        assertEquals(0.42f, listened.readerPercentage, 0.0001f)
        assertEquals(first, listened.epubLocator)
        assertEquals(300L, listened.readerUpdatedAt)
        val next = """{"providerFileId":"4","observedAt":600,"locations":{"cfi":"epubcfi(/6/4!/4/2:8)"}}"""
        assertEquals(1, dao.updateUnifiedProgress(book.id, book.connectionId, 0.46f, -1L, next, 600L))
        val read = requireNotNull(dao.getByCacheKey(book.uniqueKey))
        assertEquals(11L, read.currentTime)
        assertEquals(0.6f, read.readProgress, 0.0001f)
        assertEquals(500L, read.lastReadTime)
        assertEquals(0.46f, read.readerPercentage, 0.0001f)
        assertEquals(600L, read.readerUpdatedAt)
        assertEquals(next, read.epubLocator)
    }

    @Test fun onlyDatedNativePlaybackResetsOverrideAnEmptyState() = runBlocking {
        ProfileServerSyncStore(resources.context, resources.locations).setEnabled(true)
        val library = orbit.copy(id = "enve", source = BookSource.ENVE_LIBRARY)
        resources.connections.upsert(library)
        val book = Book("42", "Listening", source = library.source, connectionId = library.id, currentTime = 30)
        val timestamp = "2026-12-12T09:30:00.123Z"
        var headers = listOf(timestamp)
        var code = 204
        val calls = mutableListOf<String>()
        val repo = repository { method, _ ->
            calls += method
            when (method) {
                "audiobookPlaybackState" -> {
                    val http = okhttp3.Response.Builder()
                        .request(okhttp3.Request.Builder().url("https://library.invalid/playback-state").build())
                        .protocol(Protocol.HTTP_1_1).code(code).message("OK")
                    headers.forEach { http.addHeader("X-Enve-Playback-Reset-At", it) }
                    Response.success<BookOrbitAudiobookPlaybackStateDto>(null, http.build())
                }
                "hearth" -> Response.success(EnveHearthDto(BookOrbitCurrentlyReadingWidgetDto()))
                "currentlyReading" -> Response.success(BookOrbitCurrentlyReadingWidgetDto())
                else -> error("Unexpected request")
            }
        }
        withContext(ConnectionScope.asContextElement(library.id)) {
            val reset = requireNotNull(repo.fetchAudiobookProgress(book).getOrThrow())
            assertTrue(reset.isReset)
            assertEquals(0L, reset.positionMs)
            assertEquals(java.time.Instant.parse(timestamp).toEpochMilli(), reset.updatedAt)
            assertEquals(listOf("audiobookPlaybackState"), calls)
            for (values in listOf(emptyList(), listOf("invalid"), listOf(timestamp, timestamp))) {
                headers = values
                assertNull(repo.fetchAudiobookProgress(book).getOrThrow())
            }
            code = 200
            headers = listOf(timestamp)
            assertNull(repo.fetchAudiobookProgress(book).getOrThrow())
        }
        withContext(ConnectionScope.asContextElement(orbit.id)) {
            code = 204
            assertNull(repo.fetchAudiobookProgress(book.copy(source = orbit.source, connectionId = orbit.id)).getOrThrow())
        }
    }

    @Test fun nativeAudioConflictDoesNotOverwriteANewerDevicePosition() = runBlocking {
        ProfileServerSyncStore(resources.context, resources.locations).setEnabled(true)
        val library = orbit.copy(id = "enve", source = BookSource.ENVE_LIBRARY)
        resources.connections.upsert(library)
        val now = 1_797_000_000_000L
        val book = Book("42", "Listening", source = library.source, connectionId = library.id, lastReadTime = now)
        val requests = mutableListOf<BookOrbitAudiobookPlaybackStateRequest>()
        var revision = 3
        val repository = repository { method, args -> when (method) {
            "audiobookManifest" -> Response.success(BookOrbitAudiobookManifestDto("manifest", listOf(
                BookOrbitAudiobookAssetDto("first", 1, "mp3", 10_000),
                BookOrbitAudiobookAssetDto("second", 2, "mp3", 20_000),
            )))
            "audiobookPlaybackState" -> Response.success(BookOrbitAudiobookPlaybackStateDto(
                assetId = "first", revision = revision,
                capturedAt = java.time.Instant.ofEpochMilli(if (revision == 3) now - 1_000 else now + 1_000).toString(),
            ))
            "updateAudiobookPlaybackState" -> {
                requests += args[1] as BookOrbitAudiobookPlaybackStateRequest
                revision++
                Response.error<Unit>(409, "".toResponseBody())
            }
            else -> error("Unexpected request")
        } }
        withContext(ConnectionScope.asContextElement(library.id)) {
            assertTrue(repository.syncAudiobookProgress(book, 15, 0.5f).isFailure)
        }
        val sent = requests.single()
        assertEquals("second", sent.assetId)
        assertEquals(5_000L, sent.positionMs)
        assertEquals(3, sent.baseRevision)
        assertEquals(java.time.Instant.ofEpochMilli(now).toString(), sent.capturedAt)
    }

    @Test fun nativeReadingRejectsWrongEditionAndSupersededWrites() = runBlocking {
        ProfileServerSyncStore(resources.context, resources.locations).setEnabled(true)
        val library = orbit.copy(id = "enve", source = BookSource.ENVE_LIBRARY)
        resources.connections.upsert(library)
        val requests = mutableListOf<EnveReadingProgressWrite>()
        val repository = repository { method, args -> when (method) {
            "book" -> Response.success(BookOrbitBookDetailDto(id = 42, files = listOf(BookOrbitFileDto(11, "pdf", "primary"))))
            "saveReadingProgress" -> {
                requests += (args[0] as EnveReadingProgressRequest).writes.single()
                val latest = EnveReadingProgress(11, 45.0, "1970-01-01T00:00:02Z", EnveReadingText(page = 9), EnveReadingNarration())
                Response.success(EnveReadingProgressResponse(listOf(EnveReadingProgressResult(11, "superseded", latest))))
            }
            else -> error("Unexpected request")
        } }
        withContext(ConnectionScope.asContextElement(library.id)) {
            assertTrue(repository.syncEbookProgress("42", 0.1f, """{"providerFileId":"12","page":2}""").isFailure)
            val rejected = repository.syncEbookProgress("42", 0.1f, """{"providerFileId":"11","page":2}""", observedAt = 1000L)
            val conflict = rejected.exceptionOrNull() as SupersededReadingProgress
            assertEquals("11", conflict.providerFileId)
            val remote = requireNotNull(conflict.progress)
            assertEquals(2000L, remote.updatedAt)
            assertEquals(0.45f, remote.percentage, 0f)
            assertTrue(requireNotNull(remote.locatorJson).contains(""""page":9"""))
        }
        val sent = requests.single()
        assertEquals(11, sent.fileId)
        assertEquals(2, sent.text?.page)
        assertEquals("1970-01-01T00:00:01Z", sent.editedAt)
    }

    @Test fun resetRetiresOnlyTheSubmittedEditionAndKeepsAnActiveListeningPosition() = runBlocking {
        val books = resources.database.bookCacheDao()
        val positions = EnveReadingProgressStore(resources.database)
        val checkpoints = EpubBridgeCheckpointStore(resources.database, resources.profilePreferences)
        val book = Book("4", "Winter Atlas", source = BookSource.ENVE_LIBRARY, connectionId = "home",
            mediaType = AppMediaType.AUDIOBOOK, duration = 18, currentTime = 9, readProgress = 0.5f,
            hasEbook = true, hasAudio = true, lastReadTime = 900L)
        val otherAccount = book.copy(connectionId = "travel")
        val key = ReaderCheckpointIdentity.key(book.source, book.connectionId, book.id, "8", "edition")
        val lease = checkpoints.beginSession(key, "edition", "8", ReaderEngineKind.READIUM)
        val checkpoint = requireNotNull(checkpoints.commit(lease, EpubBridgeCheckpoint(
            publicationSha256 = "edition", providerFileId = "8", observedAt = 300L, sourceEngine = ReaderEngineKind.FOLIATE,
            epubCfi = "epubcfi(/6/4!/4/2:1)", totalProgression = 0.42,
        )))
        val locator = EpubBridgeCheckpointCodec.encode(checkpoint)
        books.upsert(listOf(book, otherAccount).map { it.copy(epubLocator = locator, epubProgress = 0.42f).toCachedBook() })
        positions.resolve(book, 0.42f, locator, 300L, SupersededReadingProgress("9", null))
        assertEquals(locator, books.getByCacheKey(book.uniqueKey)?.epubLocator)
        positions.resolve(book, 0.42f, locator, 300L, SupersededReadingProgress("8", null))
        val resolved = requireNotNull(books.getByCacheKey(book.uniqueKey))
        assertNull(resolved.epubLocator)
        assertEquals(0f, resolved.readerPercentage, 0f)
        assertEquals(9L, resolved.currentTime)
        assertEquals(900L, resolved.lastReadTime)
        assertTrue(resolved.inProgress)
        assertEquals(locator, books.getByCacheKey(otherAccount.uniqueKey)?.epubLocator)
        val cleared = requireNotNull(checkpoints.checkpoint(key))
        assertNull(cleared.epubCfi)
        assertNull(cleared.totalProgression)
        val newer = checkpoint.copy(epubCfi = "epubcfi(/6/4!/4/2:7)", observedAt = 1000L)
        assertNotNull(checkpoints.commit(lease, newer))
    }

    @Test fun aLateSupersededReplyCannotRollBackANewerPageTurnOrRetry() = runBlocking {
        val books = resources.database.bookCacheDao()
        val positions = EnveReadingProgressStore(resources.database)
        val book = Book("42", "Notes", source = BookSource.ENVE_LIBRARY, connectionId = "home", mediaType = AppMediaType.EBOOK)
        books.upsert(listOf(book.toCachedBook()))
        val original = """{"providerFileId":"11","page":2}"""
        val later = """{"providerFileId":"11","page":5}"""
        val remote = """{"providerFileId":"11","page":9,"observedAt":600}"""
        val conflict = SupersededReadingProgress("11", SyncSnapshot(
            0.45f, locatorJson = remote, source = book.source.displayName, updatedAt = 600L,
        ))
        positions.stage(book, 0.1f, original, 100L)
        positions.stage(book, 0.25f, later, 250L)
        positions.stage(book, 0.1f, original, 100L)
        positions.resolve(book, 0.1f, original, 100L, conflict)
        assertEquals(later, books.getByCacheKey(book.uniqueKey)?.epubLocator)
        positions.resolve(book, 0.25f, later, 250L, conflict)
        val accepted = requireNotNull(books.getByCacheKey(book.uniqueKey))
        assertEquals(remote, accepted.epubLocator)
        assertEquals(0.45f, accepted.readerPercentage, 0f)
        assertEquals(600L, accepted.readerUpdatedAt)
        positions.resolve(book, 0.45f, remote, 600L, SupersededReadingProgress("11", null))
        val cleared = requireNotNull(books.getByCacheKey(book.uniqueKey))
        assertNull(cleared.epubLocator)
        assertFalse(cleared.inProgress)
        assertEquals(0f, cleared.readProgress, 0f)
    }

    @Test fun knownEditionRestoresFromOneHearthRequestAndRechecksAnUnknownFile() = runBlocking {
        val library = orbit.copy(id = "enve", source = BookSource.ENVE_LIBRARY, serverUrl = "https://enve.invalid")
        resources.connections.upsert(library)
        val cached = Book("42", "Letters", source = library.source, connectionId = library.id,
            mediaType = AppMediaType.EBOOK, hasEbook = true, epubLocator = """{"providerFileId":"10"}""")
        val dao = resources.database.bookCacheDao()
        dao.upsert(listOf(cached.toCachedBook()))
        val calls = mutableListOf<String>()
        val repository = repository { method, _ ->
            calls += method
            when (method) {
                "hearth" -> Response.success(EnveHearthDto(BookOrbitCurrentlyReadingWidgetDto(listOf(
                    BookOrbitCurrentlyReadingBookDto(42, positions = listOf(
                        BookOrbitFileProgressDto(fileId = 10, percentage = 64.0, updatedAt = "2026-01-01T12:00:06Z"),
                    )),
                ))))
                "book" -> Response.success(BookOrbitBookDetailDto(id = 42, files = narratedFiles))
                else -> error("Unexpected request")
            }
        }
        withContext(ConnectionScope.asContextElement(library.id)) {
            val book = repository.getContinueReading().getOrThrow().single()
            assertEquals(listOf("hearth"), calls)
            assertEquals("Letters", book.title)
            assertEquals(0.64f, requireNotNull(book.epubProgress), 0.0001f)
            dao.replaceRows(listOf(cached.copy(epubLocator = """{"providerFileId":"45"}""").toCachedBook()))
            repository.getContinueReading().getOrThrow()
            assertEquals(listOf("hearth", "hearth", "book"), calls)
        }
    }

    @Test fun nativeLibraryUsesScopedHearthAndDoesNotBorrowAnOrbitConnection() = runBlocking {
        val library = orbit.copy(id = "enve", source = BookSource.ENVE_LIBRARY, serverUrl = "https://enve.invalid/prefix")
        resources.connections.upsert(library)
        val calls = mutableListOf<String>()
        val adapter = EnveLibraryProviderAdapter(repository { method, _ ->
            calls += method
            when (method) {
                "hearth" -> Response.success(EnveHearthDto(BookOrbitCurrentlyReadingWidgetDto(listOf(
                    BookOrbitCurrentlyReadingBookDto(
                        bookId = 42, progress = 38.0, fileFormat = "epub", fileId = 10,
                        positions = listOf(BookOrbitFileProgressDto(fileId = 10, percentage = 64.0)),
                        audioPosition = EnveAudioPositionDto(globalPositionMs = 6_000L, percentage = 75.0),
                    ),
                ))))
                "book" -> Response.success(BookOrbitBookDetailDto(id = 42, files = narratedFiles, hasCover = true))
                else -> error("Unexpected request")
            }
        }, EnveLibrarySession(OkHttpClient(), resources.preferences, resources.vault))
        withContext(ConnectionScope.asContextElement(library.id)) {
            assertEquals(library.source, adapter.source)
            val book = adapter.getContinueReading().getOrThrow().single()
            assertEquals(listOf("hearth", "book"), calls)
            assertEquals(library.source, book.source)
            assertEquals(library.id, book.connectionId)
            assertEquals("https://enve.invalid/prefix/api/v1/books/42/cover", book.coverUrl)
            assertEquals(0.64f, requireNotNull(book.epubProgress), 0.0001f)
        }
        withContext(ConnectionScope.asContextElement(orbit.id)) {
            assertEquals(orbit.id, endpoints.currentConnection()?.id)
        }
    }

    @Test fun nativeLoginAndRotationAreBoundToOneConnection() = runBlocking {
        val library = orbit.copy(id = "enve", source = BookSource.ENVE_LIBRARY)
        resources.connections.upsert(library)
        val first = "a".repeat(64)
        val second = "b".repeat(64)
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val body = when (chain.request().url.encodedPath) {
                "/api/v1/enve" -> """{"product":"Enve Library","apiVersion":1}"""
                "/api/v1/auth/login" -> """{"accessToken":"one","refreshToken":"$first"}"""
                "/api/v1/auth/refresh" -> """{"accessToken":"two","refreshToken":"$second"}"""
                "/api/v1/auth/logout" -> ""
                else -> error("Unexpected request")
            }
            okhttp3.Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val strategy = EnveLibrarySession(client, resources.preferences, resources.vault)
        val login = LoginAttempt(library.serverUrl, library.source, emptyMap(), library.username)
        withContext(LoginAttemptScope.asContextElement(login)) {
            strategy.login(library.serverUrl, library.username, "fixture").getOrThrow()
        }
        assertEquals("one", login.accessToken)
        assertEquals(first, login.refreshToken)
        resources.vault.put(CredentialVault.refreshTokenKey(library.id), first)
        resources.vault.put(CredentialVault.accessTokenKey(orbit.id), "untouched")
        val context = TokenRefreshContext(library.source, library.serverUrl, library.id, library, first, null, null)
        assertNull(strategy.refresh(context.copy(connection = orbit)))
        assertEquals("two", strategy.refresh(context))
        assertNull(strategy.refresh(context))
        assertEquals(3, calls)
        assertEquals(second, resources.vault.get(CredentialVault.refreshTokenKey(library.id)))
        strategy.logout(library)
        assertEquals(4, calls)
        assertNull(resources.vault.get(CredentialVault.refreshTokenKey(library.id)))
        assertEquals("untouched", resources.vault.get(CredentialVault.accessTokenKey(orbit.id)))
    }

    @Test fun cardsAndDetailsUseContentFilesAndOnlyTheSelectedOverlay() = runBlocking {
        val plainFiles = listOf(
            BookOrbitFileDto(30, "pdf", "primary"),
            BookOrbitFileDto(31, "epub", "content", mediaOverlay = BookOrbitMediaOverlayDto(true)),
        )
        val files = mapOf(1 to narratedFiles, 2 to listOf(
            BookOrbitFileDto(20, "m4b", "primary"), BookOrbitFileDto(21, "epub", "content"),
        ), 3 to plainFiles)
        val repository = repository { method, args -> when (method) {
            "books" -> {
                assertEquals(listOf(BookOrbitSort("addedAt", "asc")), (args[1] as BookOrbitBooksPageRequest).sort)
                Response.success(BookOrbitBooksPageDto(items = files.map { (id, value) ->
                    BookOrbitBookCardDto(id = id, files = value)
                }, total = files.size))
            }
            "book" -> error("Use the detail repository")
            else -> error("Unexpected API: $method")
        } }
        val cards = repository.getBooks("1", 0, 50).getOrThrow()
        for (card in cards) {
            val detailRepository = repository { method, _ ->
                check(method == "book")
                Response.success(BookOrbitBookDetailDto(id = card.id.toInt(), files = files.getValue(card.id.toInt())))
            }
            val detail = detailRepository.getBook(card.id, "1").getOrThrow()
            for (book in listOf(card, detail)) {
                when (book.id) {
                    "1" -> {
                        assertEquals(AppMediaType.EBOOK, book.mediaType)
                        assertEquals("EPUB", book.primaryFileType)
                        assertTrue(book.readAlongAvailable)
                        assertTrue(book.hasAudio)
                    }
                    "2" -> {
                        assertEquals(AppMediaType.AUDIOBOOK, book.mediaType)
                        assertTrue(book.hasEbook)
                        assertFalse(book.readAlongAvailable)
                    }
                    "3" -> {
                        assertEquals("pdf", book.primaryFileType)
                        assertFalse(book.readAlongAvailable)
                    }
                }
            }
            val ebook = detailRepository.getEbookResource(card.id)!!
            assertEquals(if (card.id == "1") "10" else if (card.id == "2") "21" else "30", ebook.providerFileId)
        }
    }

    @Test fun mixedFormatsKeepReadingWritesAndSessionsOnTheirOpenedFile() = runBlocking {
        ProfileServerSyncStore(resources.context, resources.locations).setEnabled(true)
        val files = listOf(
            BookOrbitFileDto(410, "mp3", "primary"),
            BookOrbitFileDto(411, "epub", "content"),
            BookOrbitFileDto(412, "epub", "content", mediaOverlay = BookOrbitMediaOverlayDto(true)),
        )
        val writtenFiles = mutableListOf<Int>()
        val repository = repository { method, args -> when (method) {
            "book" -> Response.success(BookOrbitBookDetailDto(id = 41, files = files))
            "ebookProgress" -> {
                assertEquals(412, args[0])
                Response.success(BookOrbitFileProgressDto(percentage = 0.0))
            }
            "updateEbookProgress", "saveReadingSession" -> {
                writtenFiles += args[0] as Int
                Response.success(Unit)
            }
            else -> error("Unexpected API: $method")
        } }
        val book = repository.getBook("41", "1").getOrThrow()
        assertTrue(book.hasAudio && book.hasEbook && book.readAlongAvailable)
        assertEquals(AppMediaType.AUDIOBOOK, book.mediaType)
        assertEquals("412", repository.getEbookResource("41")!!.providerFileId)
        assertNull(repository.fetchEbookProgress(book).getOrThrow())
        val locator = com.enve.core.reader.EpubBridgeCheckpointCodec.encode(com.enve.core.reader.EpubBridgeCheckpoint(
            publicationSha256 = "plain", providerFileId = "411", observedAt = 1L,
            sourceEngine = com.enve.core.reader.ReaderEngineKind.FOLIATE,
            epubCfi = "epubcfi(/6/2!/4/2:10)",
        ))
        assertTrue(repository.syncEbookProgress("41", 0.7f, null).isFailure)
        repository.syncEbookProgress("41", 0.7f, locator).getOrThrow()
        val now = java.time.Instant.now()
        repository.saveReadingSession(book.copy(mediaType = AppMediaType.EBOOK, epubLocator = locator),
            "plain", now, now.plusSeconds(10), 10, 0.1, 0.7).getOrThrow()
        repository.saveReadingSession(book.copy(mediaType = AppMediaType.EBOOK, epubLocator = locator.replace("411", "412")),
            "narrated", now, now.plusSeconds(10), 10, 0.1, 0.7).getOrThrow()
        repository.saveReadingSession(book, "audio", now, now.plusSeconds(10), 10, 0.1, 0.7).getOrThrow()
        assertEquals(listOf(411, 411, 412, 410), writtenFiles)
    }

    @Test fun recentBooksAskForNewestFirstInsteadOfReversingAnArbitraryPage() = runBlocking {
        val repository = repository { method, args -> when (method) {
            "libraries" -> Response.success(listOf(BookOrbitLibraryDto(1, "Books")))
            "books" -> {
                val request = args[1] as BookOrbitBooksPageRequest
                assertEquals(BookOrbitPaginationRequest(0, 3), request.pagination)
                assertEquals(listOf(BookOrbitSort("addedAt", "desc")), request.sort)
                Response.success(BookOrbitBooksPageDto(items = listOf(3, 2, 1).map { id ->
                    BookOrbitBookCardDto(id = id, files = narratedFiles, addedAt = "2026-11-0${id}T00:00:00Z")
                }, total = 203))
            }
            else -> error("Unexpected API: $method")
        } }
        assertEquals(listOf("3", "2", "1"), repository.getRecentlyAdded(3).getOrThrow().map { it.id })
    }

    @Test fun personalCollectionCreationDoesNotAskForAdministratorPrivileges() = runBlocking {
        val repository = repository { method, _ ->
            check(method == "createCollection") { "Personal collection attempted $method" }
            Response.success(BookOrbitCollectionDto(1, "Personal", isOwner = true))
        }
        assertTrue(repository.createCollection(BookOrbitCollectionRequest("Personal", "folder")).getOrThrow().isOwner)
    }

    @Test fun narrationWritesCannotMakeAnOlderTextPositionWinASyncConflict() = runBlocking {
        ProfileServerSyncStore(resources.context, resources.locations).setEnabled(true)
        var textDate: String? = "2026-11-01T00:00:00Z"
        var narrationDate: String? = "2026-11-04T00:00:00Z"
        val repository = repository { method, _ -> when (method) {
            "book" -> Response.success(BookOrbitBookDetailDto(id = 1, files = narratedFiles))
            "ebookProgress" -> Response.success(BookOrbitFileProgressDto(cfi = "epubcfi(/6/2!/4/2/2)", percentage = 42.0,
                updatedAt = "2026-11-04T00:00:00Z", textUpdatedAt = textDate, narrationUpdatedAt = narrationDate))
            else -> error("Unexpected API: $method")
        } }
        val book = repository.getBook("1", "1").getOrThrow()
        assertEquals(java.time.Instant.parse(textDate).toEpochMilli(), repository.fetchEbookProgress(book).getOrThrow()!!.updatedAt)
        textDate = null
        assertNull(repository.fetchEbookProgress(book).getOrThrow()!!.updatedAt)
        narrationDate = null
        assertEquals(java.time.Instant.parse("2026-11-04T00:00:00Z").toEpochMilli(), repository.fetchEbookProgress(book).getOrThrow()!!.updatedAt)
    }

    @Test fun refreshKeepsAccessCookiesAndTheOtherActiveAccountsCredentials() = runBlocking {
        resources.preferences.saveAuth("active-token", "active-refresh")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("CF_Authorization=access-fixture; refresh_token=refresh-fixture", request.header("Cookie"))
            okhttp3.Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Set-Cookie", "refresh_token=rotated-refresh; HttpOnly; Path=/api/v1/auth")
                .body("""{"accessToken":"rotated-token"}""".toResponseBody()).build()
        }.build()
        val strategy = BookOrbitTokenRefreshStrategy(resources.preferences, resources.vault, javax.inject.Provider { client })
        val context = TokenRefreshContext(BookSource.BOOKORBIT, orbit.serverUrl, orbit.id,
            orbit.copy(customHeaders = mapOf("Cookie" to "refresh_token=outdated; CF_Authorization=access-fixture")),
            "refresh-fixture", null, null)

        assertEquals("rotated-token", strategy.refresh(context))
        assertEquals("active-token", resources.preferences.getAccessTokenSync())
        assertEquals("active-refresh", resources.preferences.getRefreshTokenSync())
        assertEquals("rotated-token", resources.vault.get(CredentialVault.accessTokenKey(orbit.id)))
        assertEquals("rotated-refresh", resources.vault.get(CredentialVault.refreshTokenKey(orbit.id)))

        resources.preferences.setActiveConnectionId(orbit.id)
        assertEquals("rotated-token", strategy.refresh(context))
        assertEquals("active-token", resources.preferences.getAccessTokenSync())
    }

    @Test fun emptyRefreshTokensCannotReplaceWorkingCredentials() = runBlocking {
        resources.preferences.saveAuth("active-token", "active-refresh")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"accessToken":""}""".toResponseBody()).build()
        }.build()
        val strategy = BookOrbitTokenRefreshStrategy(resources.preferences, resources.vault, javax.inject.Provider { client })
        val context = TokenRefreshContext(BookSource.BOOKORBIT, orbit.serverUrl, orbit.id, orbit, "fixture", null, null)
        assertNull(strategy.refresh(context))
        assertEquals("active-token", resources.preferences.getAccessTokenSync())
        assertNull(resources.vault.get(CredentialVault.accessTokenKey(orbit.id)))
    }

    @Test fun failedSsoRefreshNeverBorrowsAPasswordFromAnotherLogin() {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            assertTrue(chain.request().url.encodedPath.endsWith("/auth/refresh"))
            okhttp3.Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized")
                .body("{}".toResponseBody()).build()
        }.build()
        val strategy = BookOrbitTokenRefreshStrategy(resources.preferences, resources.vault, javax.inject.Provider { client })
        val context = TokenRefreshContext(BookSource.BOOKORBIT, orbit.serverUrl, orbit.id,
            orbit.copy(authMode = ConnectionAuthMode.SSO), "expired", "other-login", "other-password")
        assertNull(strategy.refresh(context))
        assertEquals(1, requests)
    }

    @Test fun passwordLoginPropagatesCancellation() {
        val api = Proxy.newProxyInstance(BookOrbitApi::class.java.classLoader, arrayOf(BookOrbitApi::class.java)) { _, _, _ ->
            throw CancellationException("cancelled")
        } as BookOrbitApi
        val login = BookOrbitPasswordLogin(api, resources.preferences, resources.vault)
        assertThrows(CancellationException::class.java) {
            runBlocking { login.login(orbit.serverUrl, "reader", "fixture") }
        }
        assertNull(resources.preferences.getAccessTokenSync())
    }

    private fun repository(response: (String, Array<out Any?>) -> Any): BookOrbitRepository {
        val api = Proxy.newProxyInstance(BookOrbitApi::class.java.classLoader, arrayOf(BookOrbitApi::class.java)) { _, method, args ->
            response(method.name, args ?: emptyArray())
        } as BookOrbitApi
        return BookOrbitRepository(
            api, endpoints, ProfileServerSyncStore(resources.context, resources.locations), resources.database.bookExtrasDao(),
            resources.database.bookCacheDao(),
        )
    }
}
