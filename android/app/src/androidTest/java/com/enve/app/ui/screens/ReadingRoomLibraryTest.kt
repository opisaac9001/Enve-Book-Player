package com.enve.app.ui.screens

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.enve.hearth.home.HearthHomeScreen
import com.enve.app.profiles.ProfileRuntimeComponent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import com.enve.hearth.quiet.QuietDisplayScreen
import androidx.compose.ui.test.performScrollTo
import com.enve.app.ui.screens.reader.ComicInspectBar
import com.enve.app.ui.screens.reader.ComicInspectControls
import com.enve.app.viewmodel.ComicReaderSettings
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.profiles.DaggerProfileRuntimeComponent
import com.enve.app.profiles.ProfileResources
import com.enve.app.profiles.ProfileViewModelFactory
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.library.HearthLibraryScreen
import com.enve.hearth.shell.LocalProfileViewModelFactory
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingRoomLibraryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun bookshelfShowsLocalBooks() = withLibrary(
        screen = { HearthLibraryScreen(covered = false, onSelectBook = {}) },
    ) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("library-bookshelf").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("library-bookshelf").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Voyage ", substring = true)[0].assertIsDisplayed()
        compose.onAllNodesWithContentDescription("More library options")[0].performClick()
        compose.onNodeWithTag("library-group-series").performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithContentDescription("Voyages, series", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithContentDescription("Voyages, series", substring = true)[0].performClick()
        compose.onNodeWithText("List").performClick()
        compose.onNodeWithText("Voyage 1 ·", substring = true).assertIsDisplayed()
    }

    @Test
    fun openFocusTimer() = withLibrary(
        setup = { it.hearthRoom().update { settings -> settings.copy(enabled = true) } },
        screen = {
            HearthHomeScreen(
                isPlaying = false, onSelectBook = {}, onPlayBook = {}, onListenBook = {}, onReadBook = {},
                onOpenSettings = {}, onAddSource = {}, onOpenPodcasts = {}, onOpenHardcover = {},
                onOpenDownloads = {}, onOpenSource = {},
            )
        },
    ) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("hearth-room-tools").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("hearth-room-tools").performClick()
        compose.onNodeWithText("Focus timer", substring = true).performClick()
        compose.onNodeWithText("Focus timer").assertIsDisplayed()
    }

    @Test
    fun inspectComicLettering() {
        val power = mutableStateOf(ComicInspectPower.X2)
        val contrast = mutableStateOf(false)
        val pinned = mutableStateOf(true)
        withLibrary(screen = {
            ComicInspectBar(
                settings = ComicReaderSettings(),
                inspect = ComicInspectControls(
                    pinned.value, power.value, contrast.value,
                    { pinned.value = it }, { power.value = it }, { contrast.value = it },
                ),
                onSettingsChange = {},
            )
        }) {
            compose.onNodeWithText("1:1").performClick()
            compose.onNodeWithText("Contrast").performScrollTo().performClick()
            compose.onNodeWithText("Done").performClick()
            compose.runOnIdle {
                check(power.value == ComicInspectPower.PIXEL && contrast.value && !pinned.value)
            }
        }
    }

    @Test
    fun deliveryInboxWithoutLiveConnection() = withLibrary(
        setup = { profile ->
            profile.hearthRoom().update { it.copy(enabled = true) }
            val book = Book(
                id = "42", source = BookSource.ENVE_LIBRARY, connectionId = "fixture",
                libraryId = "fixture", libraryName = "Fixture", primaryFileType = "EPUB",
                title = "A sea voyage", mediaType = AppMediaType.EBOOK, hasEbook = true,
            )
            profile.connections().upsert(ProviderConnection(
                id = "fixture", source = BookSource.ENVE_LIBRARY, name = "Fixture",
                serverUrl = "http://127.0.0.1:1", username = "", urlScheme = UrlScheme.HTTP,
            ))
            profile.bookCacheDao().upsert(listOf(book.toCachedBook()))
        },
        screen = {
            HearthHomeScreen(
                isPlaying = false, onSelectBook = {}, onPlayBook = {}, onListenBook = {}, onReadBook = {},
                onOpenSettings = {}, onAddSource = {}, onOpenPodcasts = {}, onOpenHardcover = {},
                onOpenDownloads = {}, onOpenSource = {},
            )
        },
    ) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("hearth-room-tools").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("hearth-room-tools").performClick()
        compose.onNodeWithText("Reader deliveries").performClick()
        compose.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test
    fun quietCalendarAndDisplayOptions() = withLibrary(
        screen = { QuietDisplayScreen(onBack = {}, onOpenBook = {}) },
    ) {
        val dashboard = compose.onNodeWithTag("quiet-sections")
        dashboard.performScrollToNode(hasTestTag("quiet-calendar"))
        compose.onNodeWithTag("quiet-calendar").assertIsDisplayed()
        dashboard.performScrollToNode(hasTestTag("quiet-options"))
        compose.onNodeWithTag("quiet-options").assertIsDisplayed()
    }

    private fun withLibrary(
        setup: suspend (ProfileRuntimeComponent) -> Unit = {},
        screen: @Composable () -> Unit,
        verify: () -> Unit,
    ): Unit = runBlocking {
        compose.activityRule.scenario.onActivity { host ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                host.setShowWhenLocked(true)
                host.setTurnScreenOn(true)
            }
            host.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resources = ProfileResources.open(context, UUID.randomUUID().toString())
        val component = DaggerProfileRuntimeComponent.factory().create(resources)
        val factory = ProfileViewModelFactory(component)
        val visible = mutableStateOf(true)
        try {
            val books = (1..18).map { index ->
                Book(
                    id = "fixture-$index", title = "Voyage $index", author = "Ada Rivers",
                    source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB",
                    hasEbook = true, libraryId = "local-shelf", libraryName = "Local shelf",
                    seriesName = "Voyages", seriesNumber = index.toString(),
                )
            }
            component.bookCacheDao().upsert(books.map { it.toCachedBook() })
            component.preferencesFacade().setLibraryBookshelf("""{"layout":"BOOKSHELF"}""")
            setup(component)
            compose.setContent {
                CompositionLocalProvider(LocalProfileViewModelFactory provides factory) {
                    HearthTheme {
                        if (visible.value) screen()
                    }
                }
            }
            verify()
        } finally {
            compose.runOnIdle { visible.value = false }
            factory.retire()
            resources.close()
            resources.locations.filesDirectory.deleteRecursively()
            resources.locations.cacheDirectory.deleteRecursively()
            resources.locations.readerDatabaseFile.parentFile?.deleteRecursively()
        }
    }

}
