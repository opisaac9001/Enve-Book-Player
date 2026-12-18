package com.enve.app.ui.screens.reader

import com.enve.app.data.reader.ReaderLesson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderLessonStateTest {
    @Test
    fun turnLessonCompletesOnAForwardTurnOnly() {
        val start = ReaderLessonState.start(ReaderLesson.TURN)
        assertEquals(0, start.page)
        assertEquals(start, start.turn(forward = false))
        val turned = start.turn(forward = true)
        assertEquals(1, turned.page)
        assertTrue(turned.done)
        assertEquals(ReaderLesson.DETOUR, turned.next)
    }

    @Test
    fun turningNeverReachesTheAppendix() {
        val last = ReaderLessonState.start(ReaderLesson.NOTE)
        assertEquals(ReaderLessonState.LAST_STORY_PAGE, last.page)
        assertEquals(last, last.turn(forward = true))
    }

    @Test
    fun detourNeedsAHeldPlaceAndAReturn() {
        val start = ReaderLessonState.start(ReaderLesson.DETOUR)
        val unheld = start.followNote()
        assertTrue(unheld.onAppendix)
        assertEquals(unheld, unheld.returnToHeld())
        assertEquals(ReaderLessonState.LINK_PAGE, unheld.turn(forward = false).page)
        assertFalse(unheld.turn(forward = false).done)

        val returned = start.hold().followNote().returnToHeld()
        assertEquals(ReaderLessonState.LINK_PAGE, returned.page)
        assertNull(returned.heldPage)
        assertTrue(returned.done)
    }

    @Test
    fun followingTheNoteOnlyWorksFromItsPage() {
        val elsewhere = ReaderLessonState.start(ReaderLesson.TURN)
        assertEquals(elsewhere, elsewhere.followNote())
        assertEquals(elsewhere.followNote().hold(), elsewhere.hold())
    }

    @Test
    fun practiceNoteNeedsTextOnTheFogPage() {
        val start = ReaderLessonState.start(ReaderLesson.NOTE)
        assertEquals(start, start.saveNote("   "))
        val saved = start.saveNote("  Fog makes everything louder. ")
        assertEquals("Fog makes everything louder.", saved.note)
        assertTrue(saved.done)
        assertNull(saved.next)

        val wrongPage = ReaderLessonState.start(ReaderLesson.TURN)
        assertEquals(wrongPage, wrongPage.saveNote("Hello"))
    }
}
