package com.enve.app.ui.screens.reader

import com.enve.core.data.model.Book
import com.enve.core.data.model.Chapter
import java.util.Locale
import kotlin.math.roundToLong

data class LinkedHandoffPreview(
    val positionMs: Long,
    val chapter: String,
    val passage: String,
    val chapterStart: Boolean,
)

object LinkedAudioHandoff {
    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
    private val SPACES = Regex("\\s+")
    private val CHAPTER_MARKERS = setOf("chapter", "ch", "chap")
    private val SPELLED = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
    )
    private val ROMAN = mapOf('i' to 1, 'v' to 5, 'x' to 10, 'l' to 50, 'c' to 100)

    fun passage(seekSeconds: Double, passage: String, chapters: List<Chapter>): LinkedHandoffPreview {
        val positionMs = (seekSeconds * 1000).roundToLong().coerceAtLeast(0L)
        return LinkedHandoffPreview(positionMs, chapterAt(positionMs, chapters), passage.trim().replace(SPACES, " "), chapterStart = false)
    }

    fun chapterStart(ebookChapter: String, chapters: List<Chapter>): LinkedHandoffPreview? =
        matchingChapter(ebookChapter, chapters)?.let {
            LinkedHandoffPreview(it.startTime.coerceAtLeast(0L) * 1000, it.title.trim(), "", chapterStart = true)
        }

    fun chapterAt(positionMs: Long, chapters: List<Chapter>): String =
        chapters.lastOrNull { it.startTime * 1000 <= positionMs }?.title?.trim().orEmpty()

    fun matchingChapter(title: String, chapters: List<Chapter>): Chapter? {
        val target = Heading.of(title) ?: return null
        val headed = chapters.mapNotNull { chapter -> Heading.of(chapter.title)?.let { chapter to it } }
        val named = headed.filter { (_, heading) -> target.sameName(heading) }
        if (named.size == 1) return named.single().first
        if (named.size > 1) return null
        return headed.filter { (_, heading) -> target.sameNumber(heading) }.minByOrNull { it.first.startTime }?.first
    }

    fun timestamp(ms: Long, seconds: Boolean = true): String {
        val total = ms.coerceAtLeast(0L) / 1000
        if (!seconds) return Book.formatDuration(total)
        val hours = total / 3600
        val minutes = total % 3600 / 60
        val secs = total % 60
        return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs)
        else String.format(Locale.ROOT, "%d:%02d", minutes, secs)
    }

    private class Heading(val words: List<String>, val number: Int?, val name: String) {
        fun sameName(other: Heading): Boolean =
            words == other.words || (name.isNotEmpty() && name == other.name && (number == null || other.number == null || number == other.number))

        fun sameNumber(other: Heading): Boolean =
            number != null && number == other.number && (name.isEmpty() || other.name.isEmpty())

        companion object {
            fun of(title: String): Heading? {
                val words = title.lowercase(Locale.ROOT).split(SEPARATORS).filter(String::isNotEmpty)
                if (words.isEmpty()) return null
                val marked = words.first() in CHAPTER_MARKERS
                val rest = if (marked) words.drop(1) else words
                val number = rest.firstOrNull()?.let { numberOf(it, marked) }
                val name = (if (number != null) rest.drop(1) else rest).joinToString(" ")
                return Heading(words, number, name)
            }

            private fun numberOf(word: String, marked: Boolean): Int? =
                word.toIntOrNull()
                    ?: if (marked) SPELLED.indexOf(word).takeIf { it >= 0 } ?: romanOf(word) else null

            private fun romanOf(word: String): Int? {
                if (word.any { it !in ROMAN }) return null
                var total = 0
                word.forEachIndexed { index, c ->
                    val value = ROMAN.getValue(c)
                    val next = word.getOrNull(index + 1)?.let(ROMAN::getValue) ?: 0
                    total += if (value < next) -value else value
                }
                return total.takeIf { it > 0 }
            }
        }
    }
}
