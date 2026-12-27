package com.enve.app.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderMarkRecoveryTest {
    @Test fun reusedHrefDoesNotOverrideRevisionEvidence() {
        val hrefs = setOf("text/chapter one.xhtml")
        val same = "text/chapter%20one.xhtml#sentence-1"
        assertFalse(needsMarkRecovery(same, hrefs, "original", null))
        assertFalse(needsMarkRecovery(same, hrefs, "original", "original"))
        assertTrue(needsMarkRecovery(same, hrefs, "reordered", "original"))
        assertTrue(needsMarkRecovery("renamed/chapter one.xhtml", hrefs, "original", null))
        assertTrue(needsMarkRecovery(null, hrefs, "original", null))
    }

    @Test fun repeatedSentenceRequiresContextAcrossChapters() {
        val passages = listOf(
            Triple("Near the orchard ", "the water rose.", " We turned back."),
            Triple("Near the bridge ", "the water rose.", " We turned back."),
        )
        fun singleMatch(quote: ReaderMarkQuote) = passages.indices.singleOrNull { index ->
            val (before, text, after) = passages[index]
            quote.matches(text, before, after)
        }
        assertNull(singleMatch(ReaderMarkQuote("the water rose.", null, null)))
        assertEquals(1, singleMatch(ReaderMarkQuote("the water rose.", "the bridge ", " We turned")))
        assertNull(singleMatch(ReaderMarkQuote("the water rose.", "the bridge ", " They left.")))
        assertNull(singleMatch(ReaderMarkQuote("the water fell.", null, null)))
    }

    @Test fun changesInMarkupCanPreserveTheSameText() {
        val quote = ReaderMarkQuote("Café at\nmidnight.", " They sat ", " Outside ")
        assertTrue(quote.matches("Cafe\u0301 at\u00a0midnight.", "Then: They sat", "Outside the bridge"))
        assertFalse(quote.matches("Cafe at midnight.", "They sat", "Outside"))
        assertFalse(quote.matches("Café at midnight", "They sat", "Outside"))
    }

    @Test fun shortAndEmptyMarksNeedEvidence() {
        assertFalse(ReaderMarkQuote("", "a much longer prefix", null).searchable)
        assertFalse(ReaderMarkQuote("yes", null, null).searchable)
        assertTrue(ReaderMarkQuote("yes", "The answer was", null).matches("yes", "The answer was", null))
        assertFalse(ReaderMarkQuote("yes", "The answer was", null).matches("yes", null, null))
    }
}
