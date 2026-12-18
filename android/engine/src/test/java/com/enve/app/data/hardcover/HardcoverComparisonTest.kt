package com.enve.app.data.hardcover

import com.enve.core.data.model.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HardcoverComparisonTest {
    private val snapshot = HardcoverLibrarySnapshot(
        null, null, null, null, null, "2026-04-08T10:00:00Z", false, true, true, true,
    )

    @Test fun matchIsScopedAndDoesNotGuessBetweenVolumes() {
        val book = Book(id = "a", title = "River", author = "M. Doe", seriesName = "Land", seriesNumber = "2")
        val first = HardcoverTransferBook(id = 1, title = "River", author = "M. Doe", series = "Land", seriesNumber = 1.0)
        val second = first.copy(id = 2, slug = "river-2", seriesNumber = 2.0)
        val key = book.hardcoverLocalKey()
        fun compare(local: HardcoverLibrarySnapshot = snapshot, saved: Map<String, Int> = emptyMap(), rejected: Set<String> = emptySet()) =
            HardcoverComparison.matches(listOf(book), listOf(local), listOf(first, second), saved, rejected).single()
        assertEquals(2, compare().remoteId)
        assertTrue(compare(snapshot.copy(hardcoverSlug = "river-2")).confident)
        assertNull(compare(snapshot.copy(hardcoverBookId = 1, hardcoverSlug = "river-2")).remoteId)
        assertNull(compare(rejected = setOf("$key:2")).remoteId)
        assertNull(compare(saved = mapOf(key to 3)).remoteId)
        assertNull(compare(rejected = setOf("$key:*")).remoteId)
    }

    @Test fun matchingUsesEquivalentISBNsAndChecksAudio() {
        val book = Book(id = "a", title = "New", narrator = "A", duration = 600, isbn13 = "0-306-40615-2")
        val record = HardcoverTransferBook(id = 3, title = "Old", narrator = "A", isbn = "9780306406157", seconds = 615)
        fun confident(item: HardcoverTransferBook) =
            HardcoverComparison.matches(listOf(book), listOf(snapshot), listOf(item), emptyMap(), emptySet()).single().confident
        assertTrue(confident(record))
        assertFalse(confident(record.copy(narrator = "B")))
        assertFalse(confident(record.copy(seconds = 1650)))
    }

    @Test fun rereadAndExplicitStatesAreNeverReset() {
        val remote = HardcoverTransferBook(id = 1, title = "River", status = 3, rating = 4.5, progress = 1.0)
        for (local in listOf(snapshot.copy(status = 2, progress = 0.43), snapshot.copy(protectedStatus = true))) {
            val rows = HardcoverComparison.changes(local, remote, "hardcover")
            assertEquals("import", rows.single { it.field == "rating" }.suggested)
            assertFalse(rows.any { it.field != "rating" && (it.canImport || it.canExport) })
        }
        assertTrue(HardcoverComparison.changes(snapshot, remote, "missing").single { it.field == "status" }.warning != null)
    }

    @Test fun policyNeverRewindsOrOverwritesRatingsSilently() {
        val remote = HardcoverTransferBook(id = 1, title = "River", userBookId = 11, editionId = 8, pages = 200,
            status = 2, rating = 4.0, progress = 0.7, updatedAt = "2026-04-09T00:00:00.123Z")
        val local = snapshot.copy(status = 2, rating = 3.0, progress = 0.2)
        val rows = HardcoverComparison.changes(local, remote, "newest")
        assertEquals("import", rows.single { it.field == "progress" }.suggested)
        assertFalse(rows.single { it.field == "progress" }.canExport)
        assertNull(rows.single { it.field == "rating" }.suggested)
        assertTrue(HardcoverComparison.changes(local, remote, "missing").all { it.suggested == null })
        assertTrue(HardcoverComparison.changes(local.copy(rating = 4.0, progress = 0.7), remote, "ask").isEmpty())
    }
}
