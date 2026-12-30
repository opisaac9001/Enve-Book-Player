package com.enve.storyteller

import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.storyteller.api.StorytellerApi
import com.enve.storyteller.dto.StorytellerProgressDevice
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class StorytellerProgressClientTest {
    private val text = storytellerTextLocator(
        """{"href":"OPS/one.xhtml","locations":{"fragments":["part.2"]}}""", 0.5f,
    )
    private val now = 1_767_323_045_123L
    private val enabled = """{"capabilities":["progress-sync/v3"]}"""

    @Test
    fun legacyCapabilityIsCachedOnlyForItsServer() = runBlocking {
        var requests = 0
        val client = client {
            assertEquals("/api/v2/server/public", it.url.encodedPath)
            if (++requests == 1) 404 to "{}" else 200 to enabled
        }
        assertFalse(client.write("legacy", "id", text, now, null) { true })
        assertFalse(client.supported("legacy"))
        assertTrue(client.supported("modern"))
        assertEquals(2, requests)
    }

    @Test
    fun serverNoopRequiresTheSameReferenceEvenAtTheSameTimeAndPercentage() {
        var anchor = "part.1"
        val client = client { request ->
            when (request.url.encodedPath) {
                "/api/v2/server/public" -> 200 to enabled
                "/api/v2/books/id" -> 200 to """{"uuid":"id"}"""
                "/api/v3/books/id/progress" -> {
                    assertEquals("ebook", request.url.queryParameter("format"))
                    if (request.method == "POST") {
                        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                        assertTrue(body.contains("OPS/one.xhtml#part.2"))
                        assertTrue(body.contains("2026-01-02T03:04:05.123Z"))
                        200 to "{}"
                    } else {
                        200 to """{"modified":"2026-01-02T03:04:05.123Z","progression":0.5,"references":["OPS/one.xhtml#$anchor"]}"""
                    }
                }
                else -> error("Unexpected request")
            }
        }
        fun send() = runBlocking { client.write("server", "id", text, now, null) { true } }
        assertThrows(SupersededReadingProgress::class.java) { send() }
        anchor = "part.2"
        assertTrue(send())
    }

    @Test
    fun aServiceFailureDoesNotTriggerALegacyWrite() {
        var posts = 0
        val client = client { request ->
            when (request.url.encodedPath) {
                "/api/v2/server/public" -> 200 to enabled
                "/api/v2/books/id" -> 200 to """{"uuid":"id"}"""
                "/api/v3/books/id/progress" -> {
                    assertEquals("POST", request.method)
                    posts++
                    503 to "{}"
                }
                else -> error("Unexpected request")
            }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { client.write("server", "id", text, now, null) { true } }
        }
        assertEquals(1, posts)
    }

    private fun client(respond: (Request) -> Pair<Int, String>): StorytellerProgressClient {
        val type = "application/json".toMediaType()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (status, body) = respond(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
                .code(status).body(body.toResponseBody(type)).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("https://storyteller.invalid/").client(http)
            .addConverterFactory(Json.asConverterFactory(type)).build().create(StorytellerApi::class.java)
        return StorytellerProgressClient(api) { StorytellerProgressDevice("fixture", "Enve") }
    }
}
