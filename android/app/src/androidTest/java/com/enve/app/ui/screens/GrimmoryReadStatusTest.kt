package com.enve.app.ui.screens

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.profiles.DaggerProfileRuntimeComponent
import com.enve.app.profiles.ProfileResources
import com.enve.core.auth.CredentialVault
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.UrlScheme
import com.enve.engine.library.BookEditOutcome
import com.enve.hearth.MarkUnreadAction
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GrimmoryReadStatusTest {
    @Test
    fun resetClearsOnlyTheSelectedEbookAndSkipsAnOfflineResetAfterReadingResumes(): Unit = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resources = ProfileResources.open(context, UUID.randomUUID().toString())
        val component = DaggerProfileRuntimeComponent.factory().create(resources)
        val connectionId = UUID.randomUUID().toString()
        val tokenKey = CredentialVault.accessTokenKey(connectionId)
        val online = AtomicBoolean(true)
        val writes = CopyOnWriteArrayList<Pair<String, String>>()
        val progress = ConcurrentHashMap(mapOf(501L to 70.0, 502L to 45.0, 503L to 28.0))
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!online.get()) return MockResponse().setResponseCode(503)
                return when (request.requestUrl?.encodedPath) {
                    "/api/v1/books/42" -> MockResponse().setBody(
                        """{"id":42,"title":"Mixed Formats","readStatus":"READ",
                            "primaryFile":{"id":501,"bookType":"EPUB"},
                            "alternativeFormats":[{"id":502,"bookType":"AUDIOBOOK"},{"id":503,"bookType":"PDF"}]}""",
                    )
                    "/api/v1/books/progress" -> {
                        val body = request.body.readUtf8()
                        val file = Json.parseToJsonElement(body).jsonObject.getValue("fileProgress").jsonObject
                        progress[file.getValue("bookFileId").jsonPrimitive.long] =
                            file.getValue("progressPercent").jsonPrimitive.double
                        writes += checkNotNull(request.path) to body
                        MockResponse().setResponseCode(204)
                    }
                    "/api/v1/books/reset-progress", "/api/v1/books/status" -> {
                        writes += checkNotNull(request.path) to request.body.readUtf8()
                        MockResponse().setBody("[]")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        try {
            server.start()
            component.connections().upsert(ProviderConnection(
                connectionId, BookSource.GRIMMORY, "Fixture", server.url("/").toString(), "fixture",
                urlScheme = UrlScheme.HTTP,
            ))
            component.vault().put(tokenKey, "fixture-token")
            component.serverSync().setEnabled(true)
            val book = Book("42", "Mixed Formats", source = BookSource.GRIMMORY, connectionId = connectionId,
                mediaType = AppMediaType.EBOOK, primaryFileType = "PDF", readProgress = .28f,
                epubProgress = .28f, epubLocator = """{"page":8}""")
            val cache = component.bookCacheDao()
            cache.upsert(listOf(book.toCachedBook()))
            val library = component.library()
            val edits = component.pendingBookMutations()
            val markUnread = MarkUnreadAction(library, component.playback(),
                component.lastOpenedBookStore(), component.hearthDismissedShelfStore())

            markUnread(book)
            assertEquals(listOf("/api/v1/books/progress", "/api/v1/books/reset-progress?type=KOREADER",
                "/api/v1/books/status"), writes.map { it.first })
            assertEquals("[42]", writes[1].second)
            assertEquals("UNREAD", Json.parseToJsonElement(writes[2].second).jsonObject.getValue("status").jsonPrimitive.content)
            assertEquals(mapOf(501L to 70.0, 502L to 45.0, 503L to 0.0), progress)
            val unread = checkNotNull(cache.getByCacheKey(book.uniqueKey))
            assertEquals(0f, unread.readProgress, 0f)
            assertNull(unread.epubLocator)
            assertFalse(unread.isFinished)
            assertEquals("UNREAD", unread.serverReadStatus)

            writes.clear()
            assertTrue(library.setFinished(book, true))
            assertEquals(listOf("/api/v1/books/status"), writes.map { it.first })
            assertEquals("READ", Json.parseToJsonElement(writes.single().second).jsonObject.getValue("status").jsonPrimitive.content)

            writes.clear()
            online.set(false)
            assertTrue(library.setFinished(book, false))
            val reset = edits.pending.value.single()
            assertEquals("UNREAD", reset.value)
            component.aggregator().stageGrimmoryReaderCheckpoint(book, .375f, """{"page":4}""", reset.createdAt + 1)
            online.set(true)
            component.pendingProgressReplay().replay()
            assertEquals(BookEditOutcome.SYNCED, edits.retry(reset))
            assertTrue(edits.pending.value.isEmpty())
            assertEquals(listOf("/api/v1/books/progress"), writes.map { it.first })
            assertEquals(mapOf(501L to 70.0, 502L to 45.0, 503L to 37.5), progress)
        } finally {
            component.vault().remove(tokenKey)
            resources.close()
            server.close()
            resources.locations.filesDirectory.deleteRecursively()
            resources.locations.cacheDirectory.deleteRecursively()
            resources.locations.readerDatabaseFile.parentFile?.deleteRecursively()
        }
    }
}
