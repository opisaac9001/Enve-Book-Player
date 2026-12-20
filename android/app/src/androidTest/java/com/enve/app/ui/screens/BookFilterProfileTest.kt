package com.enve.app.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.enve.app.data.fileimport.sampleEpubBytes
import com.enve.app.data.offline.ComicOfflineStorage
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.profiles.DaggerProfileRuntimeComponent
import com.enve.app.profiles.ProfileResources
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.app.profiles.ProfileViewModelFactory
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.RemoteLibraryPage
import com.enve.engine.library.RemoteLibraryRequest
import com.enve.engine.playback.PlaybackFacade
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.detail.BookDetailScreen
import com.enve.hearth.library.BookFilter
import com.enve.hearth.library.BookFilterKind
import com.enve.hearth.library.BookFilterResultsScreen
import com.enve.hearth.shell.LocalProfileViewModelFactory
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class BookFilterProfileTest {
    @get:Rule val compose = createComposeRule()

    @Test fun authorFilterOpensTheMatchingBookFromThisProfile() {
        val match = Book("match", "The Autumn Road", author = "Alba", source = BookSource.LOCAL, duration = 600)
        val other = match.copy(id = "other", title = "Summer", author = "Kai")
        var selected: String? = null
        inProfile(listOf(match, other), content = {
            BookFilterResultsScreen(BookFilter(BookFilterKind.AUTHOR, "Alba"), onBack = {}) {
                selected = it.uniqueKey
            }
        }) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(match.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(other.title).assertDoesNotExist()
            compose.onNodeWithText(match.title).performClick()
            compose.runOnIdle { assertEquals(match.uniqueKey, selected) }
        }
    }

    @Test fun seriesAndAuthorQueueOnlyAvailableAudioInShelfOrder() {
        val first = Book("first", "Zinnia", author = "Alba", source = BookSource.LOCAL,
            mediaType = AppMediaType.AUDIOBOOK, duration = 600, seriesName = "Coast", seriesNumber = "1")
        val half = first.copy(id = "half", title = "Autumn", seriesNumber = "1½")
        val text = first.copy(id = "text", title = "Letters", seriesNumber = "2", mediaType = AppMediaType.EBOOK)
        val offline = first.copy(id = "offline", title = "Sea", seriesNumber = "3", source = BookSource.SILO, connectionId = "disabled")
        val single = first.copy(id = "single", title = "Island", seriesName = null, seriesNumber = null)
        val queues = mutableListOf<Pair<String?, List<String>>>()
        var starts = 0
        inProfile(listOf(half, single, first, text, offline), playback = { original ->
            object : PlaybackFacade by original {
                override fun playAll(books: List<Book>, groupKey: String?) {
                    queues += groupKey to books.map { it.id }
                }
            }
        }, content = {
            BookFilterResultsScreen(BookFilter(BookFilterKind.AUTHOR, "Alba"), onBack = {}, onPlaybackStarted = { starts++ }) {}
        }) {
            fun play(name: String) {
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasContentDescription("Play all $name")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("Play all $name").performClick()
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Coast").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Coast").performClick()
            play("Coast")
            compose.onNodeWithContentDescription("Back").performClick()
            play("Alba")
            compose.runOnIdle {
                assertEquals(2, starts)
                assertEquals(listOf(
                    "SERIES:Coast" to listOf("first", "half"),
                    "AUTHOR:Alba" to listOf("first", "half", "single"),
                ), queues)
            }
        }
    }

    @Test fun retryRetainsTheFirstPageAndAddsTheStandaloneTitle() {
        val first = Book("first", "First", author = "Alba", source = BookSource.SILO,
            connectionId = "fixture", seriesName = "Coast", seriesNumber = "1.5")
        val single = first.copy(id = "single", title = "Island", seriesName = null, seriesNumber = null)
        var failedOnce = false
        inProfile(emptyList(), library = { local ->
            object : LibraryFacade by local {
                override suspend fun relatedCatalogPage(
                    request: RemoteLibraryRequest, cursors: Map<String, String>?,
                ): RemoteLibraryPage {
                    if (cursors == null) return RemoteLibraryPage(listOf(first), mapOf("fixture" to "2"))
                    if (!failedOnce) {
                        failedOnce = true
                        throw java.io.IOException("Page two timed out")
                    }
                    return RemoteLibraryPage(listOf(single))
                }
            }
        }, content = {
            BookFilterResultsScreen(BookFilter(BookFilterKind.AUTHOR, "Alba"), onBack = {}) {}
        }) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("First").assertIsDisplayed()
            compose.onNodeWithText("Retry").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Island").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Standalone").assertIsDisplayed()
            compose.onNodeWithText("First").assertIsDisplayed()
            compose.onNodeWithText("Retry").assertDoesNotExist()
        }
    }

    @Test fun offlineEbookShowsEmbeddedAuthorAndDescription() {
        val book = Book("island", "Island", source = BookSource.SILO, connectionId = "fixture",
            mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB", isDownloaded = true, hasEbook = true)
        inProfile(listOf(book), setup = { resources ->
            val storage = ComicOfflineStorage(resources.locations)
            val epub = storage.createTempFile(book.offlineDownloadKey, "epub")
            epub.writeBytes(sampleEpubBytes())
            storage.saveManifest(book)
            storage.commit(epub)
        }, content = {
            BookDetailScreen(book, onBack = {}, onRead = {}, onListen = {}, onOpenBook = {})
        }) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Writer").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Writer").assertIsDisplayed()
            compose.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText("A sample story."))
            compose.onNodeWithText("A sample story.").assertIsDisplayed()
            compose.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText("Peek"))
            compose.onNodeWithText("Peek").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Peek keeps your saved place", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Track").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Peek keeps your saved place", substring = true).fetchSemanticsNodes().isEmpty()
            }
        }
    }

    @Test fun seriesShelfOpensAnUncachedBookFromTheSecondPage() {
        val current = Book("first", "First", source = BookSource.SILO, connectionId = "fixture",
            seriesName = "Coast", seriesNumber = "1", duration = 600)
        val next = current.copy(id = "second", title = "Second", seriesName = null, seriesNumber = "2", author = "Alba")
        var opened: Book? = null
        inProfile(listOf(current), library = { local ->
            object : LibraryFacade by local {
                override suspend fun relatedCatalogPage(
                    request: RemoteLibraryRequest, cursors: Map<String, String>?,
                ): RemoteLibraryPage {
                    assertEquals(setOf("Coast"), request.catalog.seriesNames)
                    return if (cursors == null) {
                        RemoteLibraryPage(listOf(current), mapOf("fixture" to "2"))
                    } else {
                        assertEquals("2", cursors["fixture"])
                        RemoteLibraryPage(listOf(next))
                    }
                }
            }
        }, content = {
            BookDetailScreen(current, onBack = {}, onRead = {}, onListen = {}, onOpenBook = { opened = it })
        }) {
            compose.onAllNodes(hasScrollAction())[0].performScrollToNode(hasContentDescription(next.title, substring = true))
            compose.onNodeWithContentDescription(next.title, substring = true).assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertEquals(next.uniqueKey, opened?.uniqueKey)
                assertEquals("Alba", opened?.author)
                assertEquals(current.seriesName, opened?.seriesName)
            }
        }
    }

    private fun inProfile(
        books: List<Book>,
        setup: (ProfileResources) -> Unit = {},
        library: (LibraryFacade) -> LibraryFacade = { it },
        playback: (PlaybackFacade) -> PlaybackFacade = { it },
        content: @Composable () -> Unit,
        verify: () -> Unit,
    ): Unit = runBlocking {
        val resources = ProfileResources.open(ApplicationProvider.getApplicationContext<Context>(), UUID.randomUUID().toString())
        val component = DaggerProfileRuntimeComponent.factory().create(resources)
        val booksForProfile = library(component.library())
        val player = playback(component.playback())
        val factory = ProfileViewModelFactory(object : ProfileRuntimeComponent by component {
            override fun library() = booksForProfile
            override fun playback() = player
        })
        val visible = mutableStateOf(true)
        try {
            setup(resources)
            component.bookCacheDao().upsert(books.map { it.toCachedBook() })
            compose.setContent {
                CompositionLocalProvider(LocalProfileViewModelFactory provides factory) {
                    HearthTheme { if (visible.value) content() }
                }
            }
            verify()
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            factory.retire()
            resources.close()
            resources.locations.filesDirectory.deleteRecursively()
            resources.locations.cacheDirectory.deleteRecursively()
            resources.locations.readerDatabaseFile.parentFile!!.deleteRecursively()
        }
    }
}
