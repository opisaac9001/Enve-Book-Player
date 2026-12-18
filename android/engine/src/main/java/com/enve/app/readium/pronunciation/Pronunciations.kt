package com.enve.app.readium.pronunciation

import java.util.UUID
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlinx.serialization.Serializable

const val PRONUNCIATION_RULE_LIMIT = 250
const val PRONUNCIATION_TEXT_LIMIT = 120
private const val MAX_BOOKS = 2_000
private const val WORD = "[\\p{L}\\p{M}\\p{N}_]"
private val WORD_START = Regex("^$WORD")
private val WORD_END = Regex("$WORD$")
private val RULE_ID = Regex("[A-Za-z0-9_-]{1,100}")

class PronunciationException(message: String) : Exception(message)

enum class PronunciationScope { BOOK, SHARED }

@Serializable
data class PronunciationRule(
    val id: String = UUID.randomUUID().toString(),
    val written: String,
    val spoken: String,
    val matchCase: Boolean = true,
)

@Serializable
data class BookPronunciations(
    val enabled: Boolean = true,
    val disabled: Set<String> = emptySet(),
    val rules: List<PronunciationRule> = emptyList(),
)

@Serializable
data class PronunciationDictionary(
    val shared: List<PronunciationRule> = emptyList(),
    val books: Map<String, BookPronunciations> = emptyMap(),
) {
    fun book(key: String): BookPronunciations = books[key] ?: BookPronunciations()

    fun rules(key: String, scope: PronunciationScope): List<PronunciationRule> =
        if (scope == PronunciationScope.SHARED) shared else book(key).rules

    fun activeRules(key: String): List<PronunciationRule> {
        val book = book(key)
        if (!book.enabled) return emptyList()
        val enabled = listOf(shared, book.rules).flatMap { list ->
            list.filter { it.id !in book.disabled }.sortedBy { it.matchCase }
        }
        val exact = HashMap<String, PronunciationRule>()
        enabled.filter { it.matchCase }.forEach { exact[it.written] = it }
        val folded = enabled.filterNot { it.matchCase }
        return enabled.filter { rule ->
            when {
                !rule.matchCase -> true
                exact[rule.written] !== rule -> false
                rule.written != rule.spoken -> true
                else -> folded.any { it.written.equals(rule.written, ignoreCase = true) }
            }
        }
    }

    fun saveRule(key: String, scope: PronunciationScope, rule: PronunciationRule): PronunciationDictionary {
        val written = rule.written.trim()
        val spoken = rule.spoken.trim()
        if (written.isEmpty() || spoken.isEmpty()) throw PronunciationException("Enter both the written and spoken forms.")
        if (written.length > PRONUNCIATION_TEXT_LIMIT || spoken.length > PRONUNCIATION_TEXT_LIMIT) {
            throw PronunciationException("Use at most $PRONUNCIATION_TEXT_LIMIT characters.")
        }
        if ((written + spoken).any(Char::isISOControl)) throw PronunciationException("Remove line breaks and control characters.")
        val updated = rule.copy(written = written, spoken = spoken)
        val list = rules(key, scope)
        if (list.hasSpelling(updated)) throw PronunciationException("This list already has that spelling. Edit its rule instead.")
        val index = list.indexOfFirst { it.id == updated.id }
        if (index < 0 && list.size >= PRONUNCIATION_RULE_LIMIT) {
            throw PronunciationException("This list can hold $PRONUNCIATION_RULE_LIMIT rules.")
        }
        val next = if (index >= 0) list.toMutableList().apply { set(index, updated) } else listOf(updated) + list
        return withRules(key, scope, next)
    }

    fun deleteRule(key: String, scope: PronunciationScope, id: String): PronunciationDictionary {
        val remaining = withRules(key, scope, rules(key, scope).filterNot { it.id == id })
        return remaining.copy(books = remaining.books.mapValues { (_, book) -> book.copy(disabled = book.disabled - id) })
    }

    fun setBookEnabled(key: String, enabled: Boolean): PronunciationDictionary =
        withBook(key, book(key).copy(enabled = enabled))

    fun setRuleEnabled(key: String, id: String, enabled: Boolean): PronunciationDictionary {
        val book = book(key)
        return withBook(key, book.copy(disabled = if (enabled) book.disabled - id else book.disabled + id))
    }

    fun sanitized(): PronunciationDictionary {
        val cleanShared = shared.cleanRules()
        val sharedIds = cleanShared.mapTo(HashSet()) { it.id }
        return PronunciationDictionary(
            shared = cleanShared,
            books = books.entries.take(MAX_BOOKS).associate { (key, book) ->
                val rules = book.rules.cleanRules().filterNot { it.id in sharedIds }
                val ids = sharedIds + rules.map { it.id }
                key to book.copy(disabled = book.disabled.filterTo(HashSet()) { it in ids }, rules = rules)
            },
        )
    }

    private fun withRules(key: String, scope: PronunciationScope, rules: List<PronunciationRule>): PronunciationDictionary =
        if (scope == PronunciationScope.SHARED) copy(shared = rules) else withBook(key, book(key).copy(rules = rules))

    private fun withBook(key: String, book: BookPronunciations): PronunciationDictionary =
        copy(books = books + (key to book))
}

internal fun List<PronunciationRule>.hasSpelling(rule: PronunciationRule): Boolean = any { other ->
    other.id != rule.id && (other.written == rule.written ||
        (!rule.matchCase && !other.matchCase && other.written.equals(rule.written, ignoreCase = true)))
}

private fun List<PronunciationRule>.cleanRules(): List<PronunciationRule> {
    val kept = mutableListOf<PronunciationRule>()
    for (rule in this) {
        if (kept.size >= PRONUNCIATION_RULE_LIMIT) break
        val valid = RULE_ID.matches(rule.id) &&
            listOf(rule.written, rule.spoken).all { it.isNotEmpty() && it.length <= PRONUNCIATION_TEXT_LIMIT && it.trim() == it && it.none(Char::isISOControl) }
        if (valid && kept.none { it.id == rule.id } && !kept.hasSpelling(rule)) kept += rule
    }
    return kept
}

data class PronunciationEdit(val start: Int, val end: Int, val replacement: String)

class SpokenText(val source: String, edits: List<PronunciationEdit> = emptyList()) {
    private val sourceStarts = IntArray(edits.size)
    private val sourceEnds = IntArray(edits.size)
    private val spokenStarts = IntArray(edits.size)
    private val spokenEnds = IntArray(edits.size)
    val text: String

    init {
        val builder = StringBuilder(source.length)
        var cursor = 0
        edits.forEachIndexed { index, edit ->
            builder.append(source, cursor, edit.start)
            sourceStarts[index] = edit.start
            sourceEnds[index] = edit.end
            spokenStarts[index] = builder.length
            builder.append(edit.replacement)
            spokenEnds[index] = builder.length
            cursor = edit.end
        }
        builder.append(source, cursor, source.length)
        text = builder.toString()
    }

    fun sourceOffset(spoken: Int, end: Boolean = false): Int {
        var delta = 0
        for (index in sourceStarts.indices) {
            if (spoken < spokenStarts[index] || (end && spoken == spokenStarts[index])) break
            if (spoken < spokenEnds[index] || (end && spoken == spokenEnds[index])) {
                return if (end) sourceEnds[index] else sourceStarts[index]
            }
            delta = sourceEnds[index] - spokenEnds[index]
        }
        return (spoken + delta).coerceIn(0, source.length)
    }

    fun spokenOffset(source: Int): Int {
        var delta = 0
        for (index in sourceStarts.indices) {
            if (source < sourceStarts[index]) break
            if (source < sourceEnds[index]) return spokenStarts[index]
            delta = spokenEnds[index] - sourceEnds[index]
        }
        return (source + delta).coerceIn(0, text.length)
    }
}

class PronunciationMatcher(rules: List<PronunciationRule>) {
    private val exact = SpellingScanner(rules.mapIndexedNotNull { priority, rule -> Spelling(rule, priority).takeIf { rule.matchCase } }, ignoreCase = false)
    private val folded = SpellingScanner(rules.mapIndexedNotNull { priority, rule -> Spelling(rule, priority).takeUnless { rule.matchCase } }, ignoreCase = true)

    fun speak(text: String): SpokenText = SpokenText(text, edits(text))

    fun edits(text: String): List<PronunciationEdit> {
        val result = mutableListOf<PronunciationEdit>()
        val exactMatches = exact.cursor(text)
        val foldedMatches = folded.cursor(text)
        var exactMatch = exactMatches?.next(0)
        var foldedMatch = foldedMatches?.next(0)
        while (exactMatch != null || foldedMatch != null) {
            val chosen = if (foldedMatch == null || (exactMatch != null && exactMatch.precedes(foldedMatch))) {
                checkNotNull(exactMatch)
            } else {
                foldedMatch
            }
            val spoken = chosen.spelling.rule.spoken
            val replacement = if (spoken.endsWith('.') && text.getOrNull(chosen.end) == '.') spoken.dropLast(1) else spoken
            if (replacement != text.substring(chosen.start, chosen.end)) {
                result += PronunciationEdit(chosen.start, chosen.end, replacement)
            }
            if (exactMatch != null && exactMatch.start < chosen.end) exactMatch = exactMatches?.next(chosen.end)
            if (foldedMatch != null && foldedMatch.start < chosen.end) foldedMatch = foldedMatches?.next(chosen.end)
        }
        return result
    }

    companion object {
        val Empty = PronunciationMatcher(emptyList())
    }
}

private class Spelling(val rule: PronunciationRule, val priority: Int)

private class SpellingMatch(val start: Int, val end: Int, val spelling: Spelling) {
    fun precedes(other: SpellingMatch): Boolean = when {
        start != other.start -> start < other.start
        end != other.end -> end > other.end
        else -> spelling.priority >= other.spelling.priority
    }
}

private class SpellingScanner(spellings: List<Spelling>, private val ignoreCase: Boolean) {
    private val ordered: List<Spelling>
    private val bySpelling: Map<String, Spelling>
    private val pattern: Pattern?

    init {
        val unique = LinkedHashMap<String, Spelling>()
        spellings.forEach { unique[it.rule.written] = it }
        bySpelling = unique
        ordered = unique.values.sortedWith(compareByDescending<Spelling> { it.rule.written.length }.thenByDescending { it.priority })
        pattern = ordered.takeIf { it.isNotEmpty() }?.joinToString("|") { spelling ->
            val written = spelling.rule.written
            val quoted = Pattern.quote(written)
            buildString {
                if (WORD_START.containsMatchIn(written)) append("(?<!$WORD)")
                append(if (ignoreCase) "($quoted)" else quoted)
                if (WORD_END.containsMatchIn(written)) append("(?!$WORD)")
            }
        }?.let { Pattern.compile(it, if (ignoreCase) Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE else 0) }
    }

    fun cursor(text: String): Cursor? = pattern?.let { Cursor(it.matcher(text), text.length) }

    inner class Cursor(private val matcher: Matcher, private val length: Int) {
        fun next(from: Int): SpellingMatch? {
            if (from > length || !matcher.find(from)) return null
            val spelling = if (ignoreCase) {
                ordered[(1..matcher.groupCount()).first { matcher.group(it) != null } - 1]
            } else {
                bySpelling.getValue(matcher.group())
            }
            return SpellingMatch(matcher.start(), matcher.end(), spelling)
        }
    }
}
