package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitCurrentlyReadingBookDto
import com.enve.bookorbit.dto.EnveAudioPositionDto
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.provider.isEnveLibraryV1
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class EnveLibraryApiTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val server = "https://reader.invalid:9443/house/books/"
    private val headers = mapOf("X-Gateway" to "proxy", "Authorization" to "stale", "Cookie" to "other")
    private val connection = ProviderConnection("test", BookSource.ENVE_LIBRARY, "Home", server, "reader", customHeaders = headers)
    private val marker = """{"product":"Enve Library","apiVersion":1,"features":["native-sessions"]}"""
    private val first = "a".repeat(64)
    private val second = "b".repeat(64)

    @Test fun discoveryAcceptsOnlySupportedEnveLibraryServers() {
        assertTrue(isEnveLibraryV1(marker))
        assertFalse(isEnveLibraryV1(marker.replace("Library", "Other")))
        assertFalse(isEnveLibraryV1(marker.replace(":1", ":2")))
        assertFalse(isEnveLibraryV1(marker.replace(":1", ":true")))
        assertFalse(isEnveLibraryV1("<html>Reverse proxy</html>"))
    }

    @Test fun oidcBindsTheProviderAndChecksTheProtectedAccountWithoutCookies() {
        val code = "x".repeat(3000)
        val calls = mutableListOf<String>()
        val api = api { request ->
            val path = request.url.encodedPath.removePrefix("/house/books/api/v1/")
            calls += path
            assertNull(request.header("Cookie"))
            assertEquals("proxy", request.header("X-Gateway"))
            assertEquals(if (path == "auth/me") "Bearer player" else null, request.header("Authorization"))
            when (path) {
                "enve" -> 200 to marker
                "auth/login-options" -> 200 to """{"oidcProviders":[{"slug":"home","clientId":"enve","scopes":"openid","enabled":true}]}"""
                "auth/oidc/home/state" -> 200 to """{"state":"once","authorizationEndpoint":"https://sso.invalid/auth"}"""
                "auth/oidc/callback" -> {
                    val fields = request.json()
                    assertEquals("com.enve.library://oauth2-callback", fields.getValue("redirectUri").jsonPrimitive.content)
                    assertEquals("native", fields.getValue("clientKind").jsonPrimitive.content)
                    assertEquals("verifier", fields.getValue("codeVerifier").jsonPrimitive.content)
                    assertEquals("nonce", fields.getValue("nonce").jsonPrimitive.content)
                    assertEquals("once", fields.getValue("state").jsonPrimitive.content)
                    assertEquals(code, fields.getValue("code").jsonPrimitive.content)
                    200 to """{"mode":"login","accessToken":"player","refreshToken":"$first","user":{"id":42,"username":"reader"}}"""
                }
                "auth/me" -> 200 to """{"id":42,"username":"reader"}"""
                else -> error("Unexpected path")
            }
        }
        val (provider, state) = api.startOidc(server, headers)
        assertEquals("home", provider.slug)
        val (tokens, username) = api.exchangeOidc(server, headers, code, "verifier", "nonce", state.state, "reader")
        assertEquals(first, tokens.refreshToken)
        assertEquals("reader", username)
        assertEquals(listOf("enve", "auth/login-options", "auth/oidc/home/state", "auth/oidc/callback", "auth/me"), calls)
    }

    @Test fun oidcRevokesUnusableOrMismatchedSessions() {
        for (mode in listOf("link", "login")) {
            var revoked = false
            val api = api { request ->
                when (request.url.encodedPath.substringAfter("/api/v1/")) {
                    "auth/oidc/callback" -> 200 to """{"mode":"$mode","accessToken":"a","refreshToken":"$first","user":{"id":42,"username":"reader"}}"""
                    "auth/me" -> 200 to """{"id":54,"username":"other"}"""
                    "auth/logout" -> {
                        assertEquals(first, request.json().getValue("refreshToken").jsonPrimitive.content)
                        revoked = true
                        204 to ""
                    }
                    else -> error("Unexpected path")
                }
            }
            assertThrows(IOException::class.java) {
                api.exchangeOidc(server, headers, "code", "verifier", "nonce", "state", null)
            }
            assertTrue(revoked)
        }
    }

    @Test fun signInDiscoversAnonymouslyThenRotatesWithoutCookiesOrGlobalHeaders() {
        val calls = mutableListOf<String>()
        val api = api { request ->
            val path = request.url.encodedPath
            calls += path
            assertNull(request.url.query)
            assertEquals("proxy", request.header("X-Gateway"))
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            when (path) {
                "/house/books/api/v1/enve" -> {
                    assertEquals("GET", request.method)
                    assertNull(request.body)
                    200 to marker
                }
                "/house/books/api/v1/auth/login" -> {
                    assertEquals("POST", request.method)
                    val login = request.json()
                    assertEquals("native", login.getValue("clientKind").jsonPrimitive.content)
                    assertEquals("reader", login.getValue("username").jsonPrimitive.content)
                    assertEquals("a / b", login.getValue("password").jsonPrimitive.content)
                    200 to """{"accessToken":"one","refreshToken":"$first","user":{"id":1}}"""
                }
                "/house/books/api/v1/auth/refresh" -> {
                    assertEquals("POST", request.method)
                    assertEquals(first, request.json().entries.single().also { assertEquals("refreshToken", it.key) }.value.jsonPrimitive.content)
                    200 to """{"accessToken":"two","refreshToken":"$second"}"""
                }
                else -> error("Unexpected path")
            }
        }
        val session = api.login(server, "reader", "a / b", headers)
        assertEquals("one", session.accessToken)
        val next = api.refresh(connection, session.refreshToken)
        assertEquals("two", next.accessToken)
        assertEquals(second, next.refreshToken)
        assertEquals(3, calls.size)
    }

    @Test fun unsupportedServerAndRedirectNeverReceiveCredentials() {
        listOf(200 to "{}", 302 to "", 401 to "").forEach { reply ->
            var requests = 0
            val api = api { request ->
                requests++
                assertEquals("GET", request.method)
                reply
            }
            assertThrows(IOException::class.java) { api.login(server, "reader", "password") }
            assertEquals(1, requests)
        }
    }

    @Test fun malformedSessionErrorDoesNotEchoCredentials() {
        val api = api { 200 to """{"accessToken":"private-token","refreshToken":""}""" }
        val failure = assertThrows(IOException::class.java) { api.refresh(connection, first) }
        assertFalse(failure.message.orEmpty().contains("private-token"))
    }

    @Test fun hearthKeepsListeningAndReadingPositionsSeparate() {
        val item = json.decodeFromString<BookOrbitCurrentlyReadingBookDto>(
            """{"bookId":42,"positions":[{"fileId":7,"percentage":53.0,"updatedAt":"2026-10-11T14:00:00Z"}],
                "audioPosition":{"currentFileId":11,"positionSeconds":12.0,"globalPositionMs":43212000,
                "percentage":65.25,"updatedAt":"2026-10-11T16:00:00Z"}}""",
        )
        val reading = requireNotNull(item.positions.single().toEbookSnapshot(7))
        val audio = requireNotNull(item.audioPosition?.snapshot())
        assertEquals(0.53f, reading.percentage, 0.0001f)
        assertEquals(0.6525f, audio.percentage, 0.0001f)
        assertEquals(43212000L, audio.positionMs)
        assertTrue(requireNotNull(audio.updatedAt) > requireNotNull(reading.updatedAt))
        assertEquals(BookSource.ENVE_LIBRARY.displayName, audio.source)
        assertNull(EnveAudioPositionDto(percentage = 38.0).snapshot())
        val book = Book("42", "Mixed", source = BookSource.ENVE_LIBRARY, hasAudio = true, hasEbook = true)
        val resumes = item.continueFeed(book, 7).books
        assertEquals(2, resumes.size)
        assertEquals(43_212L, resumes.single { it.mediaType == AppMediaType.AUDIOBOOK }.currentTime)
        assertEquals(0.53f, resumes.single { it.mediaType == AppMediaType.EBOOK }.epubProgress!!, 0.0001f)
        assertEquals(AppMediaType.AUDIOBOOK, item.continueFeed(book, 99).books.single().mediaType)
        assertEquals(AppMediaType.EBOOK, item.copy(audioPosition = null).continueFeed(book, 7).books.single().mediaType)
    }

    private fun Request.json() = Json.parseToJsonElement(Buffer().also { body!!.writeTo(it) }.readUtf8()).jsonObject

    private fun api(handler: (Request) -> Pair<Int, String>): EnveLibraryAuthApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (code, body) = handler(chain.request())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("fixture")
                .header("Location", "https://elsewhere.invalid")
                .header("Set-Cookie", "access_token=wrong-session")
                .body(body.toResponseBody())
                .build()
        }.build()
        return EnveLibraryAuthApi(client)
    }
}
