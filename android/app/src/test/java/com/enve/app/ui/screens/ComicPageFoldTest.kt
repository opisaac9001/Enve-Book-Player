package com.enve.app.ui.screens

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ComicPageFoldTest {
    private val leaf = Rect(100f, 0f, 200f, 160f)
    private val corner = Offset(200f, 160f)

    @Test
    fun spreadTurnFromTheRightRevealsTheNextLeafOnItsBack() {
        val roles = ComicPageFold.roles(fromDisplay = listOf(1, 2), toDisplay = listOf(3, 4), fromRight = true)
        assertTrue(roles.spread)
        assertEquals(listOf(1), roles.stationary)
        assertEquals(listOf(2), roles.front)
        assertEquals(3, roles.back)
        assertEquals(listOf(4), roles.under)
    }

    @Test
    fun rightToLeftSpreadKeepsTheRightFacingPageStill() {
        val roles = ComicPageFold.roles(fromDisplay = listOf(2, 1), toDisplay = listOf(4, 3), fromRight = false)
        assertEquals(listOf(1), roles.stationary)
        assertEquals(listOf(2), roles.front)
        assertEquals(3, roles.back)
        assertEquals(listOf(4), roles.under)
    }

    @Test
    fun singleLeafTurnUsesAPlainBack() {
        val roles = ComicPageFold.roles(fromDisplay = listOf(0), toDisplay = listOf(1, 2), fromRight = true)
        assertFalse(roles.spread)
        assertTrue(roles.stationary.isEmpty())
        assertNull(roles.back)
        assertEquals(listOf(1, 2), roles.under)
    }

    @Test
    fun untouchedCornerHasNoFold() {
        assertNull(ComicPageFold.fold(leaf, corner, corner))
    }

    @Test
    fun foldSplitsTheLeafAndMirrorsTheFlapOverTheCrease() {
        val finger = Offset(160f, 160f)
        val fold = ComicPageFold.fold(leaf, corner, finger)!!
        assertEquals(Offset(180f, 160f), fold.crease)
        assertEquals(Offset(1f, 0f), fold.normal)
        assertEquals(100f * 160f, area(fold.front) + area(fold.revealed), 0.01f)
        assertEquals(area(fold.revealed), area(fold.back), 0.01f)
        assertTrue(fold.back.all { it.x in 160f..180f })
        assertTrue(fold.front.all { it.x <= 180f })
    }

    @Test
    fun fullyTurnedLeafDrawsItsBackPageUntransformed() {
        val matrix = ComicPageFold.backTransform(spineX = 100f, crease = Offset(100f, 160f), normal = Offset(1f, 0f))
        val point = Offset(42f, 17f)
        assertClose(point, matrix.map(point))
    }

    @Test
    fun backTransformLandsTheFacingSlotOnTheFlap() {
        val crease = Offset(180f, 160f)
        val normal = Offset(1f, 0f)
        val matrix = ComicPageFold.backTransform(spineX = 100f, crease = crease, normal = normal)
        val leafPoint = Offset(190f, 40f)
        val facingPoint = Offset(2f * 100f - leafPoint.x, leafPoint.y)
        assertClose(ComicPageFold.reflect(leafPoint, crease, normal), matrix.map(facingPoint))
    }

    @Test
    fun fingerStaysAttachedToTheSpine() {
        val hinge = Offset(100f, 160f)
        val clamped = ComicPageFold.clampFinger(Offset(-500f, 160f), hinge, Offset(100f, 0f), reach = 100f, diagonal = 188.68f)
        assertEquals(100f, (clamped - hinge).getDistance(), 0.01f)
    }

    @Test
    fun progressFollowsTravelTowardTheMirroredCorner() {
        assertEquals(0f, ComicPageFold.progress(corner, 200f, 100f, fromRight = true), 0f)
        assertEquals(0.5f, ComicPageFold.progress(Offset(100f, 160f), 200f, 100f, fromRight = true), 0.0001f)
        assertEquals(1f, ComicPageFold.progress(Offset(0f, 160f), 200f, 100f, fromRight = true), 0.0001f)
        assertEquals(0.25f, ComicPageFold.progress(Offset(50f, 0f), 0f, 100f, fromRight = false), 0.0001f)
    }

    @Test
    fun spreadPagesHugTheSpine() {
        val bounds = ComicTurnLayout.entryBounds(listOf(Size(50f, 100f), Size(50f, 100f)), Size(400f, 200f), ContentScale.Fit)
        assertEquals(200f, bounds[0].second.right, 0.5f)
        assertEquals(200f, bounds[1].second.left, 0.5f)
        assertEquals(Rect(0f, 0f, 200f, 200f), bounds[0].first)
    }

    private fun area(points: List<Offset>): Float {
        var sum = 0f
        points.indices.forEach { i ->
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2f
    }

    private fun assertClose(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, 0.01f)
        assertEquals(expected.y, actual.y, 0.01f)
    }
}
