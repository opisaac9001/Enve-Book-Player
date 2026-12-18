package com.enve.envelibrary

import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveBookDetailDto
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.ReadStatus
import com.enve.core.data.provider.ProviderMutationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class EnveLibraryCatalogTest {
    private val requests = mutableListOf<Request>()
    private val json = "application/json".toMediaType()
    private val connection = ProviderConnection("conn-1", BookSource.ENVE_LIBRARY, "Home", "https://reader.invalid/library", "reader")
    private val apiBaseUrl = "https://reader.invalid/library/api/v1"

    private fun api(code: Int = 200, reply: (Request) -> String): EnveLibraryApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("test")
                .body(reply(request).toResponseBody(json))
                .build()
        }.build()
        return Retrofit.Builder()
            .baseUrl("https://reader.invalid/library/")
            .client(client)
            .addConverterFactory(Json.asConverterFactory(json))
            .build()
            .create(EnveLibraryApi::class.java)
    }

    private fun Request.payload() = Json.parseToJsonElement(Buffer().also { requireNotNull(body).writeTo(it) }.readUtf8()).jsonObject

    @Test
    fun catalogPagesInServerPagesOfTwoHundredUpToTheMillionBookOffset() = runBlocking {
        val api = api { request ->
            val page = request.payload().getValue("pagination").jsonObject.getValue("page").jsonPrimitive.int
            val items = (1..200).joinToString(",") { """{"id":${page * 200 + it}}""" }
            """{"items":[$items],"total":1001000}"""
        }
        assertEquals((50_101..50_400).toList(), api.libraryBookCards(7, 167, 300).map { it.id })
        assertEquals(1_000_200, api.libraryBookCards(7, 5000, 200).last().id)
        assertTrue(api.libraryBookCards(7, 5001, 200).isEmpty())
        assertEquals(listOf(250, 251, 5000), requests.map { request ->
            assertEquals("POST", request.method)
            assertEquals("/library/api/v1/libraries/7/books", request.url.encodedPath)
            val payload = request.payload()
            val sort = payload.getValue("sort").jsonArray.single().jsonObject
            assertEquals("addedAt", sort.getValue("field").jsonPrimitive.content)
            assertEquals("asc", sort.getValue("dir").jsonPrimitive.content)
            val pagination = payload.getValue("pagination").jsonObject
            assertEquals(200, pagination.getValue("size").jsonPrimitive.int)
            pagination.getValue("page").jsonPrimitive.int
        })
    }

    @Test
    fun personalRatingAndReadStatusUseTheViewerEndpoints() = runBlocking {
        val api = api { """{"id":19}""" }
        api.savePersonalRating(19, 4)
        api.saveReadStatus(19, enveServerStatus("COMPLETED"))
        assertEquals(
            listOf("/library/api/v1/books/19/personal-rating", "/library/api/v1/books/19/status"),
            requests.map { it.url.encodedPath },
        )
        for (request in requests) assertEquals("PATCH", request.method)
        assertEquals(Json.parseToJsonElement("""{"rating":4}"""), requests[0].payload())
        assertEquals(Json.parseToJsonElement("""{"status":"read"}"""), requests[1].payload())
        assertEquals(
            listOf("read", "read", "reading", "reading", "on_hold", "on_hold", "rereading", "want_to_read", "skimmed", "abandoned", "unread"),
            listOf("READ", "COMPLETED", "IN_PROGRESS", "READING", "ON_HOLD", "PAUSED", "REREADING", "WANT_TO_READ", "SKIMMED", "ABANDONED", "UNKNOWN")
                .map(::enveServerStatus),
        )
    }

    @Test
    fun rejectedMutationsKeepTheirHttpStatus() = runBlocking {
        val api = api(403) { "{}" }
        val rating = runCatching { api.savePersonalRating(19, 3) }.exceptionOrNull()
        assertEquals(403, (rating as ProviderMutationException).httpStatus)
        val status = runCatching { api.saveReadStatus(19, "read") }.exceptionOrNull()
        assertEquals(403, (status as ProviderMutationException).httpStatus)
    }

    @Test
    fun detailMapsPairedEditionsDownloadsAndCovers() {
        val detail = Json.decodeFromString<EnveBookDetailDto>(
            """{"id":42,"libraryId":7,"libraryName":"Books","title":"Mixed","rating":4.5,
                "addedAt":"2026-02-03T04:05:06Z","hasCover":true,"readStatus":{"status":"reading"},
                "authors":[{"name":"A. Writer"}],
                "audioMetadata":{"narrators":[{"name":"N. Reader"}],"durationSeconds":7200.0,
                    "chapters":[{"title":"One","startMs":0.0},{"title":"Two","startMs":3600000.0}]},
                "files":[
                    {"id":3,"format":"m4b","role":"content","durationSeconds":7200.0,"filename":"mixed.m4b"},
                    {"id":7,"format":"epub","role":"primary","mediaOverlay":{"available":true}},
                    {"id":9,"format":"pdf","role":"content"}
                ]}""",
        )
        val book = detail.toBook(connection, fallbackLibraryId = null, apiBaseUrl = apiBaseUrl)
        assertEquals("42", book.id)
        assertEquals(BookSource.ENVE_LIBRARY, book.source)
        assertEquals("conn-1", book.connectionId)
        assertEquals("7", book.libraryId)
        assertEquals(AppMediaType.AUDIOBOOK, book.mediaType)
        assertTrue(book.hasAudio)
        assertTrue(book.hasEbook)
        assertTrue(book.readAlongAvailable)
        assertEquals(7200L, book.duration)
        assertEquals("N. Reader", book.narrator)
        assertEquals("A. Writer", book.author)
        assertEquals(4.5f, book.personalRating!!, 0.0001f)
        assertEquals(ReadStatus.IN_PROGRESS, book.readStatus)
        assertEquals("READING", book.serverReadStatus)
        assertEquals("$apiBaseUrl/books/42/cover", book.coverUrl)
        assertEquals(listOf(0L to 3600L, 3600L to 7200L), book.chapters.map { it.startTime to it.endTime })
        assertEquals(listOf("3"), book.audioTracks.map { it.fileId })
        assertEquals(7_200_000L, book.audioTracks.single().durationMs)
        assertEquals(1770091506000L, book.addedOn)

        val file = requireNotNull(preferredEnveEbook(detail.files))
        assertEquals(7, file.id)
        val resource = enveEbookResource(apiBaseUrl, file)
        assertEquals("$apiBaseUrl/books/files/7/download", resource.url)
        assertEquals("7", resource.providerFileId)
        assertEquals("EPUB", resource.format.uppercase())

        val ebookOnly = detail.copy(
            files = detail.files.filter { it.id != 3 }.map { it.copy(mediaOverlay = null) },
            audioMetadata = null,
            hasCover = false,
            coverSource = null,
        )
        val ebook = ebookOnly.toBook(connection, fallbackLibraryId = null, apiBaseUrl = apiBaseUrl)
        assertEquals(AppMediaType.EBOOK, ebook.mediaType)
        assertEquals(0L, ebook.duration)
        assertFalse(ebook.hasAudio)
        assertNull(ebook.coverUrl)
        assertEquals("epub", requireNotNull(preferredEnveEbook(ebookOnly.files)).format)
    }
}
