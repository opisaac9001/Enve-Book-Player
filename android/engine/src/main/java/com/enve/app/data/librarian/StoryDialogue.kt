package com.enve.app.data.librarian

internal object StoryDialogue {
    private val pronoun = Regex("""(?i)\b(he|she|him|her|they|them|their|his)\b""")
    private val preface = Regex("""(?i)^(?:(?:so|and|but|then|wait|okay|ok)[, ]+)+""")
    private val eventLead = Regex("""(?i)^(?:where|when|how|why|what) """)
    private val auxiliary = Regex("""(?i)^(?:did|does|do|is|are|was|were|can|could|would|will|has|have|had) .+""")
    private val short = Regex("""(?i)^(why|how)(?: (?:was that|so|did (?:he|she|they) do that))?[.?! ]*$""")
    private val follow = Regex("""(?i)^(?:who|what|where|when|why|how|did|does|do|is|are|can|was|were|tell me)\b""")
    private val subject = Regex("""(?i)^(?:who (?:or what )?(?:is|was)|tell me about|what do we know about) (.+?)[.?! ]*$""")

    data class Turn(val question: String, val clarification: String? = null)

    fun resolve(input: String, history: List<LibrarianMessage>, scope: BookIntelligenceScope): Turn {
        val fresh = Turn(input)
        val question = input.replaceFirst(preface, "")
        if (!follow.containsMatchIn(question) || !pronoun.containsMatchIn(question) && !short.matches(question)) return fresh
        val prior = history.takeLast(2)
        if (prior.size != 2 || prior.any { it.scope != scope } || prior.first().role != LibrarianMessageRole.USER ||
            prior.last().role != LibrarianMessageRole.ASSISTANT || prior.last().citations.isEmpty()) return fresh
        val previous = if (history.size > 2 && pronoun.containsMatchIn(prior.first().text)) {
            resolve(prior.first().text, history.takeLast(8).dropLast(2), scope).question
        } else prior.first().text.replaceFirst(preface, "")
        val evidence = prior.last().citations.joinToString(" ") { it.excerpt }
        val candidates = StoryNames.scan(previous).map { it.text }.ifEmpty {
            listOfNotNull(subject.matchEntire(previous)?.groupValues?.get(1))
        }.distinct().filter { name -> name.split(' ').any { it.length > 2 && containsWord(evidence, it) } }
        if (candidates.isEmpty()) return fresh
        if (short.matches(question)) {
            val event = previous.trimEnd('?','.','!').replaceFirst(eventLead, "")
            if (subject.matches(previous)) return Turn(question, "What would you like to know about " + candidates.joinToString(" and ") + "?")
            if (!auxiliary.matches(event)) return fresh
            val prompt = short.matchEntire(question)!!.groupValues[1].replaceFirstChar { it.uppercase() }
            return Turn("$prompt ${event.replaceFirstChar { it.lowercase() }}?")
        }
        val token = pronoun.find(question) ?: return fresh
        val word = token.value.lowercase()
        val available = candidates.filterNot { name -> containsWord(question, name.substringBefore(' ')) }
        if (available.isEmpty()) return fresh
        val plural = word in setOf("they", "them", "their")
        if (!plural && available.size > 1) return Turn(question, "Do you mean " + available.joinToString(" or ") + "?")
        val possessive = word in setOf("their", "his") || word == "her" && question.drop(token.range.last + 1).trimStart().firstOrNull()?.isLetter() == true
        val topic = available.joinToString(" and ") + if (possessive) "’s" else ""
        return Turn(question.replaceRange(token.range, topic))
    }

    private fun containsWord(text: String, word: String): Boolean =
        Regex("""(?i)\b${Regex.escape(word)}\b""").containsMatchIn(text)
}
