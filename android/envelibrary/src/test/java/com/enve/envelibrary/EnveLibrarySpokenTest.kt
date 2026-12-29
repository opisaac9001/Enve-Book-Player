package com.enve.envelibrary

import com.enve.envelibrary.dto.EnveSpokenItemDto
import com.enve.envelibrary.dto.EnveSpokenPageDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnveLibrarySpokenTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun item(id: Long, book: Int = 7, start: Long = 1_000, end: Long = 2_000, text: String = "the lantern swung") =
        EnveSpokenItemDto(id, book, "Title", "audiobook", "v1", text, start, end)

    @Test
    fun decodesTheSpokenContract() {
        val raw = """{"items":[{"id":3,"book":9,"title":"Night","media":"audiobook","version":"2","text":"a phrase","startMs":5,"endMs":9,"extra":1}],"next":44}"""
        val page = json.decodeFromString<EnveSpokenPageDto>(raw)
        assertEquals(listOf(EnveSpokenItemDto(3, 9, "Night", "audiobook", "2", "a phrase", 5, 9)), page.items)
        assertEquals(44L, page.next)
    }

    @Test
    fun dropsInvalidAndDuplicateItems() {
        val page = boundedSpokenPage(
            EnveSpokenPageDto(
                listOf(item(1), item(1), item(0), item(2, book = 0), item(3, start = -1), item(4, start = 9, end = 3), item(5, text = " "), item(6)),
                next = 10,
            ),
            after = null,
        )
        assertEquals(listOf(1L, 6L), page.items.map { it.id })
        assertEquals(10L, page.next)
    }

    @Test
    fun boundsPageSizeAndText() {
        val page = boundedSpokenPage(EnveSpokenPageDto((1L..80L).map { item(it, text = "x".repeat(2_000)) }), after = null)
        assertEquals(50, page.items.size)
        assertEquals(600, page.items.first().text.length)
    }

    @Test
    fun keepsAdvancingCursorEvenWhenAllRowsArePrivate() {
        assertNull(boundedSpokenPage(EnveSpokenPageDto(listOf(item(1)), next = 5), after = 5).next)
        assertEquals(9L, boundedSpokenPage(EnveSpokenPageDto(emptyList(), next = 9), after = 5).next)
    }
}
