package com.enve.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.ErrorResult
import coil.request.SuccessResult
import com.enve.app.MainActivity
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.FamilyProfileRole
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.library.RemoteLibraryRequest
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.NumberFormat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SiloCoversAndCountsUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun fullTotalsAndSignedCoversUseTheProductionProfileStack() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stateFile = File(context.filesDir, "silo-covers-counts-ui-state.json")
        val bitmap = Bitmap.createBitmap(120, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(245, 146, 26)) }
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val coverRequests = CopyOnWriteArrayList<RecordedRequest>()
        val countRequests = CopyOnWriteArrayList<RecordedRequest>()
        MockWebServer().use { covers ->
            covers.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    coverRequests += request
                    if (listOf("Authorization", "X-Fixture-Private", "X-Profile-Id").any { request.getHeader(it) != null }) {
                        return MockResponse().setResponseCode(400)
                    }
                    return MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png))
                }
            }
            covers.start()
            val signedCover = covers.url("/poster.png?X-Amz-Signature=fixture%2Bsignature").toString()
            MockWebServer().use { server ->
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val url = requireNotNull(request.requestUrl)
                        fun json(value: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(value)
                        return when (url.encodedPath) {
                            "/api/v2/profiles" -> json("""{"items":[{"id":"fixture-profile","name":"Fixture","is_primary":true}]}""")
                            "/api/v2/user/libraries" -> json("""{"items":[{"id":"3","name":"Audio","type":"audiobooks"},{"id":"4","name":"Ebooks","type":"ebooks"},{"id":"5","name":"Movies","type":"movies"}]}""")
                            "/api/v2/catalog" -> {
                                if (url.queryParameter("skip_total") == "false") countRequests += request
                                val library = url.queryParameter("library_id") ?: "3"
                                val type = if (library == "3") "audiobook" else "ebook"
                                val limit = url.queryParameter("limit")?.toInt() ?: 50
                                val start = url.queryParameter("cursor")?.toInt() ?: 0
                                val end = minOf(start + limit, 120)
                                val items = JSONArray()
                                for (index in start until end) {
                                    items.put(JSONObject().put("content_id", "$type:$library-$index").put("type", type)
                                        .put("title", "Cover Fixture $library Book $index").put("poster_url", signedCover))
                                }
                                val page = JSONObject().put("has_more", end < 120)
                                if (end < 120) page.put("next_cursor", end.toString())
                                json(JSONObject().put("items", items).put("total", 120).put("total_exact", true).put("page", page).toString())
                            }
                            "/cover.png" -> if (request.getHeader("Authorization") == "Bearer fixture-access" && request.getHeader("X-Fixture-Private") == "fixture") {
                                MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png))
                            } else MockResponse().setResponseCode(401)
                            "/redirect.png" -> MockResponse().setResponseCode(302).setHeader("Location", signedCover)
                            else -> json("""{"items":[],"page":{"has_more":false}}""")
                        }
                    }
                }
                server.start()
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    lateinit var profiles: ProfileSwitchCoordinator
                    scenario.onActivity { profiles = it.profiles }
                    compose.waitUntil(30_000) { profiles.activeRuntime.value != null }
                    restore(profiles, stateFile)
                    val owner = profiles.activeRuntime.value!!.profileId
                    val enabled = profiles.state.value.enabled
                    try {
                        runBlocking {
                            if (!enabled) profiles.setupOwner(profiles.state.value.profiles.first { it.id == owner }.name, null, null)
                            val profile = profiles.addProfile("Silo Covers QA", FamilyProfileRole.ADULT).id
                            stateFile.writeText(JSONObject().put("owner", owner).put("enabled", enabled).put("profile", profile).toString())
                            profiles.switchProfile(profile)
                            val component = profiles.activeRuntime.value!!.component
                            component.serverSync().setEnabled(false)
                            component.preferencesFacade().setReadingEnabled(true)
                            val id = "silo-covers-fixture"
                            component.vault().put(CredentialVault.accessTokenKey(id), "fixture-access")
                            component.connections().upsert(ProviderConnection(id, BookSource.SILO, "Silo Covers QA", server.url("/").toString(), "fixture",
                                customHeaders = mapOf("X-Fixture-Private" to "fixture")))
                            withTimeout(60_000) { component.library().refresh() }
                            val connections = component.connections().connections.first()
                            assertEquals(mapOf(id to 240), component.sources().bookCountsByConnection(connections))
                            val page = component.library().remoteCatalogPage(RemoteLibraryRequest(source = BookSource.SILO, connectionId = id))
                            assertNull(page.error)
                            assertEquals(signedCover, page.books.first().coverUrl)
                            for ((index, url) in listOf(signedCover, server.url("/cover.png").toString(), server.url("/redirect.png").toString()).withIndex()) {
                                val request = ImageRequest.Builder(context).data(url)
                                    .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build()
                                val result = withContext(ConnectionScope.asContextElement(id)) { component.imageLoader().execute(request) }
                                assertTrue("Cover $index did not decode: ${(result as? ErrorResult)?.throwable}", result is SuccessResult)
                            }
                        }
                        if (compose.onAllNodesWithText("Maybe later").fetchSemanticsNodes().isNotEmpty()) compose.onNodeWithText("Maybe later").performClick()
                        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().isNotEmpty() }
                        compose.onNodeWithContentDescription("Settings").performClick()
                        compose.onNodeWithText("Sources").performClick()
                        val total = NumberFormat.getIntegerInstance().format(240)
                        compose.waitUntil(30_000) { compose.onAllNodesWithText(total).fetchSemanticsNodes().isNotEmpty() }
                        compose.onNodeWithText(total).assertIsDisplayed()
                        compose.onNodeWithText("24 cached").assertDoesNotExist()
                        assertTrue(countRequests.isNotEmpty())
                        assertTrue(countRequests.all { it.requestUrl!!.queryParameter("limit") == "1" })
                        assertTrue(countRequests.none { it.requestUrl!!.queryParameter("library_id") == "5" })
                        assertTrue(coverRequests.size >= 2)
                        assertTrue(coverRequests.all { it.getHeader("Authorization") == null && it.getHeader("X-Fixture-Private") == null })
                        assertTrue(coverRequests.all { it.requestUrl!!.encodedQuery == "X-Amz-Signature=fixture%2Bsignature" })
                        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                        File(context.filesDir, "silo-covers-counts-ui.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        screenshot.recycle()
                    } finally {
                        restore(profiles, stateFile)
                    }
                }
            }
        }
    }

    private fun restore(profiles: ProfileSwitchCoordinator, stateFile: File) {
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
