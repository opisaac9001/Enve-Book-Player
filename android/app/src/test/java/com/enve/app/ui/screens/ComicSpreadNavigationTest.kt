package com.enve.app.ui.screens

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicSpreadNavigationTest {
    private val entries = buildPageEntries(7, spreadActive = true, widePages = setOf(3))

    @Test
    fun stepMovesOneEntryFromEitherSideOfASpread() {
        assertEquals(3, ComicSpreadNavigation.stepTarget(entries, currentPage = 1, delta = 1))
        assertEquals(3, ComicSpreadNavigation.stepTarget(entries, currentPage = 2, delta = 1))
        assertEquals(1, ComicSpreadNavigation.stepTarget(entries, currentPage = 3, delta = -1))
        assertEquals(0, ComicSpreadNavigation.stepTarget(entries, currentPage = 2, delta = -1))
    }

    @Test
    fun stepStopsAtTheEnds() {
        assertNull(ComicSpreadNavigation.stepTarget(entries, currentPage = 0, delta = -1))
        assertNull(ComicSpreadNavigation.stepTarget(entries, currentPage = 6, delta = 1))
        assertNull(ComicSpreadNavigation.stepTarget(entries, currentPage = 42, delta = 1))
    }

    @Test
    fun upcomingArtStaysHiddenUntilReachedOrAllowed() {
        assertTrue(ComicSpreadNavigation.isRevealed(listOf(1, 2), furthestPage = 2, showUpcoming = false))
        assertFalse(ComicSpreadNavigation.isRevealed(listOf(4, 5), furthestPage = 3, showUpcoming = false))
        assertFalse(ComicSpreadNavigation.isRevealed(listOf(3, 4), furthestPage = 3, showUpcoming = false))
        assertTrue(ComicSpreadNavigation.isRevealed(listOf(4, 5), furthestPage = 3, showUpcoming = true))
    }

    @Test
    fun onlyAdjacentSettledTurnsAnimate() {
        assertTrue(ComicSpreadNavigation.shouldAnimate(2, 3, turnInFlight = false, quiet = false))
        assertFalse(ComicSpreadNavigation.shouldAnimate(2, 5, turnInFlight = false, quiet = false))
        assertFalse(ComicSpreadNavigation.shouldAnimate(2, 3, turnInFlight = true, quiet = false))
        assertFalse(ComicSpreadNavigation.shouldAnimate(2, 1, turnInFlight = false, quiet = true))
    }

    @Test
    fun lockedZoomCarriesOnlyToMatchingShapes() {
        val pair = ComicSpreadNavigation.shape(listOf(1, 2), widePages = emptySet())
        val wide = ComicSpreadNavigation.shape(listOf(3), widePages = setOf(3))
        val portrait = ComicSpreadNavigation.shape(listOf(0), widePages = emptySet())
        val locked = ComicLockedZoom(pair, 2f, Offset(10f, 4f))

        assertEquals(locked, ComicSpreadNavigation.lockedZoomFor(locked, ComicSpreadNavigation.shape(listOf(5, 6), emptySet())))
        assertNull(ComicSpreadNavigation.lockedZoomFor(locked, wide))
        assertNull(ComicSpreadNavigation.lockedZoomFor(locked, portrait))
        assertNull(ComicSpreadNavigation.lockedZoomFor(null, pair))
    }

    @Test
    fun pageStackMirrorsForRightToLeft() {
        assertEquals(0f to 1f, ComicSpreadNavigation.stackFractions(0, 5, isRtl = false))
        assertEquals(1f to 0f, ComicSpreadNavigation.stackFractions(0, 5, isRtl = true))
        assertEquals(0.5f to 0.5f, ComicSpreadNavigation.stackFractions(2, 5, isRtl = true))
        assertEquals(0f to 0f, ComicSpreadNavigation.stackFractions(0, 1, isRtl = false))
    }
}
