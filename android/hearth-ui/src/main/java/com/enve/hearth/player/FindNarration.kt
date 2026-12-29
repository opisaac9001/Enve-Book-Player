package com.enve.hearth.player

import com.enve.core.data.model.Book
import com.enve.core.data.model.Chapter
import com.enve.engine.playback.FindNarrationFacade
import com.enve.engine.playback.NarrationPage
import com.enve.engine.playback.ReadAloudLyricLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

enum class NarrationCoverage { NONE, CHAPTERS, NARRATION, LIBRARY }

data class FindNarrationHit(val key: String, val text: String, val label: String?, val startMs: Long)

data class FindNarrationUiState(
    val bookKey: String? = null,
    val query: String = "",
    val heardOnly: Boolean = true,
    val untilMs: Long? = null,
    val searching: Boolean = false,
    val searched: Boolean = false,
    val coverage: NarrationCoverage = NarrationCoverage.NONE,
    val hits: List<FindNarrationHit> = emptyList(),
    val next: Long? = null,
    val version: String? = null,
    val notice: String? = null,
    val returnToMs: Long? = null,
)

data class FindNarrationSource(
    val bookKey: String,
    val book: Book?,
    val positionMs: Long,
    val lines: List<ReadAloudLyricLine>,
    val chapters: List<Chapter>,
)

internal object FindNarrationPolicy {
    const val MIN_QUERY = 2
    const val MAX_QUERY = 200
    const val MAX_HITS = 200
    private val whitespace = Regex("\\s+")

    fun normalize(raw: String): String = raw.trim().replace(whitespace, " ").take(MAX_QUERY)

    fun local(phrase: String, untilMs: Long?, lines: List<ReadAloudLyricLine>, chapters: List<Chapter>): Pair<NarrationCoverage, List<FindNarrationHit>> {
        val needle = fold(phrase)
        if (needle.length < MIN_QUERY) return NarrationCoverage.NONE to emptyList()
        if (lines.isNotEmpty()) {
            return NarrationCoverage.NARRATION to lines.asSequence()
                .filter { untilMs == null || it.endMs <= untilMs }
                .filter { fold(it.text).contains(needle) }
                .take(MAX_HITS)
                .map { FindNarrationHit("line:${it.id}", it.text, null, it.startMs) }
                .toList()
        }
        if (chapters.isEmpty()) return NarrationCoverage.NONE to emptyList()
        return NarrationCoverage.CHAPTERS to chapters.asSequence()
            .filter { untilMs == null || it.startTime * 1000L <= untilMs }
            .filter { fold(it.title).contains(needle) }
            .take(MAX_HITS)
            .map { FindNarrationHit("chapter:${it.index}:${it.startTime}", it.title, null, it.startTime * 1000L) }
            .toList()
    }

    fun merge(state: FindNarrationUiState, page: NarrationPage, after: Long?): FindNarrationUiState {
        val restarted = after != null && state.version != null && page.version != null && page.version != state.version
        val hits = page.matches.map { FindNarrationHit("library:${it.id}", it.text, it.title.ifBlank { null }, it.startMs) }
        val combined = if (after == null || restarted) hits else state.hits + hits
        return state.copy(
            searching = false,
            searched = true,
            coverage = NarrationCoverage.LIBRARY,
            hits = combined.distinctBy { it.key }.take(MAX_HITS),
            next = page.next.takeIf { combined.size < MAX_HITS },
            version = page.version ?: state.version,
            notice = if (restarted) "Narration text changed on the server. Results were refreshed." else null,
        )
    }

    private fun fold(text: String): String = text.lowercase(Locale.ROOT).replace(whitespace, " ").trim()
}

class FindNarrationState(
    private val facade: FindNarrationFacade,
    private val scope: CoroutineScope,
) {
    private val mutable = MutableStateFlow(FindNarrationUiState())
    val state: StateFlow<FindNarrationUiState> = mutable.asStateFlow()
    private var source: FindNarrationSource? = null
    private var job: Job? = null

    fun bookChanged(bookKey: String?) {
        if (mutable.value.bookKey == bookKey) return
        job?.cancel()
        source = null
        mutable.value = FindNarrationUiState(bookKey = bookKey, heardOnly = mutable.value.heardOnly)
    }

    fun search(from: FindNarrationSource, query: String, heardOnly: Boolean) {
        job?.cancel()
        bookChanged(from.bookKey)
        val phrase = FindNarrationPolicy.normalize(query)
        val untilMs = from.positionMs.coerceAtLeast(0L).takeIf { heardOnly }
        source = from
        mutable.update {
            it.copy(
                query = query,
                heardOnly = heardOnly,
                untilMs = untilMs,
                searching = false,
                searched = false,
                hits = emptyList(),
                next = null,
                version = null,
                notice = null,
            )
        }
        if (phrase.length < FindNarrationPolicy.MIN_QUERY) return
        val book = from.book
        if (from.lines.isNotEmpty() || book == null || !facade.searchesLibrary(book)) {
            showLocal(from, phrase, untilMs, null)
            return
        }
        mutable.update { it.copy(searching = true) }
        job = scope.launch { load(from, book, phrase, untilMs, null) }
    }

    fun more() {
        val current = mutable.value
        val from = source ?: return
        val book = from.book ?: return
        val after = current.next ?: return
        if (current.searching || current.coverage != NarrationCoverage.LIBRARY) return
        mutable.update { it.copy(searching = true) }
        job = scope.launch { load(from, book, FindNarrationPolicy.normalize(current.query), current.untilMs, after) }
    }

    fun jump(hit: FindNarrationHit, bookKey: String?, positionMs: Long, seek: (Long) -> Unit) {
        if (bookKey == null || mutable.value.bookKey != bookKey) return
        mutable.update { it.copy(returnToMs = it.returnToMs ?: positionMs) }
        seek(hit.startMs)
    }

    fun returnToListening(bookKey: String?, seek: (Long) -> Unit) {
        val current = mutable.value
        val back = current.returnToMs ?: return
        if (bookKey == null || current.bookKey != bookKey) return
        mutable.update { it.copy(returnToMs = null) }
        seek(back)
    }

    fun keepHere() = mutable.update { it.copy(returnToMs = null) }

    private suspend fun load(from: FindNarrationSource, book: Book, phrase: String, untilMs: Long?, after: Long?) {
        facade.search(book, phrase, untilMs, after)
            .onSuccess { page ->
                if (page.version == null && page.matches.isEmpty() && after == null) showLocal(from, phrase, untilMs, null)
                else mutable.update { FindNarrationPolicy.merge(it, page, after) }
            }
            .onFailure { error ->
                if (after != null) {
                    mutable.update { it.copy(searching = false, notice = error.message ?: "More results couldn't be loaded.") }
                } else {
                    showLocal(from, phrase, untilMs, error.message ?: "Enve Library search is unavailable.")
                }
            }
    }

    private fun showLocal(from: FindNarrationSource, phrase: String, untilMs: Long?, notice: String?) {
        val (coverage, hits) = FindNarrationPolicy.local(phrase, untilMs, from.lines, from.chapters)
        mutable.update {
            it.copy(searching = false, searched = true, coverage = coverage, hits = hits, next = null, notice = notice)
        }
    }
}
