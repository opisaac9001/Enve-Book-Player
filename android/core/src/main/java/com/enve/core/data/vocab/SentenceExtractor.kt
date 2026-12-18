package com.enve.core.data.vocab

import java.text.BreakIterator

object SentenceExtractor {

    private val missingSentenceSpace = Regex("""(?<=\p{Ll}[.!?])(?=\p{Lu})""")

    fun enclosingSentence(before: String, word: String, after: String): String {
        val combined = missingSentenceSpace.replace(before + word + after, " ")
        val trimmed = combined.trim()
        if (trimmed.isEmpty()) return word.trim()

        val prefix = missingSentenceSpace.replace(before + word, " ")
        val mid = prefix.length - (word.length + 1) / 2

        val it = BreakIterator.getSentenceInstance()
        it.setText(combined)
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            if (mid in start until end) {
                val sentence = combined.substring(start, end).trim()
                return sentence.ifEmpty { trimmed }
            }
            start = end
            end = it.next()
        }
        return trimmed
    }
}
