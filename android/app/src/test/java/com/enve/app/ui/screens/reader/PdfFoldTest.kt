package com.enve.app.ui.screens.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfFoldTest {
    private val leaf = PdfFoldLeaf(Rect(100f, 0f, 300f, 400f), freeOnRight = true)
    private val mirroredLeaf = PdfFoldLeaf(Rect(100f, 0f, 300f, 400f), freeOnRight = false)

    private fun assertNear(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, 0.01f)
        assertEquals(expected.y, actual.y, 0.01f)
    }

    @Test
    fun grabsTheCornerNearestTheTouch() {
        assertEquals(Offset(300f, 400f), leaf.corner(350f))
        assertEquals(Offset(300f, 0f), leaf.corner(20f))
        assertEquals(Offset(100f, 400f), mirroredLeaf.corner(390f))
    }

    @Test
    fun onlyTheFreeEdgeStartsAFold() {
        assertTrue(PdfFold.grabsFreeEdge(leaf, Offset(290f, 200f)))
        assertFalse(PdfFold.grabsFreeEdge(leaf, Offset(150f, 200f)))
        assertTrue(PdfFold.grabsFreeEdge(mirroredLeaf, Offset(110f, 200f)))
    }

    @Test
    fun restingTouchHasNoFold() {
        assertNull(PdfFold.frame(leaf, Offset(300f, 400f), Offset(300f, 400f)))
    }

    @Test
    fun cornerFoldsOntoTheFinger() {
        val corner = Offset(300f, 400f)
        val touch = Offset(220f, 330f)
        val frame = PdfFold.frame(leaf, corner, touch)!!
        assertTrue(frame.flap.size >= 3)
        assertTrue(frame.back.any { (it - touch).getDistance() < 0.01f })
        assertNear(touch, PdfFold.reflect(corner, frame.origin, frame.normal))
    }

    @Test
    fun progressRunsFromFlatToTurned() {
        val corner = Offset(300f, 400f)
        assertEquals(0f, PdfFold.progress(leaf, corner, corner), 0.001f)
        assertEquals(0.5f, PdfFold.progress(leaf, corner, Offset(100f, 400f)), 0.001f)
        assertEquals(1f, PdfFold.progress(leaf, corner, leaf.turned(corner)), 0.001f)
        assertEquals(Offset(-100f, 400f), leaf.turned(corner))
    }

    @Test
    fun touchStaysWithinReachOfTheSpine() {
        val corner = Offset(300f, 400f)
        val constrained = PdfFold.constrain(leaf, corner, Offset(100f, -400f))
        assertEquals(200f, (constrained - Offset(100f, 400f)).getDistance(), 0.01f)
    }

    @Test
    fun releaseUsesPositionAndVelocity() {
        assertTrue(PdfFold.shouldComplete(0.6f, 0f, freeOnRight = true))
        assertFalse(PdfFold.shouldComplete(0.3f, 0f, freeOnRight = true))
        assertTrue(PdfFold.shouldComplete(0.1f, -2_000f, freeOnRight = true))
        assertFalse(PdfFold.shouldComplete(0.9f, 2_000f, freeOnRight = true))
        assertTrue(PdfFold.shouldComplete(0.1f, 2_000f, freeOnRight = false))
    }

    @Test
    fun fullyTurnedLeafShowsTheNextLeafUnmirrored() {
        val corner = Offset(300f, 400f)
        val frame = PdfFold.frame(leaf, corner, leaf.turned(corner))!!
        val matrix = PdfFold.backMatrix(leaf.hingeX, frame.origin, frame.normal)
        assertNear(Offset(40f, 120f), PdfFold.apply(matrix, Offset(40f, 120f)))
    }

    @Test
    fun backOfAPartialFoldIsARotationNotAMirror() {
        val corner = Offset(300f, 400f)
        val frame = PdfFold.frame(leaf, corner, Offset(200f, 300f))!!
        val m = PdfFold.backMatrix(leaf.hingeX, frame.origin, frame.normal)
        assertEquals(1f, m[0] * m[4] - m[1] * m[3], 0.001f)
    }
}
