package com.enve.app.data.librarian

import com.enve.core.data.model.Chapter
import com.enve.engine.playback.ReadAloudLyricLine
import java.text.BreakIterator

data class StorySnapshot(
    val sections: List<Pair<String, String>>,
    val lastChapter: String?,
    val highlights: String,
    val passage: String,
) {
    companion object {
        fun reading(context: EbookContext, anchor: LibrarianReadingAnchor?, progress: Double): StorySnapshot {
            val chunks = context.chunks.sortedBy { it.index }
            val current = if (anchor != null) {
                chunks.singleOrNull { it.href?.let(::resourcePath) == resourcePath(anchor.href) }
                    ?: return snapshot(emptyList(), null)
            } else null
            val complete = if (current != null) chunks.takeWhile { it.index < current.index }
                else chunks.takeWhile { it.endProgress <= progress && it.endProgress > it.startProgress }
            val sections = mutableListOf<Pair<String, String>>()
            complete.forEach { StoryChapters.append(sections, it.label(), it.text) }
            var last = sections.lastOrNull()
            if (current != null && anchor != null) {
                val text = current.text.lineSequence().map(::compactReadingText).joinToString("\n")
                val visible = text.take(anchor.boundaryIn(text.replace('\n', ' ')))
                val size = sections.size
                StoryChapters.append(sections, current.label(), visible)
                if (sections.size > size) last = sections.getOrNull(sections.lastIndex - 1)
            }
            return snapshot(sections, last)
        }

        fun listening(lines: List<ReadAloudLyricLine>, chapters: List<Chapter>, positionMs: Long): StorySnapshot {
            val heard = lines.takeWhile { it.endMs <= positionMs && it.startMs >= 0 && it.endMs > it.startMs }
            val ordered = chapters.sortedBy { it.startTime }
            val sections = heard.groupBy { line ->
                val index = ordered.binarySearchBy(line.startMs) { it.startTime * 1000 }
                if (index >= 0) index else -index - 2
            }.map { (index, group) ->
                (ordered.getOrNull(index)?.title ?: "Earlier audio") to group.joinToString("\n") { it.text }
            }
            val last = ordered.lastOrNull { it.endTime > it.startTime && it.endTime * 1000 <= positionMs }
            val chapter = last?.let { c ->
                c.title to heard.asSequence().filter { it.startMs >= c.startTime * 1000 && it.endMs <= c.endTime * 1000 }
                    .joinToString(" ") { it.text }
            }
            return snapshot(sections, chapter)
        }

        private fun EbookContextChunk.label() = title?.takeIf(String::isNotBlank) ?: "Section ${index + 1}"

        private fun snapshot(sections: List<Pair<String, String>>, chapter: Pair<String, String>?): StorySnapshot {
            val excerpts = chapter?.second?.let(::sentences).orEmpty()
            val highlights = if (excerpts.size <= 3) excerpts else {
                LibrarianEvidence.select(listOf(chapter!!.second), "Summary", 3).map { it.text }
            }
            val recent = sections.asReversed().asSequence().flatMap { (title, text) ->
                sentences(text.takeLast(5000)).asReversed().asSequence().filterNot { it == title }
            }.take(6).toList().asReversed()
            return StorySnapshot(sections, chapter?.first, highlights.joinToString(" … ").take(800), recent.joinToString(" ").takeLast(1600))
        }

        private fun sentences(text: String): List<String> = buildList {
            val iterator = BreakIterator.getSentenceInstance()
            iterator.setText(text)
            var start = iterator.first()
            while (true) {
                val end = iterator.next()
                if (end == BreakIterator.DONE) break
                val sentence = text.substring(start, end).trim()
                if (sentence.isNotEmpty()) add(sentence)
                start = end
            }
        }
    }
}
