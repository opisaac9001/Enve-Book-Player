package com.enve.app.data.offline

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.app.profiles.ProfileRuntimeRegistry
import com.enve.core.auth.CredentialVault
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebDavDownloadTest {
    @Test fun sameOriginRedirectChainKeepsCredentials() = verifyRedirect(crossOrigin = false)

    @Test fun crossOriginRedirectDoesNotSendCredentialsToCdn() = verifyRedirect(crossOrigin = true)

    private fun verifyRedirect(crossOrigin: Boolean) = runBlocking(Dispatchers.IO) {
        withProfile { component ->
            MockWebServer().use { origin ->
                MockWebServer().use { cdn ->
                    origin.start()
                    cdn.start()
                    for (source in listOf(BookSource.WEBDAV, BookSource.PREMIUMIZE, BookSource.TORBOX)) {
                        val destination = if (crossOrigin) cdn else origin
                        origin.enqueue(redirect("/second.mp3"))
                        origin.enqueue(redirect(destination.url("/audio.mp3").toString()))
                        destination.enqueue(audio())
                        val book = configure(component, source, origin.url("/start.mp3").toString())
                        assertEquals(DownloadRunOutcome.COMPLETED, download(component, book))
                        val storage = component.audioStorage()
                        assertEquals(PAYLOAD, storage.existingTrackFinalFile(book.offlineDownloadKey, 0)!!.readText())
                        val first = origin.takeRequest(5, TimeUnit.SECONDS)!!
                        val second = origin.takeRequest(5, TimeUnit.SECONDS)!!
                        val last = destination.takeRequest(5, TimeUnit.SECONDS)!!
                        assertNotNull("$source authentication", first.getHeader("Authorization"))
                        assertEquals(first.getHeader("Authorization"), second.getHeader("Authorization"))
                        assertEquals(if (crossOrigin) null else first.getHeader("Authorization"), last.getHeader("Authorization"))
                        assertEquals(if (crossOrigin) null else "fixture-value", last.getHeader("X-Fixture-Key"))
                        component.downloads().removeDownload(book.offlineDownloadKey)
                    }
                }
            }
        }
    }

    @Test fun premiumizeMultipleTracksAreAllSaved() = runBlocking(Dispatchers.IO) {
        withProfile { component ->
            MockWebServer().use { server ->
                server.start()
                val book = configure(component, BookSource.PREMIUMIZE, server.url("/one.mp3").toString())
                    .copy(audioTracks = listOf(track(server.url("/one.mp3").toString(), 0), track(server.url("/two.mp3").toString(), 1)))
                repeat(2) { server.enqueue(redirect("/audio.mp3")); server.enqueue(audio()) }
                assertEquals(DownloadRunOutcome.COMPLETED, download(component, book))
                assertEquals(2, component.downloads().localTracks(book.offlineDownloadKey)!!.size)
                for (index in 0..1) {
                    assertEquals(PAYLOAD, component.audioStorage().existingTrackFinalFile(book.offlineDownloadKey, index)!!.readText())
                }
                component.downloads().removeDownload(book.offlineDownloadKey)
            }
        }
    }

    @Test fun redirectLoopFailsWithoutPublishingDownload() = runBlocking(Dispatchers.IO) {
        withProfile { component ->
            MockWebServer().use { server ->
                server.start()
                repeat(22) { server.enqueue(redirect("/loop.mp3")) }
                val book = configure(component, BookSource.WEBDAV, server.url("/loop.mp3").toString())
                assertEquals(DownloadRunOutcome.FAILED, download(component, book))
                assertFalse(component.downloads().isDownloaded(book.offlineDownloadKey))
            }
        }
    }

    @Test fun redirectWithUserInfoIsRejected() = runBlocking(Dispatchers.IO) {
        withProfile { component ->
            MockWebServer().use { server ->
                server.start()
                server.enqueue(redirect(server.url("/audio.mp3").newBuilder().username("other").password("secret").build().toString()))
                server.enqueue(audio())
                val book = configure(component, BookSource.WEBDAV, server.url("/start.mp3").toString())
                assertEquals(DownloadRunOutcome.FAILED, download(component, book))
                assertEquals(1, server.requestCount)
                assertFalse(component.downloads().isDownloaded(book.offlineDownloadKey))
            }
        }
    }

    @Test fun publicTlsIsValidatedAndLocalCertificatesRemainSupported() = runBlocking(Dispatchers.IO) {
        val port = InstrumentationRegistry.getArguments().getString("webdav_tls_port")
        assumeTrue("Requires the disposable TLS fixture and adb reverse", port != null)
        withProfile { component ->
            for ((host, path, expected) in listOf(
                Triple("localhost", "book.wav", DownloadRunOutcome.COMPLETED),
                Triple("localhost.direct", "book.wav", DownloadRunOutcome.COMPLETED),
                Triple("localhost", "downgrade.wav", DownloadRunOutcome.FAILED),
            )) {
                val book = configure(component, BookSource.WEBDAV, "https://$host:$port/$path")
                assertEquals("$host/$path", expected, download(component, book))
                assertEquals(expected == DownloadRunOutcome.COMPLETED, component.downloads().isDownloaded(book.offlineDownloadKey))
                if (path == "downgrade.wav") {
                    assertEquals("Unsafe download redirect", component.downloads().progressByDownloadKey.value[book.offlineDownloadKey]?.errorMessage)
                }
                component.downloads().removeDownload(book.offlineDownloadKey)
            }
            val trusted = configure(component, BookSource.WEBDAV, "https://sha256.badssl.com/")
            assertEquals(DownloadRunOutcome.COMPLETED, download(component, trusted))
            component.downloads().removeDownload(trusted.offlineDownloadKey)
            val untrusted = configure(component, BookSource.WEBDAV, "https://self-signed.badssl.com/")
            assertEquals(DownloadRunOutcome.FAILED, download(component, untrusted))
            assertFalse(component.downloads().isDownloaded(untrusted.offlineDownloadKey))
        }
    }

    private suspend fun withProfile(block: suspend (ProfileRuntimeComponent) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val runtimes = ProfileRuntimeRegistry(context)
        val id = UUID.randomUUID().toString()
        val component = runtimes.open(id)
        val locations = component.storageLocations()
        try {
            block(component)
        } finally {
            component.downloads().pauseAllAndAwait()
            component.httpClient().connectionPool.evictAll()
            component.httpClient().cache?.close()
            component.httpClient().dispatcher.executorService.shutdown()
            runtimes.close(id)
            locations.filesDirectory.deleteRecursively()
            locations.cacheDirectory.deleteRecursively()
            locations.readerDatabaseFile.parentFile!!.deleteRecursively()
        }
    }

    private suspend fun configure(component: ProfileRuntimeComponent, source: BookSource, url: String): Book {
        val id = UUID.randomUUID().toString()
        component.connections().upsert(ProviderConnection(id, source, "Download fixture", url.substringBeforeLast('/'), "reader",
            customHeaders = mapOf("Authorization" to Credentials.basic("reader", "fixture-secret"), "X-Fixture-Key" to "fixture-value")))
        component.vault().put(CredentialVault.accessTokenKey(id), "fixture-secret")
        return Book(id = url, title = "Download fixture", source = source, connectionId = id,
            mediaType = AppMediaType.AUDIOBOOK, duration = 8, audioTracks = listOf(track(url, 0)))
    }

    private suspend fun download(component: ProfileRuntimeComponent, book: Book) =
        withContext(ConnectionScope.asContextElement(book.connectionId)) { component.downloads().runDownload(book) }

    private fun track(url: String, index: Int) = AudioTrack(index, "track.mp3", durationMs = 8_000, contentUrl = url)
    private fun redirect(location: String) = MockResponse().setResponseCode(302).setHeader("Location", location)
    private fun audio() = MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(PAYLOAD)

    companion object {
        private const val PAYLOAD = "downloaded audio fixture"
    }
}
