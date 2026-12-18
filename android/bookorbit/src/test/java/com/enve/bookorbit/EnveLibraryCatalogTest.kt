package com.enve.bookorbit

import com.enve.bookorbit.api.BookOrbitApi
import com.enve.core.data.model.BookSource
import com.enve.core.data.provider.ProviderMutationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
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
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class EnveLibraryCatalogTest {
    private val requests = mutableListOf<Request>()
    private val json = "application/json".toMediaType()

    private fun api(code: Int = 200, reply: (Request) -> String): BookOrbitApi {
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
            .create(BookOrbitApi::class.java)
    }

    private fun Request.payload() = Json.parseToJsonElement(Buffer().also { requireNotNull(body).writeTo(it) }.readUtf8()).jsonObject

    @Test
    fun personalRatingUsesTheViewerEndpointOnlyForEnveLibrary() = runBlocking {
        val api = api { """{"id":19}""" }
        api.saveRating(BookSource.ENVE_LIBRARY, 19, 4)
        api.saveRating(BookSource.BOOKORBIT, 19, 4)
        assertEquals(
            listOf("/library/api/v1/books/19/personal-rating", "/library/api/v1/books/19/metadata"),
            requests.map { it.url.encodedPath },
        )
        for (request in requests) {
            assertEquals("PATCH", request.method)
            assertEquals(Json.parseToJsonElement("""{"rating":4}"""), request.payload())
        }
    }

    @Test
    fun rejectedPersonalRatingPreservesStatusWithoutTryingSharedMetadata() = runBlocking {
        val api = api(403) { "{}" }
        val error = runCatching { api.saveRating(BookSource.ENVE_LIBRARY, 19, 3) }.exceptionOrNull()
        assertEquals(403, (error as ProviderMutationException).httpStatus)
        assertEquals("/library/api/v1/books/19/personal-rating", requests.single().url.encodedPath)
    }

    @Test
    fun catalogCrossesLegacyPageLimitAndStopsAfterTheFinalSupportedOffset() = runBlocking {
        val api = api { request ->
            val page = request.payload().getValue("pagination").jsonObject.getValue("page").jsonPrimitive.int
            val items = (1..200).joinToString(",") { """{"id":${page * 200 + it}}""" }
            """{"items":[$items],"total":1001000}"""
        }
        val source = BookSource.ENVE_LIBRARY
        assertEquals((50_101..50_400).toList(), api.libraryBookCards(source, 7, 167, 300).map { it.id })
        assertEquals(1_000_200, api.libraryBookCards(source, 7, 5000, 200).last().id)
        assertTrue(api.libraryBookCards(source, 7, 5001, 200).isEmpty())
        assertEquals(50_200, api.libraryBookCards(BookSource.BOOKORBIT, 7, 250, 200).last().id)
        assertTrue(api.libraryBookCards(BookSource.BOOKORBIT, 7, 251, 200).isEmpty())
        assertEquals(listOf(250, 251, 5000, 250), requests.map { request ->
            assertEquals("POST", request.method)
            assertEquals("/library/api/v1/libraries/7/books", request.url.encodedPath)
            val pagination = request.payload().getValue("pagination").jsonObject
            assertEquals(200, pagination.getValue("size").jsonPrimitive.int)
            pagination.getValue("page").jsonPrimitive.int
        })
    }
}
