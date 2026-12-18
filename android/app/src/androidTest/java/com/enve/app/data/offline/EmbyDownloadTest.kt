package com.enve.app.data.offline

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.profiles.ProfileRuntimeRegistry
import com.enve.core.auth.CredentialVault
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmbyDownloadTest {
    @Test fun standaloneAudioUsesItsOwnId() = verifyDownload(emptyList())

    @Test fun singleTrackAlbumDownloadsTheChild() = verifyDownload(listOf("track"))

    @Test fun multiTrackAlbumPreservesServerOrder() = verifyDownload(listOf("z", "a"))

    @Test fun failedTrackLookupDoesNotDownloadTheAlbum() = verifyDownload(emptyList(), lookupFails = true)

    private fun verifyDownload(children: List<String>, lookupFails: Boolean = false) = runBlocking(Dispatchers.IO) {
        val runtimes = ProfileRuntimeRegistry(ApplicationProvider.getApplicationContext<Context>())
        val profileId = UUID.randomUUID().toString()
        val component = runtimes.open(profileId)
        val locations = component.storageLocations()
        val server = MockWebServer()
        try {
            server.start()
            val id = UUID.randomUUID().toString()
            val source = BookSource.EMBY
            val connection = ProviderConnection(id, source, "Emby fixture", server.url("/emby").toString(), "reader")
            component.connections().upsert(connection)
            component.vault().put(CredentialVault.accessTokenKey(id), "fixture")
            val item = if (children.isEmpty() && !lookupFails) "standalone" else "album"
            val book = Book(id = item, title = "Fixture", source = source, connectionId = id, mediaType = AppMediaType.AUDIOBOOK)
            val key = book.offlineDownloadKey
            val downloads = component.downloads()
            assertTrue(component.library().supportsDownload(book))

            server.enqueue(MockResponse().setBody("""[{"Id":"user","Name":"reader"}]"""))
            if (lookupFails) {
                server.enqueue(MockResponse().setResponseCode(503))
            } else {
                val items = children.joinToString(",") {
                    """{"Id":"$it","Type":"Audio","Name":"$it","RunTimeTicks":20000000}"""
                }
                server.enqueue(MockResponse().setBody("""{"Items":[$items],"TotalRecordCount":${children.size}}"""))
            }
            val expected = children.ifEmpty { listOf(item) }
            for (track in expected) {
                server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody("audio-$track"))
            }

            val outcome = withContext(ConnectionScope.asContextElement(id)) { downloads.runDownload(book) }
            assertEquals("/emby/Users", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.encodedPath)
            val lookup = server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!
            assertEquals("/emby/Users/user/Items", lookup.encodedPath)
            assertEquals(item, lookup.queryParameter("ParentId"))
            assertEquals("Audio", lookup.queryParameter("IncludeItemTypes"))
            if (lookupFails) {
                assertEquals(DownloadRunOutcome.FAILED, outcome)
                assertFalse(downloads.isDownloaded(key))
                assertNull(downloads.localTracks(key))
                assertEquals(2, server.requestCount)
            } else {
                assertEquals(DownloadRunOutcome.COMPLETED, outcome)
                for (track in expected) {
                    val url = server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!
                    assertEquals("/emby/Audio/$track/stream", url.encodedPath)
                    assertEquals("true", url.queryParameter("static"))
                    assertEquals("fixture", url.queryParameter("api_key"))
                }
                assertEquals(expected.size + 2, server.requestCount)
                assertTrue(downloads.isDownloaded(key))
                val local = checkNotNull(downloads.localTracks(key))
                assertEquals(expected.map { "audio-$it" }, local.map { File(Uri.parse(it.uri).path!!).readText() })
                if (children.isNotEmpty()) {
                    assertEquals(children, local.map { it.title })
                    assertTrue(local.all { it.durationMs == 2000L })
                }
            }
        } finally {
            server.shutdown()
            component.downloads().pauseAllAndAwait()
            runtimes.close(profileId)
            locations.filesDirectory.deleteRecursively()
            locations.cacheDirectory.deleteRecursively()
            locations.readerDatabaseFile.parentFile!!.deleteRecursively()
        }
    }
}
