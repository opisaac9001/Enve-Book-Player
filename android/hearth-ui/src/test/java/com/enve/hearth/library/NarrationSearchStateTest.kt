package com.enve.hearth.library

import com.enve.engine.library.NarrationSearchFailure
import com.enve.engine.library.NarrationSearchHit
import com.enve.engine.library.NarrationSearchPage
import com.enve.engine.library.NarrationSearchServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class NarrationSearchStateTest {
    private val server = NarrationSearchServer("home", "Home")

    private fun hit(id: Long) = NarrationSearchHit("home", id, "12", "Title", "audiobook", "1", "words", id * 1000, id * 1000 + 500)

    @Test
    fun appendsPagesWithoutDuplicates() {
        val first = mergeNarrationPage(NarrationServerResults(server), NarrationSearchPage(listOf(hit(1), hit(2)), next = 2))
        val second = mergeNarrationPage(first.copy(loading = true), NarrationSearchPage(listOf(hit(2), hit(3)), next = null))
        assertEquals(listOf(1L, 2L, 3L), second.hits.map { it.id })
        assertNull(second.next)
        assertFalse(second.loading)
    }

    @Test
    fun keepsCursorWhenAPageFails() {
        val first = mergeNarrationPage(NarrationServerResults(server), NarrationSearchPage(listOf(hit(1)), next = 7))
        val failed = mergeNarrationPage(first.copy(loading = true), NarrationSearchPage(failure = NarrationSearchFailure.UNAVAILABLE))
        assertEquals(7L, failed.next)
        assertEquals(NarrationSearchFailure.UNAVAILABLE, failed.failure)
        assertEquals(1, failed.hits.size)
    }

    @Test
    fun capsResultsPerServer() {
        val page = NarrationSearchPage((1L..(NARRATION_HITS_PER_SERVER + 20L)).map(::hit), next = 99)
        val merged = mergeNarrationPage(NarrationServerResults(server), page)
        assertEquals(NARRATION_HITS_PER_SERVER, merged.hits.size)
        assertNull(merged.next)
    }

    @Test
    fun formatsPassageTimes() {
        assertEquals("0:05", narrationClock(5_400))
        assertEquals("12:03", narrationClock(723_000))
        assertEquals("1:02:03", narrationClock(3_723_000))
        assertEquals("0:00", narrationClock(-10))
    }

    @Test
    fun hitKeyMatchesLibraryBookKey() {
        assertEquals("home:12", hit(1).bookKey)
    }
}
