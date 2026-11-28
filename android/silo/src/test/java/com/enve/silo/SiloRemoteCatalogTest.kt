package com.enve.silo

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.core.data.provider.RemoteCatalogSort
import com.enve.core.data.provider.RemoteCatalogStatus
import com.enve.core.data.provider.RemoteCatalogFacet
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class SiloRemoteCatalogTest {
    private val cards = """{"items":[{"content_id":"one","type":"ebook","title":"Alice","original_language":"en","genres":["Fiction"]}],"page":{"has_more":true,"next_cursor":"page-two"}}"""

    @Test fun plainSearchUsesOneCatalogRequestWithNoDetailCalls() = runBlocking {
        val transport = SiloFakeTransport { SiloReply(200, cards) }
        val result = transport.api.remoteCatalogPage("profile", "library", RemoteCatalogRequest(search = " Alice ", mediaType = AppMediaType.EBOOK), null, 50)
        assertEquals("en", result.items.single().originalLanguage)
        assertEquals("page-two", result.page?.nextCursor)
        val call = transport.calls.single()
        assertEquals("GET", call.method)
        assertEquals("/api/v2/catalog", call.path)
        assertEquals("Alice", call.query("q"))
        assertEquals("ebook", call.query("type"))
        assertEquals("50", call.query("limit"))
        assertEquals("true", call.query("skip_total"))
        assertEquals("profile", call.headers["X-Profile-Id"])
    }

    @Test fun filtersAreOrWithinCategoriesAndAcrossCategoriesBeforePaging() = runBlocking {
        val transport = SiloFakeTransport { SiloReply(200, cards) }
        transport.api.remoteCatalogPage("profile", "library", RemoteCatalogRequest(
            search = "Alice", mediaType = AppMediaType.EBOOK, sort = RemoteCatalogSort.RECENTLY_ADDED,
            genres = setOf("History", "Fiction"), languages = setOf("en", "de"),
        ), "page-one", 200)
        val call = transport.calls.single()
        assertEquals("POST", call.method)
        assertEquals("/api/v2/catalog/query", call.path)
        val body = call.json()
        assertEquals("all", body["match"]?.jsonPrimitive?.content)
        assertEquals("100", body["limit"]?.jsonPrimitive?.content)
        assertEquals("page-one", body["cursor"]?.jsonPrimitive?.content)
        assertEquals("library", body["library_id"]?.jsonPrimitive?.content)
        assertEquals("Alice", body["q"]?.jsonPrimitive?.content)
        assertEquals("added_at", body["sort"]?.jsonPrimitive?.content)
        assertEquals("desc", body["order"]?.jsonPrimitive?.content)
        val groups = body.getValue("groups").jsonArray
        assertEquals(2, groups.size)
        groups.forEach { assertEquals("any", it.jsonObject["match"]?.jsonPrimitive?.content) }
        val rules = groups[0].jsonObject.getValue("rules").jsonArray
        assertEquals(listOf("Fiction", "History"), rules.map { it.jsonObject.getValue("value").jsonPrimitive.content })
        assertTrue(rules.all { it.jsonObject["op"]?.jsonPrimitive?.content == "contains" })
        assertEquals("original_language", groups[1].jsonObject.getValue("rules").jsonArray[0].jsonObject["field"]?.jsonPrimitive?.content)
    }

    @Test fun facetSearchUsesCapabilitiesAndRankedValues() = runBlocking {
        val transport = SiloFakeTransport { call ->
            if (call.path.endsWith("capabilities")) SiloReply(200, """{"facet_value_search":true}""")
            else SiloReply(200, """{"values":[{"value":"${if (call.query("facet") == "genre") "Fiction" else "en"}","count":10}],"values_has_more":true}""")
        }
        val result = transport.api.remoteCatalogFilterOptions("profile", "library", AppMediaType.EBOOK, "fi")
        assertEquals(listOf("Fiction"), result.genres)
        assertEquals(listOf("en"), result.languages)
        assertTrue(result.hasMore)
        assertEquals(3, transport.calls.size)
        transport.calls.filter { it.path.endsWith("search") }.forEach {
            assertEquals("24", it.query("limit"))
            assertEquals("fi", it.query("q"))
            assertEquals("ebook", it.query("type"))
            assertEquals("library", it.query("library_id"))
        }
    }

    @Test fun oldServerAndFailedQueriesAreNotEmptySuccess() {
        for (code in listOf(401, 500, 400)) {
            val transport = SiloFakeTransport { SiloReply(code, "{}") }
            assertThrows(IllegalStateException::class.java) {
                runBlocking { transport.api.remoteCatalogPage("p", "l", RemoteCatalogRequest(), null, 50) }
            }
        }
        val old = SiloFakeTransport { SiloReply(404, "{}") }
        val failure = assertThrows(UnsupportedOperationException::class.java) {
            runBlocking { old.api.remoteCatalogFilterOptions("p", "l", null, "") }
        }
        assertTrue(failure.message.orEmpty().startsWith("Update this Silo server"))
    }

    @Test fun missingTitlesOrBrokenContinuationFailInsteadOfHidingResults() {
        for (body in listOf(
            """{"items":[{"content_id":"x","type":"ebook"}]}""",
            """{"items":[],"page":{"has_more":true}}""",
            """{"items":[],"page":{"has_more":false,"next_cursor":"same"}}""",
        )) {
            val transport = SiloFakeTransport { SiloReply(200, body) }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { transport.api.remoteCatalogPage("p", "l", RemoteCatalogRequest(), "same", 50) }
            }
        }
    }
    @Test fun expiredCursorRestartsOnlyOnceWithTheSameQuery() = runBlocking {
        val transport = SiloFakeTransport { call ->
            if (call.query("cursor") != null) SiloReply(400, """{"type":"https://siloserver.org/docs/api/v2/problems/invalid_cursor","status":400}""")
            else SiloReply(200, cards)
        }
        val result = transport.api.remoteCatalogPage("profile", "library", RemoteCatalogRequest(search = "Alice"), "expired", 50)
        assertTrue(result.startsOver)
        assertEquals(listOf("expired", null), transport.calls.map { it.query("cursor") })
        assertTrue(transport.calls.all { it.query("q") == "Alice" && it.query("library_id") == "library" })
    }

    @Test fun repeatedCursorReturnsAReplacementPage() = runBlocking {
        val transport = SiloFakeTransport { SiloReply(200, cards) }
        val result = transport.api.remoteCatalogPage("profile", "library", RemoteCatalogRequest(), "page-two", 50)
        assertTrue(result.startsOver)
        assertEquals(2, transport.calls.size)
        assertNull(transport.calls.last().query("cursor"))
    }

    @Test fun failedFirstPageAfterExpiryIsNotRetriedForever() {
        val transport = SiloFakeTransport { SiloReply(400, """{"type":"https://siloserver.org/docs/api/v2/problems/invalid_cursor","status":400}""") }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { transport.api.remoteCatalogPage("p", "l", RemoteCatalogRequest(), "old", 50) }
        }
        assertEquals(2, transport.calls.size)
    }

    @Test fun namesAndStatusesUseTypedServerRules() = runBlocking {
        for (status in RemoteCatalogStatus.entries.filter { it != RemoteCatalogStatus.ALL }) {
            val transport = SiloFakeTransport { call ->
                if (call.path.endsWith("/user/libraries")) SiloReply(200, """{"items":[{"id":"l","name":"Books","type":"ebooks"}]}""")
                else SiloReply(200, cards)
            }
            transport.api.remoteCatalogPage("p", "l", RemoteCatalogRequest(
                authors = setOf("Uncached Author"), narrators = if (status == RemoteCatalogStatus.READING) emptySet() else setOf("Uncached Narrator"),
                seriesNames = setOf("Uncached Series"), status = status,
            ), null, 50)
            val body = transport.calls.last().json()
            val rules = body.getValue("groups").jsonArray.flatMap { it.jsonObject.getValue("rules").jsonArray }.associate {
                it.jsonObject.getValue("field").jsonPrimitive.content to it.jsonObject.getValue("value")
            }
            assertEquals(JsonPrimitive("Uncached Author"), rules["author"])
            if (status == RemoteCatalogStatus.READING) assertNull(rules["narrator"])
            else assertEquals(JsonPrimitive("Uncached Narrator"), rules["narrator"])
            assertEquals(JsonPrimitive("Uncached Series"), rules["series"])
            assertEquals(JsonPrimitive(status == RemoteCatalogStatus.FINISHED), rules["watched"])
            if (status in setOf(RemoteCatalogStatus.IN_PROGRESS, RemoteCatalogStatus.LISTENING, RemoteCatalogStatus.READING)) {
                assertEquals(JsonPrimitive(true), rules["in_progress"])
            } else assertNull(rules["in_progress"])
            if (status == RemoteCatalogStatus.LISTENING) assertEquals("audiobook", body["type"]?.jsonPrimitive?.content)
            if (status == RemoteCatalogStatus.READING) assertEquals("ebook", body["type"]?.jsonPrimitive?.content)
        }
    }

    @Test fun incompatibleStatusAndMediaDoNotQueryTheServer() = runBlocking {
        val transport = SiloFakeTransport { error("Unexpected request") }
        val result = transport.api.remoteCatalogPage("p", "l", RemoteCatalogRequest(mediaType = AppMediaType.EBOOK, status = RemoteCatalogStatus.LISTENING), null, 50)
        assertTrue(result.items.isEmpty())
        assertTrue(transport.calls.isEmpty())
    }

    @Test fun namePreviewAndSearchUseTheCompleteServerVocabularyEndpoints() = runBlocking {
        val transport = SiloFakeTransport { call ->
            when {
                call.path.endsWith("capabilities") -> SiloReply(200, """{"facet_value_search":true}""")
                call.path.endsWith("/filters") -> SiloReply(200, "{\"authors\":[" + (1..30).joinToString(",") { "\"Author $it\"" } + "],\"narrators\":[],\"series\":[]}")
                else -> SiloReply(200, """{"values":[{"value":"Beyond Preview","count":70}],"values_has_more":false}""")
            }
        }
        val preview = transport.api.remoteCatalogFacetValues("p", "l", AppMediaType.EBOOK, RemoteCatalogFacet.AUTHOR, "")
        assertEquals(24, preview.values.size)
        assertTrue(preview.hasMore)
        val vocabulary = transport.calls.first { it.path.endsWith("/filters") }
        assertEquals("true", vocabulary.query("skip_technical"))
        val search = transport.api.remoteCatalogFacetValues("p", "l", AppMediaType.EBOOK, RemoteCatalogFacet.AUTHOR, "Beyond")
        assertEquals(listOf("Beyond Preview"), search.values)
        val call = transport.calls.last()
        assertEquals("author", call.query("facet"))
        assertEquals("Beyond", call.query("q"))
        assertEquals("ebook", call.query("type"))
    }


    @Test fun inProgressUsesTheLibraryMediaScopeWhenNoMediaIsSelected() = runBlocking {
        val transport = SiloFakeTransport { call ->
            if (call.path.endsWith("/user/libraries")) SiloReply(200, """{"items":[{"id":"l","name":"Books","type":"ebooks"}]}""")
            else SiloReply(200, cards)
        }
        transport.api.remoteCatalogPage("p", "l", RemoteCatalogRequest(status = RemoteCatalogStatus.IN_PROGRESS), null, 50)
        assertEquals("ebook", transport.calls.last().json()["type"]?.jsonPrimitive?.content)
        assertEquals(2, transport.calls.size)
        transport.api.remoteCatalogPage("p", "l", RemoteCatalogRequest(status = RemoteCatalogStatus.IN_PROGRESS, mediaType = AppMediaType.AUDIOBOOK), null, 50)
        assertEquals("audiobook", transport.calls.last().json()["type"]?.jsonPrimitive?.content)
        assertEquals(3, transport.calls.size)
    }


    @Test fun ebookSeriesQueriesAndDirectoriesUseTheLibraryMediaScope() = runBlocking {
        val transport = SiloFakeTransport { call ->
            when {
                call.path.endsWith("/user/libraries") -> SiloReply(200, """{"items":[{"id":"l","name":"Books","type":"ebooks"}]}""")
                call.path.endsWith("/capabilities") -> SiloReply(200, """{"facet_value_search":true}""")
                call.path.endsWith("/filters") -> SiloReply(200, """{"series":["Ebook Series"]}""")
                call.path.endsWith("/search") -> SiloReply(200, """{"values":[{"value":"Ebook Series","count":60}],"values_has_more":false}""")
                else -> SiloReply(200, cards)
            }
        }
        transport.api.remoteCatalogPage("p", "l", RemoteCatalogRequest(seriesNames = setOf("Ebook Series")), null, 50)
        assertEquals("ebook", transport.calls.last().json()["type"]?.jsonPrimitive?.content)
        for (search in listOf("", "Ebook")) {
            val names = transport.api.remoteCatalogFacetValues("p", "l", null, RemoteCatalogFacet.SERIES, search)
            assertEquals(listOf("Ebook Series"), names.values)
            assertEquals("ebook", transport.calls.last().query("type"))
        }
    }


    @Test fun supportedLibraryTypeNamesKeepTheRequestedLibraryAcrossPagesAndDirectories() = runBlocking {
        for ((libraryType, media) in mapOf(
            "audiobooks" to "audiobook", "audiobook" to "audiobook",
            "ebooks" to "ebook", "ebook" to "ebook", "books" to "ebook",
        )) {
            val transport = SiloFakeTransport { call ->
                when {
                    call.path.endsWith("/user/libraries") -> SiloReply(200, """{"items":[
                        {"id":"other","name":"Other","type":"${if (media == "ebook") "audiobooks" else "ebooks"}"},
                        {"id":"selected","name":"Selected","type":"$libraryType"},
                        {"id":"video","name":"Video","type":"movies"}
                    ]}""")
                    call.path.endsWith("/capabilities") -> SiloReply(200, """{"facet_value_search":true}""")
                    call.path.endsWith("/filters") -> SiloReply(200, """{"series":["Selected Series"]}""")
                    call.path.endsWith("/search") -> SiloReply(200, """{"values":[{"value":"Selected Series","count":60}],"values_has_more":false}""")
                    else -> SiloReply(200, """{"items":[],"page":{"has_more":false}}""")
                }
            }
            for (cursor in listOf(null, "next-page")) {
                transport.api.remoteCatalogPage("profile", "selected", RemoteCatalogRequest(seriesNames = setOf("Selected Series")), cursor, 50)
                val call = transport.calls.last()
                assertEquals(media, call.json()["type"]?.jsonPrimitive?.content)
                assertEquals("selected", call.json()["library_id"]?.jsonPrimitive?.content)
                assertEquals(cursor, call.json()["cursor"]?.jsonPrimitive?.contentOrNull)
            }
            transport.api.remoteCatalogPage("profile", "selected", RemoteCatalogRequest(status = RemoteCatalogStatus.IN_PROGRESS), null, 50)
            assertEquals(media, transport.calls.last().json()["type"]?.jsonPrimitive?.content)
            assertEquals("selected", transport.calls.last().json()["library_id"]?.jsonPrimitive?.content)
            for (search in listOf("", "Selected")) {
                val names = transport.api.remoteCatalogFacetValues("profile", "selected", null, RemoteCatalogFacet.SERIES, search)
                assertEquals(listOf("Selected Series"), names.values)
                assertEquals(media, transport.calls.last().query("type"))
                assertEquals("selected", transport.calls.last().query("library_id"))
            }
            assertTrue(transport.calls.all { it.headers["X-Profile-Id"] == "profile" })
        }
    }

    @Test fun missingOrUnsupportedMetadataNeverFallsBackToUnrestrictedQueries() {
        for (type in listOf("missing", "unknown", "manga", "movies")) {
            val transport = SiloFakeTransport { call ->
                when {
                    call.path.endsWith("/user/libraries") -> SiloReply(200,
                        if (type == "missing") """{"items":[]}"""
                        else """{"items":[{"id":"selected","name":"Library","type":"$type"}]}""",
                    )
                    call.path.endsWith("/capabilities") -> SiloReply(200, """{"facet_value_search":true}""")
                    else -> error("Unexpected catalog request")
                }
            }
            for (request in listOf(
                RemoteCatalogRequest(seriesNames = setOf("Series")),
                RemoteCatalogRequest(status = RemoteCatalogStatus.IN_PROGRESS),
            )) {
                val failure = assertThrows(IllegalStateException::class.java) {
                    runBlocking { transport.api.remoteCatalogPage("profile", "selected", request, null, 50) }
                }
                assertEquals("Silo did not return a supported library type", failure.message)
            }
            val failure = assertThrows(IllegalStateException::class.java) {
                runBlocking { transport.api.remoteCatalogFacetValues("profile", "selected", null, RemoteCatalogFacet.SERIES, "") }
            }
            assertEquals("Silo did not return a supported library type", failure.message)
            assertTrue(transport.calls.all { it.path.endsWith("/user/libraries") || it.path.endsWith("/capabilities") })
        }
    }

    @Test fun narratorFiltersUseAudioScopeAndDoNotQueryUnsupportedEbookRules() = runBlocking {
        val transport = SiloFakeTransport { call ->
            when {
                call.path.endsWith("/capabilities") -> SiloReply(200, """{"facet_value_search":true}""")
                call.path.endsWith("/filters") -> SiloReply(200, """{"narrators":["Narrator"]}""")
                else -> SiloReply(200, cards)
            }
        }
        val request = RemoteCatalogRequest(narrators = setOf("Narrator"), seriesNames = setOf("Series"))
        transport.api.remoteCatalogPage("p", "l", request, null, 50)
        assertEquals("audiobook", transport.calls.last().json()["type"]?.jsonPrimitive?.content)
        assertTrue(transport.api.remoteCatalogPage("p", "l", request.copy(mediaType = AppMediaType.EBOOK), null, 50).items.isEmpty())
        assertTrue(transport.api.remoteCatalogPage("p", "l", request.copy(status = RemoteCatalogStatus.READING), null, 50).items.isEmpty())
        assertEquals(1, transport.calls.size)
        transport.api.remoteCatalogFacetValues("p", "l", null, RemoteCatalogFacet.NARRATOR, "")
        assertEquals("audiobook", transport.calls.last().query("type"))
        assertTrue(transport.api.remoteCatalogFacetValues("p", "l", AppMediaType.EBOOK, RemoteCatalogFacet.NARRATOR, "").values.isEmpty())
        assertEquals(3, transport.calls.size)
    }

}
