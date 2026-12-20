package com.enve.app.data.metadata

import com.enve.app.data.remote.GrimmoryApi
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito

class BookDetailMetadataTest {
    private val book = Book(
        "42", "The Story", mediaType = AppMediaType.EBOOK, connectionId = "a", libraryId = "books",
        epubProgress = 0.75f, epubLocator = "chapter-7", readProgress = 0.75f,
    )

    @Test fun embeddedPackageFillsDescriptionWithoutReplacingInfoCreator() = runBlocking {
        val api = Mockito.mock(GrimmoryApi::class.java)
        val info = """{"containerPath":"OEBPS/book.opf","metadata":{"creator":"Ada","description":"<p></p>"}}"""
        Mockito.`when`(api.epubDetails("42")).thenReturn(Json.parseToJsonElement(info).jsonObject)
        val xml = """<metadata xmlns:dc="urn:dc"><dc:creator>Other</dc:creator><dc:description>Story</dc:description></metadata>"""
        Mockito.`when`(api.epubPackage("42", "OEBPS/book.opf")).thenReturn(xml.toResponseBody())
        assertEquals(book.copy(author = "Ada", description = "Story"), api.embeddedDetails(book))
    }

    @Test fun packagePathStaysInsideEpub() {
        assertTrue("OPS/Book one.opf".safePackagePath())
        for (path in listOf("../book.opf", "/book.opf", "OPS/%2e%2e/book.opf", "x?y.opf", "book.xml")) {
            assertFalse(path.safePackagePath())
        }
    }

    @Test fun cachePreservesCurrentProfileAndEdits() {
        val fields = DetailFields.from(book.copy(author = "Writer", epubProgress = 0f, description = "Server"))
        val cached = ResolvedDetails(fields, DetailFields(null, null, null, "2021", listOf("Nature")))
        val edited = book.copy(description = "Mine")
        assertEquals(edited.copy(author = "Writer"), cached.applyTo(edited, false))
        assertEquals(edited.copy(author = "Writer", publishedDate = "2021", categories = listOf("Nature")), cached.applyTo(edited, true))
        assertNotEquals(detailCacheKey(book), detailCacheKey(book.copy(connectionId = "b")))
        assertNotEquals(detailCacheKey(book), detailCacheKey(book.copy(libraryId = "other")))
    }

    @Test fun exactIsbnOrTitleAndAuthorAreRequired() {
        val hit = MetadataMatchCandidate(
            "1", "1", MetadataCandidateSource.GOOGLE_BOOKS, AppMediaType.EBOOK,
            "The Story", authors = listOf("A. Writer"), isbn = "9780306406157", confidence = 1.0, matchReason = "",
        )
        assertTrue(hit.matches(book.copy(author = "A Writer")))
        assertTrue(hit.matches(book.copy(isbn13 = "978-0-306-40615-7")))
        assertFalse(hit.matches(book.copy(author = "A Writer", isbn13 = "9781234567890")))
        assertFalse(hit.matches(book.copy(author = "Other")))
        assertFalse(hit.matches(book))
    }
}
