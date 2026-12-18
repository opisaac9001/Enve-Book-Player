package com.enve.app.data.hardcover

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HardcoverTransferTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    private val audioEdition = """{"id":70,"book_id":7,"pages":null,"audio_seconds":36000,"isbn_10":null,"isbn_13":"9780000000001",
        "asin":"B00TEST","image":{"url":"https://img/edition.jpg"},
        "cached_contributors":[{"author":{"name":"Nora Narrator"},"contribution":"Narrator"}]}"""

    private val book = """{"id":7,"title":"The Book","slug":"the-book","image":{"url":"https://img/book.jpg"},
        "cached_contributors":[{"author":{"name":"Ann Author"},"contribution":null},{"author":{"name":"Ivy Illustrator"},"contribution":"Illustrator"}],
        "featured_book_series":{"position":2.5,"series":{"name":"Saga"}}}"""

    private fun shelved(reads: String) = obj(
        """{"id":100,"book_id":7,"status_id":2,"rating":"4.5","review_markdown":"Loved it","review_raw":"Loved it",
            "updated_at":"2026-12-01T10:00:00+00:00","edition":$audioEdition,"book":$book,"user_book_reads":$reads}""",
    )

    private val lists = listOf(
        obj(
            """{"id":2,"name":"Favorites","list_books":[
                {"id":21,"book_id":9,"edition":null,"book":{"id":9,"title":"List Only","slug":"list-only","cached_contributors":[]}},
                {"id":20,"book_id":7,"edition":null,"book":$book}
            ]}""",
        ),
        obj("""{"id":1,"name":"Owned","list_books":[{"id":10,"book_id":7,"edition":null,"book":$book}]}"""),
    )

    @Test fun shelvedBooksCarryEditionMetadataHistoryReviewAndLists() {
        val reads = """[
            {"id":2,"started_at":"2026-11-01","finished_at":null,"progress_seconds":9000,"edition":$audioEdition},
            {"id":1,"started_at":"2025-01-01","finished_at":"2025-02-01","progress_seconds":null,"edition":$audioEdition}
        ]"""
        val books = hardcoverTransferBooks(listOf(shelved(reads)), lists)

        assertEquals(listOf(7, 9), books.map { it.id })
        val first = books.first()
        assertEquals(100, first.userBookId)
        assertEquals("Ann Author", first.author)
        assertEquals("Nora Narrator", first.narrator)
        assertEquals("Saga", first.series)
        assertEquals(2.5, first.seriesNumber!!, 0.0)
        assertEquals(70, first.editionId)
        assertEquals("9780000000001", first.isbn)
        assertEquals("B00TEST", first.asin)
        assertEquals(36000, first.seconds)
        assertEquals(2, first.status)
        assertEquals(4.5, first.rating!!, 0.0)
        assertEquals(0.25, first.progress!!, 0.0001)
        assertEquals("Loved it", first.review)
        assertEquals("https://img/edition.jpg", first.cover)
        assertEquals(listOf(HardcoverTransferRead(1, "2025-01-01", "2025-02-01"), HardcoverTransferRead(2, "2026-11-01", null)), first.reads)
        assertEquals(listOf("Owned", "Favorites"), first.lists)
    }

    @Test fun customListOnlyBooksAreIncludedWithoutShelfState() {
        val listOnly = hardcoverTransferBooks(emptyList(), lists).single { it.id == 9 }
        assertEquals(HardcoverTransferBook(id = 9, title = "List Only", slug = "list-only", lists = listOf("Favorites")), listOnly)
    }

    @Test fun newestFinishedReadReportsComplete() {
        val reads = """[{"id":5,"started_at":"2026-01-01","finished_at":"2026-02-01","progress_seconds":10,"edition":$audioEdition}]"""
        assertEquals(1.0, hardcoverTransferBooks(listOf(shelved(reads)), emptyList()).single().progress!!, 0.0)
        assertNull(hardcoverTransferBooks(listOf(shelved("[]")), emptyList()).single().progress)
    }

    @Test fun progressFallsBackToSelectedEditionPages() {
        assertEquals(0.4, hardcoverTransferProgress(obj("""{"progress_pages":40}"""), obj("""{"pages":100}"""))!!, 0.0001)
        assertNull(hardcoverTransferProgress(obj("""{"progress_pages":40}"""), null))
    }

    @Test fun bookSerializesRoundTrip() {
        val book = HardcoverTransferBook(id = 1, title = "T", reads = listOf(HardcoverTransferRead(3, "2026-01-01")), lists = listOf("L"))
        val encoded = Json.encodeToString(HardcoverTransferBook.serializer(), book)
        assertEquals(book, Json.decodeFromString(HardcoverTransferBook.serializer(), encoded))
    }

    @Test fun pageQueriesAreSingleRootOrderedAndNeverRequestPrivateNotes() {
        listOf(hardcoverTransferUserBooks, hardcoverTransferLists).forEach { collection ->
            listOf(null, 7).forEach { bookId ->
                val page = collection.pageQuery(bookId)
                val overflow = collection.overflowQuery(bookId)
                assertEquals(1, hardcoverRootFieldCount(page))
                assertEquals(1, hardcoverRootFieldCount(overflow))
                assertTrue(page.contains("order_by: {id: asc}"))
                assertFalse(page.contains("private_notes"))
                assertEquals(bookId != null, page.contains("\$bookId: Int!"))
                assertEquals(overflow.contains("\$bookId: Int!"), collection.overflowVariables(listOf(1), 50, bookId).containsKey("bookId"))
            }
        }
        assertTrue(hardcoverTransferLists.overflowQuery(7).contains("\$bookId: Int!"))
        assertFalse(hardcoverTransferUserBooks.overflowQuery(7).contains("\$bookId"))
    }

    private val edition = obj("""{"id":70,"book_id":7,"pages":300,"audio_seconds":null}""")

    private fun userBook(statusId: Int = 2, editionId: Int? = null, read: String? = null): JsonObject =
        obj("""{"id":100,"status_id":$statusId,"edition_id":$editionId,"user_book_reads":${read?.let { "[$it]" } ?: "[]"}}""")

    @Test fun progressUpdatesActiveReadOnSelectedEdition() {
        val write = hardcoverTransferProgressWrite(7, 70, 0.5, userBook(editionId = 70, read = """{"id":5,"edition_id":70,"finished_at":null}"""), edition)
        assertEquals(HardcoverTransferProgressWrite(userBookId = 100, readId = 5, editionId = 70, pages = 150, seconds = null), write)
    }

    @Test fun progressStartsReadWhenNoneExistsAndPrefersAudioSeconds() {
        val audio = obj("""{"id":70,"book_id":7,"pages":300,"audio_seconds":1000}""")
        val write = hardcoverTransferProgressWrite(7, 70, 0.25, userBook(), audio)
        assertEquals(HardcoverTransferProgressWrite(100, null, 70, null, 250), write)
    }

    @Test fun progressNeverOverwritesCompletedReads() {
        assertThrows(HardcoverException::class.java) {
            hardcoverTransferProgressWrite(7, 70, 0.5, userBook(read = """{"id":5,"edition_id":70,"finished_at":"2026-01-01"}"""), edition)
        }
        assertThrows(HardcoverException::class.java) { hardcoverTransferProgressWrite(7, 70, 0.5, userBook(statusId = 3), edition) }
    }

    @Test fun progressRejectsMismatchedEditions() {
        assertThrows(HardcoverMatchRequiredException::class.java) {
            hardcoverTransferProgressWrite(7, 70, 0.5, userBook(), obj("""{"id":70,"book_id":8,"pages":300}"""))
        }
        assertThrows(HardcoverMatchRequiredException::class.java) { hardcoverTransferProgressWrite(7, 70, 0.5, userBook(editionId = 71), edition) }
        assertThrows(HardcoverMatchRequiredException::class.java) {
            hardcoverTransferProgressWrite(7, 70, 0.5, userBook(read = """{"id":5,"edition_id":71,"finished_at":null}"""), edition)
        }
        assertThrows(HardcoverMatchRequiredException::class.java) { hardcoverTransferProgressWrite(7, 70, 0.5, userBook(), null) }
    }

    @Test fun progressRejectsOutOfRangeValuesAndUnshelvedBooks() {
        assertThrows(HardcoverException::class.java) { hardcoverTransferProgressWrite(7, 70, 1.5, userBook(), edition) }
        assertThrows(HardcoverException::class.java) { hardcoverTransferProgressWrite(7, 70, Double.NaN, userBook(), edition) }
        assertThrows(HardcoverException::class.java) { hardcoverTransferProgressWrite(7, 70, 0.5, null, edition) }
    }

    @Test fun readConfirmationRequiresNestedRowToMatchWrite() {
        val write = HardcoverTransferProgressWrite(100, 5, 70, 150, null)
        hardcoverTransferReadConfirmed(
            obj("""{"update_user_book_read":{"id":5,"error":null,"user_book_read":{"id":5,"user_book_id":100,"edition_id":70,"progress_pages":150,"finished_at":null}}}"""),
            "update_user_book_read",
            write,
        )
        assertThrows(HardcoverException::class.java) {
            hardcoverTransferReadConfirmed(
                obj("""{"update_user_book_read":{"id":5,"error":null,"user_book_read":{"id":5,"user_book_id":100,"edition_id":71,"progress_pages":150}}}"""),
                "update_user_book_read",
                write,
            )
        }
        assertThrows(HardcoverException::class.java) {
            hardcoverTransferReadConfirmed(obj("""{"update_user_book_read":{"id":5,"error":null,"user_book_read":null}}"""), "update_user_book_read", write)
        }
    }

    @Test fun userBookConfirmationRejectsOtherAccountsAndRows() {
        val data = obj("""{"update_user_book":{"id":100,"error":null,"user_book":{"id":100,"user_id":1,"rating":"4.0"}}}""")
        val row = hardcoverTransferUserBookResult(data, "update_user_book", userId = 1, userBookId = 100)
        assertTrue(hardcoverTransferRatingConfirmed(row, 4.0))
        assertFalse(hardcoverTransferRatingConfirmed(row, 3.5))
        assertThrows(HardcoverException::class.java) { hardcoverTransferUserBookResult(data, "update_user_book", userId = 2, userBookId = 100) }
        assertThrows(HardcoverException::class.java) { hardcoverTransferUserBookResult(data, "update_user_book", userId = 1, userBookId = 101) }
        assertThrows(HardcoverException::class.java) {
            hardcoverTransferUserBookResult(obj("""{"update_user_book":{"id":100,"error":"Not allowed"}}"""), "update_user_book", 1, 100)
        }
    }
}
