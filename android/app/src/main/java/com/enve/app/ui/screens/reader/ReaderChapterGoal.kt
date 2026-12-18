package com.enve.app.ui.screens.reader

import androidx.compose.runtime.saveable.listSaver
import com.enve.app.viewmodel.ChapterMark
import kotlin.math.roundToInt

internal data class ReaderChapterGoal(val title: String, val end: Float) {
    fun reached(fraction: Float): Boolean = fraction >= end - EDGE

    fun pagesLeft(fraction: Float, totalPages: Int): Int? {
        if (totalPages <= 0) return null
        return ((end - fraction).coerceAtLeast(0f) * totalPages).roundToInt()
    }

    fun minutesLeft(fraction: Float, minutesLeftInBook: Int?): Int? {
        val bookLeft = 1f - fraction
        if (minutesLeftInBook == null || bookLeft <= EDGE) return null
        val share = ((end - fraction).coerceAtLeast(0f) / bookLeft).coerceAtMost(1f)
        if (share <= 0f) return 0
        return (minutesLeftInBook * share).roundToInt().coerceAtLeast(1)
    }

    fun estimate(fraction: Float, totalPages: Int, minutesLeftInBook: Int?): String {
        val pages = pagesLeft(fraction, totalPages)?.let { if (it == 1) "1 page" else "$it pages" }
        val minutes = minutesLeft(fraction, minutesLeftInBook)?.let { if (it <= 1) "about a minute" else "about $it min" }
        return listOfNotNull(pages, minutes).joinToString(" · ").ifEmpty { "Almost there" }
    }

    companion object {
        private const val EDGE = 0.0005f

        fun start(fraction: Float, marks: List<ChapterMark>): ReaderChapterGoal? {
            if (marks.isEmpty()) return null
            val title = marks.lastOrNull { it.start <= fraction + EDGE }?.title.orEmpty()
            val end = marks.firstOrNull { it.start > fraction + EDGE }?.start ?: 1f
            return ReaderChapterGoal(title, end)
        }

        val Saver = listSaver<ReaderChapterGoal?, Any>(
            save = { goal -> goal?.let { listOf(it.title, it.end) }.orEmpty() },
            restore = { values -> if (values.size == 2) ReaderChapterGoal(values[0] as String, values[1] as Float) else null },
        )
    }
}
