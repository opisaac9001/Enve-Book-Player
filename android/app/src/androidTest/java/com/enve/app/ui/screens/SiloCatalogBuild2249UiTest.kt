package com.enve.app.ui.screens

import android.graphics.Bitmap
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SiloCatalogBuild2249UiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun server2249CatalogParity() {
        val phase = InstrumentationRegistry.getArguments().getString("silo2249")
        assumeTrue("Requires the isolated Silo build-2249 server", phase != null)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val stateFile = File(context.filesDir, "silo-2249-ui-state.json")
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
            val config = JSONObject(File(context.filesDir, "silo-2249-config.json").readText())
            try {
                runBlocking {
                    if (!enabled) profiles.setupOwner(profiles.state.value.profiles.first { it.id == owner }.name, null, null)
                    val profile = profiles.addProfile("Silo 2249 QA", FamilyProfileRole.ADULT).id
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
                    val id = "silo-2249-live"
                    component.vault().put(CredentialVault.accessTokenKey(id), config.getString("access_token"))
                    component.connections().upsert(ProviderConnection(id, BookSource.SILO, "Silo 2249 QA", "http://127.0.0.1:57989", config.getString("username")))
                    withTimeout(60_000) { component.library().refresh() }
                }
                runBlocking {
                    val library = profiles.activeRuntime.value!!.component.library()
                    val request = RemoteLibraryRequest(source = BookSource.SILO, connectionId = "silo-2249-live")
                    val all = loadAll(library, request)
                    assertEquals(240, all.size)
                    assertEquals(120, all.count { it.mediaType == AppMediaType.AUDIOBOOK })
                    assertEquals(120, all.count { it.mediaType == AppMediaType.EBOOK })
                    for (id in listOf("1", "2")) {
                        val scoped = loadAll(library, request.copy(libraryId = "silo-2249-live::$id"))
                        assertEquals(120, scoped.size)
                        assertTrue(scoped.all { it.mediaType == if (id == "1") AppMediaType.AUDIOBOOK else AppMediaType.EBOOK })
                    }
                    assertTrue(loadAll(library, request.copy(
                        libraryId = "silo-2249-live::1", catalog = RemoteCatalogRequest(mediaType = AppMediaType.EBOOK),
                    )).isEmpty())
                    val names = library.remoteCatalogFacetValues(request, RemoteCatalogFacet.AUTHOR, "")
                    assertNull(names.error)
                    assertTrue(names.options.values.size > 24)
                    assertTrue("ZZ Beyond Preview Author" in names.options.values)
                    assertFalse(names.options.hasMore)
                    assertTrue(names.nextCursors.isEmpty())
                    for (search in listOf("", "QA E")) {
                        val series = library.remoteCatalogFacetValues(request.copy(libraryId = "silo-2249-live::2"), RemoteCatalogFacet.SERIES, search)
                        assertNull(series.error)
                        assertEquals(listOf("QA Ebook Series"), series.options.values)
                    }
                    val searched = library.remoteCatalogFacetValues(request, RemoteCatalogFacet.AUTHOR, "ZZ")
                    assertNull(searched.error)
                    assertEquals(listOf("ZZ Beyond Preview Author"), searched.options.values)
                    for ((status, expected) in mapOf(
                        RemoteCatalogStatus.IN_PROGRESS to 60,
                        RemoteCatalogStatus.READING to 30,
                        RemoteCatalogStatus.LISTENING to 30,
                        RemoteCatalogStatus.FINISHED to 60,
                        RemoteCatalogStatus.UNREAD to 180,
                    )) assertEquals(status.name, expected, loadAll(library, request.copy(catalog = RemoteCatalogRequest(status = status))).size)
                    assertEquals(120, loadAll(library, request.copy(catalog = RemoteCatalogRequest(
                        authors = setOf("ZZ Beyond Preview Author"), genres = setOf("Fiction"), languages = setOf("en"),
                    ))).size)
                    assertEquals(240, loadAll(library, request.copy(catalog = RemoteCatalogRequest(seriesNames = setOf("QA Series", "QA Ebook Series")))).size)
                    assertEquals(120, loadAll(library, request.copy(catalog = RemoteCatalogRequest(seriesNames = setOf("QA Series"), narrators = setOf("QA Narrator")))).size)
                    assertTrue(loadAll(library, request.copy(catalog = RemoteCatalogRequest(search = "nonexistent-qwerty"))).isEmpty())
                    val first = library.remoteCatalogPage(request)
                    val restarted = library.remoteCatalogPage(request, first.nextCursors.mapValues { "expired-test-cursor" })
                    assertNull(restarted.error)
                    assertEquals(100, restarted.books.size)
                    assertEquals(first.nextCursors.keys, restarted.restartedLibraryIds)
                }
                if (compose.onAllNodesWithText("Maybe later").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Maybe later").performClick()
                waitForText("Library")
                compose.onNodeWithText("Library").performClick()
                waitForText("100+ books")
                compose.onNodeWithText("Authors", ignoreCase = true).performClick()
                compose.onNodeWithContentDescription("Search the library").performClick()
                compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("ZZ")
                waitForText("ZZ Beyond Preview Author")
                compose.onNodeWithText("ZZ Beyond Preview Author").performClick()
                waitForText("100+ books")
                compose.onNodeWithText("Load more").performClick()
                waitForText("120 books")
                compose.onNodeWithContentDescription("Filter & Sort").performClick()
                compose.onNodeWithText("Reading ebooks").performScrollTo().performClick()
                compose.onNodeWithText("Done").performScrollTo().performClick()
                waitForText("30 books")
                compose.onNodeWithText("Library import incomplete").assertDoesNotExist()
                val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                File(context.filesDir, "silo-2249-ui.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                screenshot.recycle()
            } finally {
                restoreProfile(profiles, stateFile)
                File(context.filesDir, "silo-2249-config.json").delete()
            }
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(30_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private suspend fun loadAll(library: com.enve.engine.library.LibraryFacade, request: RemoteLibraryRequest): List<com.enve.core.data.model.Book> {
        val books = mutableListOf<com.enve.core.data.model.Book>()
        var cursors: Map<String, String>? = null
        repeat(10) {
            val page = library.remoteCatalogPage(request, cursors)
            assertNull(request.catalog.toString(), page.error)
            assertFalse(page.offline)
            books += page.books
            assertEquals(books.size, books.distinctBy { it.uniqueKey }.size)
            if (page.nextCursors.isEmpty()) return books
            cursors = page.nextCursors
        }
        error("Catalog paging did not finish")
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

}
