package com.enve.app.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import android.accessibilityservice.AccessibilityService
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import com.enve.engine.library.LibraryFacade
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.journal.HearthReadingRecapScreen
import com.enve.engine.annotations.AnnotationsFacade
import com.enve.hearth.journal.RecapMomentsViewModel
import com.enve.hearth.journal.ReadingRecapViewModel
import com.enve.hearth.shell.LocalProfileViewModelFactory
import java.io.File
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingRecapScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun switchesPeriodsAndProducesShareablePng() {
        val today = LocalDate.now()
        val previous = today.minusMonths(1)
        val book = Book(id = "recap-fixture", title = "Recap fixture", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK)
        val sessions = MutableStateFlow(listOf(session(today, "current", book), session(previous, "previous", book)))
        showRecap(sessions, mapOf(book.uniqueKey to book))
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Month").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Previous month").performClick()
        compose.onNodeWithText(previous.format(DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault()))).assertIsDisplayed()
        compose.onNodeWithText("Year").performClick()
        compose.onNodeWithText(previous.year.toString()).assertIsDisplayed()
        compose.onNodeWithText("Month").performClick()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "reading-recap-share")
        val before = directory.listFiles().orEmpty().map { it.name }.toSet()
        compose.onNodeWithText("Share image").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            directory.listFiles().orEmpty().any {
                it.name !in before && it.readBytes().takeLast(8).toByteArray()
                    .contentEquals(byteArrayOf(73, 69, 78, 68, -82, 66, 96, -126))
            }
        }
        val shared = directory.listFiles().orEmpty().first { it.name !in before }
        val bitmap = BitmapFactory.decodeFile(shared.absolutePath)
        assertNotNull(bitmap)
        bitmap?.recycle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        shared.delete()
    }

    @Test
    fun hiddenTitleAndItsArtworkStayOutOfTheSharedPoster() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val day = LocalDate.now()
        val assets = File(context.cacheDir, "collage-test-covers").apply { mkdirs() }
        val root = File(context.cacheDir, "reading-recap-share/collages")
        val before = root.listFiles().orEmpty().toSet()
        try {
            fun cover(id: String, color: Int): Book {
                val file = File(assets, "$id.png")
                val image = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888)
                image.eraseColor(color)
                file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
                return Book(id = id, title = id, source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK,
                    coverUrl = file.toURI().toString(), categories = listOf(id))
            }
            val visible = cover("Tidal Atlas", Color.CYAN)
            val hidden = cover("Night Gardens", Color.MAGENTA)
            showRecap(MutableStateFlow(listOf(session(day, "a", visible), session(day, "b", hidden))),
                listOf(visible, hidden).associateBy { it.uniqueKey })
            compose.onNodeWithText("Share cover collage").performScrollTo().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasContentDescription("Cover collage for", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            val controls = compose.onNode(hasScrollToIndexAction())
            fun tapControl(label: String) {
                controls.performScrollToNode(hasText(label))
                compose.onNodeWithText(label).performClick()
            }
            tapControl("Choose books (2 of 2)")
            tapControl(hidden.title)
            tapControl("Done choosing books")
            tapControl("Share collage")
            compose.waitUntil(30_000) {
                (root.listFiles().orEmpty().toSet() - before).any { dir ->
                    File(dir, "Enve-1.png").let { it.exists() && it.readBytes().takeLast(8).toByteArray()
                        .contentEquals(byteArrayOf(73, 69, 78, 68, -82, 66, 96, -126)) }
                }
            }
            val png = (root.listFiles().orEmpty().toSet() - before).single().resolve("Enve-1.png")
            val poster = requireNotNull(BitmapFactory.decodeFile(png.path))
            try {
                val colors = buildSet {
                    for (y in 0 until poster.height step 10) {
                        for (x in 0 until poster.width step 10) add(poster.getPixel(x, y))
                    }
                }
                assertTrue("Selected artwork is present", Color.CYAN in colors)
                assertFalse("Hidden artwork leaked into the poster", Color.MAGENTA in colors)
            } finally {
                poster.recycle()
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            (root.listFiles().orEmpty().toSet() - before).forEach { it.deleteRecursively() }
            assets.deleteRecursively()
        }
    }

    private fun showRecap(sessions: MutableStateFlow<List<HistorySession>>, books: Map<String, Book>) {
        val library = Proxy.newProxyInstance(LibraryFacade::class.java.classLoader, arrayOf(LibraryFacade::class.java)) { _, method, args ->
            when (method.name) {
                "getHistorySessions" -> sessions
                "bookByKeyFlow" -> flowOf(books[args?.firstOrNull()])
                else -> error("Unexpected library operation: ${method.name}")
            }
        } as LibraryFacade
        val annotations = Proxy.newProxyInstance(AnnotationsFacade::class.java.classLoader, arrayOf(AnnotationsFacade::class.java)) { _, method, _ ->
            check(method.name == "annotationsForBook" || method.name == "getSavedWords")
            flowOf(emptyList<Any>())
        } as AnnotationsFacade
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T = modelClass.cast(
                when (modelClass) {
                    RecapMomentsViewModel::class.java -> RecapMomentsViewModel(library, annotations)
                    ReadingRecapViewModel::class.java -> ReadingRecapViewModel(library)
                    else -> error("Unexpected recap model $modelClass")
                },
            )!!
        }
        compose.setContent {
            CompositionLocalProvider(LocalProfileViewModelFactory provides factory) {
                HearthTheme { HearthReadingRecapScreen(onBack = {}, onSelectBook = {}) }
            }
        }
    }

    private fun session(day: LocalDate, id: String, book: Book): HistorySession {
        val end = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return HistorySession(
            id = id, bookId = book.id, bookKey = book.uniqueKey, source = book.source,
            mediaType = AppMediaType.EBOOK, startTimeMs = end - 60_000, endTimeMs = end,
            activeDurationSeconds = 60,
        )
    }
}
