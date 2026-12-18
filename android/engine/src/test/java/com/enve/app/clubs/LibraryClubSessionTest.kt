package com.enve.app.clubs

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.clubs.LibraryClubException
import java.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class LibraryClubSessionTest {
    private val server = MockWebServer()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val api = Retrofit.Builder()
        .baseUrl(server.url("/library/"))
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build().create(LibraryClubApi::class.java)
    private val first = ProviderConnection("a", BookSource.ENVE_LIBRARY, "Home", "https://example.test/library", "reader")
    private val second = first.copy(id = "b", username = "someone")
    private val active = listOf(first, second)

    private fun session(
        connection: ProviderConnection = first,
        resolve: () -> ProviderConnection? = { active.find { it.id == ConnectionScope.getConnectionId() } },
        lookup: suspend (String, Int) -> Book? = { id, book ->
            Book(book.toString(), "Wild Letters", source = BookSource.ENVE_LIBRARY, connectionId = id)
        },
    ) = LibraryClubSessionImpl(checkNotNull(connection.clubAccount()), api, resolve, lookup)

    @After
    fun stop() = server.shutdown()

    @Test
    fun onlyDirectEnabledSessionsCanOpenClubs() {
        assertNull(first.copy(source = BookSource.BOOKORBIT).clubAccount())
        assertNull(first.copy(enabled = false).clubAccount())
        assertNull(first.copy(needsReauth = true).clubAccount())
        assertEquals("reader", first.clubAccount()?.username)
    }

    @Test
    fun concurrentAccountsUseOnlyTheirOwnBooksAndNeverTheActiveFallback() = runBlocking {
        val actual = active.map { async { session(it).book(40).uniqueKey } }.awaitAll()
        assertEquals(listOf("a:40", "b:40"), actual)
        assertNull(ConnectionScope.getConnectionId())
        val wrong = session(lookup = { _, _ -> Book("40", "Different", source = BookSource.ENVE_LIBRARY, connectionId = "b") })
        assertTrue(runCatching { wrong.book(40) }.exceptionOrNull() is LibraryClubException)
    }

    @Test
    fun staleAndExpiredSessionsNeverStartRequestsOrReturnOldResults() = runBlocking {
        val stale = session(resolve = { first.copy(username = "new user") })
        assertTrue(runCatching { stale.clubs() }.exceptionOrNull() is LibraryClubException)
        val moved = session(resolve = { first.copy(serverUrl = "https://another.test/library") })
        val failure = runCatching { moved.clubs() }.exceptionOrNull()
        assertTrue(failure is LibraryClubException && failure.accessChanged)
        assertEquals(0, server.requestCount)
        var checked = false
        val expired = session(resolve = { if (checked) null else first.also { checked = true } })
        server.enqueue(MockResponse().setBody("""[{"id":3,"name":"Novelists","host":true}]"""))
        assertTrue(runCatching { expired.clubs() }.exceptionOrNull() is LibraryClubException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun membershipUsesLibraryEndpointsAndInvitationInBody() = runBlocking {
        val client = session()
        val code = "abcd".repeat(8)
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":8}"""))
        assertEquals(8, client.create(" Novelists "))
        assertPost("", """{"name":"Novelists"}""")
        server.enqueue(MockResponse().setBody("""{"code":"$code"}"""))
        assertEquals(code, client.invite(8))
        assertPost("/8/invite", "{}")
        server.enqueue(MockResponse().setBody("""{"id":8}"""))
        assertEquals(8, client.join(" ${code.uppercase()} "))
        assertPost("/join", """{"code":"$code"}""")
        server.enqueue(MockResponse().setBody("""[{"id":8,"name":"Novelists","host":false}]"""))
        assertFalse(client.reading(42).single().host)
        assertEquals("/library/api/v1/clubs/reading/42", server.takeRequest().path)
    }

    @Test
    fun allBallotDiscussionAndMeetingBodiesMatchServerDto() = runBlocking {
        val client = session()
        val time = Instant.parse("2030-12-31T18:30:00Z")
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":6}"""))
        repeat(12) { server.enqueue(MockResponse().setResponseCode(204)) }
        client.nominate(8, 42)
        assertPost("/8/nominate", """{"bookId":42}""")
        client.vote(8, 6)
        assertPost("/8/vote", """{"pickId":6}""")
        client.start(8, 6, null)
        assertPost("/8/start", """{"pickId":6}""")
        client.start(8, 6, time)
        assertPost("/8/start", """{"pickId":6,"finishBy":"$time"}""")
        client.checkpoint(8, 6, 25)
        assertPost("/8/checkpoint", """{"pickId":6,"checkpoint":25}""")
        client.discuss(8, 6, 25, " Well read ")
        assertPost("/8/discuss", """{"pickId":6,"checkpoint":25,"body":"Well read"}""")
        client.removePost(8, 6, 4)
        assertPost("/8/remove-post", """{"pickId":6,"messageId":4}""")
        client.meeting(8, 6, 50, time)
        assertPost("/8/meeting", """{"pickId":6,"checkpoint":50,"startsAt":"$time"}""")
        client.attend(8, 6, 12, true)
        assertPost("/8/attend", """{"pickId":6,"meetingId":12,"attending":true}""")
        client.cancel(8, 6, 12)
        assertPost("/8/cancel", """{"pickId":6,"meetingId":12}""")
        client.finish(8, 6)
        assertPost("/8/finish", """{"pickId":6}""")
        client.leave(8)
        assertPost("/8/leave", "{}")
    }

    @Test
    fun readsAgendaAndPaginationAreScopedToTheCorrectClubAndPick() = runBlocking {
        val client = session()
        val read = """{"id":6,"bookId":42,"title":"Letters","finishBy":null,"progress":24,"offline":25,"posts":[],"olderCheckpoints":[]}"""
        server.enqueue(MockResponse().setBody("""[{"clubId":8,"id":6,"name":"Novelists","bookId":42,"title":"Letters","finishBy":null,"startsAt":null,"checkpoint":null}]"""))
        assertEquals(8, client.agenda().single().clubId)
        assertEquals("/library/api/v1/clubs/agenda", server.takeRequest().path)
        server.enqueue(MockResponse().setBody("""{"id":8,"name":"Novelists","host":false,"readers":3,"restricted":false,"ballot":[],"current":$read}"""))
        assertEquals(24, client.room(8).current?.progress)
        assertEquals("/library/api/v1/clubs/8", server.takeRequest().path)
        server.enqueue(MockResponse().setBody("""{"posts":[],"next":5}"""))
        assertEquals(5, client.posts(8, 6, 25, 23).next)
        assertEquals("/library/api/v1/clubs/8/reads/6/posts?checkpoint=25&before=23", server.takeRequest().path)
        server.enqueue(MockResponse().setBody("""{"picks":[],"next":12}"""))
        assertEquals(12, client.archive(8, 19).next)
        assertEquals("/library/api/v1/clubs/8/archive?before=19", server.takeRequest().path)
        server.enqueue(MockResponse().setBody(read))
        assertEquals(25, client.past(8, 6).offline)
        assertEquals("/library/api/v1/clubs/8/archive/6", server.takeRequest().path)
    }

    @Test
    fun searchKeepsBookIdentityAndNeverReturnsRawHttpErrors() = runBlocking {
        val client = session()
        server.enqueue(MockResponse().setBody("""{"books":{"items":[{"item":{"id":42,"title":"Letters","authors":["Avery"]}}]}}"""))
        assertEquals(42, client.search("Wild & new").single().id)
        val request = checkNotNull(server.takeRequest().requestUrl)
        assertEquals("Wild & new", request.queryParameter("q"))
        server.enqueue(MockResponse().setResponseCode(403).setBody("private response"))
        val error = runCatching { client.room(4) }.exceptionOrNull()
        assertTrue(error is LibraryClubException)
        assertFalse(error?.message.orEmpty().contains("private response"))
    }

    private fun assertPost(suffix: String, payload: String) {
        val actual = server.takeRequest()
        assertEquals("POST", actual.method)
        assertEquals("/library/api/v1/clubs$suffix", actual.path)
        assertEquals(json.parseToJsonElement(payload), json.parseToJsonElement(actual.body.readUtf8()))
    }
}
