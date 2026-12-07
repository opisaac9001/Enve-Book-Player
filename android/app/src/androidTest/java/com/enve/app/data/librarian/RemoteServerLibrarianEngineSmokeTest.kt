package com.enve.app.data.librarian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.ProfileStorageLocations
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RemoteServerLibrarianEngineSmokeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val profile = "librarian-test-${UUID.randomUUID()}"
    private val locations = ProfileStorageLocations.forProfile(context, profile)
    private val vault = CredentialVault.forProfile(context, profile)
    private val store = LibrarianRemoteServerStore(context, vault, locations)
    private val engine = RemoteServerLibrarianEngine(store)
    private val excerpt = BookContextResult(
        scope = BookIntelligenceScope.BOOK_SO_FAR,
        rangeStart = 0.0,
        rangeEnd = 0.25,
        text = "The sky is blue.",
        chunkCount = 1,
        citations = listOf(LibrarianReadingCitation(excerpt = "The sky is blue.", locatorJson = "{}")),
    )

    @After
    fun cleanUp() {
        CredentialVault.deleteForProfile(context, profile)
        locations.filesDirectory.deleteRecursively()
    }

    @Test
    fun configuredServer_listsModels_and_answers() = runBlocking {
        assumeTrue("No OpenAI-compatible server at localhost:11434", serverReachable())
        store.save(LibrarianRemoteServerSettings(serverUrl = "localhost:11434"))
        val models = engine.availableModels(store.load())
        assertTrue(models.isNotEmpty())
        store.save(LibrarianRemoteServerSettings(serverUrl = "localhost:11434", model = models.first()))
        val answer = engine.answer("What color is the sky?", excerpt.copy(citations = emptyList())) { true }
        assertEquals("API Server", answer.engineTitle)
        assertTrue(answer.text.isNotBlank())
    }

    @Test
    fun consentBindsRequestAndKeyToEndpointEvenWhenSettingsChange() = runBlocking {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                val original = LibrarianRemoteServerSettings(first.url("/v1").toString(), "test model")
                val changed = LibrarianRemoteServerSettings(second.url("/v1").toString(), "other model")
                store.save(original, "first-test-key")
                assertThrows(LibrarianRemoteConsentDeclined::class.java) {
                    runBlocking { engine.answer("What color?", excerpt) { false } }
                }
                assertEquals(0, first.requestCount)
                first.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"{\"answer\":\"Blue.\",\"sources\":[1]}"}}]}"""))
                val answer = engine.answer("What color?", excerpt) { endpoint ->
                    assertEquals(original.normalizedBaseUrl, endpoint)
                    store.save(changed)
                    true
                }
                assertEquals(excerpt.citations, answer.citations)
                val request = first.takeRequest()
                assertEquals("/v1/chat/completions", request.path)
                assertEquals("Bearer first-test-key", request.getHeader("Authorization"))
                val body = request.body.readUtf8()
                val payload = Json.parseToJsonElement(body).jsonObject
                assertEquals(setOf("model", "messages", "stream"), payload.keys)
                assertEquals(2, payload.getValue("messages").jsonArray.size)
                assertFalse(body.contains("Book:"))
                assertFalse(body.contains("Author:"))
                assertTrue(body.contains("The sky is blue."))
                assertEquals(0, second.requestCount)
                second.enqueue(MockResponse().setBody("""{"data":[{"id":"another-model"}]}"""))
                assertEquals(listOf("another-model"), engine.availableModels(store.load()))
                assertNull(second.takeRequest().getHeader("Authorization"))
                assertFalse(File(locations.filesDirectory, "enve-librarian/remote-server.json").readText().contains("first-test-key"))
            }
        }
    }

    @Test
    fun legacyKeyBelongsOnlyToPreviouslyConfiguredEndpoint() = runBlocking {
        val file = File(locations.filesDirectory, "enve-librarian/remote-server.json")
        file.parentFile!!.mkdirs()
        file.writeText("""{"serverUrl":"localhost:11434/proxy","model":"old"}""")
        vault.put("librarian_remote_api_key", "legacy-test-key")
        store.save(LibrarianRemoteServerSettings("https://example.test/api", "new"))
        assertEquals("legacy-test-key", store.apiKey("http://localhost:11434/proxy/v1"))
        assertNull(store.apiKey(store.load().normalizedBaseUrl))
        assertNull(vault.get("librarian_remote_api_key"))
    }

    @Test
    fun sharedExcerptsCannotFollowRedirects() = runBlocking {
        MockWebServer().use { origin ->
            MockWebServer().use { redirect ->
                store.save(LibrarianRemoteServerSettings(origin.url("/v1").toString(), "test"))
                origin.enqueue(MockResponse().setResponseCode(307).addHeader("Location", redirect.url("/forward")))
                assertThrows(EnveLibrarianException::class.java) {
                    runBlocking { engine.answer("What color?", excerpt) { true } }
                }
                assertEquals(0, redirect.requestCount)
            }
        }
    }

    private fun serverReachable(): Boolean = runCatching {
        val connection = URL("http://localhost:11434/v1/models").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            connection.responseCode in 200..499
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(false)
}
