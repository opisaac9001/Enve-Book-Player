package com.enve.app.data.librarian

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.floor

@Singleton
class BookContextRetriever @Inject constructor(
    private val contextStore: EbookContextStore,
) {
    suspend fun contextForWithFallback(
        book: LibrarianBookRef,
        scope: BookIntelligenceScope,
        currentProgress: Double,
        question: String,
    ): BookContextResult {
        val chunks = contextStore.load(book.stableId)?.chunks.orEmpty().sortedBy { it.startProgress }
        return withContext(Dispatchers.Default) { rankedContext(chunks, scope, currentProgress, question) }
    }

    suspend fun contextFor(
        book: LibrarianBookRef,
        scope: BookIntelligenceScope,
        currentProgress: Double,
    ): BookContextResult {
        val chunks = contextStore.load(book.stableId)?.chunks.orEmpty().sortedBy { it.startProgress }
        return contextFor(chunks, scope, currentProgress)
    }

    private fun contextFor(
        chunks: List<EbookContextChunk>,
        scope: BookIntelligenceScope,
        currentProgress: Double,
    ): BookContextResult {
        val range = rangeForScope(scope, currentProgress.coerceIn(0.0, 1.0), chunks)
        val selected = chunks.filter { it.endProgress >= range.start && it.startProgress <= range.end }
        val textChunks = selected
            .mapNotNull { chunk ->
                val bounded = boundedText(chunk, range.start, range.end).trim()
                if (bounded.isBlank()) return@mapNotNull null
                val title = chunk.title?.trim()?.takeIf { it.isNotBlank() }
                if (title == null) bounded else "[$title] $bounded"
            }

        return BookContextResult(
            scope = scope,
            rangeStart = range.start,
            rangeEnd = range.end,
            text = trimContext(textChunks.joinToString("\n\n")),
            chunkCount = textChunks.size,
        )
    }

    internal companion object {
        fun rankedContext(
            chunks: List<EbookContextChunk>,
            scope: BookIntelligenceScope,
            currentProgress: Double,
            question: String,
        ): BookContextResult {
            val progress = currentProgress.coerceIn(0.0, 1.0)
            val range = rangeForScope(scope, progress, chunks)
            val chapterScope = scope == BookIntelligenceScope.CURRENT_CHAPTER_SO_FAR || scope == BookIntelligenceScope.PREVIOUS_CHAPTER
            val current = chunkIndex(progress, chunks)
            val sections = mutableListOf<Pair<String, String>>()
            for ((index, chunk) in chunks.withIndex()) {
                if (chapterScope && (current == null || index < current - 1)) continue
                if (!chapterScope && chunk.endProgress <= range.start || chunk.startProgress >= progress) continue
                val text = boundedText(chunk, if (chapterScope) 0.0 else range.start, progress)
                val bounded = if (scope == BookIntelligenceScope.RECENT_PAGES && text.length < 48) {
                    boundedText(chunk, 0.0, progress).takeLast(720)
                } else text
                StoryChapters.append(sections, chunk.title.orEmpty(), bounded)
            }
            val inside = current != null && chunks[current].startProgress < progress
            val passages = when (scope) {
                BookIntelligenceScope.CURRENT_CHAPTER_SO_FAR -> if (inside) sections.takeLast(1) else emptyList()
                BookIntelligenceScope.PREVIOUS_CHAPTER -> sections.dropLast(if (inside) 1 else 0).takeLast(1)
                else -> sections
            }.map { it.second }
            val hits = LibrarianEvidence.select(passages, question, if (LibrarianEvidence.intent(question) == LibrarianEvidence.Intent.SUMMARY) 6 else 3)
            val text = hits.joinToString("\n") { it.text }
            return BookContextResult(scope, range.start, range.end, text, hits.map { it.source }.distinct().size)
        }

        private fun rangeForScope(
            scope: BookIntelligenceScope,
            currentProgress: Double,
            chunks: List<EbookContextChunk>,
        ): ProgressRange {
            if (chunks.isEmpty()) return ProgressRange(currentProgress, currentProgress)
            val currentIndex = chunkIndex(currentProgress, chunks) ?: 0
            val current = chunks[currentIndex]
            return when (scope) {
                BookIntelligenceScope.RECENT_PAGES ->
                    ProgressRange((currentProgress - 0.05).coerceAtLeast(0.0), currentProgress)
                BookIntelligenceScope.BOOK_SO_FAR ->
                    ProgressRange(0.0, currentProgress)
                BookIntelligenceScope.CURRENT_CHAPTER_SO_FAR ->
                    ProgressRange(minOf(current.startProgress, currentProgress), minOf(currentProgress, current.endProgress))
                BookIntelligenceScope.PREVIOUS_CHAPTER -> {
                    if (currentIndex <= 0) ProgressRange(0.0, 0.0)
                    else {
                        val previous = chunks[currentIndex - 1]
                        ProgressRange(previous.startProgress, previous.endProgress)
                    }
                }
            }
        }

        private fun chunkIndex(progress: Double, chunks: List<EbookContextChunk>): Int? {
            var best: Int? = null
            for (index in chunks.indices) {
                if (chunks[index].startProgress <= progress) best = index else break
            }
            return best
        }

        internal fun boundedText(chunk: EbookContextChunk, lower: Double, upper: Double): String {
            val span = chunk.endProgress - chunk.startProgress
            if (span <= 0.0 || lower >= upper) return ""
            if (lower <= chunk.startProgress && upper >= chunk.endProgress) return chunk.text
            val words = Regex("\\S+").findAll(chunk.text).map { it.range }.toList()
            val startFraction = ((lower - chunk.startProgress) / span).coerceIn(0.0, 1.0)
            val endFraction = ((upper - chunk.startProgress) / span).coerceIn(0.0, 1.0)
            val start = floor(words.size * startFraction).toInt()
            val end = floor(words.size * endFraction).toInt()
            return if (start < end) chunk.text.substring(words[start].first, words[end - 1].last + 1) else ""
        }
    }

    private fun trimContext(text: String): String {
        val maxCharacters = 12_000
        return if (text.length <= maxCharacters) text else text.takeLast(maxCharacters)
    }
}

data class ProgressRange(val start: Double, val end: Double)
