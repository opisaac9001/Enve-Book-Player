package com.enve.app.ui.screens

import androidx.compose.ui.geometry.Offset

internal data class ComicSpreadShape(val pageCount: Int, val wide: Boolean)

internal data class ComicLockedZoom(val shape: ComicSpreadShape, val scale: Float, val offset: Offset)

internal object ComicSpreadNavigation {
    fun entryIndexOf(entries: List<List<Int>>, page: Int): Int = entries.indexOfFirst { page in it }

    fun stepTarget(entries: List<List<Int>>, currentPage: Int, delta: Int): Int? {
        val index = entryIndexOf(entries, currentPage)
        if (index < 0) return null
        return entries.getOrNull(index + delta)?.first()
    }

    fun isRevealed(entry: List<Int>, furthestPage: Int, showUpcoming: Boolean): Boolean =
        showUpcoming || entry.isEmpty() || entry.max() <= furthestPage

    fun shouldAnimate(fromEntry: Int, toEntry: Int, turnInFlight: Boolean, quiet: Boolean): Boolean =
        !quiet && !turnInFlight && kotlin.math.abs(toEntry - fromEntry) == 1

    fun shape(entry: List<Int>, widePages: Set<Int>): ComicSpreadShape =
        ComicSpreadShape(entry.size, entry.any { it in widePages })

    fun lockedZoomFor(locked: ComicLockedZoom?, shape: ComicSpreadShape): ComicLockedZoom? =
        locked?.takeIf { it.shape == shape }

    fun stackFractions(entryIndex: Int, entryCount: Int, isRtl: Boolean): Pair<Float, Float> {
        if (entryCount <= 1) return 0f to 0f
        val read = (entryIndex.toFloat() / (entryCount - 1)).coerceIn(0f, 1f)
        return if (isRtl) (1f - read) to read else read to (1f - read)
    }
}
