package com.enve.app.data.jellyfin

import com.enve.app.data.provider.EmbyProviderAdapter
import com.enve.app.data.provider.JellyfinProviderAdapter
import com.enve.app.data.provider.MediaBrowserProviderAdapter
import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.remote.dto.JellyfinAuthRequest
import com.enve.app.data.remote.dto.MediaBrowserItemsDto
import com.enve.app.data.remote.dto.MediaBrowserUserDataUpdate
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.PlaybackReportEvent
import com.enve.core.data.remote.AuthHeaderContext
import com.enve.core.data.remote.XEmbyTokenAuthHeaderStrategy
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class JellyfinTransportTest {
    private val server = MockWebServer()
    private val token = "fixture-token"
    private val strategy = JellyfinAuthHeaderStrategy()
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private fun api(authenticated: Boolean = false): GrimmoryApi {
        val client = OkHttpClient.Builder()
        if (authenticated) {
            client.addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(strategy.apply(AuthHeaderContext(original, original.newBuilder(), token, "fixture-user")))
            }
        }
        return Retrofit.Builder()
            .baseUrl(server.url("/jellyfin/"))
            .client(client.build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(GrimmoryApi::class.java)
    }

    @Test
    fun passwordLoginSendsModernClientMetadataAndExpectedPayload() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"AccessToken":"fixture-token"}"""))
        val response = api().jellyfinLogin(
            server.url("/jellyfin/Users/AuthenticateByName").toString(),
            "MediaBrowser Client=\"Enve\", Device=\"Android\", DeviceId=\"fixture-device\", Version=\"1.0\"",
            JellyfinAuthRequest("fixture-user", "fixture-password"),
        )
        assertEquals(token, response.body()?.accessToken)
        val request = server.takeRequest()
        assertEquals("/jellyfin/Users/AuthenticateByName", request.path)
        assertTrue(request.getHeader("Authorization")!!.startsWith("MediaBrowser Client="))
        assertNull(request.getHeader("X-Emby-Authorization"))
        assertEquals(
            Json.parseToJsonElement("""{"Username":"fixture-user","Pw":"fixture-password"}"""),
            Json.parseToJsonElement(request.body.readUtf8()),
        )
    }

    @Test
    fun loginKeepsItsDestinationWhenAnotherProviderIsConfigured() = runBlocking {
        val other = MockWebServer()
        other.start()
        try {
            server.enqueue(MockResponse().setBody("""{"AccessToken":"fixture-token"}"""))
            val client = Retrofit.Builder()
                .baseUrl(other.url("/kavita/"))
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build().create(GrimmoryApi::class.java)
            val response = client.jellyfinLogin(
                server.url("/jellyfin/Users/AuthenticateByName").toString(),
                "MediaBrowser Client=\"Enve\"",
                JellyfinAuthRequest("fixture-user", "fixture-password"),
            )
            assertEquals(200, response.code())
            assertEquals("/jellyfin/Users/AuthenticateByName", server.takeRequest().path)
            assertEquals(0, other.requestCount)
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun modernServerAcceptsUserLibrariesItemsCoverAndMediaWithBasePath() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("Authorization") != "MediaBrowser Token=\"$token\"") {
                    return MockResponse().setResponseCode(401)
                }
                return when {
                    request.path == "/jellyfin/Users/Me" -> MockResponse().setBody("""{"Id":"user","Name":"fixture"}""")
                    request.path?.endsWith("/Views") == true || request.path?.contains("/Items?") == true ->
                        MockResponse().setBody("""{"Items":[],"TotalRecordCount":0}""")
                    request.path == "/jellyfin/Items/book/Images/Primary" -> MockResponse().setBody("fixture-cover")
                    request.path == "/jellyfin/Audio/book/stream?static=true" -> MockResponse().setBody("fixture-media")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val api = api(authenticated = true)
        assertEquals("user", api.jellyfinMe().jellyfinBody("user lookup").Id)
        assertTrue(api.jellyfinViews("user").jellyfinBody("library discovery").items.isEmpty())
        assertTrue(api.jellyfinItems("user", "library").jellyfinBody("item loading").items.isEmpty())
        assertEquals("fixture-cover", api.fetchRawUrl(server.url("/jellyfin/Items/book/Images/Primary").toString()).body()!!.string())
        assertEquals("fixture-media", api.fetchRawUrl(server.url("/jellyfin/Audio/book/stream?static=true").toString()).body()!!.string())
        repeat(5) {
            val request = server.takeRequest()
            assertTrue(request.path!!.startsWith("/jellyfin/"))
            assertNull(request.getHeader("X-Emby-Token"))
            assertFalse(request.path!!.contains(token))
        }
    }

    private fun adapter(source: BookSource): MediaBrowserProviderAdapter {
        val prefs = mock(PreferencesManager::class.java)
        val connections = mock(ConnectionRegistry::class.java)
        val connection = ProviderConnection("fixture", source, "Test", server.url("/jellyfin/").toString(), "reader")
        `when`(prefs.getActiveConnectionIdSync()).thenReturn(connection.id)
        `when`(connections.getConnectionsSync()).thenReturn(listOf(connection))
        val api = api(authenticated = true)
        return if (source == BookSource.JELLYFIN) {
            JellyfinProviderAdapter(mock(), api, prefs, mock(), connections)
        } else {
            EmbyProviderAdapter(mock(), api, prefs, mock(), connections)
        }
    }

    @Test
    fun progressUsesProviderRouteAndPreservesFileOffsets() = runBlocking {
        val writes = ConcurrentLinkedQueue<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = requireNotNull(request.requestUrl)
                val user = """{"Id":"user","Name":"reader"}"""
                return when {
                    url.encodedPath == "/jellyfin/Users/Me" -> MockResponse().setBody(user)
                    url.encodedPath == "/jellyfin/Users" -> MockResponse().setBody("[$user]")
                    url.encodedPath.endsWith("/Items/book") -> MockResponse().setBody("""{"IsFolder":true}""")
                    url.encodedPath.endsWith("/Items") -> MockResponse().setBody(
                        """{"TotalRecordCount":2,"Items":[{"Id":"one","Type":"Audio","RunTimeTicks":300000000},{"Id":"two","Type":"Audio","RunTimeTicks":300000000}]}""",
                    )
                    url.encodedPath.endsWith("/UserData") -> {
                        writes += request
                        MockResponse().setBody("{}")
                    }
                    url.encodedPath.contains("/Sessions/Playing") -> MockResponse().setResponseCode(204)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        for (source in listOf(BookSource.JELLYFIN, BookSource.EMBY)) {
            val provider = adapter(source)
            val book = Book("book", "Fixture", duration = 60, source = source)
            fun assertWrite(item: String, seconds: Long, played: Boolean? = null) {
                val request = writes.remove()
                val path = if (source == BookSource.JELLYFIN) {
                    "/jellyfin/UserItems/$item/UserData?userId=user"
                } else {
                    "/jellyfin/Users/user/Items/$item/UserData"
                }
                assertEquals(path, request.path)
                assertEquals("POST", request.method)
                val body = json.decodeFromString<MediaBrowserUserDataUpdate>(request.body.readUtf8())
                assertEquals(seconds * 10_000_000L, body.PlaybackPositionTicks)
                assertEquals(played, body.Played)
                assertTrue(body.LastPlayedDate.isNotBlank())
            }
            provider.reportPlayback(book, PlaybackReportEvent.STARTED, "session", 0).getOrThrow()
            assertTrue(writes.isEmpty())
            provider.reportPlayback(book, PlaybackReportEvent.PAUSED, "session", 2).getOrThrow()
            assertWrite("book", 2)
            provider.reportPlayback(book, PlaybackReportEvent.STOPPED, "session", 3).getOrThrow()
            assertWrite("book", 3)
            for (seconds in listOf(30L, 37L, 60L, 0L)) {
                provider.syncAudiobookProgress(book, seconds, seconds / 60f).getOrThrow()
                val played = when (seconds) {
                    0L -> false
                    60L -> true
                    else -> null
                }
                assertWrite("book", seconds, played)
                assertWrite(if (seconds == 0L) "one" else "two", (seconds - 30L).coerceAtLeast(0L))
            }
            assertTrue(writes.isEmpty())
        }
    }

    @Test
    fun jellyfinRejectsFailedWritesWithoutRetryingTheEmbyRoute() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"Id":"user","Name":"reader"}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(500))
        val provider = adapter(BookSource.JELLYFIN)
        val book = Book("book", "Fixture", source = BookSource.JELLYFIN)
        val result = provider.syncAudiobookProgress(book, 3, 0.05f)
        assertTrue(result.isFailure)
        assertEquals(2, server.requestCount)
        assertEquals("/jellyfin/Users/Me", server.takeRequest().path)
        assertEquals("/jellyfin/UserItems/book/UserData?userId=user", server.takeRequest().path)
    }

    @Test
    fun previousServerContractAcceptsModernAndLegacyClients() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.getHeader("Authorization") == "MediaBrowser Token=\"$token\"" ||
                    request.getHeader("X-Emby-Token") == token
                ) MockResponse().setBody("ok") else MockResponse().setResponseCode(401)
        }
        val original = Request.Builder().url(server.url("/Users/Me")).build()
        val client = OkHttpClient()
        for (auth in listOf(strategy, XEmbyTokenAuthHeaderStrategy())) {
            val request = auth.apply(AuthHeaderContext(original, original.newBuilder(), token, "fixture-user"))
            client.newCall(request).execute().use { assertEquals(200, it.code) }
        }
    }

    @Test
    fun modernStrategyReplacesStaleAuthorizationWithoutChangingOtherHeaders() {
        val original = Request.Builder().url(server.url("/cover?ApiKey=stale-fixture-token&size=200"))
            .header("Authorization", "Bearer stale-fixture-token")
            .header("X-Emby-Token", "stale-fixture-token")
            .header("X-Emby-Authorization", "MediaBrowser Token=\"stale-fixture-token\"")
            .header("Range", "bytes=0-99")
            .build()
        val request = strategy.apply(AuthHeaderContext(original, original.newBuilder(), token, "fixture-user"))
        assertEquals("MediaBrowser Token=\"$token\"", request.header("Authorization"))
        assertNull(request.header("X-Emby-Token"))
        assertNull(request.header("X-Emby-Authorization"))
        assertEquals("bytes=0-99", request.header("Range"))
        assertEquals("size=200", request.url.encodedQuery)
    }

    @Test
    fun failedCatalogRequestsAreErrorsRatherThanEmptyListsAndDoNotExposeBodies() {
        for (status in listOf(400, 401, 403, 500)) {
            val response = Response.error<MediaBrowserItemsDto>(status, "private-fixture-response".toResponseBody())
            val failure = assertThrows(IOException::class.java) { response.jellyfinBody("item loading") }
            assertTrue(failure.message!!.contains("HTTP $status"))
            assertFalse(failure.message!!.contains("private-fixture-response"))
        }
    }

    @Test
    fun validEmptyCatalogIsDistinctFromMissingSuccessfulResponseBody() {
        val empty = MediaBrowserItemsDto(emptyList(), 0)
        assertEquals(empty, Response.success(empty).jellyfinBody("item loading"))
        assertThrows(IOException::class.java) {
            Response.success<MediaBrowserItemsDto>(null).jellyfinBody("item loading")
        }
    }
}
