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
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GrimmoryUploadedProgressTest {
    @Test
    fun offlineCheckpointBindsToMatchingBytesAndYieldsToNewerRemoteReading() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val profile = UUID.randomUUID().toString()
        val resources = ProfileResources.open(context, profile)
        val component = DaggerProfileRuntimeComponent.factory().create(resources)
        val book = Book("sample", "Local title", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK, primaryFileType = "EPUB")
        val server = MockWebServer()
        val indexed = AtomicBoolean(false)
        val remoteTime = AtomicLong(0L)
        val writes = CopyOnWriteArrayList<String>()
        val bytes = context.assets.open("EnveSampleBook.epub").use { it.readBytes() }
        fun entry(id: Int) = """{"id":$id,"libraryId":7,"libraryPath":{"id":12},"title":"Embedded title","addedOn":"${Instant.now()}","primaryFile":{"id":${id + 100},"bookType":"EPUB","fileName":"renamed.epub"}}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                "/api/v1/files/upload" -> MockResponse().setResponseCode(204)
                "/api/v1/libraries" -> MockResponse().setBody("""[{"id":7,"name":"Books","watch":true,"paths":[{"id":12,"path":"/books"}]}]""")
                "/api/v1/books/page" -> {
                    val items = if (indexed.get()) listOf(entry(2), entry(3)) else emptyList()
                    MockResponse().setBody("""{"content":[${items.joinToString()}],"page":{"number":0,"size":100,"totalElements":${items.size},"totalPages":${if (items.isEmpty()) 0 else 1}}}""")
                }
                "/api/v1/books/2/download" -> MockResponse().setBody(Buffer().write(bytes.clone().apply { this[0] = 0 }))
                "/api/v1/books/3/download" -> MockResponse().setBody(Buffer().write(bytes))
                "/api/v1/books/3" -> {
                    val time = remoteTime.get()
                    val progress = if (time == 0L) "" else ""","lastReadTime":"${Instant.ofEpochMilli(time)}","epubProgress":{"percentage":73.0,"cfi":"epubcfi(/6/4!/4/2)"}"""
                    MockResponse().setBody(entry(3).dropLast(1) + progress + "}")
                }
                "/api/v1/books/progress" -> {
                    writes += request.body.readUtf8()
                    MockResponse().setBody("{}")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        try {
            server.start()
            component.connections().upsert(ProviderConnection("target", BookSource.GRIMMORY, "Fixture",
                server.url("/").toString(), "fixture", urlScheme = UrlScheme.HTTP))
            component.vault().put(CredentialVault.accessTokenKey("target"), "fixture-token")
            component.serverSync().setEnabled(true)
            val storage = component.comicStorage()
            val file = storage.createTempFile(book.offlineDownloadKey, "epub")
            file.writeBytes(bytes)
            storage.saveManifest(book)
            storage.commit(file)
            component.comicDownloads().refreshCompletedDownloads()
            component.bookCacheDao().upsert(listOf(book.toCachedBook()))
            component.grimmoryUpload().upload(book, "target", "7", "12") {}
            val now = System.currentTimeMillis()
            component.aggregator().syncEbookProgress(book.id, book.source, .37f, null, observedAt = now).getOrThrow()
            assertTrue(writes.isEmpty())
            indexed.set(true)
            component.pendingProgressReplay().replay()
            val sent = Json.parseToJsonElement(writes.single()).jsonObject
            assertEquals("3", sent.getValue("bookId").jsonPrimitive.content)
            assertEquals("103", sent.getValue("fileProgress").jsonObject.getValue("bookFileId").jsonPrimitive.content)
            remoteTime.set(now + 60_000L)
            component.aggregator().syncEbookProgress(book.id, book.source, .2f, null, observedAt = now + 1L).getOrThrow()
            assertEquals(1, writes.size)
            assertEquals(.73f, component.syncCoordinator().fetchSnapshot(book)!!.percentage, .001f)
            assertTrue(storage.getDownloadedFile(book.offlineDownloadKey)!!.readBytes().contentEquals(bytes))
        } finally {
            component.vault().remove(CredentialVault.accessTokenKey("target"))
            resources.close()
            server.close()
            context.deleteSharedPreferences("grimmory_uploads_profile_$profile")
            resources.locations.filesDirectory.deleteRecursively()
            resources.locations.cacheDirectory.deleteRecursively()
            resources.locations.readerDatabaseFile.parentFile?.deleteRecursively()
        }
        Unit
    }
}
