package com.enve.envelibrary.spoken

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnveSpokenSearchTest {
    private fun item(id: Long, book: Int = 7, start: Long = 1_000, end: Long = 2_000, version: String = "v1", text: String = "lantern") =
        EnveSpokenItem(id, book, "Chapter", "audiobook", version, text, start, end)

    @Test
    fun keepsOnlyValidItemsForTheRequestedBook() {
        val page = EnveSpokenPage(
            items = listOf(item(1), item(2, book = 8), item(3, start = 5_000, end = 4_000), item(4, text = " "), item(1), item(5, version = "v0")),
            next = 9,
            version = "v1",
        )
        val result = enveSpokenMatches(page, 7, untilMs = null, after = null)
        assertEquals(listOf(1L), result.items.map { it.id })
        assertEquals(9L, result.next)
    }

    @Test
    fun heardLimitHidesLaterNarration() {
        val page = EnveSpokenPage(listOf(item(1, start = 1_000, end = 2_000), item(2, start = 90_000, end = 91_000)), next = null, version = null)
        assertEquals(listOf(1L), enveSpokenMatches(page, 7, untilMs = 60_000, after = null).items.map { it.id })
    }

    @Test
    fun repeatedOrEmptyCursorStopsPaging() {
        assertNull(enveSpokenMatches(EnveSpokenPage(listOf(item(1)), next = 4), 7, null, after = 4).next)
        assertNull(enveSpokenMatches(EnveSpokenPage(emptyList(), next = 5), 7, null, after = 4).next)
    }

    @Test
    fun bookIdsMustBePositiveIntegers() {
        assertEquals(12, enveSpokenBookId("12"))
        assertNull(enveSpokenBookId("12_ebook_3"))
        assertNull(enveSpokenBookId("0"))
    }
}
