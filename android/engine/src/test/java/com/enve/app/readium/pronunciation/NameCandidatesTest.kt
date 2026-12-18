package com.enve.app.readium.pronunciation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NameCandidatesTest {
    private fun collect(vararg paragraphs: String) = NameCandidateCollector().apply { paragraphs.forEach(::add) }

    @Test
    fun frequentMidSentenceNamesAreRankedByCount() {
        val names = collect(
            "The ship carried Aelwyn and Thorne across the bay.",
            "Later, Aelwyn's sword caught the light while Thorne watched.",
            "Nobody trusted Aelwyn, not even Thorne or Aelwyn herself.",
        ).candidates()

        assertEquals(listOf("Aelwyn", "Thorne"), names.map { it.written })
        assertEquals(4, names.first().count)
        assertEquals("The ship carried Aelwyn and Thorne across the bay.", names.first().example)
    }

    @Test
    fun capitalizedCommonWordsAndSentenceOnlyWordsAreSkipped() {
        val names = collect(
            "Still the rain fell. Still nothing moved. Still, she waited.",
            "It was still dark on Monday, and Monday again, and Monday after.",
            "Brennick ran. Brennick hid. Brennick slept.",
        ).candidates()

        assertTrue(names.isEmpty())
    }

    @Test
    fun namesWithExistingRulesAreExcludedIgnoringCase() {
        val collector = collect("We met Ysolde. Then Ysolde left with Ysolde's brother Caelan, Caelan, and Caelan.")

        assertEquals(listOf("Caelan"), collector.candidates(known = listOf("ysolde")).map { it.written })
    }
}
