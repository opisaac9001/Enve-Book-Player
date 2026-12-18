package com.enve.app.ui.screens.reader

import com.enve.app.viewmodel.ChapterMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChapterGoalTest {
    private val marks = listOf(ChapterMark(0f, "One"), ChapterMark(0.25f, "Two"), ChapterMark(0.6f, "Three"))

    @Test
    fun goalEndsAtTheNextChapterStart() {
        assertEquals(ReaderChapterGoal("Two", 0.6f), ReaderChapterGoal.start(0.3f, marks))
        assertEquals(ReaderChapterGoal("Two", 0.6f), ReaderChapterGoal.start(0.25f, marks))
        assertEquals(ReaderChapterGoal("Three", 1f), ReaderChapterGoal.start(0.9f, marks))
        assertNull(ReaderChapterGoal.start(0.3f, emptyList()))
    }

    @Test
    fun reachedAtTheBoundary() {
        val goal = ReaderChapterGoal("Two", 0.6f)
        assertFalse(goal.reached(0.5f))
        assertTrue(goal.reached(0.6f))
        assertTrue(goal.reached(0.7f))
    }

    @Test
    fun estimateSharesTheBookTimeByDistance() {
        val goal = ReaderChapterGoal("Two", 0.6f)
        assertEquals(20, goal.pagesLeft(0.4f, 100))
        assertEquals(20, goal.minutesLeft(0.4f, 60))
        assertNull(goal.minutesLeft(0.4f, null))
        assertNull(goal.pagesLeft(0.4f, 0))
        assertEquals(0, goal.pagesLeft(0.8f, 100))
        assertEquals("20 pages · about 20 min", goal.estimate(0.4f, 100, 60))
        assertEquals("1 page · about a minute", goal.estimate(0.59f, 100, 1))
        assertEquals("Almost there", goal.estimate(0.4f, 0, null))
    }
}
