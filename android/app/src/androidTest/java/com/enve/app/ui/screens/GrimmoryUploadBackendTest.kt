package com.enve.app.ui.screens

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.profiles.DaggerProfileRuntimeComponent
import com.enve.app.profiles.ProfileResources
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import com.enve.engine.library.GrimmoryUploadException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GrimmoryUploadBackendTest {
    @Test
    fun uploadsOriginalDownloadedEpubToSelectedProfileConnection(): Unit = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profileId = UUID.randomUUID().toString()
        val resources = ProfileResources.open(context, profileId)
        val component = DaggerProfileRuntimeComponent.factory().create(resources)
        val received = LinkedBlockingQueue<RecordedRequest>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath
                if (path == "/target/api/v1/files/upload" && request.method == "POST") {
                    received.add(request)
                    return MockResponse().setResponseCode(204)
                }
                if (path == "/target/api/v1/libraries") {
                    return MockResponse().setBody("""[{"id":7,"name":"Books","paths":[{"id":12,"path":"/books"}]}]""")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        try {
            server.start()
            val book = Book("remote-1", "Sample Upload", source = BookSource.OPDS, connectionId = "source",
                mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB")
            val epub = context.assets.open("EnveSampleBook.epub").use { it.readBytes() }
            val api = component.grimmoryUpload()
            for (id in listOf("target", "other")) {
                component.connections().upsert(ProviderConnection(id, BookSource.GRIMMORY, id,
                    server.url("/$id").toString(), "fixture", urlScheme = UrlScheme.HTTP))
                component.vault().put(CredentialVault.accessTokenKey(id), "$id-token")
            }
            assertTrue(api.servers(book).first().isEmpty())
            val storage = component.comicStorage()
            val file = storage.createTempFile(book.offlineDownloadKey, "epub")
            file.writeBytes(epub)
            storage.saveManifest(book)
            storage.commit(file)
            component.comicDownloads().refreshCompletedDownloads()
            val audioOnly = book.copy(id = "audio-1", source = BookSource.GRIMMORY, connectionId = "target",
                mediaType = AppMediaType.AUDIOBOOK, primaryFileType = "M4B", hasEbook = false)
            component.bookCacheDao().upsert(listOf(book.toCachedBook(), audioOnly.toCachedBook()))

            withTimeout(20_000) {
                assertEquals(setOf("target", "other"), api.servers(book).first().map { it.id }.toSet())
                val library = api.libraries("target").single()
                assertEquals("7", library.id)
                val folder = library.paths.single()
                assertEquals("12", folder.id)
                assertEquals("/books", folder.name)
                val progress = mutableListOf<Float>()
                api.upload(book, "target", library.id, folder.id) { progress.add(it) }
                assertEquals(1f, progress.last())
                val request = requireNotNull(received.poll(3, TimeUnit.SECONDS))
                assertEquals("Bearer target-token", request.getHeader("Authorization"))
                assertEquals("7", request.requestUrl?.queryParameter("libraryId"))
                assertEquals("12", request.requestUrl?.queryParameter("pathId"))
                val contentType = requireNotNull(request.getHeader("Content-Type"))
                assertTrue(contentType.startsWith("multipart/form-data"))
                val body = request.body
                val headerEnd = body.indexOf("\r\n\r\n".encodeUtf8())
                assertTrue(headerEnd > 0)
                val headers = body.readUtf8(headerEnd + 4)
                assertTrue(headers.contains("name=\"file\"; filename=\"Sample Upload.epub\""))
                assertArrayEquals(epub, body.readByteArray(epub.size.toLong()))
                assertEquals("\r\n--" + contentType.substringAfter("boundary=") + "--\r\n", body.readUtf8())
                assertTrue(api.servers(book).first().isEmpty())
                assertTrue(runCatching { api.upload(book, "target", "7", "12") {} }.exceptionOrNull() is GrimmoryUploadException)
                assertTrue(received.isEmpty())
                assertNotNull(storage.getDownloadedFile(book.offlineDownloadKey))
            }
        } finally {
            resources.close()
            server.close()
            for (id in listOf("target", "other")) component.vault().remove(CredentialVault.accessTokenKey(id))
            context.deleteSharedPreferences("grimmory_uploads_profile_$profileId")
            resources.locations.filesDirectory.deleteRecursively()
            resources.locations.cacheDirectory.deleteRecursively()
            resources.locations.readerDatabaseFile.parentFile?.deleteRecursively()
        }
    }
}
