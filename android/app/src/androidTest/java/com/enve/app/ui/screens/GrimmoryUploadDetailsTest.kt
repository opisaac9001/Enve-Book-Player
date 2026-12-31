package com.enve.app.ui.screens

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.profiles.DaggerProfileRuntimeComponent
import com.enve.app.profiles.ProfileResources
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.app.profiles.ProfileViewModelFactory
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.GrimmoryUploadException
import com.enve.engine.library.GrimmoryUploadFacade
import com.enve.engine.library.GrimmoryUploadLibrary
import com.enve.engine.library.GrimmoryUploadPath
import com.enve.engine.library.GrimmoryUploadServer
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.detail.BookDetailScreen
import com.enve.hearth.shell.LocalProfileViewModelFactory
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GrimmoryUploadDetailsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun invalidLocalEpubKeepsBookActionsAvailable(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val book = Book(
            id = "content://${context.packageName}.fileprovider/unknown/book.epub",
            title = "Unavailable EPUB",
            source = BookSource.LOCAL,
            mediaType = AppMediaType.EBOOK,
            primaryFileType = "EPUB",
        )
        withBookDetails(book) { upload ->
            val servers = withTimeout(10_000) { upload.servers(book).first() }
            assertEquals(emptyList<GrimmoryUploadServer>(), servers)
            compose.onNodeWithContentDescription("More").performScrollTo().performClick()
            compose.onNodeWithText("Add to Favorites").assertIsDisplayed()
            compose.onNodeWithText("Upload to Grimmory").assertDoesNotExist()
        }
    }

    @Test
    fun selectsDestinationAndConfirmsUploadFromDetails(): Unit = runBlocking {
        val book = Book("fixture-epub", "A Local EPUB", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB")
        val servers = MutableStateFlow(emptyList<GrimmoryUploadServer>())
        val received = mutableListOf<List<String>>()
        val accepted = CompletableDeferred<Unit>()
        val facade = object : GrimmoryUploadFacade {
            override fun servers(book: Book) = servers
            override suspend fun libraries(connectionId: String): List<GrimmoryUploadLibrary> {
                assertEquals("home", connectionId)
                return listOf(
                    GrimmoryUploadLibrary("1", "Classics", listOf(GrimmoryUploadPath("3", "Fiction"), GrimmoryUploadPath("4", "Poetry"))),
                    GrimmoryUploadLibrary("2", "Reference", listOf(GrimmoryUploadPath("5", "Indexes"))),
                )
            }
            override suspend fun upload(book: Book, connectionId: String, libraryId: String, pathId: String, onProgress: (Float) -> Unit) {
                received += listOf(book.id, connectionId, libraryId, pathId)
                if (received.size == 1) throw GrimmoryUploadException("Your account needs upload permission.")
                onProgress(0.5f)
                accepted.await()
                servers.value = emptyList()
            }
        }
        try {
            withBookDetails(book, facade) {
                compose.onNodeWithContentDescription("More").performScrollTo().performClick()
                compose.onNodeWithText("Upload to Grimmory").assertDoesNotExist()
                servers.value = listOf(GrimmoryUploadServer("home", "Home"))
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Upload to Grimmory").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Upload to Grimmory").performScrollTo().performClick()
                compose.onNodeWithText("Home").assertIsDisplayed()
                compose.onNodeWithText("Choose library").performClick()
                compose.onNodeWithText("Classics").performClick()
                compose.onNodeWithText("Choose folder").performClick()
                compose.onNodeWithText("Poetry").performClick()
                compose.runOnIdle { assertEquals(0, received.size) }
                compose.onNodeWithText("Upload EPUB").performScrollTo().performClick()
                compose.onNodeWithText("Your account needs upload permission.").assertExists()
                compose.onNodeWithText("Upload EPUB").performScrollTo().performClick()
                compose.onNodeWithText("Uploading 50%").assertExists()
                accepted.complete(Unit)
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Uploaded to Grimmory").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Done").performClick()
                compose.onNodeWithContentDescription("More").performScrollTo().performClick()
                compose.onNodeWithText("Upload to Grimmory").assertDoesNotExist()
                val expected = listOf(book.id, "home", "1", "4")
                assertEquals(listOf(expected, expected), received)
            }
        } finally {
            accepted.complete(Unit)
        }
    }

    private suspend fun withBookDetails(
        book: Book,
        facade: GrimmoryUploadFacade? = null,
        check: suspend (GrimmoryUploadFacade) -> Unit,
    ) {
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
        val upload = facade ?: component.grimmoryUpload()
        val factory = ProfileViewModelFactory(object : ProfileRuntimeComponent by component {
            override fun grimmoryUpload() = upload
        })
        val visible = mutableStateOf(true)
        try {
            component.bookCacheDao().upsert(listOf(book.toCachedBook()))
            compose.setContent {
                CompositionLocalProvider(LocalProfileViewModelFactory provides factory) {
                    HearthTheme {
                        if (visible.value) BookDetailScreen(book, onBack = {}, onListen = {}, onRead = {}, onOpenBook = {})
                    }
                }
            }
            check(upload)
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
