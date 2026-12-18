package com.enve.hearth.journal

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.VocabEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Locale

class RecapMomentsSavedWordTest {
    private val november = ReadingRecapPeriod.Month(YearMonth.of(2026, 11))
    private val ebook = Book(id = "e", title = "Piranesi", source = BookSource.LOCAL, connectionId = "c1")

    @Test
    fun savedWordPrefersNotedEntriesInsideThePeriod() {
        val moments = RecapMomentPolicy.select(
            november,
            ZoneOffset.UTC,
            annotations = listOf(ebook to emptyList()),
            words = listOf(
                ebook to listOf(
                    word("late", "vestibule", "2026-11-28T10:00:00Z"),
                    word("noted", "albatross", "2026-11-04T10:00:00Z", note = "Halls", definition = "\nA large seabird\nmore"),
                    word("october", "tide", "2026-10-31T23:00:00Z", note = "old"),
                    word("blank", "  ", "2026-11-29T10:00:00Z", note = "x"),
                ),
            ),
        )

        val moment = moments.single()
        assertEquals(RecapMomentKind.WORD, moment.kind)
        assertEquals("word:noted", moment.id)
        assertEquals("Saved word", RecapMomentPolicy.label(moment))
        assertEquals("albatross — A large seabird", RecapMomentPolicy.text(moment))
        assertEquals("Saved word: albatross — A large seabird (Piranesi)", RecapMomentPolicy.shareLine(moment))
    }

    @Test
    fun savedWordsMatchOnlyTheBooksOwnIdentifiers() {
        val entries = listOf(
            word("plain", "a", "2026-11-01T00:00:00Z", book = "e"),
            word("unique", "b", "2026-11-01T00:00:00Z", book = "c1:e"),
            word("other", "c", "2026-11-01T00:00:00Z", book = "c2:e"),
            word("elsewhere", "d", "2026-11-01T00:00:00Z", book = "x"),
        )

        assertEquals(listOf("plain", "unique"), RecapMomentPolicy.savedWordsFor(ebook, entries).map(VocabEntry::id))
    }

    @Test
    fun savedWordStaysOutOfSharedTextUntilSelected() {
        val recap = ReadingRecapPolicy.totals(emptyList(), november, Instant.parse("2026-12-15T00:00:00Z").toEpochMilli(), ZoneOffset.UTC)
        val moment = RecapMomentPolicy.select(
            november,
            ZoneOffset.UTC,
            emptyList(),
            listOf(ebook to listOf(word("w", "sonder", "2026-11-10T00:00:00Z"))),
        ).single()

        assertTrue("sonder" !in ReadingRecapFormat.shareText(recap, Locale.US, emptyList()))
        assertTrue(RecapMomentPolicy.shareLine(moment) in ReadingRecapFormat.shareText(recap, Locale.US, listOf(moment)))
    }

    private fun word(
        id: String,
        term: String,
        lookedUp: String,
        note: String? = null,
        definition: String? = null,
        book: String = "e",
    ) = VocabEntry(
        id = id,
        bookStableId = book,
        word = term,
        sentence = "",
        userNote = note,
        definitionSnapshot = definition,
        lookedUpAt = Instant.parse(lookedUp).toEpochMilli(),
    )
}
