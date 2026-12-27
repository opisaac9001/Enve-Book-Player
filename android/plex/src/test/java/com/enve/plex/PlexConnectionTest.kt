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

    private fun service(connections: String, extra: String = "", reply: (Request) -> Pair<Int, String>): PlexPinAuthService {
        val resources = """[{"provides":"server","clientIdentifier":"expected","accessToken":"scoped","connections":[$connections]}$extra]"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val (code, body) = if (request.url.host == "plex.tv") 200 to resources else reply(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        return PlexPinAuthService(client)
    }

    private suspend fun PlexPinAuthService.resolveOnlyServer() =
        resolveServer(discoverServers("account", "client", "Enve").getOrThrow().single(), "client", "Enve")

    @Test fun onlySelectedServerIsProbedEvenWhenItsAddressFails() = runBlocking {
        val second = """,{"name":"Lab","provides":"server","clientIdentifier":"other","accessToken":"other-token","connections":[$remote]}"""
        val service = service(local, second) { 503 to "" }
        val servers = service.discoverServers("account", "client", "Enve").getOrThrow()
        assertEquals(2, servers.size)
        assertEquals("Lab", servers.last().name)
        assertEquals(listOf("plex.tv"), requests.map { it.url.host })
        assertTrue(service.resolveServer(servers.last(), "client", "Enve").isFailure)
        assertEquals(listOf("plex.tv", "remote.invalid"), requests.map { it.url.host })
    }

    @Test fun manualAddressMustMatchSelectedIdentityBeforeReceivingCredentials() = runBlocking {
        val service = service("") {
            when (it.url.host) {
                "wrong.invalid" -> 200 to """<MediaContainer machineIdentifier="wrong"/>"""
                "redirect.invalid" -> 302 to ""
                else -> 200 to xml
            }
        }
        val server = service.discoverServers("account", "client", "Enve").getOrThrow().single()
        assertTrue(service.resolveServer(server, "client", "Enve").isFailure)
        for (url in listOf("file:///bad", "https://u:p@host", "https://host/?token=x", "https://host/#part")) {
            assertTrue(service.resolveServer(server, "client", "Enve", url).isFailure)
        }
        assertEquals(1, requests.size)
        for (url in listOf("https://wrong.invalid", "http://redirect.invalid")) {
            assertTrue(service.resolveServer(server, "client", "Enve", url).isFailure)
        }
        val base = "http://lan.invalid:32400/plex"
        val result = service.resolveServer(server, "client", "Enve", " $base/ ").getOrThrow()
        assertEquals(base, result.url)
        val authenticated = requests.drop(1).single { it.header("X-Plex-Token") != null }
        assertEquals("$base/library/sections", authenticated.url.toString())
        assertEquals("scoped", authenticated.header("X-Plex-Token"))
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
        val server = service.resolveOnlyServer().getOrThrow()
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
        assertEquals("https://local.invalid", service.resolveOnlyServer().getOrThrow().url)
    }

    @Test fun rejectedCredentialsAndInvalidIdentitiesCannotSelectAnUnverifiedAddress() = runBlocking {
        val service = service("$local,$remote,$relay") {
            when (it.url.host) {
                "local.invalid" -> 200 to "<html>$xml</html>"
                "remote.invalid" -> 200 to """{"MediaContainer":{"machineIdentifier":"wrong"}}"""
                else -> if (it.url.encodedPath == "/identity") 200 to json else 401 to ""
            }
        }
        assertTrue(service.resolveOnlyServer().isFailure)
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
        val server = service.resolveOnlyServer().getOrThrow()
        assertEquals("https://relay.invalid", server.url)
        assertTrue(requests.none { it.url.host == "local.invalid" && it.header("X-Plex-Token") != null })
    }
}
