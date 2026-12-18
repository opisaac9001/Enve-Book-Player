package com.enve.app.ui.screens.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BilingualPageTest {
    @Test
    fun preservesOrderAndDuplicateSentences() {
        val page = BilingualPage.from("The light faded. The light faded.\n\nAnother line.", "en")
        assertEquals(listOf("The light faded.", "The light faded.", "Another line."), page.sentences)
        assertTrue(BilingualPage.from("\n \t", null).sentences.isEmpty())
    }

    @Test
    fun splitsLongRunsWithoutSplittingSurrogatePairs() {
        val longText = "A" + "🌅".repeat(1220)
        val pieces = BilingualPage.from(longText, "en").sentences
        assertEquals(longText, pieces.joinToString(""))
        assertTrue(pieces.all { it.length <= 1000 && !it.last().isHighSurrogate() })
    }
}
