package com.enve.app.ui.screens.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.tan

class PdfPaperTest {
    @Test
    fun depthIsRemovedForHighContrastAndFlatPages() {
        assertEquals(0f, PdfPaperDepth.strength(0.95f, highContrast = true, flat = false), 0f)
        assertEquals(0f, PdfPaperDepth.strength(0.95f, highContrast = false, flat = true), 0f)
        assertEquals(1f, PdfPaperDepth.strength(0.95f, highContrast = false, flat = false), 0.001f)
    }

    @Test
    fun darkPagesGetLighterShading() {
        val dark = PdfPaperDepth.strength(0.05f, highContrast = false, flat = false)
        val light = PdfPaperDepth.strength(0.9f, highContrast = false, flat = false)
        assertTrue(dark in 0.01f..0.5f)
        assertTrue(dark < light)
    }

    @Test
    fun stackGrowsWithRemainingPages() {
        assertEquals(0f, PdfPaperDepth.stackFraction(0), 0f)
        assertTrue(PdfPaperDepth.stackFraction(5) < PdfPaperDepth.stackFraction(200))
        assertEquals(1f, PdfPaperDepth.stackFraction(10_000), 0f)
    }

    @Test
    fun meanLuminanceReadsArgb() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        assertEquals(0.5f, PdfPaperDepth.meanLuminance(intArrayOf(white, black)), 0.01f)
    }

    @Test
    fun inkBoundsTrimMarginsWithPadding() {
        val width = 200
        val height = 300
        val pixels = IntArray(width * height) { 255 }
        for (y in 60 until 240) for (x in 40 until 160) pixels[y * width + x] = 0
        val bounds = PdfScanCleanup.inkBounds(pixels, width, height)
        assertNotNull(bounds)
        bounds!!
        assertTrue(bounds.left in 35..40)
        assertTrue(bounds.right in 159..165)
        assertTrue(bounds.top in 54..60)
        assertTrue(bounds.bottom in 239..245)
    }

    @Test
    fun blankPageHasNoInk() {
        assertNull(PdfScanCleanup.inkBounds(IntArray(100) { 250 }, 10, 10))
    }

    @Test
    fun detectsSkewOfSlopedTextLines() {
        val width = 300
        val height = 300
        val pixels = IntArray(width * height) { 255 }
        val slope = tan(2.0 * PI / 180.0)
        for (row in 30 until 270 step 18) {
            for (x in 20 until 280) {
                val y = (row + x * slope).roundToInt()
                if (y in 0 until height) pixels[y * width + x] = 0
            }
        }
        assertEquals(2f, PdfScanCleanup.skewDegrees(pixels, width, height), 0.3f)
    }

    @Test
    fun straightTextReportsNoSkew() {
        val width = 200
        val height = 200
        val pixels = IntArray(width * height) { 255 }
        for (row in 20 until 180 step 15) for (x in 10 until 190) pixels[row * width + x] = 0
        assertEquals(0f, PdfScanCleanup.skewDegrees(pixels, width, height), 0.01f)
    }
}
