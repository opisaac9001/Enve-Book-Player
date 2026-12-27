package com.enve.app.data.librarian

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

data class StoryGuide(
    val kind: String,
    val count: Int,
    val mentions: List<Mention>,
    val previousSectionsOnly: Boolean,
    val sections: List<Pair<String, String>> = emptyList(),
) {
    data class Mention(
        val chapter: String,
        val href: String,
        val progression: Double,
        val before: String,
        val highlight: String,
        val after: String,
        val excerpt: String,
    ) {
        fun locator() = Locator(
            href = requireNotNull(Url(href)),
            mediaType = MediaType.XHTML,
            locations = Locator.Locations(progression = progression),
            text = Locator.Text(before = before, highlight = highlight, after = after),
        )
    }

    companion object {
        suspend fun lookup(book: Publication, selection: Locator): StoryGuide? = withContext(Dispatchers.IO) {
            val term = compactReadingText(selection.text.highlight.orEmpty())
            if (term.length !in 1..120 || selection.href is AbsoluteUrl) return@withContext null
            val href = selection.href.normalize().removeFragment().toString()
            val order = book.readingOrder
            val current = order.indices.singleOrNull { order[it].url().normalize().removeFragment().toString() == href }
                ?: return@withContext null
            val anchor = LibrarianReadingAnchor(
                href = href,
                highlight = term,
                before = selection.text.before.orEmpty(),
                after = selection.text.after.orEmpty(),
            )
            val titles = flattenLinks(book.tableOfContents).associateBy { it.url().toString() }
            val index = Index(term)
            for (i in 0..current) {
                currentCoroutineContext().ensureActive()
                val link = order[i]
                if (link.url() is AbsoluteUrl || !(link.mediaType ?: MediaType.XHTML).isHtml) continue
                val title = titles[link.url().toString()]?.title ?: link.title ?: "Section ${i + 1}"
                val text = readPlainText(book, link)
                index.scan(text, title, link.url().toString(), anchor.takeIf { i == current })
            }
            index.finish()
        }
    }

    internal class Index(term: String) {
        private val pattern = Regex(
            """(?<![\p{L}\p{M}\p{N}])${Regex.escape(term)}(?![\p{L}\p{M}\p{N}])""",
            RegexOption.IGNORE_CASE,
        )
        private val speech = setOf("said", "asked", "replied", "whispered", "shouted", "answered")
        private val titles = setOf("mr", "mrs", "ms", "dr", "captain", "lady", "sir")
        private val prepositions = setOf("in", "at", "near", "inside", "across", "outside", "toward")
        private val words = Regex("""\p{L}+""")
        private var characterClues = 0
        private var placeClues = 0
        private var count = 0
        private var previousSectionsOnly = false
        private val sections = mutableListOf<Pair<String, String>>()
        private val mentions = mutableListOf<Mention>()

        suspend fun scan(text: String, chapter: String, href: String, until: LibrarianReadingAnchor? = null) {
            val visible = if (until == null) text else text.take(until.boundaryIn(text.replace('\n', ' ')))
            val parts = StoryChapters.sections(chapter, visible)
            StoryChapters.append(sections, chapter, visible, parts)
            previousSectionsOnly = until != null && visible.isBlank()
            var offset = 0
            for ((label, content) in parts) {
                val first = content.lineSequence().first { it.isNotBlank() }
                offset = visible.indexOf(first, offset).takeIf { it >= 0 } ?: continue
                for (paragraph in content.lineSequence()) {
                    if (paragraph.isEmpty()) continue
                    offset = visible.indexOf(paragraph, offset).takeIf { it >= 0 } ?: continue
                    currentCoroutineContext().ensureActive()
                    var added = false
                    for (match in pattern.findAll(paragraph)) {
                        currentCoroutineContext().ensureActive()
                        count++
                        val start = match.range.first
                        val end = match.range.last + 1
                        val before = paragraph.substring(maxOf(0, start - 100), start)
                        val after = paragraph.substring(end, minOf(end + 160, paragraph.length))
                        if (match.value.first().isUpperCase()) {
                            val left = words.findAll(before).lastOrNull()?.value?.lowercase()
                            val right = words.find(after)?.value?.lowercase()
                            if (left in speech || right in speech || left in titles) characterClues++
                            else if (left in prepositions) placeClues++
                        }
                        if (added) continue
                        val excerpt = buildString {
                            if (start > before.length) append('…')
                            append(before).append(match.value).append(after)
                            if (end + after.length < paragraph.length) append('…')
                        }
                        if (mentions.size == 6) mentions.removeAt(1)
                        mentions += Mention(
                            label, href, (offset + start).toDouble() / text.length,
                            before, match.value, after, excerpt,
                        )
                        added = true
                    }
                    offset += paragraph.length
                }
            }
        }

        fun finish(): StoryGuide {
            val kind = when {
                characterClues > placeClues -> "Likely character"
                placeClues > characterClues -> "Likely place"
                else -> "Term"
            }
            return StoryGuide(kind, count, mentions.toList(), previousSectionsOnly, sections.toList())
        }
    }
}
