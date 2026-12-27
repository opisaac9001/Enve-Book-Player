package com.enve.app.ui.screens

import com.enve.app.document.ReaderCachedSource
import android.content.Context
import android.graphics.Rect
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.MainActivity
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.sync.ServerStatusSyncTrigger
import com.enve.app.document.EbookSourceFormat
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.app.viewmodel.ReaderSearchPositionRelation
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.core.data.local.FamilyProfileRole
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderEngineKind
import dagger.hilt.android.EntryPointAccessors
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Random
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment

@RunWith(AndroidJUnit4::class)
class ReaderOfflineOpeningTest {
    @Test
    fun cachedLocalEPUBRendersRestoresAndSavesBeforeQuickCloseInBothEngines() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coordinator = EntryPointAccessors.fromApplication(context,
            ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { coordinator.activeRuntime.value != null }
        }
        val runtime = checkNotNull(coordinator.activeRuntime.value)
        val component = runtime.component
        val lastOpened = component.lastOpenedBookStore()
        val previousLastOpened = lastOpened.lastOpenedBookKey.first()
        for (engine in ReaderEngineKind.entries) {
            val id = "offline-opening-${UUID.randomUUID()}"
            val file = File(component.storageLocations().cacheDirectory, "ebooks/$id.epub")
            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
            writeEPUB(file)
            val locator = """{"enveSharedPosition":true,"href":"chapter-2.xhtml","type":"application/xhtml+xml","locations":{"progression":0,"totalProgression":0.5,"cssSelector":"#p0"}}"""
            val book = Book(id = id, title = "Synthetic offline opening", source = BookSource.LOCAL,
                mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB", epubProgress = 0.5f,
                readProgress = 0.5f, epubLocator = locator, lastReadTime = System.currentTimeMillis())
            component.bookCacheDao().upsert(listOf(book.toCachedBook()))
            fun intent(savedLocator: String?, progress: Float, lastRead: Long) = EbookReaderActivity.createIntent(
                context, id, BookSource.LOCAL, title = book.title, author = "Enve tests", bookFormat = "EPUB",
                epubLocator = savedLocator, epubProgress = progress, lastReadTime = lastRead, readerEngine = engine)
            try {
                var expectedProgress = 0f
                val firstStarted = SystemClock.elapsedRealtime()
                var scenario: ActivityScenario<EbookReaderActivity>? = ActivityScenario.launch(intent(locator, 0.5f, book.lastReadTime))
                try {
                    val opened = checkNotNull(scenario)
                    val vm = awaitReader(opened, "SECOND_CHAPTER_MARKER", engine = engine)
                    val elapsed = android.os.SystemClock.elapsedRealtime() - firstStarted
                    Log.i("ReaderOfflineOpening", "source=LOCAL stage=visible engine=$engine opening=0 ms=$elapsed")
                    assertTrue("Cached EPUB exceeded first-open budget", elapsed < 10_000L)
                    withContext(Dispatchers.Main) { vm.seekToProgress(0.05f) }
                    await("backward navigation rendered") {
                        vm.state.value.progressPct < 30 && visibleMarker(opened, "FIRST_CHAPTER_MARKER")
                    }
                    expectedProgress = withContext(Dispatchers.Main) { vm.currentReadingProgress().toFloat() }
                    withContext(Dispatchers.Main) { vm.flushProgress() }
                    val closeStarted = SystemClock.elapsedRealtime()
                    opened.close()
                    scenario = null
                    assertTrue("Closing cached reader exceeded 2 seconds",
                        SystemClock.elapsedRealtime() - closeStarted < 2_000L)
                } finally { scenario?.close() }
                await("navigation saved after immediate close ($engine)", budgetMs = 5_000L) {
                    val saved = component.bookCacheDao().getById(id)
                    saved?.epubLocator?.contains("chapter-1.xhtml") == true &&
                        abs((saved.epubProgress ?: -1f) - expectedProgress) < 0.002f
                }
                val saved = checkNotNull(component.bookCacheDao().getById(id))
                if (engine == ReaderEngineKind.FOLIATE) {
                    val cfi = com.enve.core.reader.EpubBridgeCheckpointCodec.foliateCfi(saved.epubLocator)
                    assertTrue("No native Foliate CFI", cfi?.startsWith("epubcfi(") == true)
                }
                val reopenStarted = SystemClock.elapsedRealtime()
                ActivityScenario.launch<EbookReaderActivity>(intent(saved.epubLocator,
                    checkNotNull(saved.epubProgress), saved.lastReadTime)).use { reopened ->
                    val vm = awaitReader(reopened, "FIRST_CHAPTER_MARKER", engine = engine)
                    val elapsed = android.os.SystemClock.elapsedRealtime() - reopenStarted
                    Log.i("ReaderOfflineOpening", "source=LOCAL stage=visible engine=$engine opening=1 ms=$elapsed")
                    assertTrue("Cached EPUB reopen exceeded budget", elapsed < 10_000L)
                    assertTrue("Reopen lost the saved position",
                        abs(vm.currentReadingProgress() - expectedProgress.toDouble()) < 0.03)
                }
            } finally {
                component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
                component.database().openHelper.writableDatabase.delete(
                    "epub_bridge_checkpoints", "bookKey LIKE ?", arrayOf("%|$id|%"))
                file.delete()
                val currentLastOpened = lastOpened.lastOpenedBookKey.first()
                if (currentLastOpened == "LOCAL:$id") {
                    if (previousLastOpened == null) lastOpened.forget(currentLastOpened)
                    else lastOpened.record(previousLastOpened.substringAfter(':'), BookSource.LOCAL,
                        previousLastOpened.substringBefore(':'))
                }
            }
        }
        assertEquals(runtime.generation, coordinator.activeRuntime.value?.generation)
    }

    @Test
    fun pageTurnsAndReadBackFollowVisibleText() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coordinator = EntryPointAccessors.fromApplication(context,
            ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { coordinator.activeRuntime.value != null }
        }
        val runtime = checkNotNull(coordinator.activeRuntime.value)
        val component = runtime.component
        val lastOpened = component.lastOpenedBookStore()
        val previousLastOpened = lastOpened.lastOpenedBookKey.first()
        val fixture = InstrumentationRegistry.getArguments().getString("turnBook")
        for (engine in ReaderEngineKind.entries) {
            val id = "offline-opening-${UUID.randomUUID()}"
            val connection = ProviderConnection(UUID.randomUUID().toString(), BookSource.OPDS, "Fixture",
                "http://127.0.0.1:1", "", urlScheme = UrlScheme.HTTP)
            val book = Book(id = id, title = "Page turn test", source = connection.source,
                connectionId = connection.id, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB", isDownloaded = true)
            val storage = component.comicStorage()
            component.connections().upsert(connection)
            try {
                val temp = storage.createTempFile(book.offlineDownloadKey, "epub")
                if (fixture == null) writeEPUB(temp, opening = "<p>* * * * * *</p><p>* * * * * *</p>")
                else File(context.filesDir, fixture).copyTo(temp, overwrite = true)
                storage.commit(temp)
                storage.saveManifest(book)
                component.bookCacheDao().upsert(listOf(book.toCachedBook()))
                val intent = EbookReaderActivity.createIntent(context, id, book.source, connection.id,
                    book.title, "Fixture", "EPUB", null, 0f, readerEngine = engine)
                ActivityScenario.launch<EbookReaderActivity>(intent).use { scenario ->
                    val vm = awaitReader(scenario, "", 20_000L, engine)
                    await("opening text", 15_000L) { visibleText(scenario).isNotBlank() }
                    delay(1200)
                    withContext(Dispatchers.Main) { vm.hideChrome() }
                    delay(400)
                    val pages = mutableListOf<String>()
                    val size = context.resources.displayMetrics
                    val turns = if (fixture == null) 3 else 8
                    for (step in 0..2 * turns) {
                        val page = minOf(step, 2 * turns - step)
                        if (step > 0) {
                            val distance = if (step % 2 == 0) 0.32 else 0.55
                            val direction = if (step <= turns) 1 else -1
                            val x = ((0.5 + direction * distance / 2) * size.widthPixels).toInt()
                            val y = (0.45 * size.heightPixels).toInt()
                            val swipe = "input swipe $x $y ${size.widthPixels - x} ${y + 60} 180"
                            val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(swipe)
                            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
                            delay(850)
                        }
                        val visible = visibleText(scenario).replace(Regex("[\\s\\p{Z}]+"), " ")
                        val content = withContext(Dispatchers.Main) { vm.readBackContent() }
                        val paragraph = withContext(Dispatchers.Default) { content.next() }
                        val speech = checkNotNull(paragraph).text.replace(Regex("[\\s\\p{Z}]+"), " ").trim()
                        val key = speech.take(90)
                        val label = "$engine step=$step page=$page"
                        Log.i("EnveTurns", "$label controls=${vm.state.value.showChrome} visible=${visible.contains(key)}")
                        assertTrue(label, !vm.state.value.showChrome)
                        assertTrue("$label speech outside page", key.any(Char::isLetterOrDigit) && visible.contains(key))
                        if (step <= turns) {
                            assertTrue("$label did not advance", key !in pages)
                            pages.add(key)
                        } else assertEquals(label, pages[page], key)
                    }
                }
            } finally {
                component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
                component.database().openHelper.writableDatabase.delete(
                    "epub_bridge_checkpoints", "bookKey LIKE ?", arrayOf("%|$id|%"))
                component.connections().remove(connection.id)
                storage.removeDownload(book.offlineDownloadKey)
                val currentLastOpened = lastOpened.lastOpenedBookKey.first()
                if (currentLastOpened == book.uniqueKey) {
                    if (previousLastOpened == null) lastOpened.forget(currentLastOpened)
                    else lastOpened.record(previousLastOpened.substringAfter(':'), BookSource.LOCAL,
                        previousLastOpened.substringBefore(':'))
                }
            }
        }
        assertEquals(runtime.generation, coordinator.activeRuntime.value?.generation)
    }

    @Test
    fun bookOrbitResumesExternalProgressAndRoundTripsFoliateCfi() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profiles = EntryPointAccessors.fromApplication(context,
            ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { profiles.activeRuntime.value != null }
        }
        val original = checkNotNull(profiles.activeRuntime.value)
        val enabled = profiles.state.value.enabled
        val originalName = profiles.state.value.profiles.first { it.id == original.profileId }.name
        val archive = File.createTempFile("bookorbit-resume", ".epub", context.cacheDir)
        try {
            writeEPUB(archive)
            val epub = archive.readBytes()
            MockWebServer().use { server ->
                val writtenProgress = AtomicReference<JSONObject?>()
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
                        return when (request.requestUrl?.encodedPath) {
                            "/api/v1/libraries" -> json("[]")
                            "/api/v1/books/41" -> json(
                                """{"id":41,"title":"External progress","files":[{"id":411,"format":"epub","role":"primary"}]}""",
                            )
                            "/api/v1/books/42" -> json(
                                """{"id":42,"title":"External CFI","files":[{"id":412,"format":"epub","role":"primary"}]}""",
                            )
                            "/api/v1/books/files/411/download", "/api/v1/books/files/412/download" -> MockResponse()
                                .setHeader("Content-Type", "application/epub+zip").setBody(Buffer().write(epub))
                            "/api/v1/books/files/412/progress" -> if (request.method == "GET") {
                                val cfi = checkNotNull(writtenProgress.get()).getString("cfi")
                                json(JSONObject().put("cfi", cfi).put("percentage", 5)
                                    .put("textUpdatedAt", "2026-12-26T09:31:00Z").toString())
                            } else MockResponse().setResponseCode(405)
                            "/api/v1/books/files/411/progress" -> if (request.method == "POST") {
                                writtenProgress.set(JSONObject(request.body.readUtf8()))
                                MockResponse().setResponseCode(204)
                            } else json(
                                """{"cfi":null,"percentage":22,"textUpdatedAt":"2026-12-26T09:30:00Z"}""",
                            )
                            "/api/v1/dashboard/widgets/currently-reading" -> json(
                                """{"books":[{"bookId":41,"fileId":411,"fileFormat":"epub","progress":22}]}""",
                            )
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }
                server.start()
                if (!enabled) profiles.setupOwner(originalName, null, null)
                var profileId: String? = null
                try {
                    profileId = profiles.addProfile("BookOrbit resume verification", FamilyProfileRole.ADULT).id
                    profiles.switchProfile(profileId)
                    val component = checkNotNull(profiles.activeRuntime.value).component
                    val connection = ProviderConnection(
                        "bookorbit-resume", BookSource.BOOKORBIT, "Fixture",
                        server.url("/").toString().trimEnd('/'), "fixture", urlScheme = UrlScheme.HTTP,
                    )
                    val book = Book("41", "External progress", source = connection.source,
                        connectionId = connection.id, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB")
                    component.serverSync().setEnabled(true)
                    component.connections().upsert(connection)
                    component.bookCacheDao().upsert(listOf(book.toCachedBook()))
                    component.recentlyPlayedSyncService().sync(ServerStatusSyncTrigger.MANUAL_SYNC)
                    val imported = checkNotNull(component.bookCacheDao().getByCacheKey(book.uniqueKey))
                    assertEquals(0.22f, checkNotNull(imported.epubProgress), 0.001f)
                    fun readerIntent(book: Book) = EbookReaderActivity.createIntent(
                        context, book.id, book.source, connection.id, book.title, "Fixture",
                        "EPUB", null, 0f,
                    )
                    val paragraph = Regex("paragraph ([0-9]+)")
                    val savedPage = ActivityScenario.launch<EbookReaderActivity>(readerIntent(book)).use { scenario ->
                        val vm = awaitReader(scenario, "FIRST_CHAPTER_MARKER", 20_000L, ReaderEngineKind.FOLIATE)
                        await("Foliate restored the BookOrbit position") { vm.openRestoreSettled }
                        await("Foliate rendered the page near 22 percent") {
                            paragraph.findAll(visibleText(scenario)).any { it.groupValues[1].toInt() in 22..49 }
                        }
                        val restored = vm.currentReadingProgress()
                        assertTrue("Foliate restored at $restored", abs(restored - 0.22) < 0.06)
                        assertEquals("Opening a saved BookOrbit position must not send progress", null, writtenProgress.get())

                        withContext(Dispatchers.Main) { vm.pageForward() }
                        await("Foliate advanced beyond the restored page") { vm.currentReadingProgress() > restored + 0.001 }
                        await("BookOrbit received the new page after turning") {
                            writtenProgress.get()?.let { saved ->
                                saved.optDouble("percentage") > 22.0 &&
                                    EpubBridgeCheckpointCodec.isFullEpubCfi(saved.optString("cfi"))
                            } == true
                        }
                        paragraph.findAll(visibleText(scenario)).map { it.groupValues[1] }.toList().also {
                            assertTrue("The advanced page must contain text", it.isNotEmpty())
                        }
                    }
                    val second = book.copy(id = "42", title = "External CFI")
                    component.bookCacheDao().upsert(listOf(second.toCachedBook()))
                    ActivityScenario.launch<EbookReaderActivity>(readerIntent(second)).use { scenario ->
                        val vm = awaitReader(scenario, "FIRST_CHAPTER_MARKER", 20_000L, ReaderEngineKind.FOLIATE)
                        await("Foliate reopened the passage from the server CFI despite the different percentage") {
                            vm.openRestoreSettled && paragraph.findAll(visibleText(scenario))
                                .map { it.groupValues[1] }.toList() == savedPage
                        }
                    }
                } finally {
                    profiles.switchProfile(original.profileId)
                    profileId?.let { profiles.removeProfile(it) }
                    if (!enabled) profiles.disableProfiles()
                }
            }
        } finally {
            archive.delete()
        }
    }

    @Test
    fun largeBookOrbitEpubsRestoreServerCfiInFoliate() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profiles = EntryPointAccessors.fromApplication(context,
            ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { profiles.activeRuntime.value != null }
        }
        val original = checkNotNull(profiles.activeRuntime.value)
        val wasEnabled = profiles.state.value.enabled
        val originalName = profiles.state.value.profiles.first { it.id == original.profileId }.name
        if (!wasEnabled) profiles.setupOwner(originalName, null, null)
        var fixtureProfile: String? = null
        try {
            fixtureProfile = profiles.addProfile("Large EPUB verification", FamilyProfileRole.ADULT).id
            profiles.switchProfile(fixtureProfile)
            val component = checkNotNull(profiles.activeRuntime.value).component
            component.serverSync().setEnabled(true)
            val formats = mapOf("41" to EbookSourceFormat.EPUB, "42" to EbookSourceFormat.KEPUB)
            MockWebServer().use { server ->
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.requestUrl?.encodedPath
                        for ((id, format) in formats) {
                            val body = when (path) {
                                "/api/v1/books/$id" ->
                                    """{"id":$id,"title":"Large fixture","files":[{"id":$id,"format":"${format.extension}","role":"primary"}]}"""
                                "/api/v1/books/files/$id/progress" ->
                                    """{"cfi":"epubcfi(/6/4!/4/72[p35]/1:0)","percentage":22,"textUpdatedAt":"2026-12-26T09:30:00Z"}"""
                                else -> continue
                            }
                            return MockResponse().setHeader("Content-Type", "application/json").setBody(body)
                        }
                        return MockResponse().setResponseCode(404)
                    }
                }
                server.start()
                val connection = ProviderConnection(UUID.randomUUID().toString(), BookSource.BOOKORBIT, "Fixture",
                    server.url("/").toString().trimEnd('/'), "fixture", urlScheme = UrlScheme.HTTP)
                val directory = ReaderCachedSource.directory(component.storageLocations().cacheDirectory,
                    connection.source, connection.id)
                check(directory.mkdirs())
                component.connections().upsert(connection)
                try {
                    for ((id, format) in formats) {
                        val book = Book(id, "Large ${format.name} fixture", source = connection.source,
                            connectionId = connection.id, mediaType = AppMediaType.EBOOK, primaryFileType = format.name)
                        val file = File(directory, ReaderCachedSource.filename(id, format, id))
                        writeEPUB(file, paddingMiB = 65)
                        assertTrue(file.length() > 64L * 1024 * 1024)
                        component.bookCacheDao().upsert(listOf(book.toCachedBook()))
                        try {
                            val intent = EbookReaderActivity.createIntent(context, book.id, book.source, connection.id,
                                book.title, "Fixture", format.name, null, 0f)
                            ActivityScenario.launch<EbookReaderActivity>(intent).use { scenario ->
                                val vm = awaitReader(scenario, "SECOND_CHAPTER_MARKER", 20_000L, ReaderEngineKind.FOLIATE)
                                await("Foliate restored the ${format.name} server passage") {
                                    vm.openRestoreSettled && Regex("paragraph ([0-9]+)").findAll(visibleText(scenario))
                                        .any { it.groupValues[1].toInt() in 30..44 }
                                }
                                lateinit var webView: WebView
                                scenario.onActivity { activity ->
                                    webView = webViews(activity.window.decorView)
                                        .single { it.url?.contains("/assets/foliate-reader.html") == true }
                                }
                                suspend fun bookRangeRequests() = javaScriptText(webView, """
                                    performance.getEntriesByType('resource')
                                        .map(entry => new URL(entry.name).pathname)
                                        .filter(path => path.startsWith('/book/')).join('\n')
                                """.trimIndent()).lines().filter { it.isNotBlank() }
                                val bookRequests = bookRangeRequests()
                                assertTrue("Expected bounded EPUB range requests", bookRequests.isNotEmpty())
                                assertTrue("Foliate requested the entire EPUB", bookRequests.all { it.startsWith("/book/epub-range/") })

                                val chapterStart = vm.state.value.tocEntries.first { it.href.contains("chapter-2.xhtml") }
                                withContext(Dispatchers.Main) { vm.navigateTo(chapterStart) }
                                await("second chapter start is visible") { visibleMarker(scenario, "SECOND_CHAPTER_MARKER paragraph 0.") }
                                val backwardStarted = SystemClock.elapsedRealtime()
                                withContext(Dispatchers.Main) { vm.pageBackward() }
                                await("previous chapter is visible") { visibleMarker(scenario, "FIRST_CHAPTER_MARKER") }
                                val backwardMs = SystemClock.elapsedRealtime() - backwardStarted
                                await("next chapter is read ahead of the forward turn") {
                                    bookRangeRequests().drop(bookRequests.size).any { it in bookRequests }
                                }
                                val forwardStarted = SystemClock.elapsedRealtime()
                                withContext(Dispatchers.Main) { vm.pageForward() }
                                await("next chapter is visible") { visibleMarker(scenario, "SECOND_CHAPTER_MARKER") }
                                val forwardMs = SystemClock.elapsedRealtime() - forwardStarted
                                Log.i("ReaderOfflineOpening", "large BookOrbit ${format.name} chapter boundary backwardMs=$backwardMs forwardMs=$forwardMs")
                            }
                        } finally {
                            component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
                            component.database().openHelper.writableDatabase.delete(
                                "epub_bridge_checkpoints", "bookKey LIKE ?", arrayOf("%|${connection.id}|%"))
                            file.delete()
                        }
                    }
                } finally {
                    component.connections().remove(connection.id)
                    directory.delete()
                }
            }
        } finally {
            profiles.switchProfile(original.profileId)
            fixtureProfile?.let { profiles.removeProfile(it) }
            if (!wasEnabled) profiles.disableProfiles()
        }
    }

    @Test
    fun grimmoryRestoresProgressWithoutUploadingUntilTheReaderMoves() = verifyFoliateProvider(BookSource.GRIMMORY)

    @Test
    fun siloRestoresProgressWithoutUploadingUntilTheReaderMoves() = verifyFoliateProvider(BookSource.SILO)

    @Test
    fun enveLibraryRestoresProgressWithoutUploadingUntilTheReaderMoves() = verifyFoliateProvider(BookSource.ENVE_LIBRARY)

    private fun verifyFoliateProvider(source: BookSource) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profiles = EntryPointAccessors.fromApplication(
            context, ProfileActivityBinding.DeviceEntryPoint::class.java,
        ).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { profiles.activeRuntime.value != null }
        }
        val original = checkNotNull(profiles.activeRuntime.value)
        val enabled = profiles.state.value.enabled
        val originalName = profiles.state.value.profiles.first { it.id == original.profileId }.name
        val archive = File.createTempFile("provider-resume", ".epub", context.cacheDir)
        try {
            writeEPUB(archive)
            val epub = archive.readBytes()
            val posted = AtomicReference<JSONObject?>()
            MockWebServer().use { server ->
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
                        fun download() = MockResponse().setHeader("Content-Type", "application/epub+zip").setBody(Buffer().write(epub))
                        val url = checkNotNull(request.requestUrl)
                        val path = url.encodedPath
                        val time = "2026-06-01T12:00:00Z"
                        val second = "42" in url.pathSegments || "412" in url.pathSegments ||
                            url.queryParameter("fileId") == "412"
                        val id = if (second) 42 else 41
                        val file = if (second) 412 else 411
                        val percent = if (second) 5 else 22
                        val write = posted.get()
                        return when (source) {
                            BookSource.GRIMMORY -> when (path) {
                                "/api/v1/books/$id" -> {
                                    val cfi = if (second) write?.optString("positionData") else null
                                    json("""{"id":$id,"title":"Fixture","primaryFile":{"id":$file,"bookType":"EPUB","fileName":"book.epub"},"lastReadTime":"$time","epubProgress":{"percentage":$percent,"cfi":${JSONObject.quote(cfi)},"updatedAt":"$time"}}""")
                                }
                                "/api/v1/books/$id/content" -> download()
                                "/api/v1/books/progress" -> {
                                    posted.set(JSONObject(request.body.readUtf8()).getJSONObject("fileProgress"))
                                    MockResponse().setResponseCode(204)
                                }
                                else -> MockResponse().setResponseCode(404)
                            }
                            BookSource.SILO -> when (path) {
                                "/api/v2/profiles" -> json("""{"items":[{"id":"reader","name":"Fixture","is_primary":true}]}""")
                                "/api/v2/user/libraries" -> json("""{"items":[{"id":"1","name":"Fixture","type":"ebooks"}]}""")
                                "/api/v2/catalog" -> json("""{"items":[]}""")
                                "/api/v2/progress" -> json("""{"items":[{"media_item_id":"41","updated_at":"$time"}]}""")
                                "/api/v2/catalog/items/$id" -> json(
                                    """{"content_id":"$id","title":"Fixture","type":"ebook","versions":[{"file_id":"$file","file_name":"book.epub","container":"epub"}],"user_data":{"position_seconds":7,"duration_seconds":100}}""",
                                )
                                "/api/v2/ebooks/$id/files/$file/read" -> download()
                                "/api/v2/ebooks/$id/progress" -> if (request.method == "PUT") {
                                    val body = JSONObject(request.body.readUtf8())
                                    posted.set(body)
                                    json("""{"progress":${body.put("content_id", "$id")}}""")
                                } else {
                                    val location = if (second) write?.getString("location") else "fraction:0.22"
                                    json("""{"progress":{"content_id":"$id","file_id":"$file","location":${JSONObject.quote(location)},"progress":${percent / 100.0},"updated_at":"$time"}}""")
                                }
                                else -> MockResponse().setResponseCode(404)
                            }
                            BookSource.ENVE_LIBRARY -> when (path) {
                                "/api/v1/books/$id" -> json(
                                    """{"id":$id,"title":"Fixture","files":[{"id":$file,"format":"epub","role":"primary"}]}""",
                                )
                                "/api/v1/books/files/$file/download" -> download()
                                "/api/v1/reading-progress" -> if (request.method == "PUT") {
                                    val body = JSONObject(request.body.readUtf8()).getJSONArray("writes").getJSONObject(0)
                                    posted.set(body)
                                    json("""{"results":[{"fileId":411,"status":"saved","progress":{"fileId":411,"percentage":${body.getDouble("percentage")},"text":${body.getJSONObject("text")},"narration":{}}}]}""")
                                } else {
                                    val locator = if (second) write?.getJSONObject("text")?.getJSONObject("locator") else null
                                    json("""{"items":[{"fileId":$file,"percentage":$percent,"text":{"updatedAt":"$time","locator":$locator},"narration":{}}]}""")
                                }
                                else -> MockResponse().setResponseCode(404)
                            }
                            else -> error("Unexpected fixture provider $source")
                        }
                    }
                }
                server.start()
                if (!enabled) profiles.setupOwner(originalName, null, null)
                var profileId: String? = null
                try {
                    profileId = profiles.addProfile("${source.displayName} resume verification", FamilyProfileRole.ADULT).id
                    profiles.switchProfile(profileId)
                    val component = checkNotNull(profiles.activeRuntime.value).component
                    val connection = ProviderConnection(
                        "resume-fixture", source, "Fixture", server.url("/").toString().trimEnd('/'),
                        "fixture", urlScheme = UrlScheme.HTTP,
                    )
                    component.serverSync().setEnabled(true)
                    component.connections().upsert(connection)
                    fun openBook(id: String) = EbookReaderActivity.createIntent(
                        context, id, source, connection.id, "External progress", "Fixture", "EPUB", null, 0f,
                    )
                    val books = listOf("41", "42").map { id ->
                        Book(id, "External progress", source = source, connectionId = connection.id,
                            mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB")
                    }
                    val previousDate = java.time.Instant.parse("2026-05-01T12:00:00Z").toEpochMilli()
                    val oldLocator = """{"providerFileId":"411","href":"","type":"application/xhtml+xml","locations":{"cfi":"epubcfi(/6/2!/4/6/1:2)","enveSourceEngine":"foliate","totalProgression":0.07}}"""
                    val seeded = books.first().copy(
                        readProgress = 0.07f, epubProgress = 0.07f, epubLocator = oldLocator, lastReadTime = previousDate,
                    )
                    component.bookCacheDao().upsert(listOf(seeded.toCachedBook(), books.last().toCachedBook()))
                    if (source == BookSource.GRIMMORY || source == BookSource.SILO) {
                        component.recentlyPlayedSyncService().sync(ServerStatusSyncTrigger.MANUAL_SYNC)
                        val cached = checkNotNull(component.bookCacheDao().getByCacheKey(seeded.uniqueKey))
                        assertEquals(0.22f, checkNotNull(cached.epubProgress), 0.001f)
                        assertEquals(null, EpubBridgeCheckpointCodec.cfi(cached.epubLocator))
                        assertEquals("Background sync must not upload progress", null, posted.get())
                    }
                    if (source == BookSource.SILO) {
                        val shelf = component.aggregator().getHomeSnapshot().getOrThrow().continueReading
                        assertEquals(0.22f, checkNotNull(shelf.single().epubProgress), 0.001f)
                    }
                    val paragraph = Regex("paragraph ([0-9]+)")
                    val savedPage = ActivityScenario.launch<EbookReaderActivity>(openBook("41")).use { scenario ->
                        val vm = awaitReader(scenario, "FIRST_CHAPTER_MARKER", 20_000L, ReaderEngineKind.FOLIATE)
                        await("${source.displayName} restored near 22 percent") {
                            vm.openRestoreSettled && abs(vm.currentReadingProgress() - 0.22) < 0.06 &&
                                paragraph.findAll(visibleText(scenario)).any { it.groupValues[1].toInt() in 22..49 }
                        }
                        delay(5_500)
                        assertEquals("Opening must not upload progress", null, posted.get())
                        val restored = vm.currentReadingProgress()
                        withContext(Dispatchers.Main) { vm.pageForward() }
                        await("Foliate advanced beyond the restored page") { vm.currentReadingProgress() > restored + 0.001 }
                        await("${source.displayName} saved the page turn") { posted.get() != null }
                        val body = checkNotNull(posted.get())
                        when (source) {
                            BookSource.GRIMMORY -> {
                                assertEquals(411, body.getInt("bookFileId"))
                                assertTrue(EpubBridgeCheckpointCodec.isFullEpubCfi(body.getString("positionData")))
                            }
                            BookSource.SILO -> {
                                assertEquals("411", body.getString("file_id"))
                                assertTrue(EpubBridgeCheckpointCodec.isFullEpubCfi(body.getString("location")))
                            }
                            BookSource.ENVE_LIBRARY -> {
                                assertEquals(411, body.getInt("fileId"))
                                assertTrue(body.getJSONObject("text").getJSONObject("locator").getString("href").isNotBlank())
                            }
                            else -> error("Unexpected fixture provider $source")
                        }
                        paragraph.findAll(visibleText(scenario)).map { it.groupValues[1] }.toList()
                            .also { assertTrue(it.isNotEmpty()) }
                    }
                    ActivityScenario.launch<EbookReaderActivity>(openBook("42")).use { scenario ->
                        val vm = awaitReader(scenario, "FIRST_CHAPTER_MARKER", 20_000L, ReaderEngineKind.FOLIATE)
                        await("${source.displayName} restored the saved passage despite the different percentage") {
                            vm.openRestoreSettled && paragraph.findAll(visibleText(scenario))
                                .map { it.groupValues[1] }.toList() == savedPage
                        }
                    }
                } finally {
                    profiles.switchProfile(original.profileId)
                    profileId?.let { profiles.removeProfile(it) }
                    if (!enabled) profiles.disableProfiles()
                }
            }
        } finally {
            archive.delete()
        }
    }

    @Test
    fun storytellerLiteralFragmentSurvivesLayoutChange() = runBlocking {
        checkStorytellerRestore("c4NP.xhtml-s225", 35..35)
    }

    @Test
    fun storytellerMissingFragmentKeepsChapterProgressAfterLayoutChange() = runBlocking {
        checkStorytellerRestore("missing.xhtml-s225", 30..40)
    }

    @Test
    fun storytellerFragmentOverridesStaleSelectorAndProgression() = runBlocking {
        checkStorytellerRestore("other.xhtml-s42", 60..60, selector = "#outdated:id")
    }

    @Test
    fun storytellerFragmentWithoutSelectorSurvivesLayoutChange() = runBlocking {
        checkStorytellerRestore("other.xhtml-s42", 60..60, selector = null)
    }

    private suspend fun checkStorytellerRestore(fragment: String, expected: IntRange, selector: String? = "#$fragment") {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coordinator = EntryPointAccessors.fromApplication(context,
            ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { coordinator.activeRuntime.value != null }
        }
        val component = checkNotNull(coordinator.activeRuntime.value).component
        val lastOpened = component.lastOpenedBookStore()
        val previous = lastOpened.lastOpenedBookKey.first()
        val id = UUID.randomUUID().toString()
        val locations = JSONObject().put("progression", 0.44).put("totalProgression", 0.72)
            .put("fragments", JSONArray().put(fragment)).put("cssSelector", selector)
        val locator = JSONObject().put("href", "chapter-2.xhtml").put("type", "application/xhtml+xml")
            .put("locations", locations)
        val timestamp = System.currentTimeMillis()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.method == "GET" && request.path == "/api/v2/books/$id/positions") {
                        MockResponse().setHeader("Content-Type", "application/json")
                            .setBody("""{"timestamp":$timestamp,"locator":$locator}""")
                    } else MockResponse().setResponseCode(404)
            }
            server.start()
            val connection = ProviderConnection(UUID.randomUUID().toString(), BookSource.STORYTELLER, "Fixture",
                server.url("/").toString().trimEnd('/'), "", urlScheme = UrlScheme.HTTP)
            val book = Book(id = id, title = "Storyteller opening", source = connection.source,
                connectionId = connection.id, mediaType = AppMediaType.EBOOK, primaryFileType = "READALOUD", isDownloaded = true)
            val storage = component.comicStorage()
            component.connections().upsert(connection)
            try {
                val temp = storage.createTempFile(book.offlineDownloadKey, "epub")
                writeEPUB(temp)
                storage.commit(temp)
                storage.saveManifest(book)
                component.bookCacheDao().upsert(listOf(book.toCachedBook()))
                val intent = EbookReaderActivity.createIntent(context, id, book.source, connection.id,
                    book.title, "Fixture", "READALOUD", null, 0f)
                ActivityScenario.launch<EbookReaderActivity>(intent).use { scenario ->
                    val vm = awaitReader(scenario, "SECOND_CHAPTER_MARKER")
                    await("Storyteller restore confirmed") { withContext(Dispatchers.Main) { vm.openRestoreSettled } }
                    suspend fun checkPage(stage: String): List<Int> {
                        val visible = visibleText(scenario)
                        val paragraphs = Regex("paragraph ([0-9]+)").findAll(visible).map { it.groupValues[1].toInt() }.toList()
                        assertTrue("$stage: expected $expected, saw $paragraphs", paragraphs.any { it in expected })
                        return paragraphs
                    }
                    val before = checkPage("Before reflow")
                    scenario.onActivity { activity ->
                        val nav = activity.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().single()
                        val prefs = vm.state.value.prefs
                        vm.preserveReadiumPositionAcross {
                            nav.submitPreferences(prefs.copy(fontSize = prefs.fontSize * 1.6f).toEpubPreferences())
                        }
                    }
                    delay(1200)
                    val after = checkPage("After reflow")
                    assertTrue("Font change did not repaginate the text: $after", before != after)
                }
            } finally {
                component.connections().remove(connection.id)
                storage.removeDownload(book.offlineDownloadKey)
                component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
                component.database().openHelper.writableDatabase.delete(
                    "epub_bridge_checkpoints", "bookKey LIKE ?", arrayOf("%|$id|%"))
                if (lastOpened.lastOpenedBookKey.first() == book.uniqueKey) {
                    if (previous == null) lastOpened.forget(book.uniqueKey)
                    else lastOpened.record(previous.substringAfter(':'), BookSource.LOCAL, previous.substringBefore(':'))
                }
            }
        }
    }

    @Test
    fun downloadedGrimmoryEpubRendersWhenItsServerStopsResponding() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coordinator = EntryPointAccessors.fromApplication(context,
            ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { coordinator.activeRuntime.value != null }
        }
        val component = checkNotNull(coordinator.activeRuntime.value).component
        val lastOpened = component.lastOpenedBookStore()
        val previous = lastOpened.lastOpenedBookKey.first()
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { stalled ->
            val connection = ProviderConnection(UUID.randomUUID().toString(), BookSource.GRIMMORY, "Fixture",
                "http://127.0.0.1:${stalled.localPort}", "", urlScheme = UrlScheme.HTTP)
            val book = Book(id = "offline-${UUID.randomUUID()}", title = "Downloaded EPUB", source = connection.source,
                connectionId = connection.id, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB", isDownloaded = true)
            val storage = component.comicStorage()
            component.connections().upsert(connection)
            try {
                val temp = storage.createTempFile(book.offlineDownloadKey, "epub")
                writeEPUB(temp)
                storage.commit(temp)
                storage.saveManifest(book)
                component.bookCacheDao().upsert(listOf(book.toCachedBook()))
                val intent = EbookReaderActivity.createIntent(context, book.id, book.source, connection.id,
                    book.title, "Fixture", "EPUB", null, 0f)
                val start = SystemClock.elapsedRealtime()
                ActivityScenario.launch<EbookReaderActivity>(intent).use {
                    val vm = awaitReader(it, "FIRST_CHAPTER_MARKER", engine = ReaderEngineKind.FOLIATE)
                    assertTrue("Downloaded Grimmory EPUB exceeded open budget",
                        SystemClock.elapsedRealtime() - start < 10_000L)
                    checkFoliateTools(it, vm)
                }
            } finally {
                component.connections().remove(connection.id)
                storage.removeDownload(book.offlineDownloadKey)
                component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
                if (lastOpened.lastOpenedBookKey.first() == book.uniqueKey) {
                    if (previous == null) lastOpened.forget(book.uniqueKey)
                    else lastOpened.record(previous.substringAfter(':'), BookSource.LOCAL, previous.substringBefore(':'))
                }
            }
        }
    }

    @Test
    fun benchmarkGrimmoryColdOpenAgainstChapterDelivery() = runBlocking<Unit> {
        assumeTrue(
            InstrumentationRegistry.getArguments().getString("grimmoryOpenBenchmark") == "true",
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coordinator = EntryPointAccessors.fromApplication(context,
            ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { coordinator.activeRuntime.value != null }
        }
        val component = checkNotNull(coordinator.activeRuntime.value).component
        val lastOpened = component.lastOpenedBookStore()
        val previous = lastOpened.lastOpenedBookKey.first()
        val chapterContent = chapter("FIRST_CHAPTER_MARKER")
        val image = Bitmap.createBitmap(1_400, 1_000, Bitmap.Config.ARGB_8888)
        val random = Random(97)
        image.setPixels(IntArray(image.width * image.height) { random.nextInt() or 0xFF000000.toInt() },
            0, image.width, 0, 0, image.width, image.height)
        val illustratedPage = ByteArrayOutputStream().use { data ->
            try {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, data))
                data.toByteArray()
            } finally {
                image.recycle()
            }
        }
        val archive = File.createTempFile("grimmory-open", ".epub", context.cacheDir)
        try {
            writeEPUB(archive, illustratedPage)
            val bytes = archive.readBytes()
            MockWebServer().use { server ->
                val id = UUID.randomUUID().leastSignificantBits.ushr(33).toString()
                val detail = """{"id":$id,"title":"Opening benchmark","primaryFile":{"id":90002,"bookType":"EPUB","fileName":"benchmark.epub"}}"""
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.requestUrl?.encodedPath) {
                            "/api/v1/books/$id", "/api/v1/app/books/$id" -> MockResponse().setBody(detail)
                            "/api/v1/books/$id/content", "/api/v1/books/$id/download" -> MockResponse()
                                .setHeader("Content-Type", "application/epub+zip").setBody(Buffer().write(bytes))
                                .throttleBody(128 * 1024, 125, TimeUnit.MILLISECONDS)
                            "/api/v1/epub/$id/info" -> MockResponse()
                                .setBody("""{"spine":[{"href":"chapter-1.xhtml"},{"href":"chapter-2.xhtml"}]}""")
                            "/api/v1/epub/$id/file/chapter-1.xhtml" -> MockResponse()
                                .setHeader("Content-Type", "text/html; charset=utf-8").setBody(chapterContent)
                            else -> MockResponse().setResponseCode(404)
                        }
                }
                server.start()
                val connection = ProviderConnection(UUID.randomUUID().toString(), BookSource.GRIMMORY, "Opening benchmark",
                    server.url("/").toString(), "", urlScheme = UrlScheme.HTTP)
                val book = Book(id = id, title = "Opening benchmark", source = connection.source,
                    connectionId = connection.id, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB")
                component.connections().upsert(connection)
                try {
                    component.bookCacheDao().upsert(listOf(book.toCachedBook()))
                    val intent = EbookReaderActivity.createIntent(context, book.id, book.source, connection.id,
                        book.title, "Fixture", "EPUB", null, 0f)
                    val start = SystemClock.elapsedRealtime()
                    ActivityScenario.launch<EbookReaderActivity>(intent).use {
                        awaitReader(it, "FIRST_CHAPTER_MARKER", budgetMs = 30_000L, engine = ReaderEngineKind.FOLIATE)
                        Log.i("GrimmoryOpenBenchmark", "FOLIATE elapsedMs=${SystemClock.elapsedRealtime() - start} bytes=${bytes.size}")
                    }
                } finally {
                    component.connections().remove(connection.id)
                    component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
                    ReaderCachedSource.directory(component.storageLocations().cacheDirectory, book.source, connection.id).deleteRecursively()
                    if (lastOpened.lastOpenedBookKey.first() == book.uniqueKey) {
                        if (previous == null) lastOpened.forget(book.uniqueKey)
                        else lastOpened.record(previous.substringAfter(':'), BookSource.LOCAL, previous.substringBefore(':'))
                    }
                }

                val start = SystemClock.elapsedRealtime()
                val client = OkHttpClient()
                val infoUrl = server.url("/api/v1/epub/$id/info")
                val href = withContext(Dispatchers.IO) {
                    client.newCall(Request.Builder().url(infoUrl).build()).execute().use { response ->
                        check(response.isSuccessful)
                        JSONObject(checkNotNull(response.body).string()).getJSONArray("spine").getJSONObject(0).getString("href")
                    }
                }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    lateinit var webView: WebView
                    scenario.onActivity { activity ->
                        webView = WebView(activity).apply { settings.javaScriptEnabled = true }
                        activity.addContentView(webView, FrameLayout.LayoutParams(-1, -1))
                        webView.loadUrl(server.url("/api/v1/epub/$id/file/$href").toString())
                    }
                    try {
                        await("chapter delivery rendered the first chapter") {
                            javaScriptText(webView, VISIBLE_TEXT_SCRIPT).contains("FIRST_CHAPTER_MARKER")
                        }
                        Log.i("GrimmoryOpenBenchmark", "CHAPTER_PROTOTYPE elapsedMs=${SystemClock.elapsedRealtime() - start} bytes=${chapterContent.toByteArray().size}")
                    } finally {
                        scenario.onActivity {
                            (webView.parent as ViewGroup).removeView(webView)
                            webView.destroy()
                        }
                    }
                }
            }
        } finally {
            archive.delete()
        }
    }

    @Test
    fun cachedSourceNetworkPolicyIgnoresConnectivity() {
        assertTrue(!shouldUseReaderNetwork(hasOfflineSource = true, networkAvailable = true))
        assertTrue(!shouldUseReaderNetwork(hasOfflineSource = true, networkAvailable = false))
    }

    private suspend fun checkFoliateTools(scenario: ActivityScenario<EbookReaderActivity>, vm: ReaderViewModel) {
        val view = withContext(Dispatchers.Main) {
            var surface: WebView? = null
            scenario.onActivity { activity ->
                surface = webViews(activity.window.decorView).first { it.url?.endsWith("foliate-reader.html") == true }
            }
            requireNotNull(surface)
        }
        withContext(Dispatchers.Main) {
            assertTrue("Missing page preview", !vm.stripExcerpt(0.75f).isNullOrBlank())
            assertTrue("Missing bilingual text", vm.bilingualPage() != null)
            vm.runSearch("restoration")
        }
        await("Native Foliate search results") { vm.state.value.search.results.isNotEmpty() }
        val search = vm.state.value.search
        assertTrue(search.optionsAvailable)
        assertTrue("Missing unread classification", search.results.any { it.position == ReaderSearchPositionRelation.AHEAD })
        withContext(Dispatchers.Main) { vm.showSearch(false) }

        val click = """
            (() => {
                const doc = document.querySelector('foliate-view').renderer.getContents()[0].doc
                const link = doc.createElementNS('http://www.w3.org/1999/xhtml', 'a')
                link.setAttribute('href', 'chapter-2.xhtml#p1')
                link.setAttribute('role', 'doc-noteref')
                doc.body.appendChild(link)
                link.click()
                link.remove()
                return 'clicked'
            })()
        """.trimIndent()
        val original = vm.state.value.prefs.popupFootnotes
        try {
            suspend fun popup(enabled: Boolean) {
                withContext(Dispatchers.Main) { vm.updatePreferences(vm.state.value.prefs.copy(popupFootnotes = enabled)) }
                await("Footnote preference reached the renderer") {
                    javaScriptText(view, "document.querySelector('.footnote-overlay') === null").toBoolean()
                }
                assertTrue("Link was not tapped", javaScriptText(view, click) == "clicked")
            }
            popup(true)
            await("Footnote dialog") { javaScriptText(view, "!!document.querySelector('.footnote-overlay')").toBoolean() }
            assertTrue(vm.state.value.linkReturnLocator == null)
            popup(false)
            await("Internal link with footnotes off") {
                vm.state.value.linkReturnLocator != null && visibleMarker(scenario, "SECOND_CHAPTER_MARKER")
            }
            withContext(Dispatchers.Main) { vm.returnFromInternalLink() }
            await("Return to previous passage") { visibleMarker(scenario, "FIRST_CHAPTER_MARKER") }
        } finally {
            withContext(Dispatchers.Main) { vm.updatePreferences(vm.state.value.prefs.copy(popupFootnotes = original)) }
        }
    }

    private suspend fun awaitReader(
        scenario: ActivityScenario<EbookReaderActivity>, marker: String,
        budgetMs: Long = 10_000L, engine: ReaderEngineKind = ReaderEngineKind.READIUM,
    ): ReaderViewModel {
        var reader: ReaderViewModel? = null
        await("$engine rendered the restored chapter", budgetMs) {
            var correctEngine = false
            scenario.onActivity { activity ->
                reader = ViewModelProvider(activity)[ReaderViewModel::class.java]
                val readium = activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment }
                val foliate = webViews(activity.window.decorView).any {
                    it.url?.contains("/assets/foliate-reader.html") == true && it.isShown
                }
                correctEngine = when (engine) {
                    ReaderEngineKind.READIUM -> readium
                    ReaderEngineKind.FOLIATE -> foliate && !readium
                }
            }
            correctEngine && checkNotNull(reader).state.value.tocEntries.isNotEmpty() && visibleMarker(scenario, marker)
        }
        return checkNotNull(reader)
    }

    private suspend fun visibleMarker(scenario: ActivityScenario<EbookReaderActivity>, marker: String): Boolean =
        visibleText(scenario).contains(marker)

    private suspend fun visibleText(scenario: ActivityScenario<EbookReaderActivity>): String {
        val views = mutableListOf<WebView>()
        scenario.onActivity { activity ->
            views += webViews(activity.window.decorView).filter {
                it.isShown && it.getGlobalVisibleRect(Rect()) && it.width > 0 && it.height > 0
            }
        }
        return views.map { javaScriptText(it, VISIBLE_TEXT_SCRIPT) }.joinToString("\n")
    }

    private suspend fun javaScriptText(view: WebView, script: String): String {
        val result = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<String?> { continuation ->
                view.evaluateJavascript(script) { value ->
                    if (continuation.isActive) continuation.resume(value)
                }
            }
        }
        return runCatching { JSONArray("[$result]").optString(0) }.getOrDefault("")
    }

    private fun webViews(view: View): List<WebView> = when (view) {
        is WebView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { webViews(view.getChildAt(it)) }
        else -> emptyList()
    }

    private suspend fun await(description: String, budgetMs: Long = 10_000L, condition: suspend () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + budgetMs
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { description }
            delay(50)
        }
    }

    private fun writeEPUB(file: File, illustratedPage: ByteArray? = null, opening: String = "", paddingMiB: Int = 0) {
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            "package.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">offline-fixture</dc:identifier><dc:title>Offline fixture</dc:title><dc:language>en</dc:language><meta property="dcterms:modified">2026-10-29T00:00:00Z</meta></metadata><manifest><item id="one" href="chapter-1.xhtml" media-type="application/xhtml+xml"/><item id="two" href="chapter-2.xhtml" media-type="application/xhtml+xml"/><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>""",
            "nav.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="chapter-1.xhtml">One</a></li><li><a href="chapter-2.xhtml">Two</a></li></ol></nav></body></html>""",
            "chapter-1.xhtml" to chapter("FIRST_CHAPTER_MARKER").replace("<body>", "<body>$opening"),
            "chapter-2.xhtml" to chapter("SECOND_CHAPTER_MARKER")
                .replace("id='p2'", "id='c4NP' class='xhtml-s225'")
                .replace("paragraph 35.", "<span id='c4NP.xhtml-s225'>paragraph 35.</span>")
                .replace("paragraph 60.", "<span id='other.xhtml-s42'>paragraph 60.</span>"),
        )
        if (illustratedPage != null) {
            val images = (1..2).joinToString("") { """<item id="image$it" href="image-$it.png" media-type="image/png"/>""" }
            entries["package.opf"] = entries.getValue("package.opf").replace("</manifest>", "$images</manifest>")
            entries["chapter-2.xhtml"] = entries.getValue("chapter-2.xhtml")
                .replace("</body>", """<img src="image-1.png" alt="First illustration"/><img src="image-2.png" alt="Second illustration"/></body>""")
        }
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, text) in entries) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                val entry = ZipEntry(name)
                if (name == "mimetype") {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = java.util.zip.CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            if (illustratedPage != null) {
                for (index in 1..2) {
                    zip.putNextEntry(ZipEntry("image-$index.png"))
                    zip.write(illustratedPage)
                    zip.closeEntry()
                }
            }
            if (paddingMiB > 0) {
                zip.setLevel(Deflater.NO_COMPRESSION)
                zip.putNextEntry(ZipEntry("padding.bin"))
                val padding = ByteArray(1024 * 1024)
                repeat(paddingMiB) { zip.write(padding) }
                zip.closeEntry()
            }
        }
    }

    private fun chapter(marker: String): String = "<html xmlns='http://www.w3.org/1999/xhtml'><head><title>$marker</title></head><body>" +
        (0 until 80).joinToString("") { "<p id='p$it'>$marker paragraph $it. Synthetic reader opening and restoration fixture.</p>" } +
        "</body></html>"

    private companion object {
        val VISIBLE_TEXT_SCRIPT = """
            (() => {
                const visible = (r, w) => r.width > 0 && r.height > 0 && r.bottom > 0 && r.right > 0 && r.top < w.innerHeight && r.left < w.innerWidth;
                if (document.querySelector('foliate-view')) return window.enveReader.pageText();
                return Array.from(document.querySelectorAll('h1,h2,h3,h4,h5,h6,p'))
                    .filter(p => visible(p.getBoundingClientRect(), window))
                    .map(p => p.textContent).join('\n');
            })()
        """.trimIndent()
    }
}
