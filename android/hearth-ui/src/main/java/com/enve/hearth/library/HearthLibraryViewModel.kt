package com.enve.hearth.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookCardStyle
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.BrowseGroup
import com.enve.core.data.model.ComicSection
import com.enve.core.data.model.Library
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.ReadStatus
import com.enve.core.data.model.isComic
import com.enve.core.data.provider.RemoteCatalogFacet
import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import com.enve.hearth.hasPlayableAudio
import com.enve.hearth.includesLibraryBook
import com.enve.engine.library.LibraryEditionLink
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.RemoteLibraryFilterOptions
import com.enve.engine.library.RemoteLibraryRequest
import com.enve.engine.library.SavedBookList
import com.enve.engine.library.SavedBooksFacade
import com.enve.engine.library.BookOrbitCollectionEdit
import com.enve.engine.library.LibraryConnectionOption
import com.enve.engine.library.LibraryOfflineReadiness
import com.enve.engine.playback.PlaybackFacade
import com.enve.hearth.detail.mediumUnavailableMessage
import com.enve.engine.prefs.PreferencesFacade
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import javax.inject.Inject

enum class LibraryFacet { BOOKS, SERIES, AUTHORS, NARRATORS, GENRES, SHELVES }
enum class DrillKind(val folder: BookFilterKind?) {
    SERIES(BookFilterKind.SERIES),
    AUTHOR(BookFilterKind.AUTHOR),
    NARRATOR(BookFilterKind.NARRATOR),
    GENRE(BookFilterKind.GENRE),
    SHELF(null),
}
enum class StatusFilter(val label: String) {
    ALL("All"),
    CURRENTLY_READING("Currently reading"),
    UNREAD("Unread"),
    FINISHED("Read"),
    LISTENING("Listening"),
    READING("Reading ebooks"),
    DOWNLOADED("Downloaded"),
}
enum class MediaFilter(val label: String) { ALL("All media"), AUDIOBOOKS("Audiobooks"), EBOOKS("Ebooks"), COMICS("Comics") }
enum class SeriesFilter(val label: String) { ALL("Any"), IN_SERIES("In a series"), STANDALONE("Standalone") }

data class LibraryAdvancedFilters(
    val genres: Set<String> = emptySet(),
    val languages: Set<String> = emptySet(),
    val minimumRating: Float? = null,
    val series: SeriesFilter = SeriesFilter.ALL,
    val authors: Set<String> = emptySet(),
    val narrators: Set<String> = emptySet(),
    val seriesNames: Set<String> = emptySet(),
) {
    val isActive: Boolean
        get() = genres.isNotEmpty() || languages.isNotEmpty() || minimumRating != null || series != SeriesFilter.ALL ||
            authors.isNotEmpty() || narrators.isNotEmpty() || seriesNames.isNotEmpty()

    val seriesNeedsCache: Boolean
        get() = series == SeriesFilter.STANDALONE || (series == SeriesFilter.IN_SERIES && seriesNames.isEmpty())

    fun withoutNames(): LibraryAdvancedFilters =
        copy(authors = emptySet(), narrators = emptySet(), seriesNames = emptySet())
}

data class LibraryAdvancedFilterOptions(
    val genres: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
)

internal object LibraryAdvancedFilterPolicy {
    private val combiningMarks = "\\p{Mn}+".toRegex()

    fun matches(book: Book, filters: LibraryAdvancedFilters): Boolean {
        if (!matchesAny(book.categories, filters.genres)) return false
        if (!matchesAny(contributorNames(book.author), filters.authors)) return false
        if (!matchesAny(contributorNames(book.narrator), filters.narrators)) return false
        if (!matchesAny(listOfNotNull(book.seriesName), filters.seriesNames)) return false
        if (filters.languages.isNotEmpty()) {
            val selected = filters.languages.mapTo(mutableSetOf(), ::normalized)
            val language = book.language?.let(::normalized) ?: return false
            if (language !in selected) return false
        }
        filters.minimumRating?.let { minimum ->
            val rating = maxOf(book.personalRating ?: 0f, book.goodreadsRating ?: 0f)
            if (rating < minimum) return false
        }
        val hasSeries = !book.seriesName.isNullOrBlank()
        when (filters.series) {
            SeriesFilter.ALL -> Unit
            SeriesFilter.IN_SERIES -> if (!hasSeries) return false
            SeriesFilter.STANDALONE -> if (hasSeries) return false
        }
        return true
    }

    fun options(books: List<Book>): LibraryAdvancedFilterOptions = LibraryAdvancedFilterOptions(
        genres = uniqueSorted(books.flatMap(Book::categories)),
        languages = uniqueSorted(books.mapNotNull(Book::language)),
    )

    private fun matchesAny(values: List<String>, selected: Set<String>): Boolean {
        if (selected.isEmpty()) return true
        val wanted = selected.mapTo(mutableSetOf(), ::normalized)
        return values.any { normalized(it) in wanted }
    }

    private fun uniqueSorted(values: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        return values.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .filter { seen.add(normalized(it)) }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .toList()
    }

    private fun normalized(value: String): String =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFD)
            .replace(combiningMarks, "")
            .lowercase(Locale.ROOT)
}

enum class SortDirection(val label: String, val arrow: String) {
    ASCENDING("Ascending", "↑"),
    DESCENDING("Descending", "↓"),
}

enum class LibrarySort(val label: String, val defaultDirection: SortDirection) {
    PUBLICATION("Publication date", SortDirection.DESCENDING),
    DOWNLOAD("Download date", SortDirection.DESCENDING),
    ADDED("Recently added", SortDirection.DESCENDING),
    RECENT("Recent", SortDirection.DESCENDING),
    TITLE("Title", SortDirection.ASCENDING),
    AUTHOR("Author given", SortDirection.ASCENDING),
    AUTHOR_SURNAME("Author surname", SortDirection.ASCENDING),
    NARRATOR("Narrator given", SortDirection.ASCENDING),
    NARRATOR_SURNAME("Narrator surname", SortDirection.ASCENDING),
    SERIES("Series", SortDirection.ASCENDING),
    PROGRESS("Progress", SortDirection.DESCENDING),
    DURATION("Duration", SortDirection.DESCENDING),
    YEAR("Published year", SortDirection.DESCENDING),
    GOODREADS_RATING("Goodreads rating", SortDirection.DESCENDING),
}

data class SortDescriptor(val field: LibrarySort, val direction: SortDirection) {

    val summary: String get() = "${this.field.label} ${if (direction == SortDirection.ASCENDING) "asc" else "desc"}"
}

val DEFAULT_SORT = listOf(SortDescriptor(LibrarySort.RECENT, SortDirection.DESCENDING))

data class DrillDown(
    val title: String,
    val books: List<Book>,
    val kind: DrillKind,
    val shelf: BrowseGroup? = null,
    val page: Int = 0,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
)

data class BatchCollectionPickerState(
    val isVisible: Boolean = false,
    val isLoading: Boolean = false,
    val connection: LibraryConnectionOption? = null,
    val collections: List<BrowseGroup> = emptyList(),
)

@HiltViewModel
class HearthLibraryViewModel @Inject constructor(
    private val library: LibraryFacade,
    private val savedBooksFacade: SavedBooksFacade,
    private val playback: PlaybackFacade,
    private val prefs: PreferencesFacade,
    private val connectionRegistry: ConnectionRegistry,
) : ViewModel() {

    val query = MutableStateFlow("")
    val facet = MutableStateFlow(LibraryFacet.BOOKS)
    val status = MutableStateFlow(StatusFilter.ALL)

    private val _advancedFilters = MutableStateFlow(LibraryAdvancedFilters())
    val advancedFilters: StateFlow<LibraryAdvancedFilters> = _advancedFilters.asStateFlow()
    private var hasEditedAdvancedFilters = false
    private var hasEditedStatus = false

    val readingEnabled: StateFlow<Boolean> =
        prefs.readingEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val effectiveStatus: StateFlow<StatusFilter> =
        combine(status, readingEnabled) { selected, reading -> effectiveLibraryStatus(selected, reading) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, StatusFilter.ALL)

    val sortStack: StateFlow<List<SortDescriptor>> =
        prefs.librarySortStack.map(::decodeSortStack)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DEFAULT_SORT)

    private val catalogBooks: StateFlow<List<Book>> =
        library.catalogLocalBooks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val editionLinks: StateFlow<List<LibraryEditionLink>> =
        library.editionLinks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val savedBooks: StateFlow<Map<SavedBookList, List<Book>>> =
        combine(savedBooksFacade.saved, readingEnabled, ::Pair).flatMapLatest { (saved, reading) ->
            val keys = saved.values.flatten().distinct()
            if (keys.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyMap())
            else combine(keys.map(library::bookByKeyFlow)) { records ->
                val byKey = records.filterNotNull().filter { includesLibraryBook(it, reading) }.associateBy(Book::uniqueKey)
                SavedBookList.entries.associateWith { list -> saved[list].orEmpty().mapNotNull(byKey::get) }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private val excludedLibraryIds: StateFlow<Set<String>> =
        prefs.excludedLibraryIds.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val visibleBooks: StateFlow<List<Book>> =
        combine(catalogBooks, excludedLibraryIds, readingEnabled) { books, excluded, reading ->
            books.excludingLibraries(excluded).filter { includesLibraryBook(it, reading) }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val configuredConnections: StateFlow<List<ProviderConnection>?> = connectionRegistry.connections
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val sources: StateFlow<List<BookSource>> =
        combine(visibleBooks, configuredConnections) { list, connections ->
            (list.asSequence().map { it.source } + connections.orEmpty().asSequence().filter { it.enabled }.map { it.source })
                .distinct().sortedBy { it.displayName }.toList()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val availableLibraries: StateFlow<List<Library>> =
        library.libraries.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val siloConnections: StateFlow<List<ProviderConnection>> = configuredConnections.map { connections ->
        connections.orEmpty().filter { it.enabled && it.source == BookSource.SILO }.map { it.copy(lastSyncedAt = null) }.sortedBy { it.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val requestedLibrarySelection = MutableStateFlow<LibrarySelection?>(null)

    val librarySelection: StateFlow<LibrarySelection> = librarySelectionFlow(
        prefs.librarySelection,
        requestedLibrarySelection,
        sources,
        availableLibraries,
        configuredConnections.filterNotNull(),
        prefs.excludedLibraryIds,
    ).stateIn(viewModelScope, SharingStarted.Eagerly, LibrarySelection())

    @OptIn(ExperimentalCoroutinesApi::class)
    val effectiveMedia: StateFlow<MediaFilter> =
        librarySelection.flatMapLatest { selection ->
            combine(mediaPreference(libraryScopeKey(selection.source, selection.libraryId)), visibleBooks, readingEnabled) { saved, books, reading ->
                val explicit = MediaFilter.entries.firstOrNull { it.name == saved }
                effectiveLibraryMedia(resolveLibraryMedia(explicit, books, selection.source, selection.libraryId), reading)
            }.flowOn(Dispatchers.Default)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, MediaFilter.ALL)

    val totalCount: StateFlow<Int> =
        library.totalCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val libraries: StateFlow<List<Library>> =
        combine(availableLibraries, librarySelection, excludedLibraryIds) { libs, selection, excluded ->
            val included = libs.filterNot { it.id in excluded }
            val src = selection.source
            val scoped = if (src == null) included else included.filter { it.source == src }
            scoped
                .sortedWith(compareBy<Library> { it.name.lowercase() }.thenBy { it.id })
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val libraryConnectionLabels: StateFlow<Map<String, String>> =
        connectionRegistry.connections.map { connections ->
            connections.associate { connection ->
                connection.id to (connection.name.takeIf { it.isNotBlank() } ?: connection.serverUrl)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private val hiddenIds: StateFlow<Set<String>> =
        library.hiddenBookIds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val isRefreshing: StateFlow<Boolean> = library.isRefreshing
    val refreshError: StateFlow<String?> = library.refreshError
    val importIssues = combine(library.importIssues, librarySelection) { issues, selection ->
        val source = selection.source
        val selected = selection.libraryId
        issues.filter { issue ->
            (source == null || issue.report.source == source) && (selected == null || issue.scopeKey in setOf(
                com.enve.core.data.provider.catalogImportScopeKey(selected.substringBefore("::"), selected.substringAfter("::")),
                com.enve.core.data.provider.catalogImportScopeKey(selected.substringBefore("::"), null),
            ))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())


    val columns: StateFlow<Int> =
        prefs.libraryColumns.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 3)
    val cardStyle: StateFlow<BookCardStyle> =
        prefs.bookCardStyle.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BookCardStyle.STANDARD)

    private val _shelfPrefs = MutableStateFlow(LibraryShelfPrefs())
    val shelfPrefs: StateFlow<LibraryShelfPrefs> = _shelfPrefs.asStateFlow()
    private val shelfPrefsLoad = viewModelScope.launch {
        _shelfPrefs.value = decodeLibraryShelfPrefs(prefs.libraryBookshelf.first())
    }

    private val libraryScope: StateFlow<String> =
        librarySelection.map { libraryScopeKey(it.source, it.libraryId) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, ALL_LIBRARY_SCOPE)
    private val _comicBrowse = MutableStateFlow(ComicBrowseState())
    val comicBrowse: StateFlow<ComicBrowseState> = _comicBrowse.asStateFlow()
    private var comicBrowseScope: String? = null

    val displayColumns: StateFlow<Int> =
        combine(columns, comicBrowse, effectiveMedia) { global, comics, selected ->
            if (selected == MediaFilter.COMICS) comics.columns ?: global else global
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 3)

    private data class Scope(
        val source: BookSource?,
        val libraryId: String?,
        val media: MediaFilter,
        val hidden: Set<String>,
    )

    private val scopeFilter = combine(librarySelection, effectiveMedia, hiddenIds) { selection, media, hidden ->
        Scope(selection.source, selection.libraryId, media, hidden)
    }

    private val baseScopedBooks: StateFlow<List<Book>> =
        combine(visibleBooks, scopeFilter) { list, scope ->
            list.filter { matchesScope(it, scope) }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val scopedBooks: StateFlow<List<Book>> =
        combine(baseScopedBooks, advancedFilters) { books, filters ->
            books.filter { LibraryAdvancedFilterPolicy.matches(it, filters) }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private data class CatalogScope(
        val facet: LibraryFacet,
        val status: StatusFilter,
        val media: MediaFilter,
        val selection: LibrarySelection,
        val libraries: List<Library>,
    )

    val catalogPlan: StateFlow<LibraryCatalogPlan> = combine(
        combine(facet, effectiveStatus, effectiveMedia, librarySelection, availableLibraries, ::CatalogScope),
        advancedFilters,
        sortStack,
        query,
        combine(siloConnections, excludedLibraryIds, readingEnabled, ::Triple),
    ) { scope, advanced, sort, q, (silo, excluded, reading) ->
        val selection = scope.selection
        val scopeSource = selection.source ?: selection.libraryId?.let { id ->
            scope.libraries.firstOrNull { it.id == id && (selection.connectionId == null || it.connectionId == selection.connectionId) }?.source
        }
        libraryCatalogPlan(
            facet = scope.facet,
            status = scope.status,
            media = scope.media,
            selection = selection,
            scopeSource = scopeSource,
            advanced = advanced,
            sort = sort,
            query = q,
            siloEnabled = silo.isNotEmpty(),
            excludedLibraryIds = excluded,
            readingEnabled = reading,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryCatalogPlan())

    private val remoteCatalog = RemoteCatalogPager(viewModelScope, library::remoteCatalogPage)
    private val remoteFilterOptions = RemoteLookupLoader<RemoteFilterOptionsRequest, RemoteLibraryFilterOptions>(
        scope = viewModelScope,
        failure = RemoteLibraryFilterOptions(error = "Couldn't load filter options. Please retry."),
        isTypeahead = { previous, next -> previous.request == next.request && previous.search != next.search },
    ) { library.remoteCatalogFilterOptions(it.request, it.search) }
    private val remoteNameDirectory = RemoteNameDirectoryPager(viewModelScope) { key, cursors ->
        library.remoteCatalogFacetValues(key.request, key.facet, key.search, cursors)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val catalogReadiness: StateFlow<Map<String, LibraryOfflineReadiness>> =
        combine(visibleBooks, remoteCatalog.state) { local, remote -> (local + remote.books).distinctBy(Book::uniqueKey) }
            .distinctUntilChanged()
            .flatMapLatest(library::offlineReadiness)
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val catalogStatus: StateFlow<LibraryCatalogStatus> =
        combine(catalogPlan, remoteCatalog.state) { plan, remote ->
            val current = plan.live && remote.request == plan.request
            LibraryCatalogStatus(
                live = plan.live,
                cachedNotice = plan.cachedNotice,
                sortNotice = plan.sortNotice,
                loading = plan.live && (!current || remote.loading),
                offline = current && remote.offline,
                error = remote.error.takeIf { current },
                hasMore = current && remote.hasMore,
                refreshRequired = current && remote.refreshOnRetry && remote.books.isNotEmpty(),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LibraryCatalogStatus())

    val nameDirectory: StateFlow<LibraryNameDirectoryState?> =
        combine(catalogPlan, remoteNameDirectory.state, baseScopedBooks) { plan, remote, books ->
            val key = plan.directory ?: return@combine null
            val current = remote.takeIf { it.key == key }
            val local = if (plan.directoryIncludesLocal) localDirectoryNames(books, key.facet) else emptyList()
            LibraryNameDirectoryState(
                facet = key.facet,
                names = mergeDirectoryNames(local, current?.names.orEmpty(), key.search),
                hasMore = current?.truncated == true,
                loading = current == null || current.loading,
                error = current?.error,
                notice = plan.directoryNotice,
                canLoadMore = current?.nextCursors?.isNotEmpty() == true,
                loadingMore = current?.loadingMore == true,
            )
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private data class GatheredSeries(val request: RemoteLibraryRequest, val books: List<Book>, val complete: Boolean)

    private val gatheredSeries = MutableStateFlow<GatheredSeries?>(null)
    private val seriesDownloadsInFlight = MutableStateFlow<Set<Pair<String, RemoteLibraryRequest?>>>(emptySet())

    val filteredSeries: StateFlow<SeriesDownloadScope?> =
        combine(
            advancedFilters,
            catalogPlan,
            combine(baseScopedBooks, hiddenIds, ::Pair),
            remoteCatalog.state,
            gatheredSeries,
        ) { advanced, plan, (scoped, hidden), remote, gathered ->
            val name = advanced.seriesNames.singleOrNull() ?: return@combine null
            val nameOnly = LibraryAdvancedFilters(seriesNames = setOf(name))
            val request = plan.request?.let { seriesCatalogRequest(it, name) }
            val displayed = remote.takeIf { request != null && it.request == plan.request }
            val current = gathered?.takeIf { it.request == request }
            val displayedComplete = displayed != null && plan.request == request && !displayed.hasMore &&
                !displayed.loading && displayed.error == null && !displayed.offline
            val local = scoped.filter { (request == null || it.source != BookSource.SILO) && LibraryAdvancedFilterPolicy.matches(it, nameOnly) }
            val server = current?.books
                ?: displayed?.books.orEmpty().filter { it.id !in hidden && LibraryAdvancedFilterPolicy.matches(it, nameOnly) }
            SeriesDownloadScope(
                title = name,
                books = seriesPlaybackOrder((local + server).distinctBy(Book::uniqueKey)),
                partial = request != null && current?.complete != true && !displayedComplete,
                remote = request,
            )
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _filterOptionSearch = MutableStateFlow("")
    val filterOptionSearch: StateFlow<String> = _filterOptionSearch.asStateFlow()
    private val filterSheetVisible = MutableStateFlow(false)

    val filterOptions: StateFlow<LibraryFilterOptionsState> = combine(
        combine(baseScopedBooks, effectiveStatus, catalogPlan, ::Triple),
        remoteFilterOptions.state,
        _filterOptionSearch,
        advancedFilters,
    ) { (books, selectedStatus, plan), remote, search, advanced ->
        val scope = plan.optionsRequest
        val local = LibraryAdvancedFilterPolicy.options(
            books.filter { matchesStatus(it, selectedStatus, catalogReadiness.value, readingEnabled.value) && (scope == null || it.source != BookSource.SILO) },
        )
        val remoteKey = scope?.let { RemoteFilterOptionsRequest(filterOptionsScope(it), search.trim()) }
        val current = remote.takeIf { remoteKey != null && it.key == remoteKey }
        val remoteOptions = current?.result?.options
        val (genres, moreGenres) = visibleFilterOptions(local.genres + remoteOptions?.genres.orEmpty(), advanced.genres, search)
        val (languages, moreLanguages) = visibleFilterOptions(local.languages + remoteOptions?.languages.orEmpty(), advanced.languages, search)
        LibraryFilterOptionsState(
            genres = genres,
            languages = languages,
            hasMore = moreGenres || moreLanguages || remoteOptions?.hasMore == true,
            loading = scope != null && (current == null || current.loading),
            error = current?.result?.error,
            remote = scope != null,
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LibraryFilterOptionsState())

    private data class DisplayFilter(
        val query: String,
        val status: StatusFilter,
        val sort: List<SortDescriptor>,
        val scope: Scope,
        val advanced: LibraryAdvancedFilters,
    )

    private val displayFilter =
        combine(query, effectiveStatus, sortStack, scopeFilter, advancedFilters) { q, st, stack, scope, advanced ->
            DisplayFilter(q, st, stack, scope, advanced)
        }

    val books: StateFlow<List<Book>> =
        combine(visibleBooks, displayFilter, catalogPlan, remoteCatalog.state, catalogReadiness) { list, filter, plan, remote, readiness ->
            val request = plan.request
            val local = list.asSequence()
                .filter { request == null || it.source != BookSource.SILO }
                .filter { matchesScope(it, filter.scope) }
                .filter { matchesStatus(it, filter.status, readiness, readingEnabled.value) }
                .filter { LibraryAdvancedFilterPolicy.matches(it, filter.advanced) }
                .filter { filter.query.isBlank() || matchesQuery(it, filter.query) }
            if (request == null) return@combine local.sortedWith(comparatorFor(filter.sort)).toList()
            val current = remote.request == request
            val remoteBooks = if (current) remote.books.filter { it.id !in filter.scope.hidden } else emptyList()
            mergeCatalogPages(local.toList(), remoteBooks, remoteCatalogComparator(request.catalog.sort), current && remote.hasMore)
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val comicSeries: StateFlow<List<ComicSeriesSummary>> =
        combine(books, effectiveMedia) { list, selected ->
            if (selected == MediaFilter.COMICS) comicSeriesSummaries(list) else emptyList()
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val comicSeriesView: StateFlow<ComicSeriesView?> =
        combine(baseScopedBooks, books, comicBrowse, effectiveMedia) { catalog, visible, state, selected ->
            state.seriesKey?.takeIf { selected == MediaFilter.COMICS }?.let { comicSeriesView(it, catalog, visible, state) }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val selection = MutableStateFlow<Set<String>>(emptySet())
    val selectionMode = MutableStateFlow(false)

    val series: StateFlow<List<BrowseGroup>> = scopedBooks.map { list ->
        list.groupBy { it.seriesName?.trim().orEmpty() }
            .filterKeys { it.isNotBlank() }
            .map { (name, books) ->
                val unread = books.count { !isReadInLibrary(it) }
                BrowseGroup(
                    key = name,
                    name = name,
                    count = books.size,
                    coverUrl = books.firstNotNullOfOrNull(Book::coverUrl),
                    secondary = if (unread == 0) "✓ All read" else "$unread unread",
                )
            }
            .sortedBy { it.name.lowercase() }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val authors: StateFlow<List<BrowseGroup>> = scopedBooks.map { list ->
        browseGroups(list) { contributorNames(it.author) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _shelves = MutableStateFlow<List<BrowseGroup>>(emptyList())
    val shelves: StateFlow<List<BrowseGroup>> = _shelves
    private val _shelvesLoading = MutableStateFlow(false)
    val shelvesLoading: StateFlow<Boolean> = _shelvesLoading
    private val _bookOrbitCollectionConnections = MutableStateFlow<List<LibraryConnectionOption>>(emptyList())
    val bookOrbitCollectionConnections: StateFlow<List<LibraryConnectionOption>> = _bookOrbitCollectionConnections
    private val _batchCollectionPicker = MutableStateFlow(BatchCollectionPickerState())
    val batchCollectionPicker: StateFlow<BatchCollectionPickerState> = _batchCollectionPicker

    val hasGrimmoryConnection: StateFlow<Boolean> =
        connectionRegistry.connections.map { connections ->
            connections.any { it.enabled && it.source == BookSource.GRIMMORY }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _drill = MutableStateFlow<DrillDown?>(null)
    internal val folderSettings = FolderSettings(prefs, viewModelScope)
    val drill: StateFlow<DrillDown?> =
        combine(_drill, folderSettings.values, scopedBooks, catalogReadiness, readingEnabled) { raw, settings, source, ready, reading ->
            val kind = raw?.kind?.folder ?: return@combine raw
            val filter = BookFilter(kind, raw.title)
            val options = settings[filter.kind] ?: FolderOptions()
            val matches = source.filter { filter.matches(it) }
            val ordered = library.folderBooks(matches, options, ready, reading)
            raw.copy(books = if (options.sort.isNotEmpty()) ordered else when (raw.kind) {
                DrillKind.SERIES -> seriesPlaybackOrder(ordered)
                else -> ordered.sortedWith(comparatorFor(DEFAULT_SORT))
            })
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    private var shelfSearchJob: Job? = null
    private var shelfLoadJob: Job? = null
    private var drillGeneration: Long = 0L

    init {
        viewModelScope.launch {
            library.libraries.first { it.isNotEmpty() }
            savedBooksFacade.refresh()
        }
        viewModelScope.launch {
            val saved = decodeAdvancedFilters(prefs.libraryAdvancedFilters.first())
            if (!hasEditedAdvancedFilters) _advancedFilters.value = saved
        }
        viewModelScope.launch {
            val savedStatus = prefs.libraryStatus.first().let { raw -> StatusFilter.entries.firstOrNull { it.name == raw } }
            if (!hasEditedStatus) savedStatus?.let { status.value = it }
        }
        viewModelScope.launch {
            libraryScope.collectLatest { scope ->
                val savedComics = decodeComicBrowseState(prefs.comicBrowseState(scope).first())
                if (scope != currentLibraryScope()) return@collectLatest
                if (comicBrowseScope != scope) {
                    comicBrowseScope = scope
                    _comicBrowse.value = savedComics
                }
            }
        }
        viewModelScope.launch {
            excludedLibraryIds.collect { invalidateDrill() }
        }
        viewModelScope.launch {
            combine(catalogPlan, siloConnections) { plan, connections -> plan.request to connections }
                .collect { (request, connections) -> remoteCatalog.submit(request, connections) }
        }
        viewModelScope.launch {
            siloConnections.collect {
                remoteFilterOptions.retry()
                remoteNameDirectory.reload()
            }
        }
        viewModelScope.launch {
            combine(catalogPlan, _filterOptionSearch, filterSheetVisible) { plan, search, visible ->
                plan.optionsRequest?.takeIf { visible }?.let { RemoteFilterOptionsRequest(filterOptionsScope(it), search.trim()) }
            }.collect { remoteFilterOptions.submit(it) }
        }
        viewModelScope.launch {
            catalogPlan.collect { remoteNameDirectory.submit(it.directory) }
        }
    }

    fun loadMoreCatalog() = remoteCatalog.loadMore()

    fun retryCatalog() = remoteCatalog.retry()

    fun setFilterSheetVisible(visible: Boolean) {
        filterSheetVisible.value = visible
        if (!visible) _filterOptionSearch.value = ""
    }

    fun setFilterOptionSearch(search: String) {
        _filterOptionSearch.value = search
    }

    fun retryFilterOptions() = remoteFilterOptions.retry()

    fun retryNameDirectory() = remoteNameDirectory.retry()

    fun loadMoreNames() = remoteNameDirectory.loadMore()

    fun selectDirectoryName(name: String) {
        val directory = catalogPlan.value.directory ?: return
        val current = advancedFilters.value
        setAdvancedFilters(
            when (directory.facet) {
                RemoteCatalogFacet.AUTHOR -> current.copy(authors = setOf(name))
                RemoteCatalogFacet.NARRATOR -> current.copy(narrators = setOf(name))
                RemoteCatalogFacet.SERIES -> current.copy(seriesNames = setOf(name))
            },
        )
        query.value = ""
        setFacet(LibraryFacet.BOOKS)
    }

    fun removeNameFilter(facet: RemoteCatalogFacet, name: String) {
        val current = advancedFilters.value
        setAdvancedFilters(
            when (facet) {
                RemoteCatalogFacet.AUTHOR -> current.copy(authors = current.authors - name)
                RemoteCatalogFacet.NARRATOR -> current.copy(narrators = current.narrators - name)
                RemoteCatalogFacet.SERIES -> current.copy(seriesNames = current.seriesNames - name)
            },
        )
    }

    private fun currentLibraryScope(): String = librarySelection.value.let { libraryScopeKey(it.source, it.libraryId) }

    private fun mediaPreference(scope: String) =
        if (scope == ALL_LIBRARY_SCOPE) prefs.libraryMedia else prefs.scopedLibraryMedia(scope)

    private fun currentLibrarySelection(): LibrarySelection {
        val selection = requestedLibrarySelection.value ?: librarySelection.value
        val connections = configuredConnections.value ?: return selection
        return restorableLibrarySelection(selection, sources.value, availableLibraries.value, connections, excludedLibraryIds.value)
    }

    private fun persistLibrarySelection(selection: LibrarySelection) {
        requestedLibrarySelection.value = selection
        viewModelScope.launch { prefs.setLibrarySelection(encodeLibrarySelection(selection)) }
    }

    fun setQuery(q: String) {
        query.value = q
        val shelf = _drill.value?.shelf ?: return
        shelfSearchJob?.cancel()
        shelfLoadJob?.cancel()
        val generation = nextDrillGeneration()
        shelfSearchJob = viewModelScope.launch {
            delay(300)
            val result = loadVisibleShelfPage(shelf.key, page = 0, query = q.ifBlank { null })
            if (!isCurrentShelfRequest(generation, shelf.key)) return@launch
            _drill.value = DrillDown(
                shelf.name,
                result.items.excludingLibraries(excludedLibraryIds.value),
                DrillKind.SHELF,
                shelf,
                result.page,
                result.hasMore,
            )
        }
    }
    fun setStatus(s: StatusFilter) {
        hasEditedStatus = true
        status.value = s
        viewModelScope.launch { prefs.setLibraryStatus(s.name) }
    }
    fun setSourceFilter(s: BookSource?) {
        val selection = currentLibrarySelection()
        val keepsLibrary = s == null || availableLibraries.value.any { it.id == selection.libraryId && it.source == s }
        persistLibrarySelection(if (keepsLibrary) selection.copy(source = s) else LibrarySelection(source = s))
    }
    fun setLibraryFilter(name: String?) {
        val selected = name?.takeUnless { it in excludedLibraryIds.value }
        val target = availableLibraries.value.firstOrNull { it.id == selected }
        val source = currentLibrarySelection().source?.takeIf { target == null || target.source == it }
        persistLibrarySelection(LibrarySelection(source, selected, target?.connectionId))
    }
    fun setMedia(m: MediaFilter) {
        val scope = currentLibrarySelection().let { libraryScopeKey(it.source, it.libraryId) }
        viewModelScope.launch {
            if (scope == ALL_LIBRARY_SCOPE) prefs.setLibraryMedia(m.name) else prefs.setScopedLibraryMedia(scope, m.name)
        }
    }

    fun setComicFacet(f: LibraryFacet) = updateComicBrowse {
        it.copy(facet = f, seriesKey = null, section = null, expandedVolumeIds = emptySet())
    }

    fun openComicSeries(series: ComicSeriesSummary) = updateComicBrowse { state -> openedComicSeriesState(state, series) }

    fun closeComicSeries() = updateComicBrowse { it.copy(seriesKey = null, section = null, expandedVolumeIds = emptySet()) }

    fun selectComicSection(section: ComicSection) = updateComicBrowse { it.copy(section = section) }

    fun toggleComicVolume(id: String) = updateComicBrowse { state ->
        val expanded = state.expandedVolumeIds
        state.copy(expandedVolumeIds = if (id in expanded) expanded - id else expanded + id)
    }

    private fun updateComicBrowse(transform: (ComicBrowseState) -> ComicBrowseState) {
        val scope = currentLibraryScope()
        val next = transform(if (comicBrowseScope == scope) _comicBrowse.value else ComicBrowseState())
        comicBrowseScope = scope
        _comicBrowse.value = next
        viewModelScope.launch { prefs.setComicBrowseState(scope, encodeComicBrowseState(next)) }
    }

    fun toggleGenre(genre: String) {
        val current = advancedFilters.value
        val selected = current.genres.toMutableSet()
        if (!selected.add(genre)) selected.remove(genre)
        setAdvancedFilters(current.copy(genres = selected))
    }

    fun toggleLanguage(language: String) {
        val current = advancedFilters.value
        val selected = current.languages.toMutableSet()
        if (!selected.add(language)) selected.remove(language)
        setAdvancedFilters(current.copy(languages = selected))
    }

    fun setMinimumRating(rating: Float?) {
        setAdvancedFilters(advancedFilters.value.copy(minimumRating = rating))
    }

    fun setSeriesFilter(series: SeriesFilter) {
        setAdvancedFilters(advancedFilters.value.copy(series = series))
    }

    fun addSort(field: LibrarySort) = setSortStack(
        sortStack.value + SortDescriptor(field, field.defaultDirection),
    )

    fun removeSort(field: LibrarySort) = setSortStack(
        sortStack.value.filterNot { it.field == field },
    )

    fun setSortDirection(field: LibrarySort, direction: SortDirection) = setSortStack(
        sortStack.value.map { if (it.field == field) it.copy(direction = direction) else it },
    )

    fun setPrimaryDirection(direction: SortDirection) = setSortStack(
        sortStack.value.mapIndexed { i, d -> if (i == 0) d.copy(direction = direction) else d },
    )

    fun moveSortUp(field: LibrarySort) = moveSort(field, -1)
    fun moveSortDown(field: LibrarySort) = moveSort(field, +1)

    fun clearSorting() = setSortStack(emptyList())

    fun resetFiltersAndSorting() {
        setStatus(StatusFilter.ALL)
        setMedia(MediaFilter.ALL)
        setAdvancedFilters(LibraryAdvancedFilters())
        clearSorting()
    }

    private fun setAdvancedFilters(filters: LibraryAdvancedFilters) {
        hasEditedAdvancedFilters = true
        _advancedFilters.value = filters
        viewModelScope.launch {
            prefs.setLibraryAdvancedFilters(encodeAdvancedFilters(filters))
        }
    }

    private fun moveSort(field: LibrarySort, delta: Int) {
        val stack = sortStack.value.toMutableList()
        val index = stack.indexOfFirst { it.field == field }
        val target = index + delta
        if (index == -1 || target !in stack.indices) return
        val item = stack.removeAt(index)
        stack.add(target, item)
        setSortStack(stack)
    }

    private fun setSortStack(stack: List<SortDescriptor>) {
        viewModelScope.launch {
            prefs.setLibrarySortStack(encodeSortStack(stack))
        }
    }

    fun setFacet(f: LibraryFacet) {
        facet.value = f
        invalidateDrill()
        when (f) {
            LibraryFacet.SERIES, LibraryFacet.AUTHORS, LibraryFacet.NARRATORS, LibraryFacet.GENRES -> Unit
            LibraryFacet.SHELVES -> if (_shelves.value.isEmpty()) loadShelves()
            LibraryFacet.BOOKS -> Unit
        }
    }

    val genres: StateFlow<List<BrowseGroup>> = scopedBooks.map { books ->
        browseGroups(books) { book -> book.categories.map { it.trim() }.filter(String::isNotEmpty).distinct() }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val narrators: StateFlow<List<BrowseGroup>> = scopedBooks.map { list ->
        browseGroups(list) { contributorNames(it.narrator) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun openSeries(name: String) = openFolder(name, DrillKind.SERIES)
    fun openAuthor(name: String) = openFolder(name, DrillKind.AUTHOR)
    fun openGenre(name: String) = openFolder(name, DrillKind.GENRE)
    fun openNarrator(name: String) = openFolder(name, DrillKind.NARRATOR)

    private fun openFolder(name: String, kind: DrillKind) {
        invalidateDrill()
        _drill.value = DrillDown(name, emptyList(), kind)
    }

    fun openShelf(shelf: BrowseGroup) {
        shelfSearchJob?.cancel()
        shelfLoadJob?.cancel()
        val generation = nextDrillGeneration()
        shelfLoadJob = viewModelScope.launch {
            val result = loadVisibleShelfPage(shelf.key, page = 0, query = query.value.ifBlank { null })
            if (!isCurrentShelfRequest(generation, shelf.key, allowUnopened = true)) return@launch
            _drill.value = DrillDown(
                shelf.name,
                result.items,
                DrillKind.SHELF,
                shelf,
                result.page,
                result.hasMore,
            )
        }
    }
    fun loadMoreShelf() {
        val current = _drill.value ?: return
        val shelf = current.shelf ?: return
        if (!current.hasMore || current.loadingMore || shelfSearchJob?.isActive == true) return
        shelfLoadJob?.cancel()
        val generation = nextDrillGeneration()
        _drill.value = current.copy(loadingMore = true)
        shelfLoadJob = viewModelScope.launch {
            val result = loadVisibleShelfPage(shelf.key, page = current.page + 1, query = query.value.ifBlank { null })
            if (!isCurrentShelfRequest(generation, shelf.key)) return@launch
            _drill.value = current.copy(
                books = (current.books + result.items).distinctBy(Book::uniqueKey),
                page = result.page,
                hasMore = result.hasMore,
                loadingMore = false,
            )
        }
    }
    fun clearDrill() { invalidateDrill() }

    private suspend fun loadVisibleShelfPage(key: String, page: Int, query: String?): com.enve.engine.library.LibraryShelfPage {
        var nextPage = page
        while (true) {
            val result = library.shelfBooksPage(key, page = nextPage, query = query)
            val visible = result.items.excludingLibraries(excludedLibraryIds.value)
                .filter { includesLibraryBook(it, readingEnabled.value) }
            if (visible.isNotEmpty() || !result.hasMore) return result.copy(items = visible)
            nextPage = result.page + 1
        }
    }

    private fun nextDrillGeneration(): Long {
        drillGeneration += 1L
        return drillGeneration
    }

    private fun isCurrentShelfRequest(generation: Long, shelfKey: String, allowUnopened: Boolean = false): Boolean {
        if (generation != drillGeneration) return false
        val currentShelf = _drill.value?.shelf?.key
        return (allowUnopened && currentShelf == null) || currentShelf == shelfKey
    }

    private fun invalidateDrill() {
        nextDrillGeneration()
        shelfSearchJob?.cancel()
        shelfLoadJob?.cancel()
        _drill.value = null
    }

    private fun loadShelves() {
        if (_shelvesLoading.value) return
        viewModelScope.launch {
            _shelvesLoading.value = true
            try {
                _shelves.value = library.browseShelves()
                _bookOrbitCollectionConnections.value = library.bookOrbitCollectionConnections()
            } finally {
                _shelvesLoading.value = false
            }
        }
    }

    fun dismissImportIssues(issues: List<com.enve.core.data.provider.CatalogImportIssue>) = viewModelScope.launch {
        library.dismissImportIssues(issues)
    }

    fun refresh() = viewModelScope.launch {
        library.refresh()
        gatheredSeries.value = null
        remoteCatalog.reload()
        remoteNameDirectory.reload()
        remoteFilterOptions.retry()
        savedBooksFacade.refresh()
        if (_shelves.value.isNotEmpty() || facet.value == LibraryFacet.SHELVES) {
            _shelvesLoading.value = true
            try {
                _shelves.value = library.browseShelves()
            } finally {
                _shelvesLoading.value = false
            }
        }
    }

    fun cycleColumns() {
        val next = if (displayColumns.value >= 4) 1 else displayColumns.value + 1
        if (effectiveMedia.value == MediaFilter.COMICS) updateComicBrowse { it.copy(columns = next) }
        else viewModelScope.launch { prefs.setLibraryColumns(next) }
    }

    fun setLibraryLayout(layout: LibraryLayout) = updateShelfPrefs { it.copy(layout = layout) }

    fun setSeriesGrouping(enabled: Boolean) = updateShelfPrefs { it.copy(groupSeries = enabled) }

    fun setShelfStyle(style: ShelfStyle) = updateShelfPrefs { it.copy(style = style) }

    fun toggleShelfFeatured(book: Book) = updateShelfPrefs { it.togglingFeatured(book.uniqueKey) }

    private fun updateShelfPrefs(transform: (LibraryShelfPrefs) -> LibraryShelfPrefs) {
        viewModelScope.launch {
            shelfPrefsLoad.join()
            prefs.setLibraryBookshelf(encodeLibraryShelfPrefs(_shelfPrefs.updateAndGet(transform)))
        }
    }

    fun createBookOrbitCollection(connectionId: String, edit: BookOrbitCollectionEdit) = viewModelScope.launch {
        if (library.createBookOrbitCollection(connectionId, edit) == null) {
            notice.value = "Couldn't create the collection. Check your account permissions."
        }
        reloadShelves()
    }

    fun updateBookOrbitCollection(collection: BrowseGroup, edit: BookOrbitCollectionEdit) = viewModelScope.launch {
        if (library.updateBookOrbitCollection(collection, edit) == null) notice.value = "Couldn't update the collection."
        reloadShelves()
    }

    fun deleteBookOrbitCollection(collection: BrowseGroup) = viewModelScope.launch {
        if (!library.deleteBookOrbitCollection(collection)) notice.value = "Couldn't delete the collection."
        _drill.value = null
        reloadShelves()
    }

    fun removeBookFromShelf(book: Book) = viewModelScope.launch {
        val current = _drill.value ?: return@launch
        val shelf = current.shelf ?: return@launch
        if (library.removeBookFromBookOrbitCollection(shelf, book)) {
            _drill.value = current.copy(books = current.books.filterNot { it.id == book.id })
        } else {
            notice.value = "Couldn't remove the book from the collection."
        }
        reloadShelves()
    }

    fun moveBookOrbitCollection(collection: BrowseGroup, delta: Int) = viewModelScope.launch {
        val connectionId = collection.sourceConnectionId ?: return@launch
        val ordered = _shelves.value
            .filter { it.source.usesLibraryApi && it.sourceConnectionId == connectionId }
            .sortedBy { it.displayOrder }
            .toMutableList()
        val index = ordered.indexOfFirst { it.key == collection.key }
        val target = index + delta
        if (index == -1 || target !in ordered.indices) return@launch
        val item = ordered.removeAt(index)
        ordered.add(target, item)
        if (!library.reorderBookOrbitCollections(connectionId, ordered.map { it.key })) {
            notice.value = "Couldn't reorder the collections."
        }
        reloadShelves()
    }

    private suspend fun reloadShelves() {
        _shelves.value = library.browseShelves()
        _bookOrbitCollectionConnections.value = library.bookOrbitCollectionConnections()
    }

    fun openBatchCollectionPicker() {
        val targets = selectedBooks()
        val connectionId = targets.map { it.connectionId }.distinct().singleOrNull()
        if (targets.isEmpty() || connectionId == null || targets.any { !it.source.usesLibraryApi }) {
            notice.value = "Collections require books from the same server."
            return
        }

        _batchCollectionPicker.value = BatchCollectionPickerState(isVisible = true, isLoading = true)
        viewModelScope.launch {
            val connection = library.bookOrbitCollectionConnections().firstOrNull { it.id == connectionId }
            if (connection == null) {
                _batchCollectionPicker.value = BatchCollectionPickerState()
                notice.value = "Reconnect to your server to edit your collections."
                return@launch
            }
            val collections = library.browseShelves().filter {
                it.source.usesLibraryApi && it.sourceConnectionId == connectionId && it.isEditable
            }
            _batchCollectionPicker.value = BatchCollectionPickerState(
                isVisible = true,
                connection = connection,
                collections = collections,
            )
        }
    }

    fun closeBatchCollectionPicker() {
        _batchCollectionPicker.value = BatchCollectionPickerState()
    }

    fun addSelectedToBookOrbitCollection(collection: BrowseGroup) {
        val targets = selectedBooks()
        closeBatchCollectionPicker()
        endSelection()
        viewModelScope.launch {
            if (library.addBooksToBookOrbitCollection(collection, targets)) {
                notice.value = "Added ${targets.size} ${if (targets.size == 1) "book" else "books"} to \"${collection.name}\"."
            } else {
                notice.value = "Couldn't add the selected books to the collection."
            }
            reloadShelves()
        }
    }

    fun createBookOrbitCollectionFromSelection(connectionId: String, edit: BookOrbitCollectionEdit) {
        val targets = selectedBooks()
        closeBatchCollectionPicker()
        endSelection()
        viewModelScope.launch {
            val collection = library.createBookOrbitCollection(connectionId, edit)
            if (collection == null) {
                notice.value = "Couldn't create the collection. Check your account permissions."
            } else if (!library.addBooksToBookOrbitCollection(collection, targets)) {
                notice.value = "Created \"${collection.name}\", but couldn't add the selected books."
            } else {
                notice.value = "Created \"${collection.name}\" with ${targets.size} ${if (targets.size == 1) "book" else "books"}."
            }
            reloadShelves()
        }
    }

    val notice = MutableStateFlow<String?>(null)
    fun dismissNotice() { notice.value = null }

    fun setFinished(book: Book, finished: Boolean) = viewModelScope.launch {
        if (!library.setFinished(book, finished)) {
            notice.value = "Couldn't update \"${book.title}\" on the server."
        }
    }
    fun hide(book: Book) = viewModelScope.launch { library.setHidden(book.id, true) }
    fun download(book: Book) = viewModelScope.launch { downloadBook(book) }

    private suspend fun downloadBook(book: Book) {
        try {
            library.download(book)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            notice.value = "Couldn't prepare this download. Check the server connection and try again."
        }
    }
    fun removeDownload(book: Book) = viewModelScope.launch { library.removeDownload(book) }

    fun seriesDownloadSummary(scope: SeriesDownloadScope): Flow<SeriesDownloadSummary> =
        combine(library.downloadStates(scope.books), seriesDownloadsInFlight) { states, inFlight ->
            seriesDownloadSummary(scope, states, scope.identity in inFlight, library::supportsDownload)
        }

    fun downloadSeries(scope: SeriesDownloadScope) {
        val identity = scope.identity
        if (identity in seriesDownloadsInFlight.value) return
        seriesDownloadsInFlight.update { it + identity }
        viewModelScope.launch {
            try {
                var books = scope.books
                var complete = true
                val request = scope.remote
                if (request != null && scope.partial) {
                    val gathered = collectRemoteSeries(request, load = library::remoteCatalogPage)
                    val visible = gathered.books.filter { it.id !in hiddenIds.value && includesLibraryBook(it, readingEnabled.value) }
                    gatheredSeries.value = GatheredSeries(request, visible, gathered.complete)
                    complete = gathered.complete
                    books = seriesPlaybackOrder((scope.books + visible).distinctBy(Book::uniqueKey))
                }
                val queue = seriesDownloadQueue(books, library.downloadStates(books).first(), library::supportsDownload)
                var failed = 0
                for (book in queue) {
                    try {
                        library.download(book)
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        failed += 1
                    }
                }
                notice.value = seriesDownloadNotice(
                    title = scope.title,
                    queued = queue.size - failed,
                    failed = failed,
                    unsupported = books.count { !library.supportsDownload(it) },
                    complete = complete,
                )
            } finally {
                seriesDownloadsInFlight.update { it - identity }
            }
        }
    }

    fun playAllDrill(): Boolean {
        val current = drill.value ?: return false
        if (current.kind == DrillKind.SHELF || current.books.none(Book::hasPlayableAudio)) return false
        playback.playAll(current.books, "${current.kind.name}:${current.title}")
        return true
    }

    fun playSelected(): Boolean {
        val targets = selectedBooks()
        if (targets.none(Book::hasPlayableAudio)) {
            notice.value = "The selected books don't contain playable audio."
            return false
        }
        endSelection()
        playback.playAll(targets, "SELECTION")
        return true
    }

    fun addNext(book: Book) {
        if (!book.hasPlayableAudio) return
        playback.addNext(book)
        notice.value = "\"${book.title}\" will play next."
    }

    fun addLast(book: Book) {
        if (!book.hasPlayableAudio) return
        playback.addLast(book)
        notice.value = "Added \"${book.title}\" to Up Next."
    }

    fun beginSelection() {
        selectionMode.value = true
        selection.value = emptySet()
    }

    fun startSelection(book: Book) {
        selectionMode.value = true
        selection.value = setOf(book.uniqueKey)
    }

    fun toggleSelected(book: Book) {
        selection.value = if (book.uniqueKey in selection.value) selection.value - book.uniqueKey else selection.value + book.uniqueKey
    }

    fun selectAllVisible() { selection.value = selectionCandidates().map { it.uniqueKey }.toSet() }

    fun endSelection() {
        closeBatchCollectionPicker()
        selectionMode.value = false
        selection.value = emptySet()
    }

    fun bulkAddToUpNext() {
        val targets = selectedBooks().filter(Book::hasPlayableAudio)
        if (targets.isEmpty()) {
            notice.value = "The selected books don't contain playable audio."
            return
        }
        endSelection()
        playback.addLast(targets)
        notice.value = "Added ${targets.size} ${if (targets.size == 1) "book" else "books"} to Up Next."
    }

    fun bulkFinished(finished: Boolean) {
        val targets = selectedBooks()
        endSelection()
        viewModelScope.launch {
            val failed = targets.count { !library.setFinished(it, finished) }
            if (failed > 0) notice.value = "Couldn't update $failed of ${targets.size} books."
        }
    }

    fun openBook(book: Book, listen: Boolean, open: (Book) -> Unit) {
        viewModelScope.launch {
            val readiness = library.offlineReadiness(listOf(book)).first()[book.uniqueKey]
            if (libraryOpenAllowed(readiness, listen)) {
                open(book)
            } else {
                notice.value = mediumUnavailableMessage(book, listen)
            }
        }
    }

    fun bulkHide() = bulk { library.setHidden(it.id, true) }

    fun bulkDownload() {
        val targets = selectedBooks().filter { it.source != BookSource.LOCAL }
        endSelection()
        viewModelScope.launch {
            val readiness = library.offlineReadiness(targets).first()
            val (reachable, unreachable) = targets.partition { readiness[it.uniqueKey]?.server == true }
            reachable.forEach { downloadBook(it) }
            if (unreachable.isNotEmpty()) {
                notice.value = "Skipped ${unreachable.size} ${if (unreachable.size == 1) "book" else "books"} whose source is disabled or removed."
            }
        }
    }

    private fun bulk(action: suspend (Book) -> Unit) {
        val targets = selectedBooks()
        endSelection()
        viewModelScope.launch { targets.forEach { action(it) } }
    }

    private fun selectionCandidates(): List<Book> = drill.value?.books ?: books.value

    private fun selectedBooks(): List<Book> = selectionCandidates().filter { it.uniqueKey in selection.value }

    private fun matchesScope(book: Book, scope: Scope): Boolean =
        book.id !in scope.hidden &&
            (scope.source == null || book.source == scope.source) &&
            (scope.libraryId == null || book.libraryId == scope.libraryId) &&
            matchesMedia(book, scope.media)

    private fun matchesMedia(b: Book, m: MediaFilter): Boolean = when (m) {
        MediaFilter.ALL -> true
        MediaFilter.AUDIOBOOKS -> b.mediaType == AppMediaType.AUDIOBOOK
        MediaFilter.EBOOKS -> b.mediaType == AppMediaType.EBOOK
        MediaFilter.COMICS -> b.isComic
    }

    private fun browseGroups(books: List<Book>, selector: (Book) -> List<String>): List<BrowseGroup> {
        val groups = linkedMapOf<String, MutableList<Book>>()
        books.forEach { book -> selector(book).forEach { groups.getOrPut(it, ::mutableListOf).add(book) } }
        return groups.map { (name, matches) ->
            BrowseGroup(key = name, name = name, count = matches.size, coverUrl = matches.firstNotNullOfOrNull(Book::coverUrl))
        }.sortedBy { it.name.lowercase() }
    }

    private fun matchesQuery(b: Book, q: String): Boolean {
        val needle = q.trim()
        return b.title.contains(needle, ignoreCase = true) ||
            (b.author?.contains(needle, ignoreCase = true) == true) ||
            (b.seriesName?.contains(needle, ignoreCase = true) == true) ||
            (b.narrator?.contains(needle, ignoreCase = true) == true)
    }
}

internal fun matchesStatus(b: Book, s: StatusFilter, readiness: Map<String, LibraryOfflineReadiness>, readingEnabled: Boolean): Boolean = when (s) {
    StatusFilter.ALL -> true
    StatusFilter.CURRENTLY_READING -> inProgress(b)
    StatusFilter.UNREAD -> !isReadInLibrary(b)
    StatusFilter.LISTENING -> b.mediaType == AppMediaType.AUDIOBOOK && inProgress(b)
    StatusFilter.READING -> b.mediaType == AppMediaType.EBOOK && inProgress(b)
    StatusFilter.FINISHED -> isReadInLibrary(b)
    StatusFilter.DOWNLOADED -> isDownloadedForMode(b, readiness[b.uniqueKey], readingEnabled)
}

private fun inProgress(b: Book): Boolean =
    !isReadInLibrary(b) && statusAllowsContinue(b) &&
        (b.readStatus == ReadStatus.IN_PROGRESS ||
            b.serverReadStatus?.uppercase() in setOf("READING", "RE_READING", "IN_PROGRESS") ||
            b.readProgress in 0.01f..FINISHED_PROGRESS_THRESHOLD || b.currentTime > 0L || (b.epubProgress ?: 0f) in 0.01f..FINISHED_PROGRESS_THRESHOLD)

private fun statusAllowsContinue(book: Book): Boolean {
    if (book.source != BookSource.GRIMMORY && !book.source.usesLibraryApi) return true
    val status = book.serverReadStatus?.uppercase() ?: return true
    return status == "READING" || status == "RE_READING" || status == "IN_PROGRESS"
}

internal fun comparatorFor(stack: List<SortDescriptor>, downloads: Map<String, Long> = emptyMap()): Comparator<Book> {
    val keys = SortKeys(downloads)
    return Comparator { a, b ->
        for (descriptor in stack.ifEmpty { DEFAULT_SORT }) {
            val aMissing = missingSortValue(a, descriptor.field, keys)
            val bMissing = missingSortValue(b, descriptor.field, keys)
            if (aMissing != bMissing) return@Comparator if (aMissing) 1 else -1
            val cmp = sortComparison(a, b, descriptor.field, keys)
            if (cmp != 0) {
                return@Comparator if (descriptor.direction == SortDirection.ASCENDING) cmp else -cmp
            }
        }
        a.title.compareTo(b.title, ignoreCase = true)
    }
}

private fun missingSortValue(b: Book, field: LibrarySort, keys: SortKeys): Boolean = when (field) {
    LibrarySort.PUBLICATION -> keys.publication(b) == null
    LibrarySort.DOWNLOAD -> b.uniqueKey !in keys.downloads
    LibrarySort.ADDED -> b.addedOn <= 0L
    LibrarySort.RECENT -> b.lastReadTime <= 0L && b.addedOn <= 0L
    LibrarySort.TITLE -> b.title.isBlank()
    LibrarySort.AUTHOR, LibrarySort.AUTHOR_SURNAME -> b.author.isNullOrBlank()
    LibrarySort.NARRATOR, LibrarySort.NARRATOR_SURNAME -> b.narrator.isNullOrBlank()
    LibrarySort.SERIES -> b.seriesName.isNullOrBlank()
    LibrarySort.PROGRESS -> false
    LibrarySort.DURATION -> b.duration <= 0L
    LibrarySort.YEAR -> keys.year(b) == null
    LibrarySort.GOODREADS_RATING -> b.goodreadsRating == null
}

private fun sortComparison(a: Book, b: Book, field: LibrarySort, keys: SortKeys): Int = when (field) {
    LibrarySort.PUBLICATION -> compareValues(keys.publication(a), keys.publication(b))
    LibrarySort.DOWNLOAD -> compareValues(keys.downloads[a.uniqueKey], keys.downloads[b.uniqueKey])
    LibrarySort.ADDED -> a.addedOn.compareTo(b.addedOn)
    LibrarySort.RECENT -> recentStamp(a).compareTo(recentStamp(b))
    LibrarySort.TITLE -> a.title.compareTo(b.title, ignoreCase = true)
    LibrarySort.AUTHOR -> (a.author ?: "").compareTo(b.author ?: "", ignoreCase = true)
    LibrarySort.AUTHOR_SURNAME -> keys.surname(a.author).compareTo(keys.surname(b.author), ignoreCase = true)
    LibrarySort.NARRATOR -> (a.narrator ?: "").compareTo(b.narrator ?: "", ignoreCase = true)
    LibrarySort.NARRATOR_SURNAME -> keys.surname(a.narrator).compareTo(keys.surname(b.narrator), ignoreCase = true)
    LibrarySort.SERIES -> {
        val bySeries = (a.seriesName ?: "").compareTo(b.seriesName ?: "", ignoreCase = true)
        if (bySeries != 0) bySeries
        else keys.seriesNumber(a).compareTo(keys.seriesNumber(b))
    }
    LibrarySort.PROGRESS -> bookProgress(a).compareTo(bookProgress(b))
    LibrarySort.DURATION -> a.duration.compareTo(b.duration)
    LibrarySort.YEAR -> (keys.year(a) ?: 0).compareTo(keys.year(b) ?: 0)
    LibrarySort.GOODREADS_RATING -> (a.goodreadsRating ?: 0f).compareTo(b.goodreadsRating ?: 0f)
}

private fun recentStamp(b: Book): Long = maxOf(b.lastReadTime, b.addedOn)

private fun bookProgress(b: Book): Float =
    maxOf(b.readProgress, b.epubProgress ?: 0f, if (b.duration > 0) b.currentTime.toFloat() / b.duration else 0f)

private class SortKeys(val downloads: Map<String, Long>) {
    private val publications = mutableMapOf<String, Long?>()

    fun publication(book: Book): Long? {
        val date = book.publishedDate ?: return null
        if (date !in publications) {
            val full = runCatching { java.time.LocalDate.parse(date.take(10)) }.getOrNull()
            publications[date] = (full ?: publishedYear(book)?.let { java.time.LocalDate.of(it, 1, 1) })?.toEpochDay()
        }
        return publications[date]
    }

    private val surnames = HashMap<String, String>()
    private val years = HashMap<String, Int?>()
    private val seriesNumbers = HashMap<String, Float>()

    fun surname(name: String?): String = name?.let { surnames.getOrPut(it) { surnameOf(it) } } ?: ""

    fun year(book: Book): Int? {
        val date = book.publishedDate ?: return null
        if (date !in years) years[date] = publishedYear(book)
        return years[date]
    }

    fun seriesNumber(book: Book): Float =
        book.seriesNumber?.let { seriesNumbers.getOrPut(it) { it.toFloatOrNull() ?: Float.MAX_VALUE } } ?: Float.MAX_VALUE

    private fun surnameOf(name: String): String {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return ""
        cleaned.substringBefore(',', "").trim().takeIf { it.isNotEmpty() && cleaned.contains(',') }?.let { return it }
        return cleaned.split(';', '&').first().trim().substringAfterLast(' ')
    }
}

private val PublishedYearPattern = Regex("\\d{4}")

internal fun publishedYear(book: Book): Int? =
    book.publishedDate?.let { PublishedYearPattern.find(it)?.value?.toIntOrNull() }

internal fun contributorNames(raw: String?): List<String> =
    raw.orEmpty().split(",").map(String::trim).filter(String::isNotBlank)

internal const val ALL_LIBRARY_SCOPE = "all"

internal fun libraryScopeKey(source: BookSource?, libraryId: String?): String =
    libraryId?.let { "library:$it" } ?: source?.let { "source:${it.name}" } ?: ALL_LIBRARY_SCOPE

internal fun resolveLibraryMedia(
    explicit: MediaFilter?,
    books: List<Book>,
    source: BookSource?,
    libraryId: String?,
): MediaFilter {
    if (explicit != null) return explicit
    if (source == null && libraryId == null) return MediaFilter.ALL
    val scoped = books.asSequence().filter { (source == null || it.source == source) && (libraryId == null || it.libraryId == libraryId) }
    return if (scoped.any() && scoped.all { it.isComic }) MediaFilter.COMICS else MediaFilter.ALL
}

@Serializable
data class LibrarySelection(
    val source: BookSource? = null,
    val libraryId: String? = null,
    val connectionId: String? = null,
)

private val LibrarySelectionJson = Json { ignoreUnknownKeys = true }

internal fun encodeLibrarySelection(selection: LibrarySelection): String = LibrarySelectionJson.encodeToString(selection)

internal fun decodeLibrarySelection(encoded: String): LibrarySelection =
    runCatching { LibrarySelectionJson.decodeFromString<LibrarySelection>(encoded) }.getOrNull() ?: LibrarySelection()

internal fun restorableLibrarySelection(
    saved: LibrarySelection,
    visibleSources: Collection<BookSource>,
    libraries: List<Library>,
    connections: List<ProviderConnection>,
    excludedLibraryIds: Set<String>,
): LibrarySelection {
    val enabled = connections.filter(ProviderConnection::enabled)
    val source = saved.source?.takeIf { it == BookSource.LOCAL || it in visibleSources || enabled.any { c -> c.source == it } }
    val knownLibraries = if (saved.connectionId == null) libraries else libraries.filter { it.connectionId == saved.connectionId }
    val libraryId = saved.libraryId?.takeIf { id ->
        (saved.source == null || source != null) &&
            id !in excludedLibraryIds &&
            (knownLibraries.isEmpty() || knownLibraries.any { it.id == id }) &&
            (saved.connectionId == null || enabled.any { it.id == saved.connectionId })
    }
    return LibrarySelection(source, libraryId, saved.connectionId.takeIf { libraryId != null })
}

internal fun librarySelectionFlow(
    saved: Flow<String>,
    requested: Flow<LibrarySelection?>,
    visibleSources: Flow<Collection<BookSource>>,
    libraries: Flow<List<Library>>,
    connections: Flow<List<ProviderConnection>>,
    excludedLibraryIds: Flow<Set<String>>,
): Flow<LibrarySelection> = combine(
    combine(saved.map(::decodeLibrarySelection), requested) { stored, edit -> edit ?: stored },
    visibleSources,
    libraries,
    connections,
    excludedLibraryIds,
) { selection, sources, available, configured, excluded ->
    restorableLibrarySelection(selection, sources, available, configured, excluded)
}

internal fun isReadInLibrary(book: Book): Boolean =
    book.isFinished || book.readStatus == ReadStatus.COMPLETED ||
        book.serverReadStatus?.uppercase() in setOf("READ", "COMPLETED", "FINISHED")

internal fun libraryOpenListens(book: Book, readingEnabled: Boolean): Boolean =
    book.mediaType != AppMediaType.EBOOK || !readingEnabled

internal fun libraryOpenAllowed(readiness: LibraryOfflineReadiness?, listen: Boolean): Boolean =
    readiness == null || if (listen) readiness.canListen else readiness.canRead

internal fun isDownloadedForMode(book: Book, readiness: LibraryOfflineReadiness?, readingEnabled: Boolean): Boolean =
    book.source != BookSource.LOCAL && readiness?.availableOffline(readingEnabled) == true

internal fun effectiveLibraryMedia(selected: MediaFilter, readingEnabled: Boolean): MediaFilter =
    if (!readingEnabled && selected in ReadingMediaFilters) MediaFilter.ALL else selected

internal fun effectiveLibraryStatus(selected: StatusFilter, readingEnabled: Boolean): StatusFilter =
    if (!readingEnabled && selected == StatusFilter.READING) StatusFilter.LISTENING else selected

internal fun availableLibraryMedia(readingEnabled: Boolean): List<MediaFilter> =
    MediaFilter.entries.filter { readingEnabled || it !in ReadingMediaFilters }

internal fun availableLibraryStatuses(readingEnabled: Boolean): List<StatusFilter> =
    StatusFilter.entries.filter { readingEnabled || it != StatusFilter.READING }

private val ReadingMediaFilters = setOf(MediaFilter.EBOOKS, MediaFilter.COMICS)

internal fun seriesPlaybackOrder(books: List<Book>): List<Book> = books.sortedWith(
    compareBy<Book> { seriesOrdinal(it.seriesNumber) == null }
        .thenBy { seriesOrdinal(it.seriesNumber) ?: Double.MAX_VALUE }
        .thenBy { it.title.lowercase() },
)

internal fun List<Book>.excludingLibraries(excludedLibraryIds: Set<String>): List<Book> =
    if (excludedLibraryIds.isEmpty()) this else filter { book ->
        book.libraryId == null || book.libraryId !in excludedLibraryIds
    }

internal fun libraryActiveFilterCount(
    status: StatusFilter,
    media: MediaFilter,
    advanced: LibraryAdvancedFilters,
): Int = (if (status != StatusFilter.ALL) 1 else 0) +
    (if (media != MediaFilter.ALL) 1 else 0) +
    advanced.genres.size + advanced.languages.size +
    (if (advanced.minimumRating != null) 1 else 0) +
    (if (advanced.series != SeriesFilter.ALL) 1 else 0) +
    advanced.authors.size + advanced.narrators.size + advanced.seriesNames.size

internal fun encodeSortStack(stack: List<SortDescriptor>): String =
    if (stack.isEmpty()) "[]"
    else stack.distinctBy { it.field }.joinToString(",") { "${it.field.name}:${it.direction.name}" }

internal fun decodeSortStack(encoded: String): List<SortDescriptor> {
    if (encoded == "[]") return emptyList()
    if (encoded.isBlank()) return DEFAULT_SORT
    val parsed = encoded.split(',').mapNotNull { entry ->
        val (fieldName, dirName) = entry.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
        val field = runCatching { LibrarySort.valueOf(fieldName) }.getOrNull() ?: return@mapNotNull null
        val direction = runCatching { SortDirection.valueOf(dirName) }.getOrNull() ?: return@mapNotNull null
        SortDescriptor(field, direction)
    }.distinctBy { it.field }
    return parsed.ifEmpty { DEFAULT_SORT }
}

internal fun encodeAdvancedFilters(filters: LibraryAdvancedFilters): String {
    if (!filters.isActive) return ""
    return listOf(
        "g=${encodeFilterValues(filters.genres)}",
        "l=${encodeFilterValues(filters.languages)}",
        "r=${filters.minimumRating ?: ""}",
        "s=${filters.series.name}",
        "a=${encodeFilterValues(filters.authors)}",
        "n=${encodeFilterValues(filters.narrators)}",
        "sn=${encodeFilterValues(filters.seriesNames)}",
    ).joinToString(";")
}

internal fun decodeAdvancedFilters(encoded: String): LibraryAdvancedFilters {
    if (encoded.isBlank()) return LibraryAdvancedFilters()
    val values = encoded.split(';')
        .mapNotNull { part ->
            val index = part.indexOf('=')
            if (index <= 0) null else part.take(index) to part.drop(index + 1)
        }
        .toMap()
    return LibraryAdvancedFilters(
        genres = decodeFilterValues(values["g"].orEmpty()),
        languages = decodeFilterValues(values["l"].orEmpty()),
        minimumRating = values["r"]?.toFloatOrNull(),
        series = values["s"]
            ?.let { runCatching { SeriesFilter.valueOf(it) }.getOrNull() }
            ?: SeriesFilter.ALL,
        authors = decodeFilterValues(values["a"].orEmpty()),
        narrators = decodeFilterValues(values["n"].orEmpty()),
        seriesNames = decodeFilterValues(values["sn"].orEmpty()),
    )
}

private fun encodeFilterValues(values: Set<String>): String =
    values.sortedWith(String.CASE_INSENSITIVE_ORDER).joinToString(",") { value ->
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))
    }

private fun decodeFilterValues(encoded: String): Set<String> =
    encoded.split(',')
        .mapNotNull { value ->
            if (value.isBlank()) return@mapNotNull null
            runCatching {
                String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
            }.getOrNull()
        }
        .toSet()
