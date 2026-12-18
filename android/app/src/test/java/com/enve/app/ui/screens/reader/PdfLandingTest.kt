package com.enve.app.ui.screens.reader

import com.enve.core.reader.PdfReadingLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfLandingTest {
    private val single = PdfReadingLayout()
    private val spreads = PdfReadingLayout(twoPageView = true, showCoverSeparately = true)

    @Test
    fun samePageLandsDirectly() {
        assertEquals(PdfLanding.Direct, PdfLandingPlanner.plan(4, 4, single, 100, PdfMotion.FULL))
        assertEquals(PdfLanding.Direct, PdfLandingPlanner.plan(3, 4, spreads, 100, PdfMotion.FULL))
    }

    @Test
    fun neighbouringSpreadTurnsOnce() {
        assertEquals(PdfLanding.Turn(true), PdfLandingPlanner.plan(4, 5, single, 100, PdfMotion.FULL))
        assertEquals(PdfLanding.Turn(false), PdfLandingPlanner.plan(4, 3, single, 100, PdfMotion.FULL))
        assertEquals(PdfLanding.Turn(true), PdfLandingPlanner.plan(1, 4, spreads, 100, PdfMotion.FULL))
    }

    @Test
    fun longJumpSamplesAtMostFiveLeavesInTravelOrder() {
        val landing = PdfLandingPlanner.plan(0, 90, single, 100, PdfMotion.FULL) as PdfLanding.Flick
        assertTrue(landing.forward)
        assertEquals(PdfLandingPlanner.MAX_LEAVES, landing.leaves.size)
        assertEquals(1, landing.leaves.first())
        assertEquals(89, landing.leaves.last())
        assertEquals(landing.leaves.sorted(), landing.leaves)
    }

    @Test
    fun backwardJumpSamplesDescendingLeaves() {
        val landing = PdfLandingPlanner.plan(50, 40, single, 100, PdfMotion.FULL) as PdfLanding.Flick
        assertFalse(landing.forward)
        assertEquals(49, landing.leaves.first())
        assertEquals(41, landing.leaves.last())
        assertEquals(landing.leaves.sortedDescending(), landing.leaves)
    }

    @Test
    fun shortGapUsesFewerLeaves() {
        val landing = PdfLandingPlanner.plan(10, 13, single, 100, PdfMotion.FULL) as PdfLanding.Flick
        assertEquals(listOf(11, 12), landing.leaves)
    }

    @Test
    fun reducedMotionAndEinkCutDirectly() {
        assertEquals(PdfLanding.Direct, PdfLandingPlanner.plan(0, 90, single, 100, PdfMotion.REDUCED))
        assertEquals(PdfLanding.Direct, PdfLandingPlanner.plan(0, 1, single, 100, PdfMotion.NONE))
    }

    @Test
    fun pacerFlagsRapidTurnsUntilTheReaderPauses() {
        val pacer = PdfTurnPacer(windowMs = 300)
        assertTrue(pacer.calm(1_000))
        assertFalse(pacer.calm(1_200))
        assertFalse(pacer.calm(1_450))
        assertTrue(pacer.calm(1_800))
    }
}
