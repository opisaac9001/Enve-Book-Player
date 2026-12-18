package com.enve.app.insights

import com.enve.app.data.insights.InsightSection
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.ReadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterPlannerTest {

    private fun section(words: Int = 1000, difficulty: Double = 50.0) = InsightSection("Chapter", words, difficulty, emptyList())

    private val three = List(3) { section() }

    @Test
    fun planFromStartFitsWholeSectionsInBudget() {
        val plan = insightReadingPlan(three, pace = 250, progress = 0.0, budget = 10)
        assertEquals(0, plan.start)
        assertEquals(1, plan.end)
        assertEquals(8, plan.minutes)
        assertEquals(4, plan.nextBreak)
        assertEquals(12.0, plan.remainingMinutes, 1e-9)
        assertEquals(3000L, plan.remainingWords)
    }

    @Test
    fun planUsesRemainingWordsWithinCurrentSection() {
        val plan = insightReadingPlan(three, pace = 250, progress = 0.5, budget = 5)
        assertEquals(1, plan.start)
        assertEquals(1, plan.end)
        assertEquals(2, plan.minutes)
        assertEquals(2, plan.nextBreak)
        assertEquals(6.0, plan.remainingMinutes, 1e-9)
        assertEquals(1500L, plan.remainingWords)
    }

    @Test
    fun budgetShorterThanNextBreakHasNoStop() {
        val plan = insightReadingPlan(three, pace = 250, progress = 0.0, budget = 3)
        assertEquals(0, plan.start)
        assertNull(plan.end)
        assertEquals(4, plan.nextBreak)
    }

    @Test
    fun finishedBookReachesEnd() {
        val plan = insightReadingPlan(three, pace = 250, progress = 1.0, budget = 30)
        assertEquals(3, plan.start)
        assertNull(plan.end)
        assertEquals(0L, plan.remainingWords)
        assertEquals(0.0, plan.remainingMinutes, 1e-9)
    }

    @Test
    fun harderSectionsTakeLonger() {
        val sections = listOf(section(difficulty = 0.0), section(difficulty = 100.0))
        val plan = insightReadingPlan(sections, pace = 250, progress = 0.0, budget = 4)
        assertEquals(0, plan.end)
        assertEquals(4, plan.minutes)
        assertEquals(8.0, plan.remainingMinutes, 1e-9)
    }

    @Test
    fun emptySectionsPlanNothing() {
        val plan = insightReadingPlan(emptyList(), pace = 250, progress = 0.3, budget = 20)
        assertEquals(0, plan.start)
        assertNull(plan.end)
        assertEquals(0L, plan.remainingWords)
    }

    private fun reading(book: Book, index: Int, minutes: Long, gained: Float) = HistorySession(
        id = "s$index",
        bookId = book.id,
        bookKey = book.uniqueKey,
        source = BookSource.LOCAL,
        mediaType = AppMediaType.EBOOK,
        startTimeMs = index * 10_000_000L,
        endTimeMs = index * 10_000_000L + minutes * 60_000,
        activeDurationSeconds = minutes * 60,
        startProgress = 0.1f * index,
        endProgress = 0.1f * index + gained,
    )

    @Test
    fun observedPaceConvertsBookProgressToWordsPerMinute() {
        val book = Book(id = "a", title = "A", mediaType = AppMediaType.EBOOK)
        val sections = List(10) { section(words = 10_000) }
        val history = (1..3).map { reading(book, it, minutes = 10, gained = 0.02f) }
        assertEquals(PlannerPace(200, 3), observedPlannerPace(book, sections, history))
        assertNull(observedPlannerPace(book, sections, history.take(2)))
        assertNull(observedPlannerPace(book, List(10) { section(words = 10) }, history))
    }

    @Test
    fun durationFormatsMinutesAndHours() {
        assertEquals("1 min", insightDuration(0.2))
        assertEquals("45 min", insightDuration(44.5))
        assertEquals("1 hr 0 min", insightDuration(59.1))
        assertEquals("2 hr 5 min", insightDuration(125.0))
    }

    @Test
    fun progressPrefersFurthestEbookPositionAndFinishedState() {
        assertEquals(0.4, insightProgress(Book(id = "a", title = "A", readProgress = 0.2f, epubProgress = 0.4f)), 1e-6)
        assertEquals(1.0, insightProgress(Book(id = "b", title = "B", isFinished = true)), 1e-9)
        assertEquals(1.0, insightProgress(Book(id = "c", title = "C", readStatus = ReadStatus.COMPLETED)), 1e-9)
        assertEquals(0.0, insightProgress(Book(id = "d", title = "D")), 1e-9)
    }
}
