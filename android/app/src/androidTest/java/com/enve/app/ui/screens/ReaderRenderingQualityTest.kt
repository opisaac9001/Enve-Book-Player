package com.enve.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.MainActivity
import com.enve.app.R
import com.enve.app.data.librarian.LibrarianEnginePreference
import com.enve.app.data.librarian.LibrarianRemoteServerSettings
import com.enve.app.data.repository.CustomFontRepository.Variant
import com.enve.app.data.reader.ReaderPreferences
import com.enve.app.data.reader.ReaderTheme
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.app.viewmodel.TocEntry
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.reader.ReaderEngineKind
import dagger.hilt.android.EntryPointAccessors
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import kotlin.coroutines.resume
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ReaderRenderingQualityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @OptIn(ExperimentalReadiumApi::class)
    @Test
    fun paragraphIndentIsForwardedToReadium() {
        val preferences = ReaderPreferences(paragraphIndent = 1.5f)

        assertEquals(1.5, preferences.toEpubPreferences().paragraphIndent!!, 0.0)
    }

    @Test
    fun jpegOrientationMatchesTheInlineImage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("reader-orientation", ".jpg", context.cacheDir)
        try {
            val image = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            image.recycle()
            android.media.ExifInterface(file.path).apply {
                setAttribute(android.media.ExifInterface.TAG_ORIENTATION, "6")
                saveAttributes()
            }
            val decoded = checkNotNull(com.enve.app.ui.screens.reader.ReaderIllustrationLoader.decode(file.readBytes()))
            assertEquals(100, decoded.width)
            assertEquals(200, decoded.height)
            decoded.recycle()
        } finally { file.delete() }
    }

    @Test
    fun defineMatchesTheSelectedSentence() = runBlocking {
        withRenderingFixture { scenario, reader, _ ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            val profiles = EntryPointAccessors.fromApplication(context, ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
            val component = checkNotNull(profiles.activeRuntime.value).component
            val dictionaries = component.installedDictionariesStore()
            val slug = "context-test-" + UUID.randomUUID()
            val directory = File(component.storageLocations().filesDirectory, "StarDict/$slug")
            check(directory.mkdirs())
            val word = "tarnwick"
            val meaning = "A landing place beside a river."
            val html = "<ol><li>An office that lends money.</li><li>$meaning</li></ol>".toByteArray()
            val engines = component.librarianEngineManager()
            val previousEngine = engines.selectedPreference()
            val previousServer = engines.remoteServerSettings()
            val offlineOnly = component.preferences().vocabOfflineOnly.first()
            val originalAutoSave = component.preferences().vocabAutoLogLookups.first()
            val repo = component.vocabRepository()
            val existing = repo.getAll().filter { it.word == word }.map { it.id }.toSet()
            val server = MockWebServer()
            try {
                engines.saveRemoteServerSettings(LibrarianRemoteServerSettings(server.url("/v1").toString(), "fixture"), null)
                engines.savePreference(LibrarianEnginePreference.REMOTE_SERVER)
                component.preferences().setVocabOfflineOnly(false)
                directory.resolve("context.dict").writeBytes(html)
                DataOutputStream(directory.resolve("context.idx").outputStream()).use {
                    it.writeBytes(word)
                    it.writeByte(0)
                    it.writeInt(0)
                    it.writeInt(html.size)
                }
                directory.resolve("context.ifo").writeText(
                    "StarDict's dict ifo file\nversion=2.4.2\nwordcount=1\nidxfilesize=17\nbookname=Reader test\nsametypesequence=h\n",
                )
                dictionaries.refresh()
                component.preferences().setVocabAutoLogLookups(false)
                var target: Pair<WebView, JSONObject>? = null
                await("word visible") {
                    target = dom(scenario, rectScript("context-word"))
                    target != null
                }
                val (x, y) = withContext(Dispatchers.Main) { windowPoint(checkNotNull(target)) }
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    scenario.onActivity { activity ->
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        activity.dispatchTouchEvent(event)
                        event.recycle()
                    }
                    if (action == MotionEvent.ACTION_DOWN) delay(850)
                }
                await("selection toolbar") { reader.state.value.selectionText == word }
                compose.onNodeWithContentDescription("Define").performClick()
                await("contextual lookup") { reader.state.value.definition?.loading == false }
                compose.onNodeWithText("Likely meaning", ignoreCase = true).assertExists()
                compose.onNodeWithText(meaning).assertExists()
                compose.onNodeWithText("Save meaning").performClick()
                await("saved dictionary sense") { repo.getAll().any { it.word == word && it.definitionSnapshot == meaning && it.id !in existing } }
                val card = repo.getAll().single { it.word == word && it.id !in existing }
                compose.onNodeWithText("Explain in context").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Allow and send").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Cancel").performClick()
                assertEquals(0, server.requestCount)
                val explanation = "Here it means the landing place by the river."
                server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"$explanation"}}]}"""))
                compose.onNodeWithText("Explain in context").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Allow and send").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Allow and send").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText(explanation).fetchSemanticsNodes().isNotEmpty() }
                val request = server.takeRequest()
                assertEquals("/v1/chat/completions", request.path)
                val messages = JSONObject(request.body.readUtf8()).getJSONArray("messages")
                assertEquals(2, messages.length())
                val prompt = messages.getJSONObject(1).getString("content")
                assertTrue(prompt.contains(word) && prompt.contains("river"))
                assertTrue(!prompt.contains("Synthetic rendering fixture") && !prompt.contains("WIDEWIDE"))
                compose.onNodeWithText("Save meaning").performClick()
                await("model explanation saved") { repo.getAll().any { it.id == card.id && it.definitionSnapshot == explanation } }
                assertEquals(card.copy(definitionSnapshot = explanation), repo.getAll().single { it.id == card.id })
            } finally {
                engines.saveRemoteServerSettings(previousServer, null)
                engines.savePreference(previousEngine)
                component.preferences().setVocabOfflineOnly(offlineOnly)
                server.shutdown()
                component.preferences().setVocabAutoLogLookups(originalAutoSave)
                dictionaries.delete(slug)
                repo.getAll().filter { it.word == word && it.id !in existing && it.bookStableId.startsWith("render-quality-") }
                    .forEach { repo.delete(it.id) }
            }
        }
    }

    @Test
    fun darkThemesKeepPublisherTextVisible() = runBlocking {
        withRenderingFixture { scenario, reader, baseline ->
            val preferences = baseline.copy(publisherStyles = true, studio = baseline.studio.copy(customTheme = null))
            for (theme in listOf(ReaderTheme.DARK, ReaderTheme.OLED, ReaderTheme.LIGHT)) {
                withContext(Dispatchers.Main) { reader.updatePreferences(preferences.copy(theme = theme)) }
                val dark = theme != ReaderTheme.LIGHT
                await("publisher text contrast in $theme") {
                    val paint = dom(scenario, TEXT_PAINT)?.second ?: return@await false
                    val expectedColor = if (dark) preferences.copy(theme = theme).primaryTextColor else Color.BLACK
                    Color.parseColor(paint.getString("ink-inline")) == expectedColor &&
                        listOf("ink-class", "ink-fill").all { id ->
                            (Color.red(Color.parseColor(paint.getString(id))) >= 150) == dark
                        }
                }
                val paint = checkNotNull(dom(scenario, TEXT_PAINT)).second
                assertEquals("#000000", paint.getString("panel"))
                assertEquals("rgb(20, 90, 50)", paint.getString("diagram"))
            }
        }
    }

    @Test
    fun oversizedContentIllustrationsAndPinchWork() = runBlocking {
        withRenderingFixture { scenario, reader, baseline ->
            withContext(Dispatchers.Main) {
                reader.updatePreferences(baseline.copy(publisherStyles = true, fontSize = 1f, scroll = false))
            }
            var metrics: JSONObject? = null
            await("oversized DOM content fitted") {
                metrics = dom(scenario, FIT_METRICS)?.second
                val m = metrics ?: return@await false
                m.optDouble("wideMax", 0.0) > 20 && m.optDouble("preMax", 0.0) > 20 &&
                    m.optDouble("wideMax", Double.POSITIVE_INFINITY) <= m.optDouble("available", 0.0) + 2 &&
                    m.optDouble("preMax", Double.POSITIVE_INFINITY) <= m.optDouble("preAvailable", 0.0) + 2
            }
            val fitted = checkNotNull(metrics)
            assertTrue(fitted.getDouble("wideMax") > 20)
            assertTrue(fitted.getDouble("preMax") > 20)
            assertTrue(abs(fitted.getDouble("smallWidth") - 128.0) < 2.0)
            assertEquals("auto", fitted.getString("smallLayout"))
            assertTrue(!fitted.getBoolean("smallHasFitAttribute"))
            assertEquals("7px", fitted.getString("smallInlineSpacing"))
            withContext(Dispatchers.Main) {
                reader.navigateTo(TocEntry("image-fixture", "Illustration", "image.xhtml", 0))
            }
            var image: Pair<WebView, JSONObject>? = null
            await("raster image visible") {
                image = dom(scenario, imageRectScript())
                image != null
            }
            await("illustration location observed") { reader.state.value.currentTocEntryId?.contains("image.xhtml") == true }
            delay(400)
            val beforeViewer = withContext(Dispatchers.Main) { reader.currentReadingProgress() }
            val beforeSection = reader.state.value.currentTocEntryId
            val imageTarget = checkNotNull(image)
            tap(scenario, imageTarget)
            compose.waitUntil(timeoutMillis = 5_000L) {
                compose.onAllNodesWithText("Synthetic figure caption").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Synthetic figure caption").assertIsDisplayed()
            compose.onNodeWithContentDescription("Synthetic raster diagram").assertIsDisplayed()
            compose.onNodeWithContentDescription(ApplicationProvider.getApplicationContext<Context>().getString(R.string.close_illustration)).performClick()
            await("reader restored after illustration dismissal") { dom(scenario, imageRectScript()) != null }
            assertTrue("Viewer moved from $beforeViewer to ${reader.currentReadingProgress()}", abs(withContext(Dispatchers.Main) { reader.currentReadingProgress() } - beforeViewer) < 0.002)
            assertEquals(beforeSection, reader.state.value.currentTocEntryId)
            val text = checkNotNull(dom(scenario, textRectScript()))
            val priorFont = text.second.getDouble("fontSize")
            val priorScale = reader.state.value.prefs.fontSize
            pinch(scenario, text)
            await("pinch changed actual rendered text") {
                val changed = dom(scenario, textRectScript())?.second ?: return@await false
                reader.state.value.prefs.fontSize > priorScale && changed.getDouble("fontSize") > priorFont * 1.1
            }
            assertEquals(beforeSection, reader.state.value.currentTocEntryId)
        }
    }

    private suspend fun withRenderingFixture(
        verify: suspend (ActivityScenario<EbookReaderActivity>, ReaderViewModel, ReaderPreferences) -> Unit,
    ) {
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
        val id = "render-quality-${UUID.randomUUID()}"
        val file = File(component.storageLocations().cacheDirectory, "ebooks/$id.epub")
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        writeEPUB(file)
        val book = Book(id = id, title = "Synthetic rendering fixture", source = BookSource.LOCAL,
            mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB")
        component.bookCacheDao().upsert(listOf(book.toCachedBook()))
        var original: ReaderPreferences? = null
        var vm: ReaderViewModel? = null
        val scenario = ActivityScenario.launch<EbookReaderActivity>(EbookReaderActivity.createIntent(
            context, id, BookSource.LOCAL, title = book.title, author = "Enve tests", bookFormat = "EPUB",
            epubLocator = null, epubProgress = 0f))
        try {
            await("reader ready") {
                var matched = false
                scenario.onActivity { activity ->
                    vm = ViewModelProvider(activity)[ReaderViewModel::class.java]
                    matched = activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment }
                }
                matched && checkNotNull(vm).state.value.tocEntries.isNotEmpty()
            }
            val reader = checkNotNull(vm)
            val baseline = reader.state.value.prefs
            original = baseline
            verify(scenario, reader, baseline)
        } finally {
            val preferences = original
            val reader = vm
            if (preferences != null && reader != null) {
                withContext(Dispatchers.Main) { reader.updatePreferences(preferences) }
                delay(300)
            }
            scenario.close()
            component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
            component.database().openHelper.writableDatabase.delete(
                "epub_bridge_checkpoints", "bookKey LIKE ?", arrayOf("%|$id|%"))
            file.delete()
            val current = lastOpened.lastOpenedBookKey.first()
            if (current == "LOCAL:$id") {
                if (previousLastOpened == null) lastOpened.forget(current)
                else lastOpened.record(previousLastOpened.substringAfter(':'), BookSource.LOCAL,
                    previousLastOpened.substringBefore(':'))
            }
        }
    }

    @Test
    fun importedFontCanBeSelected() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profiles = EntryPointAccessors.fromApplication(context, ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use { await("profile ready") { profiles.activeRuntime.value != null } }
        val component = checkNotNull(profiles.activeRuntime.value).component
        val fonts = component.customFontRepository()
        val id = UUID.randomUUID().toString()
        val family = "Imported " + id.take(8)
        val file = File(component.storageLocations().cacheDirectory, "ebooks/$id.epub")
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        writeEPUB(file)
        val source = File.createTempFile("reader-font", ".ttf", context.cacheDir)
        val lastOpened = component.lastOpenedBookStore()
        val previous = lastOpened.lastOpenedBookKey.first()
        var fontId: String? = null
        try {
            for ((variant, asset) in listOf(Variant.REGULAR to "Literata.ttf", Variant.ITALIC to "Literata-Italic.ttf")) {
                context.assets.open("reader-fonts/$asset").use { input -> source.outputStream().use { input.copyTo(it) } }
                fontId = fonts.addVariant(fontId, family, variant, Uri.fromFile(source)).getOrThrow().id
            }
            val intent = EbookReaderActivity.createIntent(context, id, BookSource.LOCAL, title = "Font selection",
                author = "Enve tests", bookFormat = "EPUB", epubLocator = null, epubProgress = 0f)
            ActivityScenario.launch<EbookReaderActivity>(intent).use { scenario ->
                lateinit var reader: ReaderViewModel
                scenario.onActivity { reader = ViewModelProvider(it)[ReaderViewModel::class.java] }
                await("reader ready") { reader.state.value.isReady && reader.state.value.totalPages > 0 }
                val original = reader.state.value.prefs
                try {
                    scenario.onActivity { reader.showAppearance(true) }
                    compose.onNodeWithText(family).performScrollTo().assertIsDisplayed().performClick()
                    scenario.onActivity { reader.showAppearance(false) }
                    await("reader loads the selected font on the page") {
                        val result = dom(scenario, """
                            (() => {
                                const docs = [document];
                                for (const doc of docs) {
                                    const cell = doc.querySelector('#small-table td');
                                    if (!cell) continue;
                                    const selected = doc.defaultView.getComputedStyle(cell).fontFamily.includes('$family');
                                    const loaded = Array.from(doc.fonts).some(f => f.family.includes('$family') && f.status === 'loaded');
                                    return { applied: selected && loaded };
                                }
                                return null;
                            })()
                        """.trimIndent())
                        result?.second?.getBoolean("applied") == true
                    }
                } finally {
                    scenario.onActivity { reader.updatePreferences(original) }
                    await("restored font preference") { component.preferences().readerCustomFontName.first() == original.customFontName.orEmpty() }
                }
            }
        } finally {
            fontId?.let { fonts.deleteFamily(it).getOrThrow() }
            source.delete()
            file.delete()
            component.database().openHelper.writableDatabase.delete("epub_bridge_checkpoints", "bookKey LIKE ?", arrayOf("%|$id|%"))
            if (lastOpened.lastOpenedBookKey.first()?.substringAfter(':') == id) {
                if (previous == null) lastOpened.lastOpenedBookKey.first()?.let { lastOpened.forget(it) }
                else lastOpened.record(previous.substringAfter(':'), BookSource.LOCAL, previous.substringBefore(':'))
            }
        }
    }

    @Test
    fun readiumRestoresBionicReadingOnReopen() = verifyBionicReopen(ReaderEngineKind.READIUM)

    @Test
    fun foliateRestoresBionicReadingOnReopen() = verifyBionicReopen(ReaderEngineKind.FOLIATE)

    private fun verifyBionicReopen(engine: ReaderEngineKind) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profiles = EntryPointAccessors.fromApplication(context, ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("profile runtime ready") { profiles.activeRuntime.value != null }
        }
        val component = checkNotNull(profiles.activeRuntime.value).component
        val lastOpened = component.lastOpenedBookStore()
        val previousLastOpened = lastOpened.lastOpenedBookKey.first()
        val original = component.preferences().readerBionicReading.first()
        val originalClock = component.preferences().readerShowClock.first()
        val id = "bionic-reopen-${UUID.randomUUID()}"
        val file = File(component.storageLocations().cacheDirectory, "ebooks/$id.epub")
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        writeEPUB(file)
        val book = Book(id = id, title = "Bionic reading fixture", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB")
        component.bookCacheDao().upsert(listOf(book.toCachedBook()))
        val intent = EbookReaderActivity.createIntent(context, id, BookSource.LOCAL, title = book.title, author = "Enve tests",
            bookFormat = "EPUB", epubLocator = null, epubProgress = 0f, readerEngine = engine)
        fun open() = ActivityScenario.launch<EbookReaderActivity>(intent)
        suspend fun assertRendered(scenario: ActivityScenario<EbookReaderActivity>, enabled: Boolean) {
            await("Bionic Reading rendered=$enabled") {
                val result = dom(scenario, """
                    (() => {
                        const view = document.querySelector('foliate-view');
                        if ('$engine' === 'FOLIATE') {
                            for (const {doc} of view?.renderer?.getContents?.() ?? []) {
                                if (!doc.querySelector('#small-table td')) continue;
                                const active = !!doc.defaultView.CSS.highlights.get('enve-bionic')?.size;
                                return { active, plain: !active };
                            }
                            return null;
                        }
                        const cell = document.querySelector('#small-table td');
                        if (cell?.textContent !== 'Small') return null;
                        const prefix = cell.querySelector('.br-bionic-focus');
                        return {
                            active: prefix?.textContent === 'Sm' && getComputedStyle(prefix).fontWeight === '700',
                            plain: !cell.querySelector('.br-bionic-word')
                        };
                    })()
                """.trimIndent())?.second
                result != null && result.getBoolean(if (enabled) "active" else "plain")
            }
        }
        var scenario = open()
        fun toggle(enabled: Boolean, clock: Boolean) = scenario.onActivity {
            val reader = ViewModelProvider(it)[ReaderViewModel::class.java]
            reader.updatePreferences(reader.state.value.prefs.copy(bionicReading = enabled))
            reader.updatePreferences(reader.state.value.prefs.copy(showClock = clock))
        }
        try {
            assertRendered(scenario, original)
            toggle(!original, !originalClock)
            scenario.close()
            scenario = open()
            assertRendered(scenario, !original)
            assertEquals(!original, component.preferences().readerBionicReading.first())
            scenario.onActivity {
                assertEquals(!originalClock, ViewModelProvider(it)[ReaderViewModel::class.java].state.value.prefs.showClock)
            }
            toggle(original, originalClock)
            assertRendered(scenario, original)
        } finally {
            try {
                toggle(original, originalClock)
                await("original preferences restored") {
                    component.preferences().readerBionicReading.first() == original &&
                        component.preferences().readerShowClock.first() == originalClock
                }
            } finally {
                scenario.close()
                component.bookCacheDao().deleteByCacheKeys(listOf(book.uniqueKey))
                component.database().openHelper.writableDatabase.delete("epub_bridge_checkpoints", "bookKey LIKE ?", arrayOf("%|$id|%"))
                file.delete()
                if (lastOpened.lastOpenedBookKey.first() == book.uniqueKey) {
                    if (previousLastOpened == null) lastOpened.forget(book.uniqueKey)
                    else lastOpened.record(previousLastOpened.substringAfter(':'), BookSource.LOCAL, previousLastOpened.substringBefore(':'))
                }
            }
        }
    }

    private suspend fun dom(scenario: ActivityScenario<EbookReaderActivity>, script: String): Pair<WebView, JSONObject>? {
        val views = mutableListOf<WebView>()
        scenario.onActivity { activity ->
            views += webViews(activity.window.decorView).filter { it.isShown && it.getGlobalVisibleRect(Rect()) }
        }
        for (view in views) {
            val raw = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String?> { continuation ->
                    view.evaluateJavascript(script) { value -> if (continuation.isActive) continuation.resume(value) }
                }
            }
            val value = runCatching { JSONArray("[$raw]").opt(0) as? JSONObject }.getOrNull()
            if (value != null) return view to value
        }
        return null
    }

    private fun webViews(view: View): List<WebView> = when (view) {
        is WebView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { webViews(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun tap(scenario: ActivityScenario<EbookReaderActivity>, target: Pair<WebView, JSONObject>) {
        scenario.onActivity { activity ->
            val point = windowPoint(target)
            val downTime = SystemClock.uptimeMillis()
            for ((offset, action) in listOf(0L to MotionEvent.ACTION_DOWN, 60L to MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(downTime, downTime + offset, action, point.first, point.second, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                activity.dispatchTouchEvent(event)
                event.recycle()
            }
        }
    }

    private fun pinch(scenario: ActivityScenario<EbookReaderActivity>, target: Pair<WebView, JSONObject>) {
        scenario.onActivity { activity ->
            val center = windowPoint(target)
            val density = activity.resources.displayMetrics.density
            val downTime = SystemClock.uptimeMillis()
            var tick = 0L
            fun send(action: Int, span: Float, two: Boolean) {
                val count = if (two) 2 else 1
                val properties = Array(count) { index -> MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER } }
                val coords = Array(count) { index -> MotionEvent.PointerCoords().apply {
                    x = center.first + if (index == 0) -span / 2 else span / 2
                    y = center.second
                    pressure = 1f
                    size = 1f
                } }
                val event = MotionEvent.obtain(downTime, downTime + tick, action, count, properties, coords,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                activity.dispatchTouchEvent(event)
                event.recycle()
                tick += 25
            }
            val start = 80f * density
            val finish = start * 1.35f
            send(MotionEvent.ACTION_DOWN, start, false)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), start, true)
            for (step in 1..6) send(MotionEvent.ACTION_MOVE, start + (finish - start) * step / 6, true)
            send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), finish, true)
            send(MotionEvent.ACTION_UP, finish, false)
        }
    }

    private fun windowPoint(target: Pair<WebView, JSONObject>): Pair<Float, Float> {
        val view = target.first
        val rect = target.second
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val scale = view.width / rect.getDouble("viewportWidth")
        return (location[0] + rect.getDouble("x") * scale).toFloat() to
            (location[1] + rect.getDouble("y") * scale).toFloat()
    }

    private suspend fun await(description: String, condition: suspend () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { description }
            delay(75)
        }
    }

    private fun writeEPUB(file: File) {
        val bitmap = Bitmap.createBitmap(640, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.rgb(240, 140, 20) }
        canvas.drawRect(20f, 20f, 620f, 300f, paint)
        paint.color = Color.BLACK
        canvas.drawCircle(320f, 160f, 90f, paint)
        val raster = ByteArrayOutputStream().use { bytes -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes); bytes.toByteArray() }
        bitmap.recycle()
        val wideWord = "WIDE".repeat(35)
        val preText = "PRE_CONTENT_".repeat(30)
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            "book.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">render-fixture</dc:identifier><dc:title>Rendering fixture</dc:title><dc:language>en</dc:language><meta property="dcterms:modified">2026-10-29T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="wide" href="wide.xhtml" media-type="application/xhtml+xml"/><item id="image" href="image.xhtml" media-type="application/xhtml+xml"/><item id="raster" href="diagram%23one.png" media-type="image/png"/></manifest><spine><itemref idref="wide"/><itemref idref="image"/></spine></package>""",
            "nav.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="wide.xhtml">Wide content</a></li><li><a href="image.xhtml">Illustration</a></li></ol></nav></body></html>""",
            "wide.xhtml" to """
                <html xmlns="http://www.w3.org/1999/xhtml">
                <head><title>Wide content</title><style>body p.ink span {color:#000 !important} #small-table span {font-weight:normal !important}</style></head>
                <body>
                  <p>A boat passed the <span id="context-word">tarnwick</span> on the river.</p>
                  <p class="ink">
                    <span id="ink-inline" style="color:black!important">The first line.</span>
                    <span id="ink-class">The next line.</span>
                    <span id="ink-fill" style="-webkit-text-fill-color:#000!important">The last line.</span>
                    <span id="panel" style="background-color:white!important;color:black!important">Inset.</span>
                  </p>
                  <svg xmlns="http://www.w3.org/2000/svg" width="16" height="16">
                    <rect id="diagram" width="16" height="16" fill="#145a32"/>
                  </svg>
                  <table id="wide-table" style="width:2400px;table-layout:auto"><tr><td>$wideWord</td><td>$wideWord</td></tr></table>
                  <table id="small-table" style="width:128px;table-layout:auto;border-collapse:separate;border-spacing:7px">
                    <tr><td>Small</td><td>Table</td></tr>
                  </table>
                  <pre id="wide-pre" style="width:2400px;white-space:pre">$preText</pre>
                </body></html>
            """.trimIndent(),
            "image.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Illustration</title></head><body><p id="pinch-text">Pinch this ordinary text to change its rendered size.</p><figure style="margin:100px auto 12px;text-align:center"><img id="fixture-image" src="diagram%23one.png" alt="Synthetic raster diagram" style="display:block;width:160px;height:80px;margin:0 auto"/><figcaption>Synthetic figure caption</figcaption></figure></body></html>""",
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("diagram#one.png"))
            zip.write(raster)
            zip.closeEntry()
        }
    }

    private fun imageRectScript(): String = rectScript("fixture-image")
    private fun textRectScript(): String = rectScript("pinch-text")

    private fun rectScript(id: String): String = """
        (() => {
            const foliate = document.querySelector('foliate-view');
            const docs = foliate?.renderer?.getContents?.().map(x => x.doc) ?? [document];
            for (const doc of docs) {
                const el = doc.getElementById('$id');
                if (!el) continue;
                const rect = Array.from(el.getClientRects()).find(r => r.width > 0 && r.height > 0 && r.bottom > 0 && r.top < doc.defaultView.innerHeight && r.right > 0 && r.left < doc.defaultView.innerWidth);
                if (!rect) continue;
                let x = (Math.max(0, rect.left) + Math.min(doc.defaultView.innerWidth, rect.right)) / 2;
                let y = (Math.max(0, rect.top) + Math.min(doc.defaultView.innerHeight, rect.bottom)) / 2;
                const frame = doc.defaultView.frameElement;
                if (frame) { const r = frame.getBoundingClientRect(); x += r.left; y += r.top; }
                if (x <= 0 || x >= innerWidth || y <= 0 || y >= innerHeight) continue;
                return {x, y, naturalWidth: el.naturalWidth, src:el.getAttribute("src"), resource:el.getAttribute("data-enve-resource"), viewportWidth: innerWidth, fontSize: parseFloat(doc.defaultView.getComputedStyle(el).fontSize)};
            }
            return null;
        })()
    """.trimIndent()

    private companion object {
        val TEXT_PAINT = """
            (() => {
                const foliate = document.querySelector('foliate-view');
                const docs = foliate?.renderer?.getContents?.().map(x => x.doc) ?? [document];
                const doc = docs.find(d => d.getElementById('ink-class'));
                if (!doc) return null;
                const result = { diagram: doc.defaultView.getComputedStyle(doc.getElementById('diagram')).fill };
                for (const id of ['ink-inline', 'ink-class', 'ink-fill', 'panel']) {
                    const style = doc.defaultView.getComputedStyle(doc.getElementById(id));
                    const rgb = style.webkitTextFillColor.match(/\d+/g);
                    result[id] = '#' + rgb.slice(0, 3).map(n => Number(n).toString(16).padStart(2, '0')).join('');
                }
                return result;
            })()
        """.trimIndent()

        val FIT_METRICS = """
            (() => {
                const foliate = document.querySelector('foliate-view');
                const docs = foliate?.renderer?.getContents?.().map(x => x.doc) ?? [document];
                for (const doc of docs) {
                    const wide = doc.getElementById('wide-table'), pre = doc.getElementById('wide-pre'), small = doc.getElementById('small-table');
                    if (!wide || !pre || !small) continue;
                    const win = doc.defaultView;
                    const available = el => { const p = el.parentElement, s = win.getComputedStyle(p); return p.clientWidth - parseFloat(s.paddingLeft) - parseFloat(s.paddingRight); };
                    const maxRect = el => Math.max(0, ...Array.from(el.getClientRects(), r => r.width));
                    const range = doc.createRange(); range.selectNodeContents(pre);
                    const tableText = doc.createRange(); tableText.selectNodeContents(wide);
                    const smallStyle = win.getComputedStyle(small);
                    return {available: available(wide), preAvailable: available(pre),
                        wideMax: Math.max(maxRect(wide), ...Array.from(tableText.getClientRects(), r => r.width)),
                        preMax: Math.max(maxRect(pre), ...Array.from(range.getClientRects(), r => r.width)),
                        smallWidth: maxRect(small), smallLayout: smallStyle.tableLayout, smallSpacing: smallStyle.borderSpacing, smallInlineSpacing: small.style.borderSpacing,
                        smallHasFitAttribute: Array.from(small.attributes).some(a => a.name.startsWith('data-enve-fit-'))};
                }
                return null;
            })()
        """.trimIndent()
    }
}
