package com.enve.plex

import com.enve.plex.auth.PlexPinAuthService
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PlexConnectionTest {
    private val requests = ConcurrentLinkedQueue<Request>()
    private val json = """{"MediaContainer":{"machineIdentifier":"expected"}}"""
    private val xml = """<MediaContainer machineIdentifier="expected"/>"""
    private val local = """{"uri":"https://local.invalid","local":true}"""
    private val remote = """{"uri":"https://remote.invalid/plex","local":false}"""
    private val relay = """{"uri":"https://relay.invalid","relay":true}"""

    private fun service(connections: String, reply: (Request) -> Pair<Int, String>): PlexPinAuthService {
        val resources = """[{"provides":"server","clientIdentifier":"expected","accessToken":"scoped","connections":[$connections]}]"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val (code, body) = if (request.url.host == "plex.tv") 200 to resources else reply(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        return PlexPinAuthService(client)
    }

    @Test fun remoteStartsBeforeLocalFailureAndUsesScopedTokenOnlyAfterIdentity() = runBlocking {
        val remoteStarted = CountDownLatch(1)
        val overlapped = CountDownLatch(1)
        val service = service("$local,$remote") {
            when (it.url.host) {
                "local.invalid" -> {
                    if (remoteStarted.await(2, TimeUnit.SECONDS)) overlapped.countDown()
                    200 to """<MediaContainer machineIdentifier="wrong"/>"""
                }
                else -> {
                    remoteStarted.countDown()
                    200 to if (it.url.encodedPath.endsWith("/identity")) xml else "{}"
                }
            }
        }
        val server = service.resolveAllPlexServers("account", "client", "Enve").getOrThrow().single()
        assertEquals(0L, overlapped.count)
        assertEquals("https://remote.invalid/plex", server.url)
        val discovery = requests.first()
        for (name in listOf("includeHttps", "includeRelay", "includeIPv6")) {
            assertEquals("1", discovery.url.queryParameter(name))
        }
        assertTrue(requests.filter { it.url.encodedPath.endsWith("/identity") }.all { it.header("X-Plex-Token") == null })
        val authorized = requests.single { it.header("X-Plex-Token") == "scoped" }
        assertEquals("https://remote.invalid/plex/library/sections", authorized.url.toString())
    }

    @Test fun prefersDirectLocalOverRelayAndRemote() = runBlocking {
        val service = service("$relay,$remote,$local") { 200 to json }
        assertEquals("https://local.invalid", service.resolvePlexServerForToken("account", "client", "Enve").getOrThrow().url)
    }

    @Test fun rejectedCredentialsAndInvalidIdentitiesCannotSelectAnUnverifiedAddress() = runBlocking {
        val service = service("$local,$remote,$relay") {
            when (it.url.host) {
                "local.invalid" -> 200 to "<html>$xml</html>"
                "remote.invalid" -> 200 to """{"MediaContainer":{"machineIdentifier":"wrong"}}"""
                else -> if (it.url.encodedPath == "/identity") 200 to json else 401 to ""
            }
        }
        assertTrue(service.resolvePlexServerForToken("account", "client", "Enve").isFailure)
        assertEquals(listOf("relay.invalid"), requests.filter { it.header("X-Plex-Token") == "scoped" }.map { it.url.host })
    }

    @Test fun slowRelayCanFinishAfterLocalTimeout() = runBlocking {
        val service = service("$local,$relay") {
            when {
                it.url.host == "local.invalid" -> {
                    Thread.sleep(4_300)
                    200 to json
                }
                it.url.encodedPath == "/identity" -> {
                    Thread.sleep(4_500)
                    200 to xml
                }
                else -> 200 to "{}"
            }
        }
        val servers = service.resolveAllPlexServers("account", "client", "Enve").getOrThrow()
        assertEquals("https://relay.invalid", servers.single().url)
        assertTrue(requests.none { it.url.host == "local.invalid" && it.header("X-Plex-Token") != null })
    }
}
