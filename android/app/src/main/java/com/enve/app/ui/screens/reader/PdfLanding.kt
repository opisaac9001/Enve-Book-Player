package com.enve.app.ui.screens.reader

import com.enve.core.reader.PdfReadingLayout

internal enum class PdfMotion { FULL, REDUCED, NONE }

internal sealed interface PdfLanding {
    data object Direct : PdfLanding
    data class Turn(val forward: Boolean) : PdfLanding
    data class Flick(val forward: Boolean, val leaves: List<Int>) : PdfLanding
}

internal object PdfLandingPlanner {
    const val MAX_LEAVES = 5

    fun plan(from: Int, target: Int, layout: PdfReadingLayout, pageCount: Int, motion: PdfMotion): PdfLanding {
        if (pageCount <= 0) return PdfLanding.Direct
        val current = layout.spreadContaining(from, pageCount)
        val destination = layout.spreadContaining(target, pageCount)
        if (current == destination || motion != PdfMotion.FULL) return PdfLanding.Direct
        val forward = destination.first > current.first
        val neighbour = if (forward) layout.nextSpread(current, pageCount) else layout.previousSpread(current, pageCount)
        if (neighbour == destination) return PdfLanding.Turn(forward)
        val start = if (forward) current.last + 1 else current.first - 1
        val end = if (forward) destination.first - 1 else destination.last + 1
        val step = if (forward) 1 else -1
        val count = (end - start) * step + 1
        if (count <= 0) return PdfLanding.Turn(forward)
        val leaves = minOf(MAX_LEAVES, count)
        val sampled = if (leaves == 1) {
            listOf(start)
        } else {
            (0 until leaves).map { start + step * ((it.toLong() * (count - 1) / (leaves - 1)).toInt()) }.distinct()
        }
        return PdfLanding.Flick(forward, sampled)
    }
}

internal class PdfTurnPacer(private val windowMs: Long = RAPID_WINDOW_MS) {
    private var lastAt: Long? = null

    fun calm(now: Long): Boolean {
        val previous = lastAt
        lastAt = now
        return previous == null || now - previous >= windowMs
    }

    companion object {
        const val RAPID_WINDOW_MS = 350L
    }
}
