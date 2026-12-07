package com.enve.hearth.library

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.provider.RemoteCatalogFacet
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.core.data.provider.RemoteCatalogSort
import com.enve.core.data.provider.RemoteCatalogStatus
import com.enve.engine.library.RemoteLibraryFacetValues
import com.enve.engine.library.RemoteLibraryPage
import com.enve.engine.library.RemoteLibraryRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal const val REMOTE_SEARCH_DEBOUNCE_MS = 250L
internal const val REMOTE_FILTER_OPTION_CAP = 24
internal const val REMOTE_LANE_RESTART_LIMIT = 2
private const val REMOTE_LOAD_FAILED = "Couldn't load server results. Please retry."
private const val REMOTE_REFRESH_REQUIRED = "Couldn't load more server results. Refresh to continue."
private const val REMOTE_NAMES_FAILED = "Couldn't load server names. Please retry."

data class RemoteNameDirectoryRequest(
    val request: RemoteLibraryRequest,
    val facet: RemoteCatalogFacet,
    val search: String,
)

data class LibraryCatalogPlan(
    val request: RemoteLibraryRequest? = null,
    val siloInScope: Boolean = false,
    val cachedReasons: List<String> = emptyList(),
    val sortFallback: Boolean = false,
    val directory: RemoteNameDirectoryRequest? = null,
    val directoryIncludesLocal: Boolean = false,
    val directoryNotice: String? = null,
) {
    val live: Boolean get() = request != null

    val optionsRequest: RemoteLibraryRequest? get() = request ?: directory?.request

    val cachedNotice: String?
        get() = cachedReasons.takeIf { it.isNotEmpty() }?.let { reasons ->
            "Silo can't search with ${reasons.joinToString(" or ")}, so Silo results come from cached books only and may be incomplete."
        }

    val sortNotice: String?
        get() = if (live && sortFallback) "Silo can only sort by title or recently added, so results are shown by title." else null
}

data class LibraryCatalogStatus(
    val live: Boolean = false,
    val cachedNotice: String? = null,
    val sortNotice: String? = null,
    val loading: Boolean = false,
    val offline: Boolean = false,
    val error: String? = null,
    val hasMore: Boolean = false,
    val refreshRequired: Boolean = false,
)

data class LibraryNameDirectoryState(
    val facet: RemoteCatalogFacet,
    val names: List<String> = emptyList(),
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val canLoadMore: Boolean = false,
    val loadingMore: Boolean = false,
)

internal val RemoteCatalogFacet.label: String
    get() = when (this) {
        RemoteCatalogFacet.AUTHOR -> "Author"
        RemoteCatalogFacet.NARRATOR -> "Narrator"
        RemoteCatalogFacet.SERIES -> "Series"
    }

internal val RemoteCatalogFacet.plural: String
    get() = when (this) {
        RemoteCatalogFacet.AUTHOR -> "authors"
        RemoteCatalogFacet.NARRATOR -> "narrators"
        RemoteCatalogFacet.SERIES -> "series"
    }

internal val RemoteCatalogFacet.searchPrompt: String
    get() = when (this) {
        RemoteCatalogFacet.AUTHOR -> "Find an author…"
        RemoteCatalogFacet.NARRATOR -> "Find a narrator…"
        RemoteCatalogFacet.SERIES -> "Find a series…"
    }

data class LibraryFilterOptionsState(
    val genres: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val remote: Boolean = false,
)

internal fun libraryCatalogPlan(
    facet: LibraryFacet,
    status: StatusFilter,
    media: MediaFilter,
    selection: LibrarySelection,
    scopeSource: BookSource?,
    advanced: LibraryAdvancedFilters,
    sort: List<SortDescriptor>,
    query: String,
    siloEnabled: Boolean,
    excludedLibraryIds: Set<String>,
    readingEnabled: Boolean,
): LibraryCatalogPlan {
    if (!siloEnabled || (scopeSource != null && scopeSource != BookSource.SILO) || facet == LibraryFacet.SHELVES) {
        return LibraryCatalogPlan()
    }
    val scope = RemoteLibraryRequest(
        catalog = RemoteCatalogRequest(
            mediaType = when (media) {
                MediaFilter.AUDIOBOOKS -> AppMediaType.AUDIOBOOK
                MediaFilter.EBOOKS -> AppMediaType.EBOOK
                else -> if (readingEnabled) null else AppMediaType.AUDIOBOOK
            },
        ),
        source = scopeSource,
        libraryId = selection.libraryId,
        connectionId = selection.connectionId,
        excludedLibraryIds = excludedLibraryIds,
    )
    val directoryFacet = when (facet) {
        LibraryFacet.AUTHORS -> RemoteCatalogFacet.AUTHOR
        LibraryFacet.NARRATORS -> RemoteCatalogFacet.NARRATOR
        LibraryFacet.SERIES -> RemoteCatalogFacet.SERIES
        else -> null
    }
    if (directoryFacet != null && media != MediaFilter.COMICS) {
        val narrowed = status != StatusFilter.ALL || advanced.withoutNames().isActive
        return LibraryCatalogPlan(
            siloInScope = true,
            directory = RemoteNameDirectoryRequest(scope, directoryFacet, query.trim()),
            directoryIncludesLocal = scopeSource == null,
            directoryNotice = "Names come from the whole library. Your other filters apply once you pick one.".takeIf { narrowed },
        )
    }
    val reasons = buildList {
        if (media == MediaFilter.COMICS) add("comic browsing")
        if (advanced.minimumRating != null) add("rating filters")
        if (advanced.seriesNeedsCache) add("series filters")
    }
    val remoteStatus = remoteCatalogStatus(status)
    if (reasons.isNotEmpty() || remoteStatus == null) return LibraryCatalogPlan(siloInScope = true, cachedReasons = reasons)
    val remoteSort = remoteCatalogSort(sort)
    val request = scope.copy(
        catalog = scope.catalog.copy(
            search = query.trim(),
            sort = remoteSort ?: RemoteCatalogSort.TITLE,
            genres = advanced.genres,
            languages = advanced.languages,
            authors = advanced.authors,
            narrators = advanced.narrators,
            seriesNames = advanced.seriesNames,
            status = remoteStatus,
        ),
    )
    return LibraryCatalogPlan(request = request, siloInScope = true, sortFallback = remoteSort == null)
}

internal fun remoteCatalogStatus(status: StatusFilter): RemoteCatalogStatus? = when (status) {
    StatusFilter.ALL -> RemoteCatalogStatus.ALL
    StatusFilter.CURRENTLY_READING -> RemoteCatalogStatus.IN_PROGRESS
    StatusFilter.UNREAD -> RemoteCatalogStatus.UNREAD
    StatusFilter.FINISHED -> RemoteCatalogStatus.FINISHED
    StatusFilter.LISTENING -> RemoteCatalogStatus.LISTENING
    StatusFilter.READING -> RemoteCatalogStatus.READING
    StatusFilter.DOWNLOADED -> null
}

internal fun remoteCatalogSort(stack: List<SortDescriptor>): RemoteCatalogSort? {
    val descriptor = stack.ifEmpty { DEFAULT_SORT }.singleOrNull() ?: return null
    return when {
        descriptor.field == LibrarySort.TITLE && descriptor.direction == SortDirection.ASCENDING -> RemoteCatalogSort.TITLE
        descriptor.field == LibrarySort.RECENT && descriptor.direction == SortDirection.DESCENDING -> RemoteCatalogSort.RECENTLY_ADDED
        else -> null
    }
}

internal fun remoteCatalogComparator(sort: RemoteCatalogSort): Comparator<Book> = when (sort) {
    RemoteCatalogSort.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER, Book::title)
    RemoteCatalogSort.RECENTLY_ADDED -> compareByDescending<Book> { it.addedOn }
        .thenBy(String.CASE_INSENSITIVE_ORDER, Book::title)
}

internal fun mergeCatalogPages(
    local: List<Book>,
    remote: List<Book>,
    comparator: Comparator<Book>,
    remoteHasMore: Boolean,
): List<Book> {
    val sortedLocal = local.sortedWith(comparator)
    val boundary = remote.lastOrNull()
    val shownLocal = if (remoteHasMore && boundary != null) {
        sortedLocal.filter { comparator.compare(it, boundary) <= 0 }
    } else {
        sortedLocal
    }
    val merged = ArrayList<Book>(shownLocal.size + remote.size)
    var l = 0
    var r = 0
    while (l < shownLocal.size || r < remote.size) {
        merged += when {
            l == shownLocal.size -> remote[r++]
            r == remote.size -> shownLocal[l++]
            comparator.compare(shownLocal[l], remote[r]) <= 0 -> shownLocal[l++]
            else -> remote[r++]
        }
    }
    return merged.distinctBy(Book::uniqueKey)
}

internal fun visibleFilterOptions(
    available: List<String>,
    selected: Set<String>,
    typeahead: String,
    cap: Int = REMOTE_FILTER_OPTION_CAP,
): Pair<List<String>, Boolean> {
    val needle = typeahead.trim()
    val selectedKeys = selected.mapTo(mutableSetOf()) { it.lowercase() }
    val matching = available.asSequence()
        .map(String::trim)
        .filter { it.isNotEmpty() && it.lowercase() !in selectedKeys }
        .filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) }
        .distinctBy(String::lowercase)
        .toList()
    val shown = (selected + matching.take(cap)).sortedWith(String.CASE_INSENSITIVE_ORDER)
    return shown to (matching.size > cap)
}

internal fun localDirectoryNames(books: List<Book>, facet: RemoteCatalogFacet): List<String> =
    books.filter { it.source != BookSource.SILO }.flatMap { book ->
        when (facet) {
            RemoteCatalogFacet.AUTHOR -> contributorNames(book.author)
            RemoteCatalogFacet.NARRATOR -> contributorNames(book.narrator)
            RemoteCatalogFacet.SERIES -> listOfNotNull(book.seriesName)
        }
    }

internal fun mergeDirectoryNames(local: List<String>, remote: List<String>, search: String): List<String> {
    val needle = search.trim()
    return (local.asSequence().filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) } + remote.asSequence())
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinctBy(String::lowercase)
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
        .toList()
}

internal data class RemoteCatalogState(
    val request: RemoteLibraryRequest? = null,
    val books: List<Book> = emptyList(),
    val nextCursors: Map<String, String> = emptyMap(),
    val failedLibraryIds: Set<String> = emptySet(),
    val stoppedLibraryIds: Set<String> = emptySet(),
    val refreshFailed: Boolean = false,
    val loading: Boolean = false,
    val offline: Boolean = false,
    val error: String? = null,
) {
    val hasMore: Boolean get() = nextCursors.isNotEmpty()
    val refreshOnRetry: Boolean get() = refreshFailed || stoppedLibraryIds.isNotEmpty()
}

internal class RemoteCatalogPager(
    private val scope: CoroutineScope,
    private val load: suspend (RemoteLibraryRequest, Map<String, String>?) -> RemoteLibraryPage,
) {
    private val _state = MutableStateFlow(RemoteCatalogState())
    val state: StateFlow<RemoteCatalogState> = _state.asStateFlow()
    private val seenCursors = mutableMapOf<String, MutableSet<String>>()
    private val laneRestarts = mutableMapOf<String, Int>()
    private var identity: Any? = null
    private var job: Job? = null
    private var generation = 0L

    fun submit(request: RemoteLibraryRequest?, scopeKey: Any? = null) {
        val next = request to scopeKey
        if (next == identity) return
        val previous = _state.value.request
        identity = next
        val searchOnly = previous != null && request != null &&
            previous.catalog.search != request.catalog.search &&
            previous == request.copy(catalog = request.catalog.copy(search = previous.catalog.search))
        start(request, if (searchOnly) REMOTE_SEARCH_DEBOUNCE_MS else 0L)
    }

    fun reload() {
        val request = _state.value.request ?: return
        fetch(request, null, 0L)
    }

    fun loadMore() {
        val current = _state.value
        val request = current.request ?: return
        if (current.loading || !current.hasMore) return
        fetch(request, current.nextCursors, 0L)
    }

    fun retry() {
        val current = _state.value
        val request = current.request ?: return
        if (current.loading) return
        fetch(request, current.nextCursors.takeUnless { current.refreshOnRetry || it.isEmpty() }, 0L)
    }

    private fun start(request: RemoteLibraryRequest?, debounceMs: Long) {
        job?.cancel()
        generation += 1
        seenCursors.clear()
        laneRestarts.clear()
        _state.value = RemoteCatalogState(request = request, loading = request != null)
        if (request != null) fetch(request, null, debounceMs)
    }

    private fun fetch(request: RemoteLibraryRequest, cursors: Map<String, String>?, debounceMs: Long) {
        job?.cancel()
        val token = ++generation
        _state.value = _state.value.copy(loading = true, error = null)
        job = scope.launch {
            if (debounceMs > 0) delay(debounceMs)
            val page = loadPage(request, cursors)
            if (token != generation) return@launch
            val cycling = if (cursors == null) {
                applyFirstPage(request, page)
                emptyList()
            } else {
                applyNextPage(request, page, cursors)
            }
            for (libraryId in cycling) {
                val restart = loadPage(request.copy(libraryId = libraryId), null)
                if (token != generation) return@launch
                applyLaneRestart(request, libraryId, restart)
            }
            _state.value = _state.value.copy(loading = false)
        }
    }

    private suspend fun loadPage(request: RemoteLibraryRequest, cursors: Map<String, String>?): RemoteLibraryPage =
        try {
            load(request, cursors)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            RemoteLibraryPage(error = REMOTE_LOAD_FAILED)
        }

    private fun applyFirstPage(request: RemoteLibraryRequest, page: RemoteLibraryPage) {
        val current = _state.value
        val failed = page.failedLibraryIds
        if (page.error == null && failed.isEmpty() && !page.offline) {
            seenCursors.clear()
            laneRestarts.clear()
            page.nextCursors.forEach { (libraryId, cursor) -> seenCursors[libraryId] = mutableSetOf(cursor) }
            _state.value = RemoteCatalogState(
                request = request,
                books = merged(request, emptyList(), page.books),
                nextCursors = page.nextCursors,
                loading = true,
            )
            return
        }
        val base = current.books
        val replaced = page.replacedLibraryIds + page.nextCursors.keys - failed
        replaced.forEach { libraryId ->
            laneRestarts.remove(libraryId)
            seenCursors.remove(libraryId)
        }
        page.nextCursors.forEach { (libraryId, cursor) ->
            if (libraryId in replaced) seenCursors[libraryId] = mutableSetOf(cursor)
        }
        val incoming = when {
            base.isEmpty() -> page.books
            page.offline && failed.isEmpty() -> emptyList()
            else -> page.books.filterNot { it.libraryId in failed }
        }
        val offline = page.offline && (base.isEmpty() || current.offline)
        _state.value = current.copy(
            books = merged(request, base.filterNot { it.libraryId in replaced }, incoming),
            nextCursors = current.nextCursors - replaced + page.nextCursors,
            failedLibraryIds = current.failedLibraryIds - replaced + failed,
            stoppedLibraryIds = current.stoppedLibraryIds - replaced,
            refreshFailed = true,
            offline = offline,
            error = page.error ?: REMOTE_LOAD_FAILED.takeIf { !offline },
        )
    }

    private fun applyNextPage(
        request: RemoteLibraryRequest,
        page: RemoteLibraryPage,
        cursors: Map<String, String>,
    ): List<String> {
        val current = _state.value
        val failed = when {
            page.failedLibraryIds.isNotEmpty() -> page.failedLibraryIds
            page.error != null && page.nextCursors.isEmpty() -> cursors.keys
            else -> emptySet()
        }
        val restarted = page.restartedLibraryIds - failed
        val rejected = restarted.filterNotTo(mutableSetOf<String>()) { allowRestart(it) }
        val replaced = page.replacedLibraryIds + restarted - failed - rejected
        replaced.forEach { seenCursors.remove(it) }
        val cycling = mutableListOf<String>()
        val exhausted = mutableSetOf<String>()
        page.nextCursors.forEach { (libraryId, cursor) ->
            if (libraryId in failed || libraryId in rejected) return@forEach
            if (seenCursors.getOrPut(libraryId) { mutableSetOf() }.add(cursor)) return@forEach
            if (allowRestart(libraryId)) cycling += libraryId else exhausted += libraryId
        }
        val stopped = current.stoppedLibraryIds + rejected + exhausted
        val stillFailed = current.failedLibraryIds - cursors.keys + failed
        _state.value = current.copy(
            books = merged(
                request,
                current.books.filterNot { it.libraryId in replaced },
                page.books.filterNot { it.libraryId in failed || it.libraryId in rejected },
            ),
            nextCursors = current.nextCursors - cursors.keys + cursors.filterKeys { it in failed } + page.nextCursors - stopped,
            failedLibraryIds = stillFailed,
            stoppedLibraryIds = stopped,
            refreshFailed = current.refreshFailed && (stillFailed.isNotEmpty() || current.offline),
            error = if (stopped.isNotEmpty()) {
                REMOTE_REFRESH_REQUIRED
            } else {
                page.error ?: REMOTE_LOAD_FAILED.takeIf { stillFailed.isNotEmpty() }
            },
        )
        return cycling
    }

    private fun applyLaneRestart(request: RemoteLibraryRequest, libraryId: String, page: RemoteLibraryPage) {
        val current = _state.value
        if (page.error != null || page.offline || libraryId in page.failedLibraryIds) {
            _state.value = current.copy(
                failedLibraryIds = current.failedLibraryIds + libraryId,
                error = current.error ?: page.error ?: REMOTE_LOAD_FAILED,
            )
            return
        }
        val cursor = page.nextCursors.filterKeys { it == libraryId }
        seenCursors[libraryId] = cursor.values.toMutableSet()
        _state.value = current.copy(
            books = merged(request, current.books.filterNot { it.libraryId == libraryId }, page.books),
            nextCursors = current.nextCursors - libraryId + cursor,
        )
    }

    private fun allowRestart(libraryId: String): Boolean {
        val count = (laneRestarts[libraryId] ?: 0) + 1
        laneRestarts[libraryId] = count
        return count <= REMOTE_LANE_RESTART_LIMIT
    }

    private fun merged(request: RemoteLibraryRequest, base: List<Book>, incoming: List<Book>): List<Book> =
        (base + incoming).distinctBy(Book::uniqueKey).sortedWith(remoteCatalogComparator(request.catalog.sort))
}

internal data class RemoteNameDirectoryState(
    val key: RemoteNameDirectoryRequest? = null,
    val names: List<String> = emptyList(),
    val nextCursors: Map<String, String> = emptyMap(),
    val failedLibraryIds: Set<String> = emptySet(),
    val truncated: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
)

internal class RemoteNameDirectoryPager(
    private val scope: CoroutineScope,
    private val load: suspend (RemoteNameDirectoryRequest, Map<String, String>?) -> RemoteLibraryFacetValues,
) {
    private val _state = MutableStateFlow(RemoteNameDirectoryState())
    val state: StateFlow<RemoteNameDirectoryState> = _state.asStateFlow()
    private val seenCursors = mutableMapOf<String, MutableSet<String>>()
    private var job: Job? = null
    private var generation = 0L

    fun submit(key: RemoteNameDirectoryRequest?) {
        val previous = _state.value.key
        if (key == previous) return
        val typeahead = previous != null && key != null && previous.search != key.search && previous.copy(search = key.search) == key
        start(key, if (typeahead) REMOTE_SEARCH_DEBOUNCE_MS else 0L)
    }

    fun reload() = start(_state.value.key, 0L)

    fun loadMore() {
        val current = _state.value
        val key = current.key ?: return
        if (current.loading || current.loadingMore || current.nextCursors.isEmpty()) return
        fetch(key, current.nextCursors, 0L)
    }

    fun retry() {
        val current = _state.value
        val key = current.key ?: return
        if (current.loadingMore) return
        val failed = current.nextCursors.filterKeys { it in current.failedLibraryIds }
        if (failed.size < current.failedLibraryIds.size || failed.isEmpty()) start(key, 0L) else fetch(key, failed, 0L)
    }

    private fun start(key: RemoteNameDirectoryRequest?, debounceMs: Long) {
        job?.cancel()
        generation += 1
        seenCursors.clear()
        _state.value = RemoteNameDirectoryState(key = key, loading = key != null)
        if (key != null) fetch(key, null, debounceMs)
    }

    private fun fetch(key: RemoteNameDirectoryRequest, cursors: Map<String, String>?, debounceMs: Long) {
        job?.cancel()
        val token = ++generation
        if (cursors != null) _state.value = _state.value.copy(loadingMore = true)
        job = scope.launch {
            if (debounceMs > 0) delay(debounceMs)
            val page = try {
                load(key, cursors)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                RemoteLibraryFacetValues(error = REMOTE_NAMES_FAILED, nextCursors = cursors.orEmpty(), failedLibraryIds = cursors?.keys.orEmpty())
            }
            if (token != generation) return@launch
            _state.value = if (cursors == null) firstPage(key, page) else nextPage(_state.value, page, cursors)
        }
    }

    private fun firstPage(key: RemoteNameDirectoryRequest, page: RemoteLibraryFacetValues): RemoteNameDirectoryState {
        page.nextCursors.forEach { (libraryId, cursor) -> seenCursors[libraryId] = mutableSetOf(cursor) }
        return RemoteNameDirectoryState(
            key = key,
            names = mergeDirectoryNames(emptyList(), page.options.values, ""),
            nextCursors = page.nextCursors,
            failedLibraryIds = page.failedLibraryIds,
            truncated = page.options.hasMore,
            error = page.error,
        )
    }

    private fun nextPage(
        current: RemoteNameDirectoryState,
        page: RemoteLibraryFacetValues,
        cursors: Map<String, String>,
    ): RemoteNameDirectoryState {
        val failed = page.failedLibraryIds
        val repeated = page.nextCursors.filter { (libraryId, cursor) ->
            libraryId !in failed && !seenCursors.getOrPut(libraryId) { mutableSetOf() }.add(cursor)
        }.keys
        val stillFailed = current.failedLibraryIds - cursors.keys + failed
        return current.copy(
            names = mergeDirectoryNames(emptyList(), current.names + page.options.values, ""),
            nextCursors = current.nextCursors - cursors.keys + page.nextCursors - repeated,
            failedLibraryIds = stillFailed,
            truncated = current.truncated || page.options.hasMore || repeated.isNotEmpty(),
            loadingMore = false,
            error = page.error ?: current.error.takeIf { stillFailed.isNotEmpty() },
        )
    }
}

internal fun filterOptionsScope(request: RemoteLibraryRequest): RemoteLibraryRequest =
    request.copy(catalog = RemoteCatalogRequest(mediaType = request.catalog.mediaType))

internal data class RemoteFilterOptionsRequest(val request: RemoteLibraryRequest, val search: String)

internal data class RemoteLookupState<K, T>(
    val key: K? = null,
    val result: T? = null,
    val loading: Boolean = false,
)

internal class RemoteLookupLoader<K : Any, T>(
    private val scope: CoroutineScope,
    private val failure: T,
    private val isTypeahead: (previous: K, next: K) -> Boolean,
    private val load: suspend (K) -> T,
) {
    private val _state = MutableStateFlow(RemoteLookupState<K, T>())
    val state: StateFlow<RemoteLookupState<K, T>> = _state.asStateFlow()
    private var job: Job? = null
    private var generation = 0L

    fun submit(key: K?, force: Boolean = false) {
        val previous = _state.value.key
        if (key == previous && !force) return
        job?.cancel()
        val token = ++generation
        _state.value = RemoteLookupState(key = key, loading = key != null)
        if (key == null) return
        val debounce = previous != null && isTypeahead(previous, key)
        job = scope.launch {
            if (debounce) delay(REMOTE_SEARCH_DEBOUNCE_MS)
            val result = try {
                load(key)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                failure
            }
            if (token == generation) _state.value = RemoteLookupState(key = key, result = result)
        }
    }

    fun retry() = submit(_state.value.key, force = true)
}
