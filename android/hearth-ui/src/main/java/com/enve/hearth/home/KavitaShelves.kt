package com.enve.hearth.home

import com.enve.engine.library.KavitaReadingListEntry
import com.enve.engine.library.KavitaShelfPage
import com.enve.engine.library.KavitaShelfUnsupportedException
import com.enve.engine.library.KavitaWantToReadSeries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal const val KAVITA_READING_LIST_PREVIEW = 3

internal sealed interface KavitaDestination {
    data object WantToRead : KavitaDestination
    data object ReadingLists : KavitaDestination
    data class Entries(val title: String) : KavitaDestination
}

internal data class KavitaShelfState<T>(
    val items: List<T> = emptyList(),
    val nextPages: Map<String, Int> = emptyMap(),
    val failedPages: Map<String, Int> = emptyMap(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
) {
    val hasMore: Boolean get() = nextPages.isNotEmpty()
    val showsOnHome: Boolean get() = items.isNotEmpty() || error != null
}

internal data class KavitaEntriesState(
    val entries: List<KavitaReadingListEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

internal fun kavitaSeriesEntries(series: KavitaWantToReadSeries): List<KavitaReadingListEntry> =
    series.books.mapIndexed { index, book -> KavitaReadingListEntry(id = index, title = book.title, book = book) }

internal class KavitaShelfPager<T>(
    private val scope: CoroutineScope,
    private val failure: String,
    private val key: (T) -> String,
    private val load: suspend (connectionId: String, page: Int) -> KavitaShelfPage<T>,
) {
    private val _state = MutableStateFlow(KavitaShelfState<T>())
    val state: StateFlow<KavitaShelfState<T>> = _state.asStateFlow()
    private var connections: List<String> = emptyList()
    private var job: Job? = null
    private var generation = 0L

    fun submit(connectionIds: List<String>, reloadIfUnchanged: Boolean = false) {
        if (connectionIds == connections && !reloadIfUnchanged) return
        connections = connectionIds
        reload()
    }

    fun reload() {
        job?.cancel()
        generation += 1
        _state.value = KavitaShelfState()
        if (connections.isNotEmpty()) fetch(connections.associateWith { 1 }, more = false)
    }

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.loadingMore || !current.hasMore) return
        fetch(current.nextPages, more = true)
    }

    fun retry() {
        val current = _state.value
        if (current.loading || current.loadingMore) return
        if (current.failedPages.isEmpty()) reload() else fetch(current.failedPages, more = current.items.isNotEmpty())
    }

    private fun fetch(pages: Map<String, Int>, more: Boolean) {
        job?.cancel()
        val token = ++generation
        _state.value = _state.value.copy(loading = !more, loadingMore = more, error = null)
        job = scope.launch {
            for ((connectionId, page) in pages) {
                val result = try {
                    Result.success(load(connectionId, page))
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.failure(error)
                }
                if (token != generation) return@launch
                _state.value = applied(_state.value, connectionId, page, result)
            }
            _state.value = _state.value.copy(loading = false, loadingMore = false)
        }
    }

    private fun applied(
        current: KavitaShelfState<T>,
        connectionId: String,
        page: Int,
        result: Result<KavitaShelfPage<T>>,
    ): KavitaShelfState<T> {
        val loaded = result.getOrNull()
        if (loaded == null) {
            val unsupported = result.exceptionOrNull() is KavitaShelfUnsupportedException
            return current.copy(
                nextPages = current.nextPages - connectionId,
                failedPages = if (unsupported) current.failedPages - connectionId else current.failedPages + (connectionId to page),
                error = if (unsupported) current.error else failure,
            )
        }
        val known = current.items.mapTo(HashSet(), key)
        val fresh = loaded.items.filter { known.add(key(it)) }
        val next = loaded.nextPage?.takeIf { it > page && (fresh.isNotEmpty() || loaded.items.isEmpty()) }
        return current.copy(
            items = current.items + fresh,
            nextPages = if (next == null) current.nextPages - connectionId else current.nextPages + (connectionId to next),
            failedPages = current.failedPages - connectionId,
        )
    }
}
