package com.enve.app.ui.screens

import com.enve.app.document.ReaderCachedSource
import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.MainActivity
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.core.data.local.FamilyProfileRole
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderEngineKind
import java.net.URL
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class BookOrbitMixedFormatUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun mixedFormatsReplaceCachedPlainEpubAndKeepAudioIndependent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = File(context.filesDir, "bookorbit-mixed-test.json")
        assumeTrue("Requires the disposable mixed-format BookOrbit fixture", fixture.isFile)
        val config = JSONObject(fixture.readText())
        var stage = "profile setup"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var profiles: ProfileSwitchCoordinator
            scenario.onActivity { profiles = it.profiles }
            compose.waitUntil(30_000) { profiles.activeRuntime.value != null }
            val owner = profiles.activeRuntime.value!!
            val enabled = profiles.state.value.enabled
            val ownerName = profiles.state.value.profiles.first { it.id == owner.profileId }.name
            var profileId: String? = null
            try {
                runBlocking {
                    if (!enabled) profiles.setupOwner(ownerName, null, null)
                    profileId = profiles.addProfile("BookOrbit mixed-format verification", FamilyProfileRole.ADULT).id
                    profiles.switchProfile(profileId)
                }
                compose.waitUntil(30_000) { profiles.activeRuntime.value?.profileId == profileId && !profiles.state.value.switching }
                stage = "manual connection navigation"
                compose.waitUntil(30_000) { runCatching { compose.onRoot().fetchSemanticsNode(); true }.getOrDefault(false) }
                if (compose.onAllNodesWithText("Maybe later").fetchSemanticsNodes().isNotEmpty()) {
                    compose.onNodeWithText("Maybe later").performClick()
                }
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Connect a server").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Connect a server").performClick()
                stage = "manual setup"
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Set up manually").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Set up manually").performClick()
                stage = "BookOrbit selection"
                compose.waitUntil(10_000) { compose.onAllNodesWithText("BookOrbit").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("BookOrbit").performScrollTo().performClick()
                stage = "password login"
                compose.onNodeWithText("HTTP", useUnmergedTree = true).performClick()
                val fields = compose.onAllNodes(hasSetTextAction())
                assertEquals(3, fields.fetchSemanticsNodes().size)
                fields[0].performTextReplacement(Uri.parse(config.getString("base_url")).authority!!)
                fields[1].performTextReplacement(config.getString("username"))
                fields[2].performTextReplacement(config.getString("password"))
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.waitForIdle()
                compose.onNodeWithText("Connect BookOrbit").performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick) { it() }
                val component = profiles.activeRuntime.value!!.component
                compose.waitUntil(60_000) { component.connections().getConnectionsSync().any { it.source == BookSource.BOOKORBIT } }
                if (component.connections().getConnectionsSync().any { it.source == BookSource.BOOKORBIT && it.awaitingLibrarySelection }) {
                    compose.waitUntil(15_000) { compose.onAllNodesWithText("Use all libraries").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("Use all libraries").performClick()
                    compose.waitUntil(15_000) { component.connections().getConnectionsSync().none { it.awaitingLibrarySelection } }
                }
                val connection = component.connections().getConnectionsSync().single { it.source == BookSource.BOOKORBIT }
                stage = "mixed-format metadata and progress"
                val narrated = runBlocking {
                    withContext(ConnectionScope.asContextElement(connection.id)) {
                        component.serverSync().setEnabled(true)
                        val repository = component.bookOrbitRepository()
                        val book = repository.getBook("41", "1").getOrThrow()
                        val card = repository.getBooks("1", 0, 200).getOrThrow().single()
                        for (entry in listOf(book, card)) {
                            assertEquals(AppMediaType.AUDIOBOOK, entry.mediaType)
                            assertTrue(entry.hasAudio && entry.hasEbook && entry.readAlongAvailable)
                            assertEquals("410", entry.audioTracks.single().fileId)
                        }
                        assertEquals("412", repository.getEbookResource("41")!!.providerFileId)
                        assertNull(repository.fetchEbookProgress(book).getOrThrow())
                        val checkpoint = EpubBridgeCheckpoint(
                            publicationSha256 = "plain-publication", providerFileId = "411", observedAt = System.currentTimeMillis(),
                            sourceEngine = ReaderEngineKind.FOLIATE, epubCfi = "epubcfi(/6/2!/4/2:10)", totalProgression = 0.7,
                        )
                        val locator = EpubBridgeCheckpointCodec.encode(checkpoint)
                        val dao = component.database().bookCacheDao()
                        dao.upsert(listOf(book.copy(currentTime = 4L, readProgress = 0.3f, epubProgress = 0.7f, epubLocator = locator).toCachedBook(System.currentTimeMillis())))
                        dao.updateUnifiedProgress("41", connection.id, 0.4f, -1L, locator, System.currentTimeMillis())
                        assertEquals(0.3f, dao.getByCacheKey(book.uniqueKey)!!.readProgress, 0.001f)
                        assertEquals(4L, dao.getByCacheKey(book.uniqueKey)!!.currentTime)
                        dao.updateAudiobookProgress(book.uniqueKey, 0.6f, 6L, System.currentTimeMillis())
                        assertEquals(0.4f, dao.getByCacheKey(book.uniqueKey)!!.epubProgress!!, 0.001f)
                        repository.syncEbookProgress("41", 0.7f, locator).getOrThrow()
                        val now = Instant.now()
                        repository.saveReadingSession(book.copy(mediaType = AppMediaType.EBOOK, epubLocator = locator),
                            "mixed-plain", now, now.plusSeconds(10), 10, 0.1, 0.7).getOrThrow()
                        val cache = ReaderCachedSource.directory(component.storageLocations().cacheDirectory, BookSource.BOOKORBIT, connection.id)
                        cache.mkdirs()
                        withContext(kotlinx.coroutines.Dispatchers.IO) {
                            URL(config.getString("base_url") + "/api/v1/books/files/411/download").openStream().use { input ->
                                File(cache, "41.411.epub").outputStream().use { input.copyTo(it) }
                            }
                        }
                        book
                    }
                }
                stage = "return to library"
                repeat(4) {
                    if (compose.onAllNodesWithText("Library").fetchSemanticsNodes().isEmpty()) {
                        androidx.test.espresso.Espresso.pressBack()
                        compose.waitForIdle()
                    }
                }
                compose.onNodeWithText("Library").performClick()
                stage = "find narrated book"
                runBlocking { withTimeout(300_000) { component.library().allBooks.first { books -> books.any { it.title == narrated.title } } } }
                compose.onNodeWithContentDescription("Source").performClick()
                compose.onNodeWithText("BookOrbit").performClick()
                compose.onNodeWithContentDescription("Search the library").performClick()
                compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(narrated.title)
                compose.waitUntil(60_000) { compose.onAllNodesWithText(narrated.title).fetchSemanticsNodes().isNotEmpty() }
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNode(hasText(narrated.title) and hasClickAction() and !hasSetTextAction()).performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithText("Read").fetchSemanticsNodes().isNotEmpty() }
                stage = "original audiobook playback"
                compose.onNode(hasText("Listen") and hasText("BookOrbit", substring = true)).performScrollTo().performClick()
                compose.waitUntil(30_000) { component.playback().transport.value.isPlaying }
                compose.waitUntil(15_000) { component.playback().transport.value.positionMs > 500L }
                assertEquals("41", component.playback().transport.value.bookId)
                runBlocking { component.playback().stop() }
                val audioCheckpoint = runBlocking { component.database().bookCacheDao().getByCacheKey(narrated.uniqueKey)!! }
                repeat(3) {
                    if (compose.onAllNodesWithText("Read").fetchSemanticsNodes().isEmpty()) {
                        androidx.test.espresso.Espresso.pressBack()
                        compose.waitForIdle()
                    }
                }
                stage = "read BookOrbit format"
                compose.onNode(hasText("Read") and hasText("BookOrbit", substring = true)).performScrollTo().performClick()
                stage = "narrated reader"
                compose.waitUntil(60_000) { compose.onAllNodesWithContentDescription("Read Aloud").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("Read Aloud").performClick()
                compose.waitUntil(30_000) { component.readAloud().state.value.isPlaying }
                compose.waitUntil(15_000) { component.readAloud().state.value.positionMs > 500L }
                stage = "pause and resume"
                compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Pause read aloud").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("Pause read aloud").performClick()
                compose.waitUntil(10_000) { !component.readAloud().state.value.isPlaying }
                runBlocking {
                    val row = component.database().bookCacheDao().getByCacheKey(narrated.uniqueKey)!!
                    assertEquals(audioCheckpoint.currentTime, row.currentTime)
                    assertEquals(audioCheckpoint.readProgress, row.readProgress, 0.001f)
                    assertEquals("412", EpubBridgeCheckpointCodec.decode(row.epubLocator)?.providerFileId)
                }
                compose.onNodeWithContentDescription("Play read aloud").performClick()
                compose.waitUntil(10_000) { component.readAloud().state.value.isPlaying }
            } catch (failure: Throwable) {
                var message = failure.message.orEmpty()
                for (key in listOf("base_url", "username", "password")) message = message.replace(config.getString(key), "<private>")
                message = message.replace(Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b"), "<lab>")
                throw AssertionError("BookOrbit mixed-format UI failed at $stage: ${failure.javaClass.simpleName}: $message")
            } finally {
                runBlocking {
                    profiles.activeRuntime.value?.component?.readAloud()?.stopActiveAndAwait()
                    profiles.activeRuntime.value?.component?.playback()?.stop()
                    profiles.switchProfile(owner.profileId)
                    profileId?.let { profiles.removeProfile(it) }
                    if (!enabled) profiles.disableProfiles()
                }
            }
        }
    }
}
