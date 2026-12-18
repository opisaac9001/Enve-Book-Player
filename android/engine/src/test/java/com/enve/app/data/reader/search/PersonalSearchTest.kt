package com.enve.app.data.reader.search

import com.enve.app.data.offline.offlineDownloadKey
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.model.VocabEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalSearchTest {

    private val current = Book(id = "c", title = "Current", mediaType = AppMediaType.EBOOK)
    private val other = Book(id = "o", title = "Café Stories", author = "Ann", mediaType = AppMediaType.EBOOK, epubLocator = "{\"href\":\"a\"}")

    private fun annotation(id: String, text: String, note: String = "", kind: AnnotationKind = AnnotationKind.HIGHLIGHT) =
        ReaderAnnotation(id = id, bookId = "x", kind = kind.name, selectedText = text, note = note, locatorJson = "{\"href\":\"$id\"}")

    private fun word(word: String, sentence: String) =
        VocabEntry(id = word, bookStableId = "x", word = word, sentence = sentence, locator = "{\"href\":\"w\"}")

    @Test
    fun groupsTitlesNotesHighlightsAndSavedWordsPerBook() {
        val groups = personalSearchGroups(
            query = "cafe",
            wholeWords = false,
            titleBooks = listOf(other),
            annotations = listOf(
                other to annotation("h", "A small café"),
                current to annotation("n", "Quiet morning", note = "Like the cafe scene"),
                current to annotation("b", "cafe", kind = AnnotationKind.BOOKMARK),
            ),
            words = listOf(other to word("barista", "The café barista"), current to word("tea", "No match")),
            currentBookKey = current.offlineDownloadKey,
        )
        assertEquals(listOf(current, other), groups.map { it.book })
        assertEquals(listOf(PersonalMatchKind.NOTE), groups[0].matches.map { it.kind })
        assertEquals("Like the cafe scene", groups[0].matches[0].text)
        assertEquals("Quiet morning", groups[0].matches[0].context)
        assertEquals(
            listOf(PersonalMatchKind.TITLE, PersonalMatchKind.HIGHLIGHT, PersonalMatchKind.SAVED_WORD),
            groups[1].matches.map { it.kind },
        )
        assertEquals(other.epubLocator, groups[1].matches[0].locatorJson)
    }

    @Test
    fun wholeWordsAndLimitsApply() {
        val many = (1..6).map { other to annotation("h$it", "the cafeteria $it") }
        assertTrue(personalSearchGroups("cafe", true, emptyList(), many, emptyList(), null).isEmpty())
        val group = personalSearchGroups("cafeteria", true, emptyList(), many, emptyList(), null).single()
        assertEquals(4, group.matches.size)
        assertEquals(2, group.hiddenMatches)
        assertTrue(personalSearchGroups("  ", false, listOf(other), many, emptyList(), null).isEmpty())
    }
}
