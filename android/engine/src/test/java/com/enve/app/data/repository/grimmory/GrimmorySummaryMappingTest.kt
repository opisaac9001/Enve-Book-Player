package com.enve.app.data.repository.grimmory

import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.remote.dto.BookDetailDto
import com.enve.app.data.remote.dto.BookSummaryDto
import com.enve.app.data.remote.dto.BookFileDto
import com.enve.app.data.remote.dto.LegacyBookloreBookDto
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookIdentity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit

class GrimmorySummaryMappingTest {
    @Test
    fun futureServerTimeDoesNotBecomeAFutureLocalCheckpoint() {
        val record = BookSummaryDto(
            id = "7", title = "Ebook", primaryFileType = "EPUB", lastReadTime = "2099-01-01T00:00:00Z",
        )
        val book = record.toBook("http://grimmory.test", null, 0f)

        assertEquals(0L, book.lastReadTime)
    }

    @Test
    fun uniqueSeriesTitleKeepsServerMetadata() {
        val book = BookSummaryDto(
            id = "75",
            title = "Spellmonger",
            seriesName = "Spellmonger",
            authors = listOf("Terry Mancour"),
            primaryFileType = "M4B",
            primaryFileName = "Marshal Arcane.m4b",
            narrator = "John Lee",
            publisher = "Podium Audio",
            categories = listOf("Fantasy"),
            language = "en",
            isbn13 = "9781039414723",
        ).toBook("http://grimmory.test", null, 0f)

        assertEquals("Spellmonger", book.title)
        assertEquals("John Lee", book.narrator)
        assertEquals("Podium Audio", book.publisher)
        assertEquals(listOf("Fantasy"), book.categories)
        assertEquals("en", book.language)
        assertEquals("9781039414723", book.isbn13)
    }

    @Test
    fun pairedBooksKeepMetadataThroughDetailEnrichment() = runBlocking {
        val server = "https://grimmory.test"
        val file = BookFileDto(fileName = "01 - Dont look back.m4b", bookType = "M4B")
        val audio = BookSummaryDto(
            id = "2", title = "Dont Look Back", authors = listOf("Alex Morgan"),
            primaryFile = file, primaryFileName = file.fileName,
        )
        val ebook = audio.copy(id = "1", primaryFile = BookFileDto(bookType = "EPUB", fileName = "01.epub"))
        assertTrue(listOf(ebook, audio).duplicateAudioTitles { it.audioTitleKey() }.isEmpty())
        val detail = BookDetailDto(id = audio.id, title = audio.title, primaryFile = file)
        val book = audio.toBook(server, null, 0f)
        assertTrue(BookIdentity.linkScore(ebook.toBook(server, null, 0f), book) > 0)
        val cached = resolveAmbiguousAudiobookTitles(
            listOf(book), Retrofit.Builder().baseUrl("$server/").build().create(GrimmoryApi::class.java),
            mutableMapOf(book.id to "01 - Dont look back"), mutableMapOf(book.id to 123L),
        ).single()
        assertEquals(audio.title, cached.title)
        assertEquals(123L, cached.duration)
        assertEquals(audio.title, book.title)
        assertEquals(audio.title, detail.toBook(server).title)
        assertEquals(audio.title, mergeListedAudiobook(book, detail, null).title)
        assertEquals("01 - Dont look back", audio.copy(title = " ").toBook(server, null, 0f).title)
    }

    @Test
    fun audioFirstMixedRecordKeepsSharedTitleAndDoesNotCountAsAnAudioDuplicate() {
        val audio = BookFileDto(bookType = "M4B", fileName = "Audio First.m4b")
        val epub = BookFileDto(bookType = "EPUB", fileName = "Edition.epub")
        val mixed = BookSummaryDto(
            id = "1", title = "Saga", authors = listOf("A"), primaryFile = audio, alternativeFormats = listOf(epub),
        )
        val standalone = mixed.copy(id = "2", alternativeFormats = null)
        val detail = BookDetailDto(
            id = mixed.id, title = mixed.title, authors = mixed.authors, primaryFile = audio, files = listOf(audio, epub),
        )
        val summaries = listOf(mixed, standalone)
        assertTrue(summaries.duplicateAudioTitles { it.audioTitleKey() }.isEmpty())
        assertEquals(null, mixed.audioTitleKey())
        assertEquals(null, detail.audioTitleKey())
        val server = "https://grimmory.test"
        val books = summaries.map { it.toBook(server, null, 0f) }
        assertEquals("Saga", books.first().title)
        assertEquals("Saga", detail.toBook(server).title)
        assertTrue(unresolvedAudioTitleIds(books).isEmpty())
        assertEquals(setOf("2", "3"), unresolvedAudioTitleIds(books + books.last().copy(id = "3")))
        assertEquals("Audio First", mixed.copy(title = "Unknown").toBook(server, null, 0f).title)
    }

    @Test
    fun onlyDuplicateAudiobooksByTheSameAuthorUseFilenames() {
        val first = BookSummaryDto(id = "1", title = "Saga", authors = listOf("A"), primaryFileType = "M4B", primaryFileName = "First.m4b")
        val books = listOf(
            first,
            first.copy(id = "2", title = " saga ", primaryFileName = "Second.m4b"),
            first.copy(id = "3", authors = listOf("B"), primaryFileName = "Third.m4b"),
        )
        val duplicates = books.duplicateAudioTitles { it.audioTitleKey() }
        val titles = books.map { it.toBook("https://grimmory.test", null, 0f, it.audioTitleKey() in duplicates).title }
        assertEquals(listOf("First", "Second", "Saga"), titles)
    }

    @Test
    fun detailKeepsTheFilenameTitleOfAKnownDuplicate() {
        val detail = BookDetailDto(
            id = "1", title = "Saga", authors = listOf("A"),
            primaryFile = BookFileDto(fileName = "First.m4b", bookType = "M4B"),
        )
        assertEquals(audioTitleKey("Saga", "A"), detail.audioTitleKey())
        val book = detail.toBook("https://grimmory.test", duplicate = true)
        assertEquals("First", book.title)
        assertEquals("First", mergeListedAudiobook(book, detail, null).title)
        assertEquals("Saga", detail.toBook("https://grimmory.test").title)
    }

    @Test
    fun unresolvedDuplicateAudiobooksStayEligibleForDetailTitles() = runBlocking {
        val server = "https://grimmory.test"
        val first = BookSummaryDto(id = "1", title = "Saga", authors = listOf("A"), primaryFileType = "M4B")
            .toBook(server, null, 0f, duplicate = true)
        val companion = grimmoryCompanionAudiobookId("3")
        val books = listOf(first, first.copy(id = "2"), first.copy(id = companion))
        assertEquals(listOf("Saga", "Saga", "Saga"), books.map { it.title })
        assertEquals(setOf("1", "2"), unresolvedAudioTitleIds(books))
        val preferred = resolveAmbiguousAudiobookTitles(
            books, Retrofit.Builder().baseUrl("$server/").build().create(GrimmoryApi::class.java),
            mutableMapOf("1" to "First", "2" to "Second"), mutableMapOf("1" to 1L, "2" to 1L, companion to 1L),
            preferServerTitles = true,
        )
        assertEquals(listOf("Saga", "Saga", "Saga"), preferred.map { it.title })
        assertTrue(preferred.all { it.duration == 1L })
        assertEquals(setOf("4"), unresolvedAudioTitleIds(books + first.copy(id = "4", title = " "), preferServerTitles = true))
        val resolved = resolveAmbiguousAudiobookTitles(
            books, Retrofit.Builder().baseUrl("$server/").build().create(GrimmoryApi::class.java),
            mutableMapOf("1" to "First", "2" to "Second", companion to "Third"),
            mutableMapOf("1" to 1L, "2" to 1L, companion to 1L),
        )
        assertEquals(listOf("First", "Second", "Saga"), resolved.map { it.title })
    }

    @Test
    fun duplicateAudiobooksAreRememberedAcrossPagesPerConnectionAndLibrary() {
        val index = GrimmoryAudioTitleIndex()
        val saga = audioTitleKey("Saga", "A")
        assertFalse(index.isDuplicate("c1", "1", "1", saga))
        assertFalse(index.isDuplicate("c2", "1", "2", saga))
        assertFalse(index.isDuplicate("c1", "2", "2", saga))
        assertTrue(index.isDuplicate("c1", "1", "2", saga))
        assertTrue(index.isDuplicate("c1", "1", "1", saga))
        val cached = BookSummaryDto(id = "1", title = "Saga", authors = listOf("A"), primaryFileType = "M4B")
            .toBook("https://grimmory.test", null, 0f).copy(libraryId = "1")
        assertTrue(index.isKnownDuplicate("c1", cached))
        assertFalse(index.isKnownDuplicate("c1", cached.copy(hasEbook = true)))
        assertFalse(index.isDuplicate("c1", "1", "2", audioTitleKey("Saga Two", "A")))
        assertFalse(index.isKnownDuplicate("c1", cached))
        assertFalse(index.isDuplicate("c1", "1", "1", saga))
        index.clear()
        assertFalse(index.isDuplicate("c1", "1", "2", saga))
    }

    @Test
    fun audiobookGridCoverUsesThumbnailEndpoint() {
        assertEquals(
            "/api/v1/media/book/75/audiobook-thumbnail",
            rewriteLegacyCoverPath("/api/books/75/cover", AppMediaType.AUDIOBOOK),
        )
        assertEquals(
            "/api/v1/media/book/75/audiobook-thumbnail",
            fallbackCoverPath("75", AppMediaType.AUDIOBOOK),
        )
    }

    @Test
    fun mixedFormatInventoryCreatesCompanionForEitherPrimaryOrder() {
        val ebookFile = BookFileDto(id = "epub", fileName = "story.epub", bookType = "EPUB")
        val audioFile = BookFileDto(id = "audio", fileName = "story.m4b", bookType = "AUDIOBOOK")
        for ((primary, alternative) in listOf(ebookFile to audioFile, audioFile to ebookFile)) {
            val summary = BookSummaryDto(id = "42", title = "Story", primaryFileType = primary.bookType)
            val inventory = LegacyBookloreBookDto(
                id = "42",
                primaryFile = primary,
                alternativeFormats = listOf(alternative),
            )

            val book = summary.withFormatInventory(inventory).toBook("https://grimmory.test", null, 0f)

            assertEquals(AppMediaType.EBOOK, book.mediaType)
            assertEquals(true, book.hasAudio)
            assertEquals(true, book.hasEbook)
            assertEquals("Story", book.companionAudiobook("https://grimmory.test")?.title)
            assertEquals("grimmory-ab-42", book.companionAudiobook("https://grimmory.test")?.id)
        }
    }

    @Test
    fun batchInventoryTakesProgressFromThePrimaryFormat() {
        val json = Json { ignoreUnknownKeys = true }
        val batch = json.decodeFromString<List<LegacyBookloreBookDto>>(
            """[
                {"id":30260,"primaryFile":{"id":30260,"bookType":"EPUB"},"readStatus":"READING","lastReadTime":"2026-11-11T07:23:15Z",
                 "epubProgress":{"cfi":"epubcfi(/6/8!/4/2/1:0)","href":"chapter4.html","contentSourceProgressPercent":0.0,"percentage":25.0},
                 "koreaderProgress":{"percentage":25.0}},
                {"id":30279,"primaryFile":{"id":30279,"bookType":"AUDIOBOOK"},"readStatus":"READING",
                 "audiobookProgress":{"positionMs":36000,"percentage":60.0},"epubProgress":{"percentage":28.3}},
                {"id":30274,"primaryFile":{"id":30274,"bookType":"CBX"},"readStatus":"READ","cbxProgress":{"page":4,"percentage":100.0}},
                {"id":30293,"primaryFile":{"id":30293,"bookType":"PDF"}}
            ]""",
        )

        val summaries = batch.map { it.toBookSummaryDto(fallbackLibraryId = "1") }

        assertEquals(listOf(25f, 60f, 100f, null), summaries.map { it.readProgress })
        val fractions = summaries.associate { it.id to (grimmoryPercentFraction(it.readProgress) ?: 0f) }
        assertEquals(0.25f, fractions.getValue("30260"), 0.0001f)
        assertEquals(0.6f, fractions.getValue("30279"), 0.0001f)
        assertEquals(1f, fractions.getValue("30274"), 0.0001f)
        assertEquals(0f, fractions.getValue("30293"), 0.0001f)
    }

    @Test
    fun koreaderOnlyBrowseRecordUsesItsPercentScale() {
        val json = Json { ignoreUnknownKeys = true }
        val record = json.decodeFromString<LegacyBookloreBookDto>(
            """{"id":7,"metadata":{"title":"Nested Only"},"primaryFile":{"id":70,"bookType":"EPUB"},"koreaderProgress":{"percentage":42.5}}""",
        )

        val summary = record.toCatalogSummary(fallbackLibraryId = "1")

        assertEquals("Nested Only", summary.title)
        assertEquals(0.425f, grimmoryPercentFraction(summary.readProgress) ?: 0f, 0.0001f)
    }
}
