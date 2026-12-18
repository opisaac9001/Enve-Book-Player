package com.enve.app.data.vocab

import java.text.Normalizer
import java.util.Locale

object ContextualDefinition {
    private val commonWords = """
        a an and are as at be been being but by can could did do does for from had has have he her
        here him his how into its just may more most not noun one only other our out over own she some
        something such than that the their them then there these they this those through under upon
        used verb was were what when where which while who will with would you your countable
        uncountable transitive intransitive usually especially also particular very dans des les une
        aux sur pour est avec elle ils der die das dem den ein eine mit und ist sich auf von del las
        los una por con para como que sus ella
    """.trimIndent().split(Regex("\\s+")).toSet()
    private val word = Regex("\\p{L}{3,}")

    fun excerpt(term: String, sentence: String): String? {
        val spaces = Regex("\\s+")
        val selected = term.trim().replace(spaces, " ")
        val text = sentence.trim().replace(spaces, " ")
        val selectedLength = selected.codePointCount(0, selected.length)
        if (selectedLength !in 1..80 || selected.none(Char::isLetterOrDigit)) return null
        val match = text.indexOf(selected, ignoreCase = true)
        if (match < 0 || text.removeRange(match, match + selected.length).none(Char::isLetterOrDigit)) return null
        val length = text.codePointCount(0, text.length)
        if (length <= 600) return text
        val position = text.codePointCount(0, match)
        val offset = (position - (600 - selectedLength) / 2).coerceIn(0, length - 600)
        val start = text.offsetByCodePoints(0, offset)
        return text.substring(start, text.offsetByCodePoints(start, 600))
    }

    fun suggest(term: String, sentence: String, definition: String?): String? {
        if (definition == null) return null
        val excerpt = excerpt(term, sentence) ?: return null
        val clues = words(excerpt) - words(term) - commonWords
        if (clues.isEmpty()) return null

        val senses = definition.lineSequence().map(String::trim)
            .filter { it.length <= 600 && it.any(Char::isWhitespace) }.distinct().toList()
        if (senses.size < 2) return null

        var best: String? = null
        var bestScore = 0
        for (sense in senses) {
            val score = words(sense).count(clues::contains)
            if (score > bestScore) {
                best = sense
                bestScore = score
            } else if (score == bestScore) {
                best = null
            }
        }
        return best
    }

    private fun words(text: String): Set<String> =
        word.findAll(Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT))
            .map { it.value }.toSet()
}
