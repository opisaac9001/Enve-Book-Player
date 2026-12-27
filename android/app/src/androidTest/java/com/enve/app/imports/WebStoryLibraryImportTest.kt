package com.enve.app.imports

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.MainActivity
import com.enve.app.cloud.WebStoryImportActivity
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.data.fileimport.WebStoryFollowStore
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.app.webimport.PdfStoryReader
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class WebStoryLibraryImportTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun serialBecomesAnOfflineEpubInTheCurrentLibrary() = runBlocking<Unit> {
        val title = "Willow walk ${UUID.randomUUID()}"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val component = activeProfile(context)
        val dao = component.bookCacheDao()
        val downloads = component.comicDownloads()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = when (request.path) {
                    "/book" -> """<h1>$title</h1><ul id="chapters"><li><a href="/chapter/21/">The orchard</a></li><li><a href="/chapter/22/">The river</a></li></ul>"""
                    "/chapter/21/" -> """<article><h1>The orchard</h1><p>She counted the trees in the orchard and wrote their names in her notebook as the sun came over the hill.</p><script>fixtureScriptMarker()</script></article>"""
                    "/chapter/22/" -> """<article><h1>The river</h1><p>She crossed the river on the stone bridge, then followed the reeds upstream until she reached the old mill.</p></article>"""
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("""<!doctype html><html lang="en"><head><title>$title</title><meta name="author" content="Enve fixtures"></head><body>$body</body></html>""")
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            ActivityScenario.launch<WebStoryImportActivity>(WebStoryImportActivity.createIntent(context)).use {
                compose.onNode(hasSetTextAction() and hasImeAction(ImeAction.Go)).performTextInput(server.url("/book").toString())
                click("Preview")
                click("Import 2 chapters")
                click("Done")
            }
            val book = withTimeout(8_000) { dao.observeAllForList().first { rows -> rows.any { it.title == title } } }
                .single { it.title == title }
            assertEquals("LOCAL", book.source)
            assertEquals("Enve fixtures", book.author)
            val file = checkNotNull(downloads.getLocalFile(book.id))
            ZipFile(file).use { zip ->
                val pages = zip.entries().asSequence().filter { it.name.endsWith(".xhtml") }.map {
                    zip.getInputStream(it).bufferedReader().use { reader -> reader.readText() }
                }.toList()
                assertTrue(pages.any { "trees in the orchard" in it })
                assertTrue(pages.any { "crossed the river" in it })
                assertTrue(pages.any { it.contains("epub:type=\"toc\"") && "The orchard" in it && "The river" in it })
                assertFalse(pages.any { "fixtureScriptMarker" in it })
            }
            val follows = WebStoryFollowStore.of(component.storageLocations())
            val story = WebStoryFollow(
                bookId = book.id, title = title, sourceUrl = server.url("/book").toString(),
                kind = WebStoryFollowKind.ROYAL_ROAD, autoCheck = false, chapterCount = 2,
                unreadHrefs = listOf("chapter-0002.xhtml"), updatedAt = System.currentTimeMillis(),
            )
            follows.put(story)
            try {
                val updates = WebStoryImportActivity.createIntent(context, openUpdates = true)
                ActivityScenario.launch<WebStoryImportActivity>(updates).use {
                    click("Unread only")
                    val first = hasText("First unread") and hasAnyAncestor(hasAnyChild(hasText(title)))
                    compose.onNode(first).performScrollTo().performClick()
                    compose.waitUntil(20_000) {
                        follows.follows.value.any { it.bookId == book.id && it.unreadHrefs.isEmpty() }
                    }
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                }
            } finally {
                follows.remove(book.id)
            }
        } finally {
            server.shutdown()
            val fixtures = dao.observeAllForList().first().filter { it.title == title }
            fixtures.forEach { downloads.removeDownload(it.id) }
            dao.deleteByCacheKeys(fixtures.map { it.cacheKey })
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 35)
    fun pdfTextReflowsOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("reflow-", ".pdf", context.cacheDir)
        try {
            val document = PdfDocument()
            try {
                val ink = Paint().apply { textSize = 18f }
                val page = document.startPage(PdfDocument.PageInfo.Builder(480, 640, 1).create())
                page.canvas.drawText("The river winds", 20f, 40f, ink)
                page.canvas.drawText("through the orchard.", 20f, 64f, ink)
                document.finishPage(page)
                file.outputStream().use { document.writeTo(it) }
            } finally {
                document.close()
            }
            val result = runBlocking { PdfStoryReader.read(context, file) }
            assertEquals(1, result.pages)
            assertEquals("The river winds through the orchard.", result.text.trim())
        } finally {
            file.delete()
        }
    }

    @Test
    fun recognizesRasterOnlyPdf() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("scan-", ".pdf", context.cacheDir)
        try {
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(900, 550, 1).create())
                val image = android.graphics.Bitmap.createBitmap(900, 550, android.graphics.Bitmap.Config.ARGB_8888)
                image.eraseColor(android.graphics.Color.WHITE)
                val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f }
                android.graphics.Canvas(image).drawText("The lantern by the river", 40f, 180f, brush)
                page.canvas.drawBitmap(image, 0f, 0f, null)
                document.finishPage(page)
                file.outputStream().use { document.writeTo(it) }
                image.recycle()
            } finally {
                document.close()
            }
            val result = runBlocking { PdfStoryReader.read(context, file) }
            assertEquals(1, result.scannedPages)
            assertTrue(result.text.contains("lantern", ignoreCase = true))
        } finally {
            file.delete()
        }
    }

    private suspend fun activeProfile(context: Context) = ActivityScenario.launch(MainActivity::class.java).use {
        val coordinator = EntryPointAccessors.fromApplication(context, ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        withTimeout(20_000) { coordinator.activeRuntime.filterNotNull().first().component }
    }

    @Test
    fun pasteMarkdownAndEditChapterBreaks() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        activeProfile(context)
        ActivityScenario.launch<WebStoryImportActivity>(WebStoryImportActivity.createIntent(context)).use {
            click("Text")
            click("Markdown")
            compose.onNode(hasSetTextAction()).performTextInput("# River\n\n## One\nNorth bank.\n\n## Two\nSouth bank.")
            click("Preview chapters")
            click("Starts a chapter")
            compose.onNodeWithText("Import 1 chapter").assertExists()
            click("Joined to the chapter above")
            compose.onNodeWithText("Import 2 chapters").assertExists()
            compose.onNodeWithTag("text-import-section-0").performScrollTo().performClick()
            compose.onNodeWithTag("text-import-body-editor").performTextInput("A new paragraph. ")
            compose.onNodeWithText("Save text").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithTag("text-import-section-0").assertTextContains("A new paragraph.", substring = true)
            click("Move down")
            compose.onNodeWithTag("text-import-section-1").assertTextContains("A new paragraph.", substring = true)
            click("Start over")
            click("Updates")
        }
    }

    private fun click(label: String) {
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasText(label)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText(label).performScrollTo().performClick()
    }
}
