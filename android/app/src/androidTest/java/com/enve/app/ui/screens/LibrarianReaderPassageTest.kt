package com.enve.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.MainActivity
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import com.enve.app.data.librarian.LibrarianRemoteServerSettings
import com.enve.app.data.librarian.LibrarianEnginePreference
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.reader.ReaderEngineKind
import com.enve.engine.eink.EinkMode
import com.enve.engine.theme.HearthThemeMode
import com.enve.hearth.design.HearthPalette
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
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
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator

@RunWith(AndroidJUnit4::class)
class LibrarianReaderPassageTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val readerEngine = ReaderEngineKind.valueOf(
        InstrumentationRegistry.getArguments().getString("readerEngine") ?: ReaderEngineKind.READIUM.name,
    )

    @Test
    fun previewsSourceOverOriginalPageAndJumpsOnlyOnRequest() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val coordinator = EntryPointAccessors.fromApplication(context,
            ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("active profile") { coordinator.activeRuntime.value != null }
        }
        val component = checkNotNull(coordinator.activeRuntime.value).component
        val engine = component.librarianEngineManager()
        val prefs = component.preferencesFacade()
        val eink = component.einkFacade()
        val originalMode = prefs.themeMode.first()
        val originalOled = prefs.oledEnabled.first()
        val originalEink = EinkMode.valueOf(component.einkManager().displayMode.first().name)
        val originalEngine = engine.selectedPreference()
        val lastOpened = component.lastOpenedBookStore()
        val previousBook = lastOpened.lastOpenedBookKey.first()
        val paletteStyle = prefs.paletteStyle.first()
        val id = "librarian-qa-" + UUID.randomUUID()
        val cache = component.storageLocations().cacheDirectory
        val epub = File(cache, "ebooks/$id.epub")
        val locator = """{"enveSharedPosition":true,"href":"harbor.xhtml","type":"application/xhtml+xml","locations":{"progression":0,"totalProgression":0.5,"cssSelector":"#opening"}}"""
        val book = Book(id = id, title = "The Lantern at Greywater", source = BookSource.LOCAL,
            mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB", epubProgress = 0.5f,
            readProgress = 0.5f, epubLocator = locator, lastReadTime = System.currentTimeMillis())
        val originalPage = "harbor.xhtml"
        val citedPage = "bell.xhtml"
        val intent = EbookReaderActivity.createIntent(context, id, BookSource.LOCAL,
            title = book.title, author = "Enve", bookFormat = "EPUB", epubLocator = locator,
            epubProgress = 0.5f, lastReadTime = book.lastReadTime, readerEngine = readerEngine)
        try {
            epub.parentFile!!.mkdirs()
            writeBook(epub)
            component.bookCacheDao().upsert(listOf(book.toCachedBook()))
            engine.savePreference(LibrarianEnginePreference.LOCAL_EXTRACTIVE)
            prefs.setThemeMode(HearthThemeMode.INK)
            prefs.setOledEnabled(false)
            eink.setMode(EinkMode.OFF)
            ActivityScenario.launch<EbookReaderActivity>(intent).use { scenario ->
                var nav: EpubNavigatorFragment? = null
                var foliate: WebView? = null
                suspend fun position(): Locator? = when (readerEngine) {
                    ReaderEngineKind.READIUM -> nav?.currentLocator?.value
                    ReaderEngineKind.FOLIATE -> foliate?.let { view ->
                        val result = evaluate(view, "window.enveReader?.readingAnchor()")
                        result?.takeIf { it.startsWith("{") }?.let { Locator.fromJSON(JSONObject(it)) }
                    }
                }
                await("second chapter rendered in $readerEngine") {
                    scenario.onActivity { activity ->
                        nav = activity.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().firstOrNull()
                        if (readerEngine == ReaderEngineKind.FOLIATE) foliate = findFoliate(activity.window.decorView)
                    }
                    position()?.href.toString().endsWith(originalPage)
                }
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[ReaderViewModel::class.java]
                    if (!vm.state.value.showChrome) vm.toggleChrome()
                }
                click((hasText("Librarian") or hasContentDescription("Librarian")) and hasClickAction())
                click(hasText("Set up Librarian"))
                waitFor(hasText("API server", ignoreCase = true))
                snap("01-model-settings")
                click(hasText("Done"))
                click(hasText("Catch me up") and isEnabled())
                val sources = hasText("source passage", substring = true, ignoreCase = true) and hasClickAction()
                waitFor(sources)
                val source = hasText("Source 1", substring = true, ignoreCase = true) and hasClickAction()
                click(sources, scroll = true)
                waitFor(source)
                val originalPosition = checkNotNull(position())
                assertTrue(originalPosition.href.toString().endsWith(originalPage))
                suspend fun assertPageUnchanged() {
                    val current = checkNotNull(position())
                    assertEquals(originalPosition.href, current.href)
                    assertEquals(originalPosition.locations.progression, current.locations.progression)
                    assertEquals(originalPosition.locations.totalProgression, current.locations.totalProgression)
                    assertEquals(originalPosition.text.highlight, current.text.highlight)
                }

                suspend fun verifyTheme(name: String, mode: HearthThemeMode, oled: Boolean, paperDisplay: Boolean, color: Int) {
                    prefs.setThemeMode(mode)
                    prefs.setOledEnabled(oled)
                    eink.setMode(if (paperDisplay) EinkMode.ON else EinkMode.OFF)
                    val deadline = SystemClock.elapsedRealtime() + 25_000
                    while (true) {
                        compose.waitForIdle()
                        val bitmap = screen()
                        try {
                            val sampled = bitmap.getPixel(bitmap.width / 70, bitmap.height / 2)
                            if ((0..2).all { channel ->
                                val shift = channel * 8
                                abs(((sampled shr shift) and 255) - ((color shr shift) and 255)) <= 3
                            }) break
                            check(SystemClock.elapsedRealtime() < deadline) {
                                "$name background was %08x, expected %08x; mode=%s oled=%s e-ink=%s".format(
                                    sampled, color, prefs.themeMode.first(), prefs.oledEnabled.first(), eink.state.value.mode,
                                )
                            }
                        } finally { bitmap.recycle() }
                        delay(100)
                    }
                    snap(name)
                }
                verifyTheme("02-chat-paper", HearthThemeMode.PAPER, false, false, HearthPalette.paper(style = paletteStyle).bgElevated.toArgb())
                verifyTheme("03-chat-oled", HearthThemeMode.INK, true, false, HearthPalette.oled(style = paletteStyle).bgElevated.toArgb())
                verifyTheme("04-chat-monochrome", HearthThemeMode.INK, false, true, HearthPalette.eink().bgElevated.toArgb())
                verifyTheme("05-chat-ink", HearthThemeMode.INK, false, false, HearthPalette.ink(style = paletteStyle).bgElevated.toArgb())

                click(source, scroll = true)
                waitFor(hasContentDescription("Close passage"))
                waitFor(hasText("brass lantern", substring = true, ignoreCase = true))
                assertPageUnchanged()
                compose.onNode(hasText("brass lantern", substring = true, ignoreCase = true))
                    .performTouchInput { click() }
                snap("06-source-over-reader")
                click(hasContentDescription("Expand passage"))
                click(hasContentDescription("Collapse passage"))
                waitFor(hasContentDescription("Expand passage"))
                assertPageUnchanged()
                click(hasContentDescription("Close passage"))
                waitFor(source)
                assertPageUnchanged()
                click(source, scroll = true)
                click(hasText("Open in book"))
                await("explicit jump opened the cited chapter") { position()?.href.toString().endsWith(citedPage) }
                snap("07-open-in-book")
                if (readerEngine == ReaderEngineKind.FOLIATE) {
                    val selected = evaluate(checkNotNull(foliate), """
                        (() => {
                            const view = document.querySelector('foliate-view');
                            const doc = view?.lastLocation?.range?.startContainer?.ownerDocument;
                            const node = doc?.querySelector('p:last-of-type')?.firstChild;
                            const offset = node?.textContent?.indexOf('Mara') ?? -1;
                            if (offset < 0) return false;
                            const range = doc.createRange();
                            range.setStart(node, offset);
                            range.setEnd(node, offset + 4);
                            const selection = doc.defaultView.getSelection();
                            selection.removeAllRanges();
                            selection.addRange(range);
                            return selection.toString() === 'Mara';
                        })()
                    """.trimIndent())
                    assertEquals("true", selected)
                    waitFor(hasContentDescription("Define"))
                    val lookup = hasText("Who is this?") or hasContentDescription("Who is this?")
                    if (compose.onAllNodes(lookup).fetchSemanticsNodes().isEmpty()) click(hasContentDescription("More"))
                    click(lookup)
                    waitFor(hasText("Who or what is Mara?"))
                    waitFor(hasText("source passage", substring = true, ignoreCase = true) and hasClickAction())
                    snap("08-name-lookup")
                    click(hasContentDescription("Close the Librarian"))
                } else {
                    val originalServer = engine.remoteServerSettings()
                    try {
                        MockWebServer().use { server ->
                            engine.saveRemoteServerSettings(LibrarianRemoteServerSettings(server.url("/v1").toString(), "test-model"), null)
                            engine.savePreference(LibrarianEnginePreference.REMOTE_SERVER)
                            scenario.onActivity { activity ->
                                val vm = ViewModelProvider(activity)[ReaderViewModel::class.java]
                                vm.navigateTo(vm.state.value.tocEntries.first { it.href.endsWith(originalPage) })
                                if (!vm.state.value.showChrome) vm.toggleChrome()
                            }
                            await("returned to the harbor") { position()?.href.toString().endsWith(originalPage) }
                            click((hasText("Librarian") or hasContentDescription("Librarian")) and hasClickAction())
                            val question = "What did Ivo give Mara?"
                            waitFor(hasSetTextAction() and isEnabled())
                            compose.onNode(hasSetTextAction()).performTextInput(question)
                            click(hasContentDescription("Send question"))
                            click(hasText("Cancel"))
                            assertEquals(0, server.requestCount)
                            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"{\"answer\":\"Ivo gave Mara a lantern.\",\"sources\":[1]}"}}]}"""))
                            click(hasContentDescription("Send question"))
                            click(hasText("Allow and send"))
                            waitFor(hasText("Ivo gave Mara a lantern."))
                            val request = server.takeRequest()
                            assertEquals("/v1/chat/completions", request.path)
                            val payload = request.body.readUtf8()
                            assertTrue(payload.contains(question))
                            assertTrue(payload.contains("brass lantern"))
                            assertFalse(payload.contains("A gull circled"))
                            assertFalse(payload.contains("Catch me up"))
                            assertEquals(1, server.requestCount)
                            click(hasContentDescription("Close the Librarian"))
                        }
                    } finally {
                        engine.saveRemoteServerSettings(originalServer, null)
                    }
                }
            }
        } finally {
            engine.savePreference(originalEngine)
            prefs.setThemeMode(originalMode)
            prefs.setOledEnabled(originalOled)
            eink.setMode(originalEink)
            component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
            component.database().openHelper.writableDatabase.delete("epub_bridge_checkpoints", "bookKey LIKE ?", arrayOf("%|$id|%"))
            if (lastOpened.lastOpenedBookKey.first() == book.uniqueKey) {
                if (previousBook == null) lastOpened.forget(book.uniqueKey)
                else lastOpened.record(previousBook.substringAfter(':'), BookSource.LOCAL, previousBook.substringBefore(':'))
            }
            component.librarianConversationStore().clear("LOCAL:$id")
            if (epub.exists()) {
                val digest = MessageDigest.getInstance("SHA-256")
                fun hex(bytes: ByteArray) = digest.digest(bytes).joinToString("") { "%02x".format(it) }
                val contextKey = "LOCAL:$id:epub-paragraphs:${hex(epub.readBytes())}"
                val folder = hex(contextKey.toByteArray(Charsets.UTF_8))
                File(component.storageLocations().filesDirectory, "enve-librarian/ebook-contexts/$folder").deleteRecursively()
            }
            File(cache, "normalized-ebooks/$id.epub").delete()
            epub.delete()
        }
    }

    private fun findFoliate(view: View): WebView? = when (view) {
        is WebView -> view.takeIf { it.isShown && it.url?.endsWith("/assets/foliate-reader.html") == true }
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findFoliate(view.getChildAt(it)) }
        else -> null
    }

    private suspend fun evaluate(view: WebView, script: String): String? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { waiting ->
            view.evaluateJavascript(script) { value -> if (waiting.isActive) waiting.resume(value) }
        }
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(25_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(matcher: SemanticsMatcher, scroll: Boolean = false) {
        waitFor(matcher)
        val node = compose.onNode(matcher)
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private suspend fun await(description: String, condition: suspend () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { description }
            delay(100)
        }
    }

    private fun screen(): Bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())

    private suspend fun snap(name: String) {
        if (InstrumentationRegistry.getArguments().getString("screenshots") != "true") return
        compose.mainClock.advanceTimeBy(2_500)
        compose.waitForIdle()
        delay(1_800)
        val bitmap = screen()
        try {
            val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "librarian-qa")
            check(dir.isDirectory || dir.mkdirs())
            val filename = if (readerEngine == ReaderEngineKind.FOLIATE) "foliate-$name" else name
            File(dir, "$filename.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun writeBook(file: File) {
        fun chapter(title: String, body: String) =
            """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>$title</title></head><body><h1 id="opening">$title</h1>$body</body></html>"""
        val contents = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            "book.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">greywater</dc:identifier><dc:title>The Lantern at Greywater</dc:title><dc:language>en</dc:language><meta property="dcterms:modified">2026-10-29T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="one" href="bell.xhtml" media-type="application/xhtml+xml"/><item id="two" href="harbor.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>""",
            "nav.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="bell.xhtml">The Bell Tower</a></li><li><a href="harbor.xhtml">The Waiting Harbor</a></li></ol></nav></body></html>""",
            "bell.xhtml" to chapter("The Bell Tower", "<p>Mara climbed the bell tower before the fog reached Greywater.</p><p>Inside the belfry, Ivo handed her a brass lantern and showed her the harbor signal.</p><p>When the bell fell silent, Mara and Ivo carried the lantern down to the empty pier.</p>"),
            "harbor.xhtml" to chapter("The Waiting Harbor", "<p>At the water’s edge, Mara listened for a boat she could no longer see.</p><p>A gull circled the pilings. Ivo drew his coat against the wind and watched the channel.</p><p>Across the inlet a lamp flickered, then held steady.</p>"),
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            contents.forEach { (name, value) ->
                val bytes = value.toByteArray(Charsets.UTF_8)
                val entry = ZipEntry(name)
                if (name == "mimetype") {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }
}
