package com.enve.hearth.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.LibraryOfflineReadiness
import com.enve.engine.playback.PlaybackFacade
import com.enve.engine.library.RemoteLibraryPage
import com.enve.engine.library.RemoteLibraryRequest
import com.enve.engine.prefs.PreferencesFacade
import com.enve.hearth.includesLibraryBook
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update

internal data class TitleSection(val series: String?, val groups: List<TitleGroup>)

internal data class FilterResults(
    val filter: BookFilter,
    val sections: List<TitleSection>,
    val loading: Boolean,
    val failed: Boolean,
    val playable: List<Book> = emptyList(),
) {
    val count: Int get() = sections.sumOf { it.groups.size }
    val playableCount: Int get() = playable.size
}

internal fun List<TitleSection>.playableBooks(readiness: Map<String, LibraryOfflineReadiness>): List<Book> =
    flatMap { section ->
        section.groups.mapNotNull { group ->
            group.editions.firstOrNull { it.mediaType != AppMediaType.EBOOK && readiness[it.uniqueKey]?.canListen == true }
        }
    }.distinctBy(Book::uniqueKey)

internal data class RelatedBooks(
    val filter: BookFilter?,
    val books: List<Book>,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val unavailableKeys: Set<String> = emptySet(),
)

private data class RemoteRelated(val books: List<Book>, val loading: Boolean, val failed: Boolean)

@HiltViewModel
class BookFilterResultsViewModel @Inject constructor(
    library: LibraryFacade,
    prefs: PreferencesFacade,
    private val playback: PlaybackFacade,
) : ViewModel() {
    internal val folderSettings = FolderSettings(prefs, viewModelScope)
    private val filter = MutableStateFlow<BookFilter?>(null)
    private val retries = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val results: StateFlow<FilterResults?> = combine(
        library.relatedBookState(filter, prefs, includeLinkedEditions = true, retries = retries),
        library.editionLinks,
        prefs.readingEnabled,
        folderSettings.values,
    ) { related, links, reading, settings ->
        val active = related.filter ?: return@combine null
        val options = settings[active.kind] ?: FolderOptions()
        val books = related.books.filter { includesLibraryBook(it, reading) }
        val ready = if (options.status == StatusFilter.DOWNLOADED) library.offlineReadiness(books).first() else emptyMap()
        val ordered = library.folderBooks(books, options, ready, reading)
        val groups = filterTitleGroups(active, ordered, links, preserveOrder = options.sort.isNotEmpty())
        val sections = if (options.sort.isNotEmpty() && groups.isNotEmpty()) listOf(TitleSection(null, groups))
            else filterSections(active, groups)
        FilterResults(active, sections, related.loading, related.failed)
    }.flatMapLatest { result ->
        if (result == null) return@flatMapLatest flowOf(null)
        val candidates = result.sections.flatMap { it.groups }.flatMap { it.editions }.filter { it.mediaType != AppMediaType.EBOOK }
        if (candidates.isEmpty()) return@flatMapLatest flowOf(result)
        library.offlineReadiness(candidates).map { result.copy(playable = result.sections.playableBooks(it)) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun show(active: BookFilter) {
        filter.value = active
    }

    fun playAll(active: BookFilter): Boolean {
        val current = results.value ?: return false
        if (current.filter != active || active != filter.value || current.playable.isEmpty()) return false
        playback.playAll(current.playable, "${active.kind.name}:${active.value}")
        return true
    }

    fun retry() {
        retries.update { it + 1 }
    }
}

internal fun BookFilter.catalogRequest(): RemoteCatalogRequest = when (kind) {
    BookFilterKind.AUTHOR -> RemoteCatalogRequest(authors = setOf(value), groupBySeries = true)
    BookFilterKind.NARRATOR -> RemoteCatalogRequest(narrators = setOf(value))
    BookFilterKind.SERIES -> RemoteCatalogRequest(seriesNames = setOf(value))
    BookFilterKind.GENRE -> RemoteCatalogRequest(genres = setOf(value))
}

private val TitleGroup.seriesTitle: String?
    get() = editions.firstNotNullOfOrNull { it.seriesName?.trim()?.takeIf(String::isNotEmpty) }

private val ReadingOrder = compareBy<TitleGroup> { it.seriesPosition == null }
    .thenBy { it.seriesPosition }
    .thenBy { it.primary.title.lowercase(Locale.ROOT) }
    .thenBy { it.key }

internal fun filterSections(filter: BookFilter, groups: List<TitleGroup>): List<TitleSection> {
    if (groups.isEmpty()) return emptyList()
    if (filter.kind != BookFilterKind.AUTHOR) return listOf(TitleSection(null, groups))
    val bySeries = LinkedHashMap<String, MutableList<TitleGroup>>()
    val standalone = mutableListOf<TitleGroup>()
    groups.forEach { group ->
        val series = group.seriesTitle
        if (series == null) standalone += group
        else bySeries.getOrPut(series.lowercase(Locale.ROOT)) { mutableListOf() } += group
    }
    val series = bySeries.values
        .map { members -> TitleSection(members.first().seriesTitle, members.sortedWith(ReadingOrder)) }
        .sortedWith(compareBy<TitleSection, String>(String.CASE_INSENSITIVE_ORDER) { it.series.orEmpty() })
    return series + listOfNotNull(TitleSection(null, standalone).takeIf { standalone.isNotEmpty() })
}

fun LibraryFacade.relatedBooks(
    filter: Flow<BookFilter?>,
    prefs: PreferencesFacade,
    includeLinkedEditions: Boolean = false,
): Flow<Pair<BookFilter?, List<Book>>> =
    relatedBookState(filter, prefs, includeLinkedEditions, flowOf(0)).map { it.filter to it.books }

@OptIn(ExperimentalCoroutinesApi::class)
internal fun LibraryFacade.relatedBookState(
    filter: Flow<BookFilter?>,
    prefs: PreferencesFacade,
    includeLinkedEditions: Boolean,
    retries: Flow<Int>,
): Flow<RelatedBooks> = combine(filter, prefs.excludedLibraryIds) { active, excluded ->
    active to excluded
}.distinctUntilChanged().flatMapLatest { (active, excluded) ->
    if (active == null || active.value.isBlank()) {
        return@flatMapLatest flowOf(RelatedBooks(null, emptyList()))
    }
    val request = RemoteLibraryRequest(catalog = active.catalogRequest(), excludedLibraryIds = excluded)
    var retained = emptyList<Book>()
    val remote = retries.transformLatest {
        emit(RemoteRelated(retained, loading = true, failed = false))
        val result = collectRemoteSeries(request) { query, cursors ->
            try {
                relatedCatalogPage(query, cursors)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                RemoteLibraryPage(error = "Couldn’t load related books.")
            }
        }
        val fetched = result.books.map { book ->
            when {
                active.kind == BookFilterKind.SERIES && book.seriesName.isNullOrBlank() -> book.copy(seriesName = active.value)
                active.kind == BookFilterKind.AUTHOR && book.author.isNullOrBlank() -> book.copy(author = active.value)
                else -> book
            }
        }
        retained = if (result.complete) fetched else (retained + fetched).associateBy(Book::uniqueKey).values.toList()
        emit(RemoteRelated(retained, loading = false, failed = !result.complete))
    }
    val stored = if (!includeLinkedEditions && active.kind == BookFilterKind.SERIES) {
        flow { emit(booksInSeries(active.value)) }
    } else {
        catalogLocalBooks
    }
    combine(stored, hiddenBookIds, remote) { local, hidden, additions ->
        val unique = LinkedHashMap<String, Book>()
        for (book in local) unique[book.uniqueKey] = book
        for (book in additions.books) {
            val cached = unique[book.uniqueKey]
            unique[book.uniqueKey] = cached?.let { current ->
                current.copy(
                    author = current.author?.takeIf { it.isNotBlank() } ?: book.author,
                    narrator = current.narrator?.takeIf { it.isNotBlank() } ?: book.narrator,
                    categories = current.categories.ifEmpty { book.categories },
                    seriesName = current.seriesName?.takeIf { it.isNotBlank() } ?: book.seriesName,
                    seriesNumber = current.seriesNumber?.takeIf { it.isNotBlank() } ?: book.seriesNumber,
                )
            } ?: book
        }
        val visible = unique.values.filter { it.id !in hidden && it.libraryId !in excluded }
        RelatedBooks(active, visible, additions.loading, additions.failed)
    }
}.flowOn(Dispatchers.Default)

internal fun Flow<Book?>.seriesFilter(): Flow<BookFilter?> = map { book ->
    book?.seriesName?.trim()?.takeIf { it.isNotEmpty() }?.let { BookFilter(BookFilterKind.SERIES, it) }
}.distinctUntilChanged()
