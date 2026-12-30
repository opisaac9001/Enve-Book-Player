package com.enve.hearth.player

import com.enve.core.data.model.Book
import com.enve.core.data.model.Chapter
import com.enve.engine.playback.FindNarrationFacade
import com.enve.engine.playback.NarrationMatch
import com.enve.engine.playback.NarrationPage
import com.enve.engine.playback.ReadAloudLyricLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FindNarrationTest {
    private val lines = listOf(
        ReadAloudLyricLine("a", "The lantern flickered.", 0, 10_000, 14_000),
        ReadAloudLyricLine("b", "She  lit the LANTERN again.", 0, 40_000, 45_000),
    )
    private val chapters = listOf(
        Chapter(0, "The Lantern Road", 0, 600),
        Chapter(1, "Lantern's End", 600, 1200),
    )

    private class FakeFacade(private val library: Boolean, private val result: Result<NarrationPage>) : FindNarrationFacade {
        val calls = mutableListOf<Pair<String, Long?>>()
        override fun searchesLibrary(book: Book) = library
        override suspend fun search(book: Book, phrase: String, untilMs: Long?, after: Long?): Result<NarrationPage> {
            calls += phrase to untilMs
            return result
        }
    }

    private fun source(lines: List<ReadAloudLyricLine> = emptyList(), position: Long = 20_000) =
        FindNarrationSource("book", Book(id = "7", title = "Book"), position, lines, chapters)

    @Test
    fun localSearchStopsAtHeardPosition() {
        val (coverage, hits) = FindNarrationPolicy.local("lantern", 20_000, lines, chapters)
        assertEquals(NarrationCoverage.NARRATION, coverage)
        assertEquals(listOf(10_000L), hits.map { it.startMs })
        assertEquals(listOf(40_000L), FindNarrationPolicy.local("lit the lantern", null, lines, chapters).second.map { it.startMs })
    }

    @Test
    fun chapterTitlesAreTheFallback() {
        val (coverage, hits) = FindNarrationPolicy.local("lantern", 30_000, emptyList(), chapters)
        assertEquals(NarrationCoverage.CHAPTERS, coverage)
        assertEquals(listOf(0L), hits.map { it.startMs })
        assertEquals(NarrationCoverage.NONE, FindNarrationPolicy.local("lantern", null, emptyList(), emptyList()).first)
    }

    @Test
    fun localTimedLinesNeverReachTheServer() {
        val facade = FakeFacade(true, Result.success(NarrationPage(emptyList(), null, null)))
        val state = FindNarrationState(facade, CoroutineScope(Dispatchers.Unconfined))
        state.search(source(lines), "lantern", heardOnly = true)
        assertTrue(facade.calls.isEmpty())
        assertEquals(NarrationCoverage.NARRATION, state.state.value.coverage)
    }

    @Test
    fun librarySearchSendsHeardLimitOnlyWhenChecked() {
        val page = NarrationPage(listOf(NarrationMatch(3, "Chapter 1", "lantern", 5_000, 6_000)), next = 3, version = "v1")
        val facade = FakeFacade(true, Result.success(page))
        val state = FindNarrationState(facade, CoroutineScope(Dispatchers.Unconfined))
        state.search(source(), " lantern ", heardOnly = true)
        state.search(source(), "lantern", heardOnly = false)
        assertEquals(listOf("lantern" to 20_000L, "lantern" to null), facade.calls)
        assertEquals(NarrationCoverage.LIBRARY, state.state.value.coverage)
        assertEquals(3L, state.state.value.next)
    }

    @Test
    fun libraryFailureFallsBackToChapters() {
        val facade = FakeFacade(true, Result.failure(IllegalStateException("denied")))
        val state = FindNarrationState(facade, CoroutineScope(Dispatchers.Unconfined))
        state.search(source(), "lantern", heardOnly = true)
        assertEquals(NarrationCoverage.CHAPTERS, state.state.value.coverage)
        assertEquals("denied", state.state.value.notice)
    }

    @Test
    fun jumpsReturnToTheFirstListeningPosition() {
        val state = FindNarrationState(FakeFacade(false, Result.success(NarrationPage(emptyList(), null, null))), CoroutineScope(Dispatchers.Unconfined))
        state.search(source(lines, position = 50_000), "lantern", heardOnly = true)
        val seeks = mutableListOf<Long>()
        val hits = state.state.value.hits
        state.jump(hits[0], "book", 50_000, seeks::add)
        state.jump(hits[1], "book", 10_000, seeks::add)
        state.returnToListening("book", seeks::add)
        assertEquals(listOf(10_000L, 40_000L, 50_000L), seeks)
        assertNull(state.state.value.returnToMs)
        state.jump(hits[0], "other", 0, seeks::add)
        assertEquals(3, seeks.size)
    }

    @Test
    fun changedServerVersionRestartsResults() {
        val first = FindNarrationPolicy.merge(
            FindNarrationUiState(),
            NarrationPage(listOf(NarrationMatch(1, "", "a", 1, 2)), next = 1, version = "v1"),
            after = null,
        )
        val next = FindNarrationPolicy.merge(first, NarrationPage(listOf(NarrationMatch(2, "", "b", 3, 4)), null, "v2"), after = 1)
        assertEquals(listOf("library:2"), next.hits.map { it.key })
        assertTrue(next.notice != null)
    }
}
