package com.enve.app.ui.screens.reader

import com.enve.core.data.local.ReaderPageTurnStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTurnLandingTest {
    @Test
    fun pageStepCountsLocationsBetweenTwoFractions() {
        assertEquals(1, ReaderPageStripMath.pageStep(0.10f, 0.12f, 50))
        assertEquals(-1, ReaderPageStripMath.pageStep(0.12f, 0.10f, 50))
        assertEquals(10, ReaderPageStripMath.pageStep(0.1f, 0.3f, 50))
        assertEquals(0, ReaderPageStripMath.pageStep(0.1f, 0.9f, 0))
    }

    @Test
    fun smallJumpsTurnOneLeafAndLongerJumpsFlickAFewSampledLeaves() {
        assertEquals(0, ReaderPageStripMath.flickLeaves(0))
        assertEquals(1, ReaderPageStripMath.flickLeaves(1))
        assertEquals(1, ReaderPageStripMath.flickLeaves(-1))
        assertEquals(2, ReaderPageStripMath.flickLeaves(-2))
        assertEquals(4, ReaderPageStripMath.flickLeaves(10))
        assertEquals(5, ReaderPageStripMath.flickLeaves(400))
    }

    @Test
    fun flightLeavesTravelFromStartToTargetInTurn() {
        assertEquals(0.2f, ReaderPageStripMath.flightLeaf(0.2f, 0.8f, 0, 3, 0f)!!, 0.0001f)
        assertNull(ReaderPageStripMath.flightLeaf(0.2f, 0.8f, 2, 3, 0.1f))
        val late = ReaderPageStripMath.flightLeaf(0.2f, 0.8f, 2, 3, 0.7f)!!
        assertTrue(late in 0.2f..0.8f)
        assertNull(ReaderPageStripMath.flightLeaf(0.2f, 0.8f, 0, 3, 1f))
    }

    @Test
    fun rightToLeftMirrorsStripPositions() {
        assertEquals(0.75f, ReaderPageStripMath.visual(0.25f, rightToLeft = true), 0f)
        assertEquals(0.25f, ReaderPageStripMath.visual(0.25f, rightToLeft = false), 0f)
    }

    @Test
    fun samplerStartsFromTheBooksCurrentTurnStyle() {
        assertEquals(ReaderTurnSample.SCROLL, ReaderTurnSample.of(ReaderPageTurnStyle.CURL, scroll = true))
        assertEquals(ReaderTurnSample.CURL, ReaderTurnSample.of(ReaderPageTurnStyle.CURL, scroll = false))
        assertEquals(ReaderTurnSample.SLIDE, ReaderTurnSample.of(ReaderPageTurnStyle.STANDARD, scroll = false))
    }

    @Test
    fun samplerStaysWithinItsPagesAndCommitsPastAThreshold() {
        assertEquals(1, ReaderTurnSamplerMath.target(0, forward = true, pageCount = 3))
        assertNull(ReaderTurnSamplerMath.target(0, forward = false, pageCount = 3))
        assertNull(ReaderTurnSamplerMath.target(2, forward = true, pageCount = 3))
        assertEquals(0.5f, ReaderTurnSamplerMath.dragProgress(-100f, 200f), 0f)
        assertTrue(ReaderTurnSamplerMath.commits(0.5f))
        assertFalse(ReaderTurnSamplerMath.commits(0.1f))
    }

    @Test
    fun samplerFoldTiltsAndCrossesThePage() {
        assertEquals(200f, ReaderTurnSamplerMath.foldTop(200f, 0f), 0.001f)
        assertTrue(ReaderTurnSamplerMath.foldTop(200f, 0.5f) > ReaderTurnSamplerMath.foldBottom(200f, 0.5f))
        assertEquals(0f, ReaderTurnSamplerMath.foldBottom(200f, 1f), 0.001f)
    }

    @Test
    fun ribbonPullAddsABookmarkOnlyPastTheThreshold() {
        assertFalse(ReaderSilkPull.commits(30f, 48f))
        assertTrue(ReaderSilkPull.commits(48f, 48f))
        assertFalse(ReaderSilkPull.commits(48f, 0f))
        assertEquals(0.5f, ReaderSilkPull.reach(24f, 48f), 0f)
        assertEquals(1f, ReaderSilkPull.reach(96f, 48f), 0f)
    }
}
