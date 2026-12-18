package com.enve.app.webimport

import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class StoryIndexTerm(
    val word: String,
    val kind: Kind,
    val count: Int,
    val references: List<Reference>,
) {
    enum class Kind(val label: String) { NAME("Names"), PLACE("Places"), TERM("Terms") }
    data class Reference(val chapter: String, val excerpt: String)
}

internal object StoryIndex {
    private val words = Regex("""\p{L}[\p{L}\p{M}'’\-]{2,49}""")
    private val spaces = Regex("\\s+")
    private val ignored = "the and from with all for have was that this they but had said you them his her she not what when how has him then one there their could would were will like your are did into out now just only been which about more than down chapter some other after before where first while through".split(" ").toSet()
    private val places = setOf("at", "in", "toward", "near", "from", "across", "outside", "inside")

    suspend fun terms(book: PortableStory, revealAll: Boolean): List<StoryIndexTerm> {
        val position = book.marks.firstOrNull { it.kind == PROGRESS_MARK }
        if (!revealAll && book.chapters.none { it.id == position?.chapter }) return emptyList()
        val terms = mutableMapOf<String, StoryIndexTerm>()
        val context = currentCoroutineContext()
        for (chapter in book.chapters) {
            context.ensureActive()
            val current = !revealAll && chapter.id == position?.chapter
            val text = if (current) {
                chapter.text.take((position.fraction * chapter.text.length).toInt()).dropLastWhile(Char::isHighSurrogate)
            } else chapter.text
            for (match in words.findAll(text)) {
                context.ensureActive()
                val token = match.value
                val key = token.lowercase(Locale.ROOT)
                if (key in ignored || (key.length < 5 && !token.first().isUpperCase())) continue
                val previous = terms[key]
                if (previous == null && terms.size >= 50_000) continue
                val refs = previous?.references.orEmpty()
                val updated = if (refs.size < 5 && refs.lastOrNull()?.chapter != chapter.title) {
                    val excerpt = text.substring(maxOf(0, match.range.first - 65), minOf(text.length, match.range.last + 86))
                        .dropWhile(Char::isLowSurrogate).dropLastWhile(Char::isHighSurrogate).trim().replace(spaces, " ")
                    refs + StoryIndexTerm.Reference(chapter.title, excerpt)
                } else refs
                if (previous != null) {
                    terms[key] = previous.copy(count = previous.count + 1, references = updated)
                } else {
                    val lead = text.substring(maxOf(0, match.range.first - 16), match.range.first)
                        .trimEnd().split(spaces).last().lowercase(Locale.ROOT)
                    val kind = when {
                        !token.first().isUpperCase() -> StoryIndexTerm.Kind.TERM
                        lead in places -> StoryIndexTerm.Kind.PLACE
                        else -> StoryIndexTerm.Kind.NAME
                    }
                    terms[key] = StoryIndexTerm(token, kind, 1, updated)
                }
            }
            if (current) break
        }
        return terms.values.filter { it.count > 1 }.sortedWith(compareByDescending<StoryIndexTerm> { it.count }.thenBy { it.word.lowercase(Locale.ROOT) })
    }
}
