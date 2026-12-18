package com.enve.hearth.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryGridAnchorTest {
    private val keys = listOf("a", "b", "c", "d")

    @Test
    fun visibleAnchorThatMovedIsHeldAtItsPreviousOffset() {
        assertEquals(
            GridAnchorMove.Hold(index = 2, offsetPx = 240),
            gridAnchorMove(keys, "c", previousOffsetPx = 240, currentOffsetPx = 80, reveal = false),
        )
    }

    @Test
    fun visibleAnchorPushedOffscreenIsStillHeld() {
        assertEquals(
            GridAnchorMove.Hold(index = 3, offsetPx = 120),
            gridAnchorMove(keys, "d", previousOffsetPx = 120, currentOffsetPx = null, reveal = false),
        )
    }

    @Test
    fun anchorThatStayedPutNeedsNoScroll() {
        assertNull(gridAnchorMove(keys, "b", previousOffsetPx = 64, currentOffsetPx = 64, reveal = true))
    }

    @Test
    fun anchorRemovedByAFilterFallsBackToTheGridDefault() {
        assertNull(gridAnchorMove(keys, "z", previousOffsetPx = 64, currentOffsetPx = null, reveal = true))
        assertNull(gridAnchorMove(keys, null, previousOffsetPx = 64, currentOffsetPx = null, reveal = true))
    }

    @Test
    fun openBookOffscreenAfterAResortIsRevealed() {
        assertEquals(
            GridAnchorMove.Reveal(index = 1),
            gridAnchorMove(keys, "b", previousOffsetPx = null, currentOffsetPx = null, reveal = true),
        )
    }

    @Test
    fun anchorTheReaderScrolledAwayFromIsLeftAlone() {
        assertNull(gridAnchorMove(keys, "b", previousOffsetPx = null, currentOffsetPx = null, reveal = false))
        assertNull(gridAnchorMove(keys, "b", previousOffsetPx = null, currentOffsetPx = 300, reveal = true))
    }
}
