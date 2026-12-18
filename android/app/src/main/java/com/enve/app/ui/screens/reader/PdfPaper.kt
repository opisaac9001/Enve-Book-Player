package com.enve.app.ui.screens.reader

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class PdfDepth(val strength: Float, val pagesBefore: Int, val pagesAfter: Int, val rightToLeft: Boolean)

internal object PdfPaperDepth {
    private const val DARK = 0.15f
    private const val LIGHT = 0.75f
    private const val DARK_FLOOR = 0.25f
    private const val FULL_STACK_PAGES = 400

    fun strength(meanLuminance: Float, highContrast: Boolean, flat: Boolean): Float {
        if (highContrast || flat) return 0f
        val lightness = ((meanLuminance - DARK) / (LIGHT - DARK)).coerceIn(0f, 1f)
        return DARK_FLOOR + (1f - DARK_FLOOR) * lightness
    }

    fun stackFraction(remainingPages: Int): Float {
        if (remainingPages <= 0) return 0f
        return (ln(1f + remainingPages) / ln(1f + FULL_STACK_PAGES)).coerceIn(0.15f, 1f)
    }

    fun meanLuminance(pixels: IntArray): Float {
        if (pixels.isEmpty()) return 1f
        return pixels.sumOf { luminance(it).toDouble() }.toFloat() / pixels.size / 255f
    }

    fun luminance(argb: Int): Int {
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }
}

internal data class PdfInkBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal object PdfScanCleanup {
    const val INK_THRESHOLD = 150
    const val MAX_SKEW_DEGREES = 5f
    private const val SKEW_STEP_DEGREES = 0.25f
    private const val MARGIN_FRACTION = 0.015f
    private const val NOISE_FRACTION = 0.004f

    fun inkBounds(luminance: IntArray, width: Int, height: Int): PdfInkBounds? {
        val rowInk = IntArray(height)
        val columnInk = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (luminance[y * width + x] < INK_THRESHOLD) {
                    rowInk[y]++
                    columnInk[x]++
                }
            }
        }
        val rowMinimum = (width * NOISE_FRACTION).roundToInt().coerceAtLeast(1)
        val columnMinimum = (height * NOISE_FRACTION).roundToInt().coerceAtLeast(1)
        val top = rowInk.indexOfFirst { it >= rowMinimum }
        if (top < 0) return null
        val bottom = rowInk.indexOfLast { it >= rowMinimum }
        val left = columnInk.indexOfFirst { it >= columnMinimum }
        val right = columnInk.indexOfLast { it >= columnMinimum }
        if (left < 0) return null
        val padX = (width * MARGIN_FRACTION).roundToInt()
        val padY = (height * MARGIN_FRACTION).roundToInt()
        return PdfInkBounds(
            (left - padX).coerceAtLeast(0),
            (top - padY).coerceAtLeast(0),
            (right + padX).coerceAtMost(width - 1),
            (bottom + padY).coerceAtMost(height - 1),
        )
    }

    fun skewDegrees(luminance: IntArray, width: Int, height: Int): Float {
        val ink = ArrayList<Long>()
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (luminance[y * width + x] < INK_THRESHOLD) ink += (x.toLong() shl 32) or y.toLong()
            }
        }
        if (ink.size < 32) return 0f
        val centerX = width / 2f
        val centerY = height / 2f
        val bins = IntArray(height * 2 + 1)
        var best = 0f
        var bestScore = Long.MIN_VALUE
        var degrees = -MAX_SKEW_DEGREES
        while (degrees <= MAX_SKEW_DEGREES + 1e-4f) {
            val radians = degrees * PI.toFloat() / 180f
            val s = sin(radians)
            val c = cos(radians)
            bins.fill(0)
            ink.forEach { packed ->
                val x = (packed ushr 32).toInt() - centerX
                val y = (packed and 0xFFFFFFFFL).toInt() - centerY
                val row = (y * c - x * s + height).roundToInt()
                if (row in bins.indices) bins[row]++
            }
            val score = bins.sumOf { it.toLong() * it }
            if (score > bestScore || (score == bestScore && abs(degrees) < abs(best))) {
                bestScore = score
                best = degrees
            }
            degrees += SKEW_STEP_DEGREES
        }
        return best
    }
}
