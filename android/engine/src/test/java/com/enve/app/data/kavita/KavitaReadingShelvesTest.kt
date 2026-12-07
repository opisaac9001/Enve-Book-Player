package com.enve.app.data.kavita

import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.remote.dto.KavitaReadingListItemDto
import com.enve.app.data.remote.dto.KavitaSeriesDto
import com.enve.app.data.remote.dto.KavitaSeriesFilterDto
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ComicMetadata
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class KavitaReadingShelvesTest {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    private fun api(server: MockWebServer): GrimmoryApi = Retrofit.Builder()
        .baseUrl(server.url("/kavita/"))
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(GrimmoryApi::class.java)

    private fun issue(id: String, title: String = "Issue $id", order: Double? = null, libraryId: String = "c::2") = Book(
        id = id,
        title = title,
        source = BookSource.KAVITA,
        mediaType = AppMediaType.EBOOK,
        seriesName = "Saga",
        connectionId = "c",
        libraryId = libraryId,
        coverUrl = "https://kavita.example/cover/$id",
        comic = order?.let { ComicMetadata(seriesId = id.substringBefore(':'), issueOrder = it) },
    )

    @Test
    fun wantToReadPostsTheSeriesFilterWithPagingAndDecodesSeries() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setHeader("Pagination", """{"currentPage":1,"itemsPerPage":20,"totalItems":41,"totalPages":3}""")
                    .setBody(
                        """
                        [{"id":20,"name":"Saga","libraryId":2,"libraryName":"Comics","format":1,"pages":120,"pagesRead":4,
                          "created":"2026-08-18T00:02:37.3398405","userRating":0,"coverImage":"series20.png"},
                         {"id":31,"name":"Paper Girls","libraryId":2,"format":1,"pages":40,"pagesRead":0}]
                        """,
                    ),
            )

            val response = api(server).kavitaWantToRead(pageNumber = 1, pageSize = 20, filter = KavitaSeriesFilterDto.forLibrary(null))

            assertEquals(listOf(20, 31), response.body().orEmpty().map(KavitaSeriesDto::id))
            assertEquals(2, kavitaNextPage(response.headers()["Pagination"], page = 1, received = 2, pageSize = 20))
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/kavita/api/want-to-read/v2?pageNumber=1&pageSize=20", request.path)
            val body = json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertTrue(body.getValue("statements").jsonArray.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun readingListsPostWithoutABodyAndItemsAreFetchedPerList() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """
                    [{"id":4,"title":"Crossover Event","summary":"Read in this order","promoted":true,"itemCount":3,
                      "coverImage":null,"startingYear":2020,"ownerUserName":"fixture"},
                     {"id":9,"title":"Weekend","summary":null,"promoted":false,"itemCount":0}]
                    """,
                ),
            )
            server.enqueue(
                MockResponse().setBody(
                    """
                    [{"id":70,"order":1,"chapterId":502,"seriesId":31,"seriesName":"Paper Girls","seriesFormat":1,
                      "pagesRead":0,"pagesTotal":24,"chapterNumber":"2","volumeNumber":"1","chapterTitleName":null,
                      "volumeId":310,"libraryId":2,"title":"Issue #2","libraryType":1,"readingListId":4},
                     {"id":69,"order":0,"chapterId":210,"seriesId":20,"seriesName":"Saga","volumeId":200,"libraryId":2,
                      "title":"Issue #10"}]
                    """,
                ),
            )
            val api = api(server)

            val lists = api.kavitaReadingLists(includePromoted = true, sortByLastModified = false, pageNumber = 2, pageSize = 30)
            val items = api.kavitaReadingListItems(4)

            assertEquals(listOf(4 to "Crossover Event", 9 to "Weekend"), lists.body().orEmpty().map { it.id to it.title })
            assertEquals(listOf(3, 0), lists.body().orEmpty().map { it.itemCount })
            assertEquals(listOf(502, 210), items.body().orEmpty().map { it.chapterId })
            val listsRequest = server.takeRequest()
            assertEquals("POST", listsRequest.method)
            assertEquals(
                "/kavita/api/ReadingList/lists?includePromoted=true&sortByLastModified=false&pageNumber=2&pageSize=30",
                listsRequest.path,
            )
            assertEquals(0L, listsRequest.bodySize)
            val itemsRequest = server.takeRequest()
            assertEquals("GET", itemsRequest.method)
            assertEquals("/kavita/api/ReadingList/items?readingListId=4", itemsRequest.path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun nextPageFollowsTheServerTotalAndFallsBackToFullPages() {
        assertEquals(3, kavitaNextPage("""{"currentPage":2,"totalPages":3}""", page = 2, received = 20, pageSize = 20))
        assertNull(kavitaNextPage("""{"currentPage":3,"totalPages":3}""", page = 3, received = 20, pageSize = 20))
        assertEquals(2, kavitaNextPage(null, page = 1, received = 20, pageSize = 20))
        assertNull(kavitaNextPage(null, page = 1, received = 19, pageSize = 20))
        assertEquals(2, kavitaNextPage("not json", page = 1, received = 20, pageSize = 20))
        assertNull(kavitaNextPage("""{"totalPages":9}""", page = 1, received = 0, pageSize = 20))
    }

    @Test
    fun readingListKeepsServerOrderAndResolvesTheExactChapter() {
        val items = listOf(
            KavitaReadingListItemDto(id = 3, order = 2, chapterId = 77, seriesId = 40, volumeId = 400, libraryId = 2, seriesName = "Solo", title = "Volume 1"),
            KavitaReadingListItemDto(id = 1, order = 0, chapterId = 210, seriesId = 20, volumeId = 200, libraryId = 2, seriesName = "Saga", title = "Issue #10"),
            KavitaReadingListItemDto(id = 2, order = 1, chapterId = 205, seriesId = 20, volumeId = 200, libraryId = 2, seriesName = "Saga", title = "Issue #5"),
            KavitaReadingListItemDto(id = 4, order = 3, chapterId = 900, seriesId = 90, volumeId = 9, libraryId = 2, seriesName = "Elsewhere", title = "Issue #1"),
        )
        val cached = listOf(issue("20:200:201"), issue("20:200:205"), issue("20:200:210"), issue("40", title = "Solo"))
            .associateBy(Book::id)

        val entries = kavitaReadingListEntries(items, cached, legacyChapters = mapOf(40 to 77, 20 to 201))

        assertEquals(listOf(1, 2, 3, 4), entries.map { it.id })
        assertEquals(listOf("20:200:210", "20:200:205", "40", null), entries.map { it.book?.id })
        assertEquals("Elsewhere · Issue #1", entries.last().title)
    }

    @Test
    fun aLegacyAliasOnlyAppliesToItsOwnChapter() {
        val items = listOf(
            KavitaReadingListItemDto(id = 1, order = 0, chapterId = 78, seriesId = 40, volumeId = 400, libraryId = 2),
        )
        val cached = listOf(issue("40"), issue("40:400:78")).associateBy(Book::id)

        val entries = kavitaReadingListEntries(items, cached, legacyChapters = mapOf(40 to 77))

        assertEquals("40:400:78", entries.single().book?.id)
    }

    @Test
    fun wantToReadGroupsCachedIssuesBySeriesInReadingOrder() {
        val series = listOf(
            KavitaSeriesDto(id = 20, name = "Saga", libraryId = 2),
            KavitaSeriesDto(id = 31, name = "Paper Girls", libraryId = 3),
            KavitaSeriesDto(id = 40, name = "Solo", libraryId = 2),
            KavitaSeriesDto(id = 20, name = "Saga", libraryId = 2),
        )
        val cached = listOf(
            issue("20:200:210", order = 10.0),
            issue("20:200:205", order = 5.0),
            issue("200:1:1", order = 1.0),
            issue("40", title = "Solo"),
        )

        val shelf = kavitaWantToReadSeries("c", series, cached)

        assertEquals(listOf(20, 40), shelf.map { it.seriesId })
        assertEquals(listOf("20:200:205", "20:200:210"), shelf[0].books.map(Book::id))
        assertEquals("https://kavita.example/cover/20:200:205", shelf[0].coverUrl)
        assertEquals(listOf("40"), shelf[1].books.map(Book::id))
    }

    @Test
    fun libraryExclusionMatchesTheConnectionScopedAndPlainForms() {
        assertTrue(kavitaLibraryExcluded("c", 2, setOf("c::2")))
        assertTrue(kavitaLibraryExcluded("c", 2, setOf("2")))
        assertFalse(kavitaLibraryExcluded("c", 2, setOf("other::2")))
        assertFalse(kavitaLibraryExcluded("c", 2, setOf("c::22", "c::3")))
    }
}
