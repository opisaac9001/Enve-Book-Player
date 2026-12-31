package com.enve.envelibrary.delivery

import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveBookDetailDto
import com.enve.envelibrary.dto.EnveBookFileDto
import com.enve.envelibrary.dto.EnveRoomDestinationDto
import com.enve.envelibrary.dto.EnveRoomDestinationsDto
import com.enve.envelibrary.dto.EnveRoomLimitsDto
import com.enve.envelibrary.dto.EnveRoomReceiptDto
import com.enve.envelibrary.dto.EnveRoomReceiptsDto
import com.enve.envelibrary.dto.EnveRoomSendItem
import com.enve.envelibrary.dto.EnveRoomSendRequest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

class EnveRoomDeliveryTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val requests = mutableListOf<Request>()
    private val first = "3f2b6c1e-8a57-4d0b-9a55-0c8e3d1f7a10"
    private val second = "9d4e7a22-1b3c-4f5d-8e6f-7a8b9c0d1e2f"

    private fun api(body: String): EnveLibraryApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("test")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return Retrofit.Builder()
            .baseUrl("https://reader.invalid/library/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(EnveLibraryApi::class.java)
    }

    private fun Request.text(): String = Buffer().also { requireNotNull(body).writeTo(it) }.readUtf8()

    @Test
    fun theFeatureIsReadFromTheServerAdvert() = runBlocking {
        val advert = api("""{"product":"Enve Library","apiVersion":1,"features":["companions-v1","room-delivery-v1"]}""")

        val features = requireNotNull(advert.features().body()).features

        assertEquals("/library/api/v1/enve", requests.single().url.encodedPath)
        assertTrue(ENVE_ROOM_DELIVERY_FEATURE in features)
        assertFalse(ENVE_ROOM_DELIVERY_FEATURE in requireNotNull(api("""{"apiVersion":1}""").features().body()).features)
    }

    @Test
    fun destinationsAreDecodedFromTheDeliveryRoute() = runBlocking {
        val api = api(
            """{"canSend":true,"items":[{"id":3,"label":"Kitchen Kobo","kind":"koreader","active":2}],
               "limits":{"items":50,"formats":["epub","pdf"]}}""",
        )

        val options = enveRoomOptions(requireNotNull(api.roomDestinations().body()))

        assertEquals("/library/api/v1/enve/room-delivery/destinations", requests.single().url.encodedPath)
        assertEquals(
            EnveRoomOptions(true, listOf(EnveRoomDestination(3, "Kitchen Kobo", 2)), 50, setOf("epub", "pdf")),
            options,
        )
    }

    @Test
    fun onlyKoreaderDestinationsWithLabelsAreOffered() {
        val options = enveRoomOptions(
            EnveRoomDestinationsDto(
                canSend = true,
                items = listOf(
                    EnveRoomDestinationDto(1, " Den\u0000 ", "koreader", -4),
                    EnveRoomDestinationDto(1, "Den again", "koreader", 1),
                    EnveRoomDestinationDto(2, "Inbox mail", "email", 0),
                    EnveRoomDestinationDto(3, "Shelf", "kobo", 0),
                    EnveRoomDestinationDto(0, "No id", "koreader", 0),
                    EnveRoomDestinationDto(4, "   ", "koreader", 0),
                ),
                limits = EnveRoomLimitsDto(items = 900, formats = listOf("EPUB", " pdf ", "", "x/y")),
            ),
        )

        assertEquals(listOf(EnveRoomDestination(1, "Den", 0)), options.destinations)
        assertEquals(ENVE_ROOM_ITEM_LIMIT, options.itemLimit)
        assertEquals(setOf("epub", "pdf"), options.formats)
    }

    @Test
    fun sendingPostsTheDeviceAndKeyedItems() = runBlocking {
        val api = api(
            """{"items":[{"key":"$first","status":"queued"},{"key":"$second","status":"rejected","reason":"stale_edition"}]}""",
        )
        val sent = listOf(EnveRoomItem(first, 42, 7), EnveRoomItem(second, 43, 9))

        val response = api.sendToRoom(
            EnveRoomSendRequest(3, sent.map { EnveRoomSendItem(it.key, it.bookId, it.fileId) }),
        )

        val request = requests.single()
        assertEquals("POST", request.method)
        assertEquals("/library/api/v1/enve/room-delivery", request.url.encodedPath)
        assertNull(request.url.query)
        assertEquals(
            """{"deviceId":3,"items":[{"key":"$first","bookId":42,"fileId":7},{"key":"$second","bookId":43,"fileId":9}]}""",
            request.text(),
        )
        assertEquals(
            listOf(
                EnveRoomReceipt(first, EnveRoomReceiptStatus.QUEUED, null),
                EnveRoomReceipt(second, EnveRoomReceiptStatus.REJECTED, "stale_edition"),
            ),
            enveRoomReceipts(requireNotNull(response.body()), sent),
        )
    }

    @Test
    fun receiptsForUnknownKeysOrStatusesAreNotTrusted() {
        val sent = listOf(EnveRoomItem(first, 42, 7), EnveRoomItem(second, 43, 9))

        val receipts = enveRoomReceipts(
            EnveRoomReceiptsDto(
                listOf(
                    EnveRoomReceiptDto(first, "duplicate"),
                    EnveRoomReceiptDto(first, "queued"),
                    EnveRoomReceiptDto(second, "installed"),
                    EnveRoomReceiptDto("7c1d2e3f-0000-4000-8000-000000000000", "queued"),
                ),
            ),
            sent,
        )

        assertEquals(listOf(EnveRoomReceipt(first, EnveRoomReceiptStatus.DUPLICATE, null)), receipts)
    }

    @Test
    fun requestsAreListedForOneBookWithTheContractLimit() = runBlocking {
        val api = api(
            """{"items":[
                {"id":9,"device":"Den","bookId":42,"title":"Dune","filename":"dune.epub","state":"acknowledged","available":true,"format":"EPUB"},
                {"id":8,"device":"Den","bookId":42,"state":"failed","reason":"full_disk","available":false,"format":"epub"},
                {"id":7,"device":"Den","bookId":42,"state":"installed","available":true,"format":"epub"},
                {"id":6,"device":"Den","bookId":77,"state":"pending","available":true,"format":"epub"},
                {"id":8,"device":"Den","bookId":42,"state":"pending","available":true,"format":"epub"}
               ],"next":5,"counts":{"pending":1}}""",
        )

        val page = enveRoomRequests(requireNotNull(api.roomRequests(ENVE_ROOM_PAGE_LIMIT, 42).body()), 42)

        val url = requests.single().url
        assertEquals("/library/api/v1/enve/room-delivery", url.encodedPath)
        assertEquals("24", url.queryParameter("limit"))
        assertEquals("42", url.queryParameter("bookId"))
        assertTrue(page.more)
        assertEquals(
            listOf(
                EnveRoomRequest(9, "Den", 42, "Dune", "dune.epub", "epub", EnveRoomState.ACKNOWLEDGED, null, true),
                EnveRoomRequest(8, "Den", 42, null, null, "epub", EnveRoomState.FAILED, "full_disk", false),
            ),
            page.items,
        )
    }

    @Test
    fun everyContractStateIsRecognised() {
        assertEquals(
            setOf("pending", "transferring", "failed", "expired", "cancelled", "acknowledged"),
            EnveRoomState.entries.mapTo(mutableSetOf()) { it.name.lowercase() },
        )
        assertEquals(
            setOf("queued", "duplicate", "rejected"),
            EnveRoomReceiptStatus.entries.mapTo(mutableSetOf()) { it.name.lowercase() },
        )
    }

    @Test
    fun cancelAndRetryPostToTheRequestRoutes() = runBlocking {
        val api = api("{}")

        api.cancelRoomRequest(9)
        api.retryRoomRequest(9)

        assertEquals(listOf("POST", "POST"), requests.map { it.method })
        assertEquals(
            listOf("/library/api/v1/enve/room-delivery/9/cancel", "/library/api/v1/enve/room-delivery/9/retry"),
            requests.map { it.url.encodedPath },
        )
    }

    @Test
    fun onlyContentFilesInAcceptedFormatsCanBeSent() {
        val detail = EnveBookDetailDto(
            id = 42,
            title = " Dune ",
            files = listOf(
                EnveBookFileDto(7, "EPUB", "primary", filename = "dune.epub"),
                EnveBookFileDto(7, "epub", "content", filename = "copy.epub"),
                EnveBookFileDto(8, "pdf", "content"),
                EnveBookFileDto(9, "m4b", "primary"),
                EnveBookFileDto(10, "epub", "companion"),
                EnveBookFileDto(0, "epub", "primary"),
                EnveBookFileDto(11, null, "primary"),
            ),
        )

        assertEquals(
            listOf(
                EnveRoomFile(42, 7, "Dune", "dune.epub", "epub"),
                EnveRoomFile(42, 8, "Dune", null, "pdf"),
            ),
            enveRoomFiles(detail, setOf("epub", "pdf")),
        )
        assertEquals(listOf(8), enveRoomFiles(detail, setOf("pdf")).map { it.fileId })
        assertTrue(enveRoomFiles(detail, emptySet()).isEmpty())
    }

    @Test
    fun responsesMapToDistinctFailures() {
        assertNull(enveRoomFailure(200))
        assertNull(enveRoomFailure(204))
        assertEquals(EnveRoomError.SIGNED_OUT, enveRoomFailure(401))
        assertEquals(EnveRoomError.DENIED, enveRoomFailure(403))
        assertEquals(EnveRoomError.MISSING, enveRoomFailure(404))
        assertEquals(EnveRoomError.MISSING, enveRoomFailure(410))
        assertEquals(EnveRoomError.CONFLICT, enveRoomFailure(409))
        assertEquals(EnveRoomError.FAILED, enveRoomFailure(507))
    }

    @Test
    fun aSessionNeedsASignedInConnectionAndChangesWithItsServer() {
        val home = ProviderConnection("home", BookSource.ENVE_LIBRARY, "Home", "https://books.invalid/", "ada")

        assertEquals(EnveRoomSession("home", "https://books.invalid", "ada"), enveRoomSession(home))
        assertEquals(enveRoomSession(home), enveRoomSession(home.copy(lastSyncedAt = 5L)))
        assertNull(enveRoomSession(home.copy(needsReauth = true)))
        assertNull(enveRoomSession(home.copy(enabled = false)))
        assertFalse(enveRoomSession(home) == enveRoomSession(home.copy(serverUrl = "https://other.invalid")))
        assertFalse(enveRoomSession(home) == enveRoomSession(home.copy(username = "grace")))
    }
}
