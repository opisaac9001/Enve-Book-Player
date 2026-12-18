package com.enve.app.ui.screens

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
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import dagger.hilt.android.EntryPointAccessors
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Random
import java.util.UUID
import java.util.concurrent.TimeUnit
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
    fun cachedLocalEPUBRendersRestoresAndSavesBeforeQuickCloseInReadium() = runBlocking {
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
        run {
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
                epubLocator = savedLocator, epubProgress = progress, lastReadTime = lastRead)
            try {
                var expectedProgress = 0f
                val firstStarted = SystemClock.elapsedRealtime()
                var scenario: ActivityScenario<EbookReaderActivity>? = ActivityScenario.launch(intent(locator, 0.5f, book.lastReadTime))
                try {
                    val opened = checkNotNull(scenario)
                    val vm = awaitReader(opened, "SECOND_CHAPTER_MARKER")
                    val elapsed = SystemClock.elapsedRealtime() - firstStarted
                    Log.i("ReaderOfflineOpening", "source=LOCAL stage=visible engine=Readium opening=0 ms=$elapsed")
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
                await("navigation saved after immediate close (Readium)", budgetMs = 5_000L) {
                    val saved = component.bookCacheDao().getById(id)
                    saved?.epubLocator?.contains("chapter-1.xhtml") == true &&
                        abs((saved.epubProgress ?: -1f) - expectedProgress) < 0.002f
                }
                val saved = checkNotNull(component.bookCacheDao().getById(id))
                val reopenStarted = SystemClock.elapsedRealtime()
                ActivityScenario.launch<EbookReaderActivity>(intent(saved.epubLocator,
                    checkNotNull(saved.epubProgress), saved.lastReadTime)).use { reopened ->
                    val vm = awaitReader(reopened, "FIRST_CHAPTER_MARKER")
                    val elapsed = SystemClock.elapsedRealtime() - reopenStarted
                    Log.i("ReaderOfflineOpening", "source=LOCAL stage=visible engine=Readium opening=1 ms=$elapsed")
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
                    awaitReader(it, "FIRST_CHAPTER_MARKER")
                    assertTrue("Downloaded Grimmory EPUB exceeded open budget",
                        SystemClock.elapsedRealtime() - start < 10_000L)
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
                        awaitReader(it, "FIRST_CHAPTER_MARKER", budgetMs = 30_000L)
                        Log.i("GrimmoryOpenBenchmark", "READIUM elapsedMs=${SystemClock.elapsedRealtime() - start} bytes=${bytes.size}")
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

    private suspend fun awaitReader(
        scenario: ActivityScenario<EbookReaderActivity>, marker: String,
        budgetMs: Long = 10_000L,
    ): ReaderViewModel {
        var reader: ReaderViewModel? = null
        await("Readium rendered the restored chapter", budgetMs) {
            var correctEngine = false
            scenario.onActivity { activity ->
                reader = ViewModelProvider(activity)[ReaderViewModel::class.java]
                correctEngine = activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment }
            }
            correctEngine && checkNotNull(reader).state.value.tocEntries.isNotEmpty() && visibleMarker(scenario, marker)
        }
        return checkNotNull(reader)
    }

    private suspend fun visibleMarker(scenario: ActivityScenario<EbookReaderActivity>, marker: String): Boolean {
        val views = mutableListOf<WebView>()
        scenario.onActivity { activity ->
            views += webViews(activity.window.decorView).filter {
                it.isShown && it.getGlobalVisibleRect(Rect()) && it.width > 0 && it.height > 0
            }
        }
        return views.any { javaScriptText(it, VISIBLE_TEXT_SCRIPT).contains(marker) }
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

    private fun writeEPUB(file: File, illustratedPage: ByteArray? = null) {
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            "package.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">offline-fixture</dc:identifier><dc:title>Offline fixture</dc:title><dc:language>en</dc:language><meta property="dcterms:modified">2026-10-29T00:00:00Z</meta></metadata><manifest><item id="one" href="chapter-1.xhtml" media-type="application/xhtml+xml"/><item id="two" href="chapter-2.xhtml" media-type="application/xhtml+xml"/><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>""",
            "nav.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="chapter-1.xhtml">One</a></li><li><a href="chapter-2.xhtml">Two</a></li></ol></nav></body></html>""",
            "chapter-1.xhtml" to chapter("FIRST_CHAPTER_MARKER"),
            "chapter-2.xhtml" to chapter("SECOND_CHAPTER_MARKER"),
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
        }
    }

    private fun chapter(marker: String): String = "<html xmlns='http://www.w3.org/1999/xhtml'><head><title>$marker</title></head><body>" +
        (0 until 80).joinToString("") { "<p id='p$it'>$marker paragraph $it. Synthetic reader opening and restoration fixture.</p>" } +
        "</body></html>"

    private companion object {
        val VISIBLE_TEXT_SCRIPT = """
            (() => {
                const visible = (r, w) => r.width > 0 && r.height > 0 && r.bottom > 0 && r.right > 0 && r.top < w.innerHeight && r.left < w.innerWidth;
                const docs = [document];
                return docs.flatMap(doc => Array.from(doc.querySelectorAll('p'))
                    .filter(p => visible(p.getBoundingClientRect(), doc.defaultView))
                    .map(p => p.textContent)).join('\n');
            })()
        """.trimIndent()
    }
}
