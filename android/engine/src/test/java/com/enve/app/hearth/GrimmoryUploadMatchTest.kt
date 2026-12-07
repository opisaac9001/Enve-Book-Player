package com.enve.app.hearth

import com.enve.core.data.local.GrimmoryFormatCandidate
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookIdentity
import com.enve.core.data.model.BookSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrimmoryUploadMatchTest {
    private val source = Book(
        id = "local-1", title = "A Small Book", author = "Alex",
        source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK, isbn13 = "978-0316769488",
    )
    private val work = BookIdentity.workKey(source)
    private val match = GrimmoryFormatCandidate("server:1", "1", "EPUB", "server", "A Small Book", "Alex", null, null, null)

    @Test
    fun eligibilityRecognizesKnownEditionsAndExplicitlyGroupedCopies() {
        assertTrue(match.matchesUpload(source, work, emptyMap()))
        val different = match.copy(title = "Another Book")
        assertFalse(different.matchesUpload(source, work, emptyMap()))
        assertTrue(different.copy(isbn13 = "9780316769488").matchesUpload(source, work, emptyMap()))
        assertTrue(different.matchesUpload(source, work, mapOf(source.uniqueKey to different.cacheKey)))
        assertFalse(match.copy(author = "A Different Author").matchesUpload(source, work, emptyMap()))
    }
}
