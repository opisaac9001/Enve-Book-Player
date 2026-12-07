package com.enve.app.storyalign

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookLinkAnalyzer
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.LibraryLinkCandidate
import com.enve.engine.storyalign.StoryAlignEngine
import com.enve.engine.storyalign.StoryAlignFacade
import com.enve.engine.storyalign.StoryAlignJobUi
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.storyalign.HearthStoryAlignScreen
import com.enve.hearth.storyalign.HearthStoryAlignViewModel
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoryAlignPickerTest {
    @get:Rule val compose = createComposeRule()
    private val store = ViewModelStore()
    private val linked = mutableListOf<Pair<Book, Book>>()
    private val jobs = mutableListOf<Pair<String, String>>()
    private lateinit var vm: HearthStoryAlignViewModel

    @After fun clear() { compose.runOnIdle { store.clear() } }

    @Test fun mixedBookOrbitItemSuppliesBothFormats() = verifyMixed(AppMediaType.AUDIOBOOK)

    @Test fun mixedEbookItemSuppliesBothFormats() = verifyMixed(AppMediaType.EBOOK)

    private fun verifyMixed(type: AppMediaType) {
        val mixed = Book("mixed", "Mixed format book", source = BookSource.BOOKORBIT,
            mediaType = type, hasEbook = true, hasAudio = true, connectionId = "orbit")
        show(listOf(
            mixed.copy(id = "other-audio", title = "Another recording", mediaType = AppMediaType.AUDIOBOOK, hasEbook = false),
            mixed.copy(id = "text-only", title = "Text only", mediaType = AppMediaType.EBOOK, hasAudio = false),
            mixed,
        ))
        pick("Ebook", mixed)
        compose.onNodeWithText("Audiobook").performClick()
        compose.waitUntil(5_000) { vm.pickResults.value.size == 2 }
        assertEquals(mixed.uniqueKey, vm.pickResults.value.first().uniqueKey)
        compose.onNodeWithText(mixed.title).assertIsDisplayed().performClick()
        start()
        assertEquals(listOf(mixed.uniqueKey to mixed.uniqueKey), jobs)
        assertTrue("Formats within one record must not create an edition self-link", linked.isEmpty())
    }

    @Test fun separateEditionsStayRankedSearchableAndLinked() {
        val ebook = Book("text", "Willow garden", author = "Enve fixtures", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK)
        val matching = ebook.copy(id = "matching", mediaType = AppMediaType.AUDIOBOOK)
        val unrelated = matching.copy(id = "unrelated", title = "A different story")
        val mixed = matching.copy(id = "mixed", title = "Mixed format edition", mediaType = AppMediaType.EBOOK,
            hasAudio = true, hasEbook = true)
        show(listOf(unrelated, mixed, ebook, matching))
        pick("Ebook", ebook)
        compose.onNodeWithText("Audiobook").performClick()
        compose.waitUntil(5_000) { vm.pickResults.value.size == 3 }
        assertEquals(matching.uniqueKey, vm.pickResults.value.first().uniqueKey)
        compose.onNode(hasSetTextAction()).performTextReplacement("mixed")
        compose.waitUntil(5_000) { vm.pickResults.value.map { it.uniqueKey } == listOf(mixed.uniqueKey) }
        compose.onNodeWithText(mixed.title).assertIsDisplayed().performClick()
        start()
        assertEquals(listOf(ebook.uniqueKey to mixed.uniqueKey), jobs)
        assertEquals(AppMediaType.EBOOK, linked.single().first.mediaType)
        assertEquals(AppMediaType.AUDIOBOOK, linked.single().second.mediaType)
    }

    @Test fun audiobookCanBeChosenBeforeEbook() {
        val ebook = Book("text", "The orchard", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK)
        val audio = ebook.copy(id = "audio", title = "The orchard recording", mediaType = AppMediaType.AUDIOBOOK)
        show(listOf(ebook, audio))
        pick("Audiobook", audio)
        pick("Ebook", ebook)
        start()
        assertEquals(listOf(ebook.uniqueKey to audio.uniqueKey), jobs)
        assertEquals(listOf(ebook to audio), linked)
    }

    private fun pick(slot: String, book: Book) {
        compose.onNodeWithText(slot).performClick()
        compose.waitUntil(5_000) { vm.pickResults.value.any { it.uniqueKey == book.uniqueKey } }
        compose.onNodeWithText(book.title).assertIsDisplayed().performClick()
    }

    private fun start() {
        compose.waitUntil(5_000) { vm.canStart.value }
        compose.onNodeWithText("Start alignment").performScrollTo().performClick()
        compose.onNodeWithText("Continue").performClick()
        compose.waitUntil(5_000) { jobs.isNotEmpty() }
        assertEquals(null, vm.selectedEbook.value)
        assertEquals(null, vm.selectedAudiobook.value)
    }

    private fun show(books: List<Book>) {
        val library = Proxy.newProxyInstance(LibraryFacade::class.java.classLoader, arrayOf(LibraryFacade::class.java)) { _, method, args ->
            when (method.name) {
                "getAllBooks" -> MutableStateFlow(books)
                "linkCandidates" -> BookLinkAnalyzer.rankMatches(args!![0] as Book, books)
                    .map { LibraryLinkCandidate(it.book, it.confidence) }
                "linkEditions" -> { linked += (args!![0] as Book) to (args[1] as Book); true }
                else -> error("Unexpected library call: ${method.name}")
            }
        } as LibraryFacade
        val storyAlign = Proxy.newProxyInstance(StoryAlignFacade::class.java.classLoader, arrayOf(StoryAlignFacade::class.java)) { _, method, args ->
            when (method.name) {
                "getPreferredEngine" -> MutableStateFlow(StoryAlignEngine.WHISPER)
                "getJobs" -> flowOf(emptyList<StoryAlignJobUi>())
                "createJob" -> { jobs += (args!![0] as String) to (args[1] as String); "picker-test" }
                else -> error("Unexpected alignment call: ${method.name}")
            }
        } as StoryAlignFacade
        compose.runOnIdle {
            vm = HearthStoryAlignViewModel(storyAlign, library)
            store.put("picker", vm)
        }
        compose.setContent { HearthTheme { HearthStoryAlignScreen(onBack = {}, vm = vm) } }
    }
}
