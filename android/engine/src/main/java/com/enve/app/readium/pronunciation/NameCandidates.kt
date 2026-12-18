package com.enve.app.readium.pronunciation

import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.content

data class NameCandidate(val written: String, val count: Int, val example: String)

private const val MIN_NAME_COUNT = 3
private const val MAX_NAME_CANDIDATES = 40
private const val EXAMPLE_LENGTH = 160
private const val MAX_TRACKED_WORDS = 50_000
private val TOKEN = Regex("[\\p{L}\\p{M}](?:[\\p{L}\\p{M}'’-]*[\\p{L}\\p{M}])?")
private val POSSESSIVE = Regex("['’]s$")
private const val SENTENCE_OPENERS = ".!?\"“”'‘’—–:;(["
private val COMMON = setOf(
    "i", "mr", "mrs", "ms", "dr", "sir", "madam", "lady", "lord", "miss", "god", "chapter", "part", "book",
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
    "ok", "okay", "tv",
)

class NameCandidateCollector {
    private class Tally(var count: Int = 0, var midSentence: Boolean = false, var example: String = "")

    private val tallies = HashMap<String, Tally>()
    private val lowercase = HashSet<String>()

    fun add(paragraph: String) {
        for (match in TOKEN.findAll(paragraph)) {
            val word = match.value.replace(POSSESSIVE, "")
            if (word.isEmpty()) continue
            val folded = word.lowercase(Locale.ROOT)
            if (!word.first().isUpperCase()) {
                lowercase += folded
                continue
            }
            if (word.length < 3 || (word.all { !it.isLetter() || it.isUpperCase() } && word.length > 5)) continue
            val tally = tallies[word] ?: if (tallies.size < MAX_TRACKED_WORDS) Tally().also { tallies[word] = it } else continue
            tally.count++
            if (!paragraph.opensSentenceAt(match.range.first)) {
                tally.midSentence = true
                if (tally.example.isEmpty()) tally.example = paragraph.excerptAround(match.range.first)
            }
        }
    }

    fun candidates(known: Collection<String> = emptyList()): List<NameCandidate> {
        val excluded = known.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        return tallies.entries.asSequence()
            .filter { (word, tally) ->
                val folded = word.lowercase(Locale.ROOT)
                tally.count >= MIN_NAME_COUNT && tally.midSentence &&
                    folded !in lowercase && folded !in COMMON && folded !in excluded
            }
            .sortedWith(compareByDescending<Map.Entry<String, Tally>> { it.value.count }.thenBy { it.key })
            .take(MAX_NAME_CANDIDATES)
            .map { (word, tally) -> NameCandidate(word, tally.count, tally.example) }
            .toList()
    }
}

@OptIn(ExperimentalReadiumApi::class)
suspend fun Publication.likelyNames(known: Collection<String>): List<NameCandidate> {
    val collector = NameCandidateCollector()
    val iterator = content()?.iterator() ?: return emptyList()
    while (iterator.hasNext()) {
        currentCoroutineContext().ensureActive()
        (iterator.next() as? Content.TextElement)?.text?.let(collector::add)
    }
    return collector.candidates(known)
}

private fun String.opensSentenceAt(start: Int): Boolean {
    var i = start - 1
    while (i >= 0 && this[i].isWhitespace()) i--
    return i < 0 || this[i] in SENTENCE_OPENERS
}

private fun String.excerptAround(start: Int): String {
    val from = (lastIndexOfAny(charArrayOf('.', '!', '?'), start) + 1).coerceAtLeast(start - EXAMPLE_LENGTH / 2)
    val sentenceEnd = indexOfAny(charArrayOf('.', '!', '?'), start).let { if (it < 0) length else it + 1 }
    val to = sentenceEnd.coerceAtMost(from + EXAMPLE_LENGTH).coerceAtMost(length)
    return substring(from.coerceAtLeast(0), to).trim()
}
