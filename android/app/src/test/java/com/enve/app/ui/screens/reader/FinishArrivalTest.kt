package com.enve.app.ui.screens.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinishArrivalTest {
    private val pages = 300
    private val tolerance = FinishArrival.tolerance(pages)

    private fun FinishArrival.page(page: Int) =
        advance(page >= pages, FinishArrival.position(page, pages, 0), tolerance)

    @Test
    fun turningOntoTheLastPageIsDeliberate() {
        assertTrue(FinishArrival().page(297).page(298).page(299).page(300).deliberate)
    }

    @Test
    fun seekingFromTheMiddleToTheEndIsNot() {
        assertFalse(FinishArrival().page(120).page(300).deliberate)
    }

    @Test
    fun openingAlreadyAtTheEndIsNot() {
        assertFalse(FinishArrival().page(300).deliberate)
    }

    @Test
    fun arrivalStaysDecidedWhileAtTheEndAndResetsAfterLeaving() {
        val accidental = FinishArrival().page(40).page(300)
        assertFalse(accidental.page(300).deliberate)
        assertTrue(accidental.page(299).page(300).deliberate)
    }

    @Test
    fun percentOnlyReadersUseProgressSteps() {
        val step = FinishArrival.tolerance(0)
        val turned = FinishArrival()
            .advance(false, FinishArrival.position(0, 0, 97), step)
            .advance(true, FinishArrival.position(0, 0, 98), step)
        val jumped = FinishArrival()
            .advance(false, FinishArrival.position(0, 0, 60), step)
            .advance(true, FinishArrival.position(0, 0, 98), step)
        assertTrue(turned.deliberate)
        assertFalse(jumped.deliberate)
    }
}
