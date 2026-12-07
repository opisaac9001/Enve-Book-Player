package com.enve.app.ui.screens

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.MainActivity
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.FamilyProfileRole
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.RemoteCatalogFacet
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.core.data.provider.RemoteCatalogStatus
import com.enve.engine.library.RemoteLibraryRequest
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SiloCatalogParityUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun serverNamesStatusAndRecovery() {
        val phase = InstrumentationRegistry.getArguments().getString("siloParity")
        assumeTrue("Requires the loopback Silo fixture", phase != null)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val stateFile = File(context.filesDir, "silo-parity-ui-state.json")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var profiles: ProfileSwitchCoordinator
            scenario.onActivity { profiles = it.profiles }
            compose.waitUntil(30_000) { profiles.activeRuntime.value != null }
            if (phase == "cleanup") {
                restoreProfile(profiles, stateFile)
                return
            }
            check(!stateFile.exists()) { "Restore the previous parity test profile first" }
            val owner = profiles.activeRuntime.value!!.profileId
            val enabled = profiles.state.value.enabled
            setMode("ready")
            try {
                runBlocking {
                    if (!enabled) profiles.setupOwner(profiles.state.value.profiles.first { it.id == owner }.name, null, null)
                    val profile = profiles.addProfile("Silo Parity QA", FamilyProfileRole.ADULT).id
                    stateFile.writeText(JSONObject().put("owner", owner).put("enabled", enabled).put("profile", profile).toString())
                    profiles.switchProfile(profile)
                    val component = profiles.activeRuntime.value!!.component
                    val prefs = component.preferencesFacade()
                    prefs.setReadingEnabled(true)
                    prefs.setLibraryAdvancedFilters("")
                    prefs.setLibraryStatus("ALL")
                    prefs.setLibrarySelection("")
                    prefs.setLibraryMedia("ALL")
                    component.serverSync().setEnabled(false)
                    val id = "silo-parity-fixture"
                    component.vault().put(CredentialVault.accessTokenKey(id), "fixture-access")
                    component.connections().upsert(ProviderConnection(id, BookSource.SILO, "Silo Parity QA", "http://127.0.0.1:18764", "fixture"))
                    withTimeout(60_000) { component.library().refresh() }
                }
                if (compose.onAllNodesWithText("Maybe later").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Maybe later").performClick()
                waitForText("Library")
                compose.onNodeWithText("Library").performClick()
                waitForText("100+ books")
                compose.onNodeWithText("Series", ignoreCase = true).performClick()
                waitForText("Fixture Series")
                compose.onNodeWithTag("library-names").performScrollToNode(hasText("Fixture Series 119"))
                compose.onNodeWithText("Authors", ignoreCase = true).performClick()
                waitForText("Beyond Preview Author")
                compose.onNodeWithTag("library-names").performScrollToNode(hasTestTag("library-names-load-more"))
                compose.onNodeWithTag("library-names-load-more").performClick()
                compose.waitUntil(30_000) { compose.onAllNodesWithTag("library-names-load-more").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithTag("library-names").performScrollToNode(hasText("Fixture Author 239"))
                compose.onNodeWithTag("library-names").performScrollToNode(hasText("Beyond Preview Author"))
                compose.onNodeWithText("Beyond Preview Author").performClick()
                waitForText("100+ books")
                if (phase == "names") {
                    runBlocking {
                        val library = profiles.activeRuntime.value!!.component.library()
                        val request = RemoteLibraryRequest(source = BookSource.SILO, connectionId = "silo-parity-fixture")
                        val audioAuthors = request.copy(libraryId = "silo-parity-fixture::3")
                        val firstNames = library.remoteCatalogFacetValues(audioAuthors, RemoteCatalogFacet.AUTHOR, "")
                        assertNull(firstNames.error)
                        assertEquals(200, firstNames.options.values.size)
                        assertEquals(setOf("silo-parity-fixture::3"), firstNames.nextCursors.keys)
                        setMode("page_failure")
                        val failedNames = library.remoteCatalogFacetValues(audioAuthors, RemoteCatalogFacet.AUTHOR, "", firstNames.nextCursors)
                        assertNotNull(failedNames.error)
                        assertEquals(firstNames.nextCursors, failedNames.nextCursors)
                        assertEquals(firstNames.nextCursors.keys, failedNames.failedLibraryIds)
                        setMode("ready")
                        val lastNames = library.remoteCatalogFacetValues(audioAuthors, RemoteCatalogFacet.AUTHOR, "", failedNames.nextCursors)
                        assertNull(lastNames.error)
                        assertEquals(42, lastNames.options.values.size)
                        assertTrue(lastNames.nextCursors.isEmpty())
                        assertEquals(242, (firstNames.options.values + lastNames.options.values).distinct().size)
                        val ebookAuthors = library.remoteCatalogFacetValues(request.copy(libraryId = "silo-parity-fixture::4"), RemoteCatalogFacet.AUTHOR, "")
                        assertNull(ebookAuthors.error)
                        assertEquals(242, ebookAuthors.options.values.size)
                        assertFalse(ebookAuthors.options.hasMore)
                        assertTrue(ebookAuthors.nextCursors.isEmpty())
                        val series = library.remoteCatalogFacetValues(request, RemoteCatalogFacet.SERIES, "")
                        assertNull(series.error)
                        assertEquals(61, series.options.values.size)
                        assertTrue(library.remoteCatalogFacetValues(request.copy(libraryId = "silo-parity-fixture::4"), RemoteCatalogFacet.NARRATOR, "").options.values.isEmpty())
                    }
                    return
                }
                compose.onNodeWithText("Load more").performClick()
                waitForText("120 books")
                compose.onNodeWithContentDescription("Filter & Sort").performClick()
                compose.onNodeWithText("Reading ebooks").performScrollTo().performClick()
                compose.onNodeWithText("Done").performScrollTo().performClick()
                waitForText("30 books")
                setMode("failure")
                refresh()
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithText("Couldn't load", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("30 books").assertExists()
                setMode("ready")
                refresh()
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithText("Couldn't load", substring = true).fetchSemanticsNodes().isEmpty()
                }
                compose.waitUntil(30_000) {
                    !profiles.activeRuntime.value!!.component.library().isRefreshing.value &&
                        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNodes().isEmpty()
                }
                compose.onNodeWithText("Library import incomplete").assertDoesNotExist()
                waitForText("30 books")
                val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                File(context.filesDir, "silo-parity-ui.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                screenshot.recycle()
                runBlocking {
                    val library = profiles.activeRuntime.value!!.component.library()
                    val request = RemoteLibraryRequest(source = BookSource.SILO, connectionId = "silo-parity-fixture")
                    val first = library.remoteCatalogPage(request)
                    assertEquals(100, first.books.size)
                    assertEquals(2, first.nextCursors.size)
                    setMode("partial_failure")
                    val partial = library.remoteCatalogPage(request, first.nextCursors)
                    assertNotNull(partial.error)
                    assertEquals(1, partial.failedLibraryIds.size)
                    val failedId = partial.failedLibraryIds.single()
                    assertEquals(first.nextCursors[failedId], partial.nextCursors[failedId])
                    assertEquals(2, partial.nextCursors.size)
                    setMode("ready")
                    val retry = library.remoteCatalogPage(request, partial.nextCursors)
                    assertNull(retry.error)
                    assertTrue(retry.failedLibraryIds.isEmpty())
                    setMode("cursor_expired")
                    val restarted = library.remoteCatalogPage(request, first.nextCursors)
                    assertEquals(first.nextCursors.keys, restarted.restartedLibraryIds)
                    assertEquals(first.nextCursors.keys, restarted.replacedLibraryIds)
                    assertTrue(restarted.books.all { it.title.contains("Updated Book") })
                    setMode("ready")
                    val reading = library.remoteCatalogPage(request.copy(catalog = RemoteCatalogRequest(status = RemoteCatalogStatus.READING)))
                    assertEquals(30, reading.books.size)
                    assertTrue(reading.books.all { it.mediaType == AppMediaType.EBOOK })
                    val names = library.remoteCatalogFacetValues(request, RemoteCatalogFacet.AUTHOR, "Beyond")
                    assertEquals(listOf("Beyond Preview Author"), names.options.values)
                }
            } finally {
                restoreProfile(profiles, stateFile)
            }
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(30_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun refresh() {
        compose.onNodeWithContentDescription("More library options").performClick()
        compose.onNodeWithText("Refresh sources").performClick()
    }

    private fun restoreProfile(profiles: ProfileSwitchCoordinator, stateFile: File) {
        if (!stateFile.exists()) return
        val state = JSONObject(stateFile.readText())
        runBlocking {
            profiles.activeRuntime.value!!.component.playback().stop()
            profiles.switchProfile(state.getString("owner"))
            profiles.removeProfile(state.getString("profile"))
            if (!state.getBoolean("enabled")) profiles.disableProfiles()
        }
        stateFile.delete()
    }

    private fun setMode(mode: String) {
        val connection = URL("http://127.0.0.1:18764/__fixture/mode").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(JSONObject().put("mode", mode).put("mixed", true).toString().toByteArray()) }
            assertEquals(200, connection.responseCode)
        } finally {
            connection.disconnect()
        }
    }
}
