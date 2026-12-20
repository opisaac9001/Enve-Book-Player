package com.enve.app.ui.screens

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
import com.enve.core.data.model.AppMediaType
import com.enve.core.reader.EpubBridgeCheckpointCodec

@RunWith(AndroidJUnit4::class)
class BookOrbitNarrationResumeUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun restoresAndSyncsSavedNarration() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fixture = File(context.filesDir, "bookorbit-narration-resume-test.json")
        assumeTrue("Requires a disposable BookOrbit narrated EPUB fixture", fixture.isFile)
        val config = JSONObject(fixture.readText())
        val expectedStart = config.getLong("expected_position_ms")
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
                    profileId = profiles.addProfile("BookOrbit issue 60 check", FamilyProfileRole.ADULT).id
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
                val connection = component.connections().getConnectionsSync().single { it.source == BookSource.BOOKORBIT }
                stage = "mixed-format metadata and progress"
                val bookId = config.getString("book_id")
                val fileId = config.getString("ebook_id")
                val libraryId = config.getString("library_id")
                var savedAt: Long? = null
                val narrated = runBlocking {
                    withContext(ConnectionScope.asContextElement(connection.id)) {
                        val repository = component.bookOrbitRepository()
                        val book = repository.getBook(bookId, libraryId).getOrThrow()
                        component.serverSync().setEnabled(true)
                        val card = repository.getBooks(libraryId, 0, 200).getOrThrow().single()
                        for (entry in listOf(book, card)) {
                            assertEquals(AppMediaType.AUDIOBOOK, entry.mediaType)
                            assertTrue(entry.hasAudio && entry.hasEbook && entry.readAlongAvailable)
                            assertEquals(config.getString("audio_id"), entry.audioTracks.single().fileId)
                        }
                        assertEquals(fileId, repository.getEbookResource(bookId)!!.providerFileId)
                        val snapshot = repository.fetchEbookProgress(book).getOrThrow()!!
                        val marker = EpubBridgeCheckpointCodec.narration(snapshot.locatorJson)!!
                        assertEquals(expectedStart.takeUnless { config.optBoolean("anchor_only") }, marker.audioTimeMs)
                        savedAt = snapshot.updatedAt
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
                val cards = compose.onAllNodes(hasText(narrated.title) and hasClickAction() and !hasSetTextAction())

                assertEquals(1, cards.fetchSemanticsNodes().size)
                cards[0].performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithText("Read").fetchSemanticsNodes().isNotEmpty() }

                stage = "read BookOrbit format"
                compose.onNode(hasText("Read") and hasText("BookOrbit", substring = true)).performScrollTo().performClick()
                stage = "narrated reader"
                compose.waitUntil(60_000) { compose.onAllNodesWithContentDescription("Read Aloud").fetchSemanticsNodes().isNotEmpty() }

                compose.onNodeWithContentDescription("Read Aloud").performClick()
                compose.waitUntil(30_000) { component.readAloud().state.value.isPlaying }
                val startedAt = component.readAloud().state.value.positionMs
                assertTrue("Narration began at ${startedAt}ms instead of ${expectedStart}ms",
                    startedAt in (expectedStart - 250)..(expectedStart + 1500))
                compose.waitUntil(10_000) { component.readAloud().state.value.positionMs >= expectedStart + 350 }

                stage = "pause and resume"
                compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Pause read aloud").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("Pause read aloud").performClick()
                compose.waitUntil(10_000) { !component.readAloud().state.value.isPlaying }
                runBlocking {
                    val row = component.database().bookCacheDao().getByCacheKey(narrated.uniqueKey)!!
                    assertEquals(fileId, EpubBridgeCheckpointCodec.decode(row.epubLocator)?.providerFileId)
                }
                stage = "narration writeback"
                runBlocking {
                    withContext(ConnectionScope.asContextElement(connection.id)) {
                        withTimeout(20_000) {
                            var saved = false
                            while (!saved) {
                                val snapshot = component.bookOrbitRepository().fetchEbookProgress(narrated).getOrThrow()
                                val time = EpubBridgeCheckpointCodec.narration(snapshot?.locatorJson)?.audioTimeMs
                                saved = time != null && time > expectedStart && (snapshot?.updatedAt ?: 0L) > (savedAt ?: 0L)
                                if (!saved) kotlinx.coroutines.delay(250)
                            }
                        }
                    }
                }
                if (config.optBoolean("check_text_move")) {
                    stage = "ordinary reading writeback"
                    compose.onNodeWithContentDescription("Stop read aloud").performClick()
                    androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isRoot())
                        .perform(androidx.test.espresso.action.ViewActions.pressKey(android.view.KeyEvent.KEYCODE_DPAD_RIGHT))

                    runBlocking {
                        withContext(ConnectionScope.asContextElement(connection.id)) {
                            withTimeout(25_000) {
                                val repository = component.bookOrbitRepository()
                                while (true) {
                                    val snapshot = repository.fetchEbookProgress(narrated).getOrThrow()
                                    val marker = EpubBridgeCheckpointCodec.narration(snapshot?.locatorJson)
                                    if (snapshot?.epubCfi != null && (marker == null || marker.prefersTextAnchor)) break
                                    kotlinx.coroutines.delay(250)
                                }
                            }
                        }
                    }

                }
            } catch (failure: Throwable) {
                var message = failure.message.orEmpty()
                for (key in listOf("base_url", "username", "password")) message = message.replace(config.getString(key), "<private>")
                message = message.replace(Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b"), "<lab>")
                throw AssertionError("BookOrbit narration resume failed at $stage: ${failure.javaClass.simpleName}: $message")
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
