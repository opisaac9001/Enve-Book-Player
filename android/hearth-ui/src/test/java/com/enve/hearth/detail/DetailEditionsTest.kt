package com.enve.hearth.detail

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailEditionsTest {

    private val ebook = Book(
        id = "e",
        title = "Story",
        mediaType = AppMediaType.EBOOK,
        source = BookSource.KOMGA,
        primaryFileType = ".epub",
        language = "en",
        readProgress = 0.25f,
    )
    private val audiobook = Book(
        id = "a",
        title = "Story",
        mediaType = AppMediaType.AUDIOBOOK,
        source = BookSource.AUDIOBOOKSHELF,
        narrator = "Ada Reader",
        libraryName = "Audio",
        isDownloaded = true,
        isFinished = true,
    )

    @Test
    fun counterpartIsTheOtherMediaTypeAndHonoursReadingMode() {
        assertEquals(audiobook, editionCounterpart(ebook, audiobook, null, readingEnabled = true))
        assertEquals(ebook, editionCounterpart(audiobook, null, ebook, readingEnabled = true))
        assertNull(editionCounterpart(audiobook, null, ebook, readingEnabled = false))
        assertNull(editionCounterpart(ebook, ebook, null, readingEnabled = true))
    }

    @Test
    fun factsDescribeNarratorLanguageSourceAndOfflineState() {
        assertEquals(
            listOf(
                EditionFact("Format", "Audiobook"),
                EditionFact("Narrator", "Ada Reader"),
                EditionFact("Source", "Audiobookshelf · Audio"),
                EditionFact("Offline", "Available offline"),
                EditionFact("Position", "Finished"),
            ),
            editionFacts(audiobook),
        )
        assertEquals(
            listOf(
                EditionFact("Format", "Ebook · EPUB"),
                EditionFact("Language", "EN"),
                EditionFact("Source", "Komga"),
                EditionFact("Offline", "Needs a connection"),
                EditionFact("Position", "25% complete"),
            ),
            editionFacts(ebook),
        )
    }

    @Test
    fun localEditionsAreAlwaysOffline() {
        val local = ebook.copy(source = BookSource.LOCAL, readProgress = 0f)
        assertEquals(EditionFact("Offline", "Available offline"), editionFacts(local).first { it.label == "Offline" })
        assertEquals(EditionFact("Position", "Not started"), editionFacts(local).last())
    }
}
